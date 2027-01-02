package br.dev.castle.shell

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.Insets
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.Executors
import org.json.JSONObject

/**
 * The whole app: asks where the server is, then shows the server's own page, and does for
 * it what a browser would: camera and files, downloads, the back button, files shared
 * from other apps.
 */
class MainActivity : ComponentActivity() {

    private lateinit var preferences: SharedPreferences
    private lateinit var files: Files
    private lateinit var root: View
    private lateinit var web: WebView
    private lateinit var loading: View
    private lateinit var screen: FrameLayout
    private lateinit var bar: View
    private lateinit var barText: TextView
    private lateinit var barOpen: View

    /** What [screen] has, when it's on. */
    private var connect: ConnectScreen? = null
    private var problem: String? = null

    /** Everything slow, one at a time and in order. */
    private val background = Executors.newSingleThreadExecutor()

    private var supported = false
    private var server: String? = null
    private var pageScript: ScriptHandler? = null
    private var loadFailed = false
    private var stoppedAt = 0L

    private var shared: Shared? = null
    private var sharedDelivered = true

    private var fileChoice: ValueCallback<Array<Uri>>? = null
    private var photo: Uri? = null
    private var savingFromPage: Files.Download? = null

    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        answerFileChoice(photo?.takeIf { taken }?.let { arrayOf(it) })
    }

    private val pickFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data?.takeIf { result.resultCode == RESULT_OK }
        val several = data?.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it).uri } }
        answerFileChoice((several ?: listOfNotNull(data?.data)).toTypedArray())
    }

    private var afterLocalNetwork: (() -> Unit)? = null
    private val askLocalNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        afterLocalNetwork?.invoke()
        afterLocalNetwork = null
    }

    // --- life ---------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.main)
        preferences = getSharedPreferences("app", MODE_PRIVATE)
        files = Files(applicationContext)
        bindViews()
        paint(getColor(R.color.background))
        keepClearOfSystemBars()
        offerChangeServerShortcut()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = goBack()
        })

        supported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        if (!supported) {
            showProblem(getString(R.string.old_webview))
            return
        }
        setUpWeb()
        if (savedInstanceState == null) background.execute { files.clearTemporary() }
        server = preferences.getString(SERVER, null)
        // After a rotation or a restart by the system, the intent is an old one.
        if (savedInstanceState == null) receive(intent)
        if (server == null || intent.action == CHANGE_SERVER && savedInstanceState == null) showConnect() else openServer()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!supported) return
        if (intent.action == CHANGE_SERVER) showConnect() else receive(intent)
        deliverShared()
    }

    override fun onStart() {
        super.onStart()
        // A browser tab can be reloaded; here, a page left for long reloads itself, unless it's in use.
        val away = SystemClock.elapsedRealtime() - stoppedAt
        if (stoppedAt != 0L && away > STALE_AFTER && web.isVisible) {
            inPage("castleApp.idle()") { idle -> if (idle) web.reload() }
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()  // or a session could be lost with the process
    }

    override fun onStop() {
        super.onStop()
        stoppedAt = SystemClock.elapsedRealtime()
    }

    override fun onDestroy() {
        background.shutdown()
        web.destroy()
        super.onDestroy()
    }

    // The theme is picked when the activity starts, and the page asks it whether it's dark.
    override fun onConfigurationChanged(newConfig: Configuration) {
        setTheme(R.style.App)
        theme.rebase()
        super.onConfigurationChanged(newConfig)
        if (web.isVisible) return
        paint(getColor(R.color.background))
        // The app's own screens keep the colors they were made with, so they're made again.
        val typing = connect?.address?.text?.toString()
        problem?.let(::showProblem)
        if (typing != null) {
            showConnect()
            connect?.address?.setText(typing)
        }
    }

    private fun goBack() {
        when {
            connect != null && server != null -> cancelConnect()
            web.isVisible -> inPage("castleApp.back()") { wentBack ->
                when {
                    wentBack -> Unit
                    // A login page in front of the server has a history; the app's page doesn't.
                    !atServer() && web.canGoBack() -> web.goBack()
                    else -> moveTaskToBack(true)
                }
            }
            else -> moveTaskToBack(true)
        }
    }

    // --- screens ------------------------------------------------------------------------

    private fun bindViews() {
        root = findViewById(R.id.root)
        web = findViewById(R.id.web)
        loading = findViewById(R.id.loading)
        screen = findViewById(R.id.screen)
        bar = findViewById(R.id.bar)
        barText = findViewById(R.id.bar_text)
        barOpen = findViewById(R.id.bar_open)
    }

    private fun show(view: View) {
        if (view !== screen) {
            if (connect != null) WindowCompat.getInsetsController(window, root).hide(WindowInsetsCompat.Type.ime())
            screen.removeAllViews()
            connect = null
            problem = null
        }
        for (each in listOf(web, loading, screen)) each.isVisible = each === view
        if (view !== web) paint(getColor(R.color.background))
    }

    private inner class ConnectScreen {
        private val view = layoutInflater.inflate(R.layout.connect, screen, false)
        private val status: TextView = view.findViewById(R.id.connect_status)
        private val button: Button = view.findViewById(R.id.connect_button)
        val address: EditText = view.findViewById(R.id.address)

        init {
            address.setText(server.orEmpty())
            status.text = getString(R.string.server_help, getString(R.string.app_name))
            button.setOnClickListener { tryConnect(this) }
            address.setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_GO && button.isEnabled) tryConnect(this)
                action == EditorInfo.IME_ACTION_GO
            }
            view.findViewById<View>(R.id.connect_cancel).apply {
                isVisible = server != null
                setOnClickListener { cancelConnect() }
            }
            screen.removeAllViews()
            screen.addView(view)
        }

        fun connecting() {
            button.isEnabled = false
            button.setText(R.string.connecting)
        }

        fun failed(why: String) {
            button.isEnabled = true
            button.setText(R.string.connect)
            status.text = why
        }
    }

    private fun showConnect() {
        problem = null
        connect = ConnectScreen()
        show(screen)
    }

    private fun cancelConnect() {
        if (loadFailed || !atServer()) openServer() else show(web)
    }

    private fun showProblem(text: String) {
        connect = null
        problem = text
        val view = layoutInflater.inflate(R.layout.problem, screen, false)
        view.findViewById<TextView>(R.id.problem_text).text = text
        val retry = view.findViewById<Button>(R.id.problem_retry)
        val change = view.findViewById<View>(R.id.problem_change)
        retry.setOnClickListener { openServer() }
        change.setOnClickListener { showConnect() }
        // Android doesn't ask again once it's been refused twice: the way back is the settings.
        if (localNetworkDenied && !shouldShowRequestPermissionRationale(LOCAL_NETWORK)) {
            retry.setText(R.string.app_settings)
            retry.setOnClickListener {
                retry.setText(R.string.retry)
                retry.setOnClickListener { openServer() }
                start(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
            }
        }
        retry.isVisible = supported
        change.isVisible = supported
        screen.removeAllViews()
        screen.addView(view)
        show(screen)
    }

    /** The system bars are see-through: they show the root's color, which follows the page's. */
    private fun paint(color: Int) {
        root.setBackgroundColor(color)
        val light = ColorUtils.calculateLuminance(color) > 0.5
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun keepClearOfSystemBars() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val types = WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime()
            val space = insets.getInsets(types)
            view.setPadding(space.left, space.top, space.right, space.bottom)
            // The page must not leave the same space again.
            WindowInsetsCompat.Builder(insets).setInsets(types, Insets.NONE).build()
        }
    }

    private fun showBar(text: String, file: SavedFile? = null, forMs: Long = 0) {
        bar.removeCallbacks(hideBar)
        barText.text = text
        barOpen.isVisible = file != null
        barOpen.setOnClickListener {
            bar.isVisible = false
            if (file != null) openFile(file)
        }
        bar.isVisible = true
        if (forMs > 0) bar.postDelayed(hideBar, forMs)
    }

    private val hideBar = Runnable { bar.isVisible = false }

    /** Long press on the app's icon; the way to change servers that no page can hide. */
    @SuppressLint("ReportShortcutUsage")  // a fixed entry, not one to be ranked
    private fun offerChangeServerShortcut() {
        val label = getString(R.string.change_server)
        val shortcut = ShortcutInfo.Builder(this, CHANGE_SERVER)
            .setShortLabel(label)
            .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(Intent(CHANGE_SERVER, null, this, MainActivity::class.java))
            .build()
        getSystemService(ShortcutManager::class.java)?.dynamicShortcuts = listOf(shortcut)
    }

    // --- connecting ---------------------------------------------------------------------

    private fun tryConnect(form: ConnectScreen) {
        val candidates = Address.candidates(form.address.text.toString())
        if (candidates.isEmpty()) return form.failed(getString(R.string.bad_address))
        val host = Address.host(candidates.first())!!
        form.connecting()
        withLocalNetwork(host) {
            inBackground({ Server.find(candidates, getString(R.string.app_name)) }) { answer ->
                if (connect !== form) return@inBackground  // cancelled meanwhile
                when (val found = answer.getOrDefault(Server.Answer.NoAnswer)) {
                    is Server.Answer.Found -> {
                        server = found.address
                        preferences.edit { putString(SERVER, found.address) }
                        openServer()
                    }
                    Server.Answer.OtherServer ->
                        form.failed(getString(R.string.not_this_app, getString(R.string.app_name)))
                    Server.Answer.BadCertificate -> form.failed(getString(R.string.bad_certificate, host))
                    Server.Answer.NoAnswer -> form.failed(noAnswer(host))
                }
            }
        }
    }

    private fun openServer() {
        val address = server ?: return showConnect()
        loadFailed = false
        show(loading)
        tiePageToApp(Address.origin(address)!!)
        withLocalNetwork(Address.host(address)!!) {
            // Never the cached page: with the server away, it would open with nothing in it.
            web.loadUrl(address, mapOf("Cache-Control" to "no-cache"))
        }
    }

    private fun noAnswer(host: String) =
        if (localNetworkDenied) getString(R.string.local_network_denied) else getString(R.string.unreachable, host)

    private var localNetworkDenied = false

    /** Since Android 17 an app needs a permission to reach devices on the same network. It's only
     *  asked for a server that is on it: one reached through the internet works without it. */
    private fun withLocalNetwork(host: String, then: () -> Unit) {
        if (Build.VERSION.SDK_INT < 37 || checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) {
            localNetworkDenied = false
            return then()
        }
        // A name that can't be found may be one of the local network's (.local), which needs it too.
        inBackground({ InetAddress.getAllByName(host).any(Address::isLocal) }) { local ->
            if (!local.getOrDefault(true)) return@inBackground then()
            afterLocalNetwork = {
                localNetworkDenied = checkSelfPermission(LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
                then()
            }
            askLocalNetwork.launch(LOCAL_NETWORK)
        }
    }

    // --- the page -----------------------------------------------------------------------

    @SuppressLint("SetJavaScriptEnabled")  // the page is the server's app
    private fun setUpWeb() {
        web.setBackgroundColor(Color.TRANSPARENT)
        web.isHorizontalScrollBarEnabled = false
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            userAgentString += " CastleApp/${packageManager.getPackageInfo(packageName, 0).versionName}"
        }
        WebView.setWebContentsDebuggingEnabled(
            applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        )
        web.webViewClient = Page()
        web.webChromeClient = Chooser()
        web.setDownloadListener { url, _, disposition, _, _ ->
            // Files shown in place (a PDF in a frame) end up here too, because a WebView can't
            // show them. Only what the server sends to be saved is a download.
            if (disposition.orEmpty().trimStart().startsWith("attachment", ignoreCase = true)) download(url)
        }
    }

    /** Only the server's own pages can talk to the app, not a login page in front of it. */
    @SuppressLint("RequiresFeature")  // checked in onCreate
    private fun tiePageToApp(origin: String) {
        if (pageScript != null) {
            pageScript?.remove()
            WebViewCompat.removeWebMessageListener(web, NATIVE)
        }
        val origins = setOf(origin)
        WebViewCompat.addWebMessageListener(web, NATIVE, origins) { _, message, _, isMainFrame, reply ->
            if (isMainFrame) onPageMessage(message, reply)
        }
        val script = assets.open("shell.js").bufferedReader().use { it.readText() }
        pageScript = WebViewCompat.addDocumentStartJavaScript(web, script, origins)
    }

    private fun atServer() = server != null && Address.origin(web.url.orEmpty()) == Address.origin(server!!)

    /** Runs an expression of shell.js's; false when the page doesn't have it. */
    private fun inPage(expression: String, then: (Boolean) -> Unit) {
        web.evaluateJavascript("!!(window.castleApp && $expression)") { then(it == "true") }
    }

    private inner class Page : WebViewClient() {

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            loadFailed = false
        }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            if (!loadFailed && connect == null) show(web)
        }

        override fun onPageFinished(view: WebView, url: String?) = deliverShared()

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
            shared?.answer(request.url)

        // Links that leave the server open in the browser. A redirect doesn't, nor does anything
        // in a login page: signing in through a proxy has to end back here.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            val isWeb = url.scheme == "http" || url.scheme == "https"
            if (isWeb && (request.isRedirect || !request.hasGesture() || !atServer())) return false
            if (isWeb && Address.origin(url.toString()) == Address.origin(server!!)) return false
            if (isWeb || url.scheme == "mailto" || url.scheme == "tel") start(Intent(Intent.ACTION_VIEW, url))
            return true
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) fail(noAnswer(request.url.host.orEmpty()))
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (request.isForMainFrame && response.statusCode >= 500) {
                fail(getString(R.string.server_error, request.url.host, response.statusCode))
            }
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            fail(getString(R.string.bad_certificate, Address.host(error.url)))
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            recreate()
            return true
        }

        private fun fail(text: String) {
            if (loadFailed) return  // the first error is the telling one
            loadFailed = true
            if (connect == null) showProblem(text)
        }
    }

    // --- what the page asks (shell.js) --------------------------------------------------

    private fun onPageMessage(message: WebMessageCompat, reply: JavaScriptReplyProxy) {
        if (message.type == WebMessageCompat.TYPE_ARRAY_BUFFER) {
            val piece = message.arrayBuffer
            return pageStep(reply) { savingFromPage?.output?.write(piece) ?: throw IOException("nothing being saved") }
        }
        val asked = JSONObject(message.data ?: return)
        when (asked.optString("type")) {
            "color" -> parseColor(asked.optString("value"))?.let { if (web.isVisible || loading.isVisible) paint(it) }
            "change-server" -> showConnect()
            "open" -> open(asked.getString("url"))
            "save" -> {
                val name = FileNames.safe(asked.optString("name"))
                showBar(getString(R.string.downloading, name))
                pageStep(reply) {
                    savingFromPage?.discard()
                    savingFromPage = files.Download(name, asked.optString("mime"))
                }
            }
            "save-end" -> inBackground({ savingFromPage!!.finish().also { savingFromPage = null } }, ::showSaved)
            "save-failed" -> inBackground({
                savingFromPage?.discard()
                savingFromPage = null
            }) { showBar(getString(R.string.download_failed), forMs = BAR_TIME) }
        }
    }

    /** Does one step of saving a file of the page's, and only then lets it send the next. */
    @SuppressLint("RequiresFeature")  // checked in onCreate
    private fun pageStep(reply: JavaScriptReplyProxy, step: () -> Unit) {
        inBackground(step) { done -> reply.postMessage(if (done.isSuccess) "ok" else "failed") }
    }

    private fun parseColor(value: String): Int? = try {
        value.toColorInt()
    } catch (_: IllegalArgumentException) {
        null
    }

    // --- downloads ----------------------------------------------------------------------

    private fun download(url: String) {
        val userAgent = web.settings.userAgentString
        showBar(getString(R.string.downloading, "").trim())
        inBackground({ files.download(url, userAgent) }, ::showSaved)
    }

    private fun showSaved(saved: Result<SavedFile>) = saved.fold(
        { showBar(getString(R.string.saved, it.name), it, BAR_TIME) },
        { showBar(getString(R.string.download_failed), forMs = BAR_TIME) }
    )

    /** "Open": in the phone's app for it, as there are no tabs here. */
    private fun open(url: String) {
        if (Address.origin(url) != Address.origin(server!!)) return
        val userAgent = web.settings.userAgentString
        loading.isVisible = true
        inBackground({ files.fetchToOpen(url, userAgent) }) { fetched ->
            loading.isVisible = false
            fetched.fold(::openFile) { showBar(getString(R.string.download_failed), forMs = BAR_TIME) }
        }
    }

    private fun openFile(file: SavedFile) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(file.uri, file.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        start(Intent.createChooser(view, file.name))
    }

    private fun start(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // no app for it on this phone
        }
    }

    // --- choosing files -----------------------------------------------------------------

    private inner class Chooser : WebChromeClient() {
        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams
        ): Boolean {
            answerFileChoice(null)
            fileChoice = callback
            val types = params.acceptTypes.filter { '/' in it }
            if (params.isCaptureEnabled && types.any { it.startsWith("image/") }) {
                try {
                    photo = files.newPhoto().also(takePhoto::launch)
                    return true
                } catch (_: ActivityNotFoundException) {
                    // no camera app: a photo from the gallery, then
                }
            }
            val pick = Intent(Intent.ACTION_GET_CONTENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(types.singleOrNull() ?: "*/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
            if (types.size > 1) pick.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            try {
                pickFiles.launch(pick)
            } catch (_: ActivityNotFoundException) {
                answerFileChoice(null)
            }
            return true
        }
    }

    /** The page waits for an answer, even for "nothing", before it can ask again. */
    private fun answerFileChoice(chosen: Array<Uri>?) {
        fileChoice?.onReceiveValue(chosen)
        fileChoice = null
        photo = null
    }

    // --- files shared from other apps ---------------------------------------------------

    private fun receive(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val received = Shared.from(this, intent)
        if (received == null) {
            showBar(getString(R.string.share_failed), forMs = BAR_TIME)
            return
        }
        shared = received
        sharedDelivered = false
    }

    /** Once the page is there: right away, or after connecting or signing in through a proxy. */
    private fun deliverShared() {
        val files = shared
        if (sharedDelivered || files == null || loadFailed || !atServer() || web.progress < 100) return
        sharedDelivered = true
        inPage("castleApp.share(${files.describe(Address.origin(server!!)!!)})") { taken ->
            if (!taken) showBar(getString(R.string.share_unsupported), forMs = BAR_TIME)
        }
    }

    // --- threads ------------------------------------------------------------------------

    private fun <T> inBackground(work: () -> T, then: (Result<T>) -> Unit) {
        background.execute {
            val result = runCatching(work)
            runOnUiThread { if (!isDestroyed) then(result) }
        }
    }

    private companion object {
        const val SERVER = "server"
        const val CHANGE_SERVER = "br.dev.castle.shell.CHANGE_SERVER"
        const val NATIVE = "castleNative"
        @SuppressLint("InlinedApi")  // only used from Android 17 on
        const val LOCAL_NETWORK = Manifest.permission.ACCESS_LOCAL_NETWORK
        const val STALE_AFTER = 30 * 60 * 1000L
        const val BAR_TIME = 8_000L
    }
}
