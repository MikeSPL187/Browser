package dev.sk2andy.materialbrowser.data

import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyFetch
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyFetcher
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyRules
import dev.sk2andy.materialbrowser.readUpTo
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal class UserScriptDependencyClient : UserScriptDependencyFetcher {
    override fun fetch(url: String, maxBytes: Int): UserScriptDependencyFetch? {
        var currentUrl = url
        repeat(MAX_REDIRECTS + 1) { redirectCount ->
            val parsed = UserScriptDependencyRules.parseUrl(currentUrl) ?: return null
            val host = URL(currentUrl).host
            if (
                parsed.url != currentUrl ||
                !UserScriptDependencyRules.isTrustedFetchHost(host) ||
                !hasOnlyPublicAddresses(host)
            ) return null
            val connection = runCatching {
                URL(currentUrl).openConnection() as HttpsURLConnection
            }.getOrNull() ?: return null
            try {
                connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
                connection.readTimeout = READ_TIMEOUT_MILLIS
                connection.instanceFollowRedirects = false
                connection.requestMethod = "GET"
                connection.setRequestProperty("Accept-Encoding", "identity")
                val responseCode = connection.responseCode
                if (responseCode in REDIRECT_STATUS_CODES) {
                    if (redirectCount >= MAX_REDIRECTS) return null
                    val location = connection.getHeaderField("Location") ?: return null
                    currentUrl = UserScriptDependencyRules.resolveTrustedRedirect(
                        currentUrl = currentUrl,
                        location = location,
                    ) ?: return null
                    return@repeat
                }
                if (responseCode != HttpURLConnection.HTTP_OK) return null
                val declaredLength = connection.contentLengthLong
                if (declaredLength > maxBytes) {
                    return UserScriptDependencyFetch(ByteArray(maxBytes + 1))
                }
                val bytes = connection.inputStream.use { input -> input.readUpTo(maxBytes + 1) }
                return UserScriptDependencyFetch(
                    bytes = bytes,
                    mimeType = connection.contentType,
                )
            } catch (_: Exception) {
                return null
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private fun hasOnlyPublicAddresses(host: String): Boolean = runCatching {
        val addresses = InetAddress.getAllByName(host)
        addresses.isNotEmpty() && addresses.all(::isPublicAddress)
    }.getOrDefault(false)

    internal fun isPublicAddress(address: InetAddress): Boolean {
        if (
            address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) return false
        val bytes = address.address
        return when (bytes.size) {
            4 -> isPublicIpv4(bytes)
            16 -> isPublicIpv6(bytes)
            else -> false
        }
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        if (b0 == 0 || b0 == 10 || b0 == 127) return false
        if (b0 == 100 && b1 in 64..127) return false // RFC 6598 CGNAT 100.64.0.0/10
        if (b0 == 169 && b1 == 254) return false // Link-local
        if (b0 == 172 && b1 in 16..31) return false // RFC 1918
        if (b0 == 192 && b1 == 168) return false // RFC 1918
        if (b0 == 192 && b1 == 0 && b2 == 0) return false // IETF protocol assignments
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return false // Benchmarking
        if (b0 >= 224) return false // Multicast / reserved
        return true
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and 0xFF
        // fc00::/7 Unique Local Addresses (ULA)
        if ((b0 and 0xFE) == 0xFC) return false
        // IPv4-mapped ::ffff:0:0/96
        val isIpv4Mapped = (0 until 10).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF &&
            (bytes[11].toInt() and 0xFF) == 0xFF
        if (isIpv4Mapped) {
            return isPublicIpv4(byteArrayOf(bytes[12], bytes[13], bytes[14], bytes[15]))
        }
        return true
    }

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 8_000
        const val READ_TIMEOUT_MILLIS = 12_000
        const val MAX_REDIRECTS = 3
        val REDIRECT_STATUS_CODES = setOf(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307,
            308,
        )
    }
}
