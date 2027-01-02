package br.dev.castle.shell

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException

/** Server addresses, as typed and as used. An address always ends in "/". */
object Address {

    /** What to try for what was typed, in order: without a scheme, https and then http. */
    fun candidates(typed: String): List<String> {
        val text = typed.trim()
        if (text.isEmpty()) return emptyList()
        val withScheme = if ("://" in text) listOf(text) else listOf("https://$text", "http://$text")
        return withScheme.mapNotNull(::normalize)
    }

    fun normalize(address: String): String? {
        val uri = parse(address) ?: return null
        val path = uri.rawPath.orEmpty().removeSuffix("index.html").trimEnd('/')
        return origin(uri) + path + "/"
    }

    /** "https://host:port", the way a page's origin is written. Null if it isn't http(s). */
    fun origin(address: String): String? = parse(address)?.let(::origin)

    fun host(address: String): String? = parse(address)?.host?.removeSurrounding("[", "]")

    private fun origin(uri: URI): String {
        val scheme = uri.scheme.lowercase()
        val standard = if (scheme == "https") 443 else 80
        val port = if (uri.port == -1 || uri.port == standard) "" else ":${uri.port}"
        return "$scheme://${uri.host.lowercase()}$port"
    }

    private fun parse(address: String): URI? {
        val uri = try {
            URI(address)
        } catch (_: URISyntaxException) {
            return null
        }
        val http = uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)
        return uri.takeIf { http && !it.host.isNullOrEmpty() && it.userInfo == null && it.port <= 65535 }
    }

    /** Whether Android 17 and later ask for a permission to reach it. */
    fun isLocal(address: InetAddress): Boolean {
        if (address.isSiteLocalAddress || address.isLinkLocalAddress) return true
        val bytes = address.address.map { it.toInt() and 0xff }
        if (address is Inet6Address) return bytes[0] and 0xfe == 0xfc  // fc00::/7, unique local
        return bytes[0] == 100 && bytes[1] and 0xc0 == 64  // 100.64.0.0/10, carriers and some VPNs
    }
}
