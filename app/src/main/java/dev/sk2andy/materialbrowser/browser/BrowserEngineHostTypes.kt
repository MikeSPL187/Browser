package dev.sk2andy.materialbrowser.browser

import android.net.Uri
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.integration.ExternalAppHandoff
import dev.sk2andy.materialbrowser.browser.integration.ExternalNavigationGrant
import java.net.URI
import java.util.Locale

/*
 * Bookkeeping types of BrowserController, kept apart so the controller stays within its size
 * budget (docs/vola/tech-plan.md, section 1).
 */

internal data class FirefoxExtensionOptionsTabChrome(
    val title: String,
    val scheme: String,
    val host: String,
    val port: Int,
) {
    fun owns(url: String): Boolean {
        val origin = parseOrigin(url) ?: return false
        return origin.scheme == scheme &&
            origin.host == host &&
            origin.port == port
    }

    companion object {
        private data class ParsedOrigin(
            val scheme: String,
            val host: String,
            val port: Int,
        )

        private fun parseOrigin(url: String): ParsedOrigin? {
            val androidUri = runCatching { Uri.parse(url) }.getOrNull()
            val androidScheme = androidUri?.scheme?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank)
            val androidHost = androidUri?.host?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank)
            if (androidScheme != null && androidHost != null) {
                return ParsedOrigin(androidScheme, androidHost, androidUri.port)
            }
            val javaUri = runCatching { URI(url) }.getOrNull() ?: return null
            val scheme = javaUri.scheme?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return null
            val host = javaUri.host?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return null
            return ParsedOrigin(scheme, host, javaUri.port)
        }

        fun create(title: String, url: String): FirefoxExtensionOptionsTabChrome? {
            val origin = parseOrigin(url) ?: return null
            if (origin.scheme != "moz-extension") return null
            return FirefoxExtensionOptionsTabChrome(
                title = title,
                scheme = origin.scheme,
                host = origin.host,
                port = origin.port,
            )
        }
    }
}

internal sealed interface ExternalAppHandoffSource {
    data class Tab(
        val tabId: String,
        val profileId: String,
        val isPrivate: Boolean,
        val session: AndroidBrowserEngineSessionPort?,
    ) : ExternalAppHandoffSource

    data class Preview(
        val sessionId: Long,
        val generation: Int,
        val profileId: String,
        val session: AndroidBrowserEngineSessionPort,
    ) : ExternalAppHandoffSource
}

internal data class PendingExternalAppHandoff(
    val match: ExternalAppHandoff,
    val source: ExternalAppHandoffSource,
)

internal data class PendingExternalAppPrompt(
    val prompt: ExternalAppPrompt,
    val requestUrl: String,
    val safeHttpUrl: String?,
    val webTargetUrl: String?,
    val source: ExternalAppHandoffSource,
    val grant: ExternalNavigationGrant?,
    val isRedirect: Boolean,
    val sourceNavigationGeneration: Int,
    val sourcePageUrl: String?,
)

internal enum class ExternalAppNavigationHandling {
    Automatic,
    Prompted,
    Unavailable,
}
