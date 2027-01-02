package br.dev.castle.shell

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException

/** Finds out what's at an address, before it's kept. */
object Server {

    sealed interface Answer {
        /** It's the app, or a login page in front of it (a proxy's), which opens in the app too. */
        data class Found(val address: String) : Answer
        data object OtherServer : Answer
        data object BadCertificate : Answer
        data object NoAnswer : Answer
    }

    /** The first address that answers as the app; otherwise, the most telling failure. */
    fun find(addresses: List<String>, appName: String): Answer {
        val answers = mutableListOf<Answer>()
        for (address in addresses) {
            val answer = ask(address, appName)
            if (answer is Answer.Found) return answer
            answers += answer
        }
        return listOf(Answer.OtherServer, Answer.BadCertificate).firstOrNull(answers::contains) ?: Answer.NoAnswer
    }

    private fun ask(address: String, appName: String): Answer {
        var url = address
        try {
            repeat(MAX_REDIRECTS) {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 10_000
                connection.setRequestProperty("Accept", "text/html")
                try {
                    val status = connection.responseCode
                    val location = connection.getHeaderField("Location")
                    if (status in 300..399 && location != null) {
                        val next = URI(url).resolve(location).toString()
                        if (Address.host(next) != Address.host(url)) return Answer.Found(Address.normalize(url)!!)
                        url = next
                        return@repeat
                    }
                    if (status != 200) return Answer.OtherServer
                    val page = connection.inputStream.use { it.readStart(PAGE_START) }
                    val isApp = Regex("<title>\\s*" + Regex.escape(appName)).containsMatchIn(page)
                    return if (isApp) Answer.Found(Address.normalize(url)!!) else Answer.OtherServer
                } finally {
                    connection.disconnect()
                }
            }
            return Answer.OtherServer
        } catch (e: IOException) {
            // Any other TLS failure may just be a plain http server being asked for https.
            val certificate = generateSequence<Throwable>(e) { it.cause }.any { it is CertificateException }
            return if (certificate || e is SSLPeerUnverifiedException) Answer.BadCertificate else Answer.NoAnswer
        } catch (_: IllegalArgumentException) {
            return Answer.OtherServer  // a redirect to something that isn't an address
        }
    }

    private fun InputStream.readStart(limit: Int): String {
        val buffer = ByteArray(limit)
        var size = 0
        while (size < limit) {
            val read = read(buffer, size, limit - size)
            if (read < 0) break
            size += read
        }
        return String(buffer, 0, size, Charsets.UTF_8)
    }

    private const val MAX_REDIRECTS = 5
    private const val PAGE_START = 16 * 1024
}
