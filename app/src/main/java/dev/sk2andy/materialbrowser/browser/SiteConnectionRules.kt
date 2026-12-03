package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.safety.IdnDisplayRules

internal enum class SiteConnectionKind {
    Https,
    Http,
    Unavailable,
    Other,
}

internal object SiteConnectionRules {
    fun kind(
        pageUrl: String,
        isLoading: Boolean = false,
        hasError: Boolean = false,
    ): SiteConnectionKind {
        val parts = BrowserUriPolicy.parseHttpParts(pageUrl) ?: return SiteConnectionKind.Other
        if (isLoading || hasError) return SiteConnectionKind.Unavailable
        return if (parts.scheme == "https") {
            SiteConnectionKind.Https
        } else {
            SiteConnectionKind.Http
        }
    }

    fun host(pageUrl: String): String {
        val parts = BrowserUriPolicy.parseHttpParts(pageUrl) ?: return ""
        return IdnDisplayRules.displayHost(parts.asciiHost)
    }
}
