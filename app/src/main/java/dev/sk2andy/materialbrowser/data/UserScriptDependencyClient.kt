package dev.sk2andy.materialbrowser.data

import dev.sk2andy.materialbrowser.blocking.SsrfAddressValidator
import dev.sk2andy.materialbrowser.blocking.SsrfSafeOkHttp
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyFetch
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyFetcher
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyRules
import dev.sk2andy.materialbrowser.readUpTo
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import okhttp3.OkHttpClient
import okhttp3.Request

internal class UserScriptDependencyClient(
    private val client: OkHttpClient = SsrfSafeOkHttp.newClient(
        connectTimeoutMs = CONNECT_TIMEOUT_MILLIS,
        readTimeoutMs = READ_TIMEOUT_MILLIS,
    ),
) : UserScriptDependencyFetcher {
    override fun fetch(url: String, maxBytes: Int): UserScriptDependencyFetch? {
        var currentUrl = url
        repeat(MAX_REDIRECTS + 1) { redirectCount ->
            val parsed = UserScriptDependencyRules.parseUrl(currentUrl) ?: return null
            val host = runCatching { URL(currentUrl).host }.getOrNull() ?: return null
            if (
                parsed.url != currentUrl ||
                !UserScriptDependencyRules.isTrustedFetchHost(host)
            ) return null
            val request = Request.Builder()
                .url(currentUrl)
                .get()
                .header("Accept-Encoding", "identity")
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    val responseCode = response.code
                    if (responseCode in REDIRECT_STATUS_CODES) {
                        if (redirectCount >= MAX_REDIRECTS) return null
                        val location = response.header("Location") ?: return null
                        currentUrl = UserScriptDependencyRules.resolveTrustedRedirect(
                            currentUrl = currentUrl,
                            location = location,
                        ) ?: return null
                        return@repeat
                    }
                    if (responseCode != HttpURLConnection.HTTP_OK) return null
                    val body = response.body
                    val declaredLength = body.contentLength()
                    if (declaredLength > maxBytes) {
                        return UserScriptDependencyFetch(ByteArray(maxBytes + 1))
                    }
                    val bytes = body.byteStream().use { input -> input.readUpTo(maxBytes + 1) }
                    return UserScriptDependencyFetch(
                        bytes = bytes,
                        mimeType = response.header("Content-Type"),
                    )
                }
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    internal fun isPublicAddress(address: InetAddress): Boolean =
        SsrfAddressValidator.isPublicRoutable(address)

    private companion object {
        const val CONNECT_TIMEOUT_MILLIS = 8_000L
        const val READ_TIMEOUT_MILLIS = 12_000L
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
