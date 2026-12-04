package dev.sk2andy.materialbrowser.browser.integration

import dev.sk2andy.materialbrowser.browser.KnownTopLevelDomains
import dev.sk2andy.materialbrowser.browser.SiteDomainRules
import dev.sk2andy.materialbrowser.browser.safety.IdnDisplayRules
import java.net.IDN
import java.util.Locale

internal data class ParsedHttpUrl(
    val scheme: String,
    val rawAuthority: String,
    val host: String,
    val asciiHost: String,
    val port: Int?,
    val pathAndSuffix: String,
) {
    val path: String
        get() = pathAndSuffix.substringBefore('?').substringBefore('#')
    val effectivePort: Int
        get() = port ?: if (scheme == "https") 443 else 80
}

/** Shared validation for URLs entering the browser from another Android component. */
object BrowserUriPolicy {
    private const val MAX_HOST_LENGTH = 253
    private val schemePrefix = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val blockedExternalSchemes = setOf(
        "about",
        "android-app",
        "blob",
        "chrome",
        "chrome-extension",
        "content",
        "data",
        "file",
        "filesystem",
        "jar",
        "javascript",
        "moz-extension",
        "resource",
        "vbscript",
        "view-source",
    )
    private val searchOperatorSchemes = setOf(
        "cache",
        "define",
        "filetype",
        "intitle",
        "inurl",
        "related",
        "site",
    )

    internal fun parseHttpParts(value: String?, allowUserInfo: Boolean = false): ParsedHttpUrl? {
        val candidate = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (candidate.any { it.code <= 0x20 || it.code == 0x7f }) return null
        val schemeSeparator = candidate.indexOf("://")
        if (schemeSeparator <= 0) return null
        val scheme = candidate.substring(0, schemeSeparator).lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null

        val authorityStart = schemeSeparator + 3
        val authorityEnd = candidate.indexOfAny(charArrayOf('/', '?', '#'), authorityStart)
            .let { if (it >= 0) it else candidate.length }
        val rawAuthority = candidate.substring(authorityStart, authorityEnd)
        if (rawAuthority.isEmpty() || '\\' in rawAuthority) return null
        val hostAuthority = if ('@' in rawAuthority) {
            if (!allowUserInfo) return null
            rawAuthority.substringAfterLast('@').takeIf(String::isNotEmpty) ?: return null
        } else {
            rawAuthority
        }

        val (host, asciiHost, port) = parseAuthority(hostAuthority) ?: return null
        return ParsedHttpUrl(
            scheme = scheme,
            rawAuthority = hostAuthority,
            host = host,
            asciiHost = asciiHost,
            port = port,
            pathAndSuffix = candidate.substring(authorityEnd),
        )
    }

    fun normalizeHttpUrl(value: String?): String? {
        val candidate = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        parseHttpParts(candidate) ?: return null
        return candidate
    }

    fun displayHttpHost(value: String?): String {
        val parts = parseHttpParts(value) ?: return ""
        return IdnDisplayRules.displayHost(parts.asciiHost).removePrefix("www.")
    }

    fun normalizeExternalUri(value: String?): String? {
        val candidate = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (candidate.length > MAX_EXTERNAL_URI_LENGTH) return null
        if (candidate.any { it.code <= 0x20 || it.code == 0x7f }) return null
        if (isHostWithPort(candidate)) return null
        if (!schemePrefix.containsMatchIn(candidate)) return null
        val scheme = candidate.substringBefore(':').lowercase(Locale.ROOT)
        if ("://" !in candidate) {
            if (scheme in searchOperatorSchemes) return null
            if ('.' in scheme && hasKnownOrPunycodeTld(scheme)) return null
        }
        return candidate.takeIf { scheme == "intent" || canOpenExternally(scheme) }
    }

    fun canOpenExternally(scheme: String?): Boolean {
        val normalized = scheme?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return false
        return normalized != "http" &&
            normalized != "https" &&
            normalized != "intent" &&
            normalized !in blockedExternalSchemes
    }

