package br.dev.castle.shell

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/** A file the phone has, ready to be opened by another app. */
data class SavedFile(val name: String, val mime: String, val uri: Uri)

/** What a download's name and type are, from its headers. */
object FileNames {

    fun fromHeader(contentDisposition: String?, fallback: String): String {
        val header = contentDisposition.orEmpty()
        val encoded = Regex("""filename\*\s*=\s*UTF-8''([^;\s]+)""", RegexOption.IGNORE_CASE).find(header)
        val plain = Regex("""filename\s*=\s*(?:"([^"]*)"|([^;\s]+))""", RegexOption.IGNORE_CASE).find(header)
        val name = encoded?.let { percentDecode(it.groupValues[1]) }
            ?: plain?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            ?: fallback
        return safe(name)
    }

    /** One path segment, whatever the server says. */
    fun safe(name: String): String {
        val clean = name.replace(Regex("""[/\\:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.')
        return clean.takeLast(150).ifEmpty { "file" }
    }

    // Not URLDecoder: it turns "+" into a space.
    private fun percentDecode(text: String): String? {
        val bytes = ByteArrayOutputStream()
        var i = 0
        while (i < text.length) {
            if (text[i] == '%') {
                val byte = text.substring(i + 1, minOf(i + 3, text.length)).toIntOrNull(16) ?: return null
                bytes.write(byte)
                i += 3
            } else {
                bytes.write(text[i].toString().toByteArray())
                i++
            }
        }
        return bytes.toString("UTF-8")
    }
}

/** Downloads and temporary files. Everything here blocks: call it off the main thread. */
class Files(private val context: Context) {

    /** A file being written to the phone's Downloads, visible only once [finish]ed. */
    inner class Download(name: String, mime: String) {
        private val resolver = context.contentResolver
        private val name = FileNames.safe(name)
        private val mime = typeOf(name, mime)
        private val uri: Uri = resolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, this@Download.name)
                put(MediaStore.Downloads.MIME_TYPE, this@Download.mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        ) ?: throw IOException("no Downloads folder")
        val output: OutputStream = resolver.openOutputStream(uri) ?: throw IOException("can't write to Downloads")

        fun finish(): SavedFile {
            output.close()
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return SavedFile(name, mime, uri)
        }

        fun discard() {
            try {
                output.close()
            } catch (_: IOException) {
                // it's going away anyway
            }
            resolver.delete(uri, null, null)
        }
    }

    /** From the server to Downloads. */
    fun download(url: String, userAgent: String): SavedFile = fetch(url, userAgent) { name, mime, input ->
        val download = Download(name, mime)
        try {
            input.copyTo(download.output)
            download.finish()
        } catch (e: IOException) {
            download.discard()
            throw e
        }
    }

    /** From the server to a temporary file another app can read. */
    fun fetchToOpen(url: String, userAgent: String): SavedFile = fetch(url, userAgent) { name, mime, input ->
        val file = File(folder("open"), name)
        file.outputStream().use(input::copyTo)
        SavedFile(name, mime, shareable(file))
    }

    /** Where the camera app puts a photo. */
    fun newPhoto(): Uri = shareable(File(folder("camera"), "photo-${System.currentTimeMillis()}.jpg"))

    /** Documents opened and photos taken shouldn't pile up, in the clear, in the app's cache. */
    fun clearTemporary() {
        File(context.cacheDir, "open").deleteRecursively()
        File(context.cacheDir, "camera").deleteRecursively()
    }

    private fun folder(name: String) = File(context.cacheDir, name).apply { mkdirs() }

    private fun shareable(file: File) = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    private fun <T> fetch(url: String, userAgent: String, read: (String, String, InputStream) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("User-Agent", userAgent)
        CookieManager.getInstance().getCookie(url)?.let { connection.setRequestProperty("Cookie", it) }
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val fallback = URL(url).path.substringAfterLast('/')
            val name = FileNames.fromHeader(connection.getHeaderField("Content-Disposition"), fallback)
            return connection.inputStream.use { read(name, typeOf(name, connection.contentType), it) }
        } finally {
            connection.disconnect()
        }
    }

    // The server sends what it doesn't preview as octet-stream; the phone needs the real type to open it.
    private fun typeOf(name: String, mime: String?): String {
        val sent = mime.orEmpty().substringBefore(';').trim().lowercase()
        if (sent.isNotEmpty() && sent != OCTET_STREAM) return sent
        val extension = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: OCTET_STREAM
    }

    private companion object {
        const val OCTET_STREAM = "application/octet-stream"
    }
}
