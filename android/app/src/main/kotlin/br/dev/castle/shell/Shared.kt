package br.dev.castle.shell

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.WebResourceResponse
import androidx.core.content.IntentCompat
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Files sent by another app's "Share". The page reads them at addresses only it is told,
 *  which never reach the server: the app answers them itself. */
class Shared private constructor(private val resolver: ContentResolver, private val files: List<Item>) {

    private class Item(val name: String, val mime: String, val uri: Uri)

    private val path = "/__castle__/${UUID.randomUUID()}/"

    /** What the page gets; see `share` in shell.js. */
    fun describe(origin: String): String = JSONArray().apply {
        files.forEachIndexed { index, file ->
            put(JSONObject().put("name", file.name).put("type", file.mime).put("url", "$origin$path$index"))
        }
    }.toString()

    /** The answer to a request of the page's, if it's for one of these files. */
    fun answer(url: Uri): WebResourceResponse? {
        val requested = url.path.orEmpty()
        if (!requested.startsWith(path)) return null
        val file = requested.removePrefix(path).toIntOrNull()?.let(files::getOrNull)
        val headers = mapOf("Cache-Control" to "no-store")
        return try {
            WebResourceResponse(file!!.mime, null, 200, "OK", headers, resolver.openInputStream(file.uri))
        } catch (_: Exception) {  // gone, or no longer allowed: whatever the other app's provider throws
            WebResourceResponse("text/plain", null, 404, "Not Found", headers, null)
        }
    }

    companion object {
        /** Null if the intent isn't a share, or has no file the app may read. */
        fun from(context: Context, intent: Intent): Shared? {
            val uris = when (intent.action) {
                Intent.ACTION_SEND ->
                    listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
                Intent.ACTION_SEND_MULTIPLE ->
                    IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                else -> return null
            }
            val resolver = context.contentResolver
            // Only other apps' content: a file:// or the app's own provider would lend them its private files.
            val files = uris
                .filter { it.scheme == ContentResolver.SCHEME_CONTENT && it.authority != "${context.packageName}.files" }
                .map { uri ->
                    val mime = resolver.getType(uri) ?: intent.type?.takeIf { '*' !in it } ?: "application/octet-stream"
                    Item(nameOf(resolver, uri), mime, uri)
                }
            return if (files.isEmpty()) null else Shared(resolver, files)
        }

        private fun nameOf(resolver: ContentResolver, uri: Uri): String {
            val name = try {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            } catch (_: Exception) {
                null  // some providers don't answer queries
            }
            return FileNames.safe(name ?: uri.lastPathSegment.orEmpty())
        }
    }
}