    private fun parseAuthority(rawAuthority: String): Triple<String, String, Int?>? {
        if (rawAuthority.startsWith('[')) {
            val closingBracket = rawAuthority.indexOf(']')
            if (closingBracket <= 1) return null
            val inner = rawAuthority.substring(1, closingBracket)
            if (':' !in inner || !isValidIpv6Literal(inner)) return null
            val host = "[${inner.lowercase(Locale.ROOT)}]"
            val port = if (closingBracket == rawAuthority.lastIndex) {
                null
            } else {
                if (rawAuthority.getOrNull(closingBracket + 1) != ':') return null
                parsePort(rawAuthority.substring(closingBracket + 2)) ?: return null
            }
            return Triple(host, host, port)
        }
        if ('[' in rawAuthority || ']' in rawAuthority) return null
        val colonCount = rawAuthority.count { it == ':' }
        if (colonCount > 1) return null
        val rawHost: String
        val port: Int?
        if (colonCount == 1) {
            val colonIndex = rawAuthority.indexOf(':')
            rawHost = rawAuthority.substring(0, colonIndex)
            port = parsePort(rawAuthority.substring(colonIndex + 1)) ?: return null
        } else {
            rawHost = rawAuthority
            port = null
        }
        val cleanHost = rawHost.trimEnd('.')
        if (cleanHost.isEmpty() || rawHost.startsWith('.') || ".." in rawHost) return null
        val asciiHost = runCatching { IDN.toASCII(cleanHost, IDN.ALLOW_UNASSIGNED) }
            .getOrNull()
            ?.trimEnd('.')
            ?.lowercase(Locale.ROOT)
            ?.takeIf { isValidWebHost(it) }
            ?: return null
        return Triple(cleanHost, asciiHost, port)
    }

    private fun parsePort(rawPort: String): Int? {
        if (rawPort.isEmpty() || !rawPort.all(Char::isDigit)) return null
        return rawPort.toIntOrNull()?.takeIf { it in 1..65_535 }
    }

    private fun isValidIpv6Literal(address: String): Boolean = address.all { char ->
        char.isDigit() || char.lowercaseChar() in 'a'..'f' || char == ':' || char == '.'
    }

    private fun isValidWebHost(asciiHost: String): Boolean {
        if (asciiHost.isEmpty() || asciiHost.length > MAX_HOST_LENGTH) return false
        if (asciiHost.startsWith('.') || asciiHost.endsWith('.') || ".." in asciiHost) return false
        return asciiHost.split('.').all { label ->
            label.isNotEmpty() &&
                label.length <= 63 &&
                label.first() != '-' &&
                label.last() != '-' &&
                label.all { char ->
                    char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '_'
                }
        }
    }

    private fun isHostWithPort(candidate: String): Boolean {
        if ("://" in candidate) return false
        val authority = candidate.substringBefore('/').substringBefore('?').substringBefore('#')
        val colonIndex = authority.lastIndexOf(':')
        if (colonIndex <= 0) return false
        parsePort(authority.substring(colonIndex + 1)) ?: return false
        val rawHost = authority.substring(0, colonIndex)
        val cleanHost = rawHost.trimEnd('.')
        if (cleanHost.isEmpty() || rawHost.startsWith('.') || ".." in rawHost) return false
        val asciiHost = runCatching { IDN.toASCII(cleanHost, IDN.ALLOW_UNASSIGNED) }
            .getOrNull()
            ?.trimEnd('.')
            ?.lowercase(Locale.ROOT)
            ?: return false
        return asciiHost == "localhost" || ('.' in asciiHost && isValidWebHost(asciiHost))
    }

    private fun hasKnownOrPunycodeTld(hostLike: String): Boolean {
        val label = hostLike.substringAfterLast('.')
        return label.startsWith("xn--", ignoreCase = true) || KnownTopLevelDomains.contains(label)
    }

    private const val MAX_EXTERNAL_URI_LENGTH = 32_768
}

/** Identifies Google Play URLs that Android documents for direct Play Store handoff. */
internal object GooglePlayAppLinkRules {
    fun shouldOpenInPlayStore(url: String?): Boolean {
        val parts = BrowserUriPolicy.parseHttpParts(url) ?: return false
        return parts.scheme == "https" &&
            parts.asciiHost == PLAY_HOST &&
            parts.path.startsWith(STORE_PATH_PREFIX)
    }

    private const val PLAY_HOST = "play.google.com"
    private const val STORE_PATH_PREFIX = "/store/"
}

/** Limits automatic app handoffs to user-driven links and their main-frame redirect chains. */
object ExternalNavigationPolicy {
    fun isUserNavigationGrantActive(
        expirationElapsedRealtime: Long?,
        nowElapsedRealtime: Long,
    ): Boolean = expirationElapsedRealtime != null &&
        expirationElapsedRealtime >= nowElapsedRealtime

