package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import java.net.IDN
import java.util.Locale

internal object TlsErrorRules {
    fun isForMainFrame(
        errorUrl: String?,
        currentMainFrameUrls: Collection<String?>,
    ): Boolean {
        val errorTarget = normalizedTarget(errorUrl) ?: return false
        return currentMainFrameUrls.any { candidate ->
            normalizedTarget(candidate) == errorTarget
        }
    }

    private fun normalizedTarget(rawUrl: String?): Target? {
        val parts = BrowserUriPolicy.parseHttpParts(rawUrl) ?: return null
        val host = if (':' in parts.asciiHost) {
            parts.asciiHost.lowercase(Locale.ROOT)
        } else {
            runCatching { IDN.toASCII(parts.host, IDN.USE_STD3_ASCII_RULES) }
                .getOrNull()
                ?.lowercase(Locale.ROOT)
                ?.removeSuffix(".")
                ?.takeIf(String::isNotEmpty)
                ?: return null
        }
        val withoutFragment = parts.pathAndSuffix.substringBefore('#')
        val queryIndex = withoutFragment.indexOf('?')
        val rawPath = if (queryIndex >= 0) withoutFragment.substring(0, queryIndex) else withoutFragment
        val rawQuery = if (queryIndex >= 0) withoutFragment.substring(queryIndex + 1) else null
        return Target(
            scheme = parts.scheme,
            host = host,
            port = parts.effectivePort,
            path = rawPath.takeIf(String::isNotEmpty) ?: "/",
            query = rawQuery,
        )
    }

    private data class Target(
        val scheme: String,
        val host: String,
        val port: Int,
        val path: String,
        val query: String?,
    )
}