    fun shouldAttemptExternalLaunch(
        scheme: String?,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean,
        hasUserNavigationGrant: Boolean = false,
        currentPageUrl: String? = null,
        targetUrl: String? = null,
        isPopupOrAuthTab: Boolean = false,
        visitedDomains: Set<String> = emptySet(),
        openerUrl: String? = null,
    ): Boolean {
        if (!isForMainFrame) return false
        val normalizedScheme = scheme?.lowercase(Locale.ROOT)?.takeIf(String::isNotBlank) ?: return false
        if (normalizedScheme == "http" || normalizedScheme == "https") {
            if (
                ExternalAuthNavigationRules.shouldKeepHttpNavigationInBrowser(
                    currentPageUrl = currentPageUrl,
                    targetUrl = targetUrl,
                    isRedirect = isRedirect,
                    isPopupOrAuthTab = isPopupOrAuthTab,
                    visitedDomains = visitedDomains,
                    openerUrl = openerUrl,
                )
            ) {
                return false
            }
            if (
                isSameSiteWebNavigation(currentPageUrl, targetUrl) &&
                !GooglePlayAppLinkRules.shouldOpenInPlayStore(targetUrl)
            ) return false
            return hasGesture || (isRedirect && hasUserNavigationGrant)
        }
        if (
            normalizedScheme != "intent" &&
            !BrowserUriPolicy.canOpenExternally(normalizedScheme)
        ) {
            return false
        }
        return hasGesture || hasUserNavigationGrant
    }

    private fun isSameSiteWebNavigation(currentPageUrl: String?, targetUrl: String?): Boolean {
        val currentSite = SiteDomainRules.domainForUrl(currentPageUrl) ?: return false
        val targetSite = SiteDomainRules.domainForUrl(targetUrl) ?: return false
        return currentSite == targetSite
    }
}

internal data class ExternalNavigationGrant(
    val currentUrl: String,
    val sourceUrl: String? = null,
    val expiresAtElapsedRealtime: Long,
)

/** Binds one external app handoff to the active user-driven main-frame navigation. */
internal object ExternalNavigationGrantRules {
    fun start(
        url: String?,
        nowElapsedRealtime: Long,
        sourceUrl: String? = null,
    ): ExternalNavigationGrant? {
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return null
        return ExternalNavigationGrant(
            currentUrl = safeUrl,
            sourceUrl = BrowserUriPolicy.normalizeHttpUrl(sourceUrl),
            expiresAtElapsedRealtime = nowElapsedRealtime + MAX_LIFETIME_MILLIS,
        )
    }

    fun followRedirect(
        grant: ExternalNavigationGrant,
        url: String?,
        isForMainFrame: Boolean,
        isRedirect: Boolean,
        nowElapsedRealtime: Long,
    ): ExternalNavigationGrant? {
        if (!isForMainFrame) return grant.takeIf { isActive(it, nowElapsedRealtime) }
        if (!isRedirect || !isActive(grant, nowElapsedRealtime)) return null
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return null
        return grant.copy(currentUrl = safeUrl)
    }

    fun isActive(
        grant: ExternalNavigationGrant?,
        nowElapsedRealtime: Long,
    ): Boolean = grant != null && grant.expiresAtElapsedRealtime >= nowElapsedRealtime

    fun shouldClearForMainFrameCallback(
        grant: ExternalNavigationGrant,
        callbackUrl: String?,
        currentBrowserUrl: String?,
        nowElapsedRealtime: Long,
    ): Boolean {
        if (!isActive(grant, nowElapsedRealtime)) return true
        val safeCallbackUrl = BrowserUriPolicy.normalizeHttpUrl(callbackUrl) ?: return false
        val safeCurrentUrl = BrowserUriPolicy.normalizeHttpUrl(currentBrowserUrl) ?: return false
        return safeCallbackUrl == grant.currentUrl && safeCurrentUrl == grant.currentUrl
    }

    internal const val MAX_LIFETIME_MILLIS = 15_000L
}

internal data class ExternalAppHandoff(
    val targetUrl: String,
    val expiresAtElapsedRealtime: Long,
)

/** Recognizes a web link immediately returned by the app Candy just opened. */
internal object ExternalAppHandoffRules {
    fun start(
        targetUrl: String?,
        nowElapsedRealtime: Long,
    ): ExternalAppHandoff? {
        val safeTargetUrl = BrowserUriPolicy.normalizeHttpUrl(targetUrl) ?: return null
        return ExternalAppHandoff(
            targetUrl = safeTargetUrl,
            expiresAtElapsedRealtime = nowElapsedRealtime + MAX_LIFETIME_MILLIS,
        )
    }

    fun returnedUrl(
        handoff: ExternalAppHandoff?,
        url: String?,
        nowElapsedRealtime: Long,
    ): String? {
        if (handoff == null || handoff.expiresAtElapsedRealtime < nowElapsedRealtime) return null
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return null
        val targetSite = SiteDomainRules.domainForUrl(handoff.targetUrl)
        val returnedSite = SiteDomainRules.domainForUrl(safeUrl)
        return safeUrl.takeIf {
            safeUrl == handoff.targetUrl || targetSite != null && targetSite == returnedSite
        }
    }

    private const val MAX_LIFETIME_MILLIS = 15_000L
}

/** Prevents a redirected app handoff from blindly skipping browser history entries. */
internal object ExternalNavigationRollbackRules {
    fun isAtSource(sourceUrl: String?, currentUrl: String?): Boolean {
        val safeSourceUrl = BrowserUriPolicy.normalizeHttpUrl(sourceUrl) ?: return false
        val safeCurrentUrl = BrowserUriPolicy.normalizeHttpUrl(currentUrl) ?: return false
        return safeSourceUrl == safeCurrentUrl
    }

    fun canGoBackToSource(sourceUrl: String?, previousUrl: String?): Boolean {
        val safeSourceUrl = BrowserUriPolicy.normalizeHttpUrl(sourceUrl) ?: return false
        val safePreviousUrl = BrowserUriPolicy.normalizeHttpUrl(previousUrl) ?: return false
        return safeSourceUrl == safePreviousUrl
    }
}

/** Routes an explicit APK navigation to the download pipeline before the renderer displays it. */
object ApkDownloadNavigationRules {
    fun shouldRoute(
        url: String?,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean,
        hasUserNavigationGrant: Boolean = false,
    ): Boolean {
        if (!isForMainFrame) return false
        val parts = BrowserUriPolicy.parseHttpParts(url) ?: return false
        val extension = parts.path.substringAfterLast('.', missingDelimiterValue = "")
        if (!extension.equals("apk", ignoreCase = true)) return false
        return hasGesture || (isRedirect && hasUserNavigationGrant)
    }
}

internal data class ExternalPreviewDownloadGrant(
    val currentUrl: String,
    val allowedUrls: Set<String>,
    val expiresAtElapsedRealtime: Long,
)

/** Binds preview downloads to one user-authorized main-frame navigation and redirect chain. */
internal object ExternalPreviewDownloadGrantRules {
    fun start(
        url: String?,
        nowElapsedRealtime: Long,
    ): ExternalPreviewDownloadGrant? {
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return null
        return ExternalPreviewDownloadGrant(
            currentUrl = safeUrl,
            allowedUrls = setOf(safeUrl),
            expiresAtElapsedRealtime = nowElapsedRealtime + MAX_LIFETIME_MILLIS,
        )
    }

    fun followRedirect(
        grant: ExternalPreviewDownloadGrant,
        url: String?,
        isForMainFrame: Boolean,
        isRedirect: Boolean,
        nowElapsedRealtime: Long,
    ): ExternalPreviewDownloadGrant? {
        if (!isForMainFrame) return grant
        if (!isRedirect || !isActive(grant, nowElapsedRealtime)) return null
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return null
        if (safeUrl !in grant.allowedUrls && grant.allowedUrls.size >= MAX_URLS) return null
        return grant.copy(
            currentUrl = safeUrl,
            allowedUrls = grant.allowedUrls + safeUrl,
        )
    }

    fun canConsume(
        grant: ExternalPreviewDownloadGrant?,
        url: String?,
        nowElapsedRealtime: Long,
    ): Boolean {
        if (grant == null || !isActive(grant, nowElapsedRealtime)) return false
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        return safeUrl == grant.currentUrl && safeUrl in grant.allowedUrls
    }

    fun shouldClearForMainFrameCallback(
        grant: ExternalPreviewDownloadGrant,
        callbackUrl: String?,
        currentBrowserUrl: String?,
        nowElapsedRealtime: Long,
    ): Boolean {
        if (!isActive(grant, nowElapsedRealtime)) return true
        val safeCallbackUrl = BrowserUriPolicy.normalizeHttpUrl(callbackUrl) ?: return false
        val safeCurrentUrl = BrowserUriPolicy.normalizeHttpUrl(currentBrowserUrl) ?: return false
        return safeCallbackUrl == grant.currentUrl && safeCurrentUrl == grant.currentUrl
    }

    private fun isActive(
        grant: ExternalPreviewDownloadGrant,
        nowElapsedRealtime: Long,
    ): Boolean = grant.expiresAtElapsedRealtime >= nowElapsedRealtime

    internal const val MAX_LIFETIME_MILLIS = 120_000L
    private const val MAX_URLS = 10
}

/** Link Peek never hands non-web navigation to another app or an internal engine scheme. */
object LinkPeekPreviewNavigationPolicy {
    fun shouldBlock(url: String?): Boolean = BrowserUriPolicy.normalizeHttpUrl(url) == null
}
