package dev.sk2andy.materialbrowser.browser.systemwebview

import android.webkit.PermissionRequest
import android.webkit.WebViewClient
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineFailureKind

internal object SystemWebViewRequestContextRules {
    fun mainFrameSnapshotCandidate(url: String?): String? =
        BrowserUriPolicy.normalizeHttpUrl(url)

    fun resolvePageUrl(
        snapshotPageUrl: String?,
        requestHeaders: Map<String, String>?,
        policyPageHost: String?,
    ): String? {
        BrowserUriPolicy.normalizeHttpUrl(snapshotPageUrl)?.let { return it }
        headerIgnoreCase(requestHeaders, "Referer")
            ?.let(BrowserUriPolicy::normalizeHttpUrl)
            ?.let { return it }
        headerIgnoreCase(requestHeaders, "Origin")
            ?.takeUnless { value -> value.trim().equals("null", ignoreCase = true) }
            ?.let(BrowserUriPolicy::normalizeHttpUrl)
            ?.let { return it }
        return normalizePolicyPageHost(policyPageHost)
    }

    fun observesCompatibilityHost(
        requestHost: String?,
        compatibilityRequestHosts: Set<String>,
    ): Boolean {
        if (compatibilityRequestHosts.isEmpty()) return false
        val normalized = requestHost
            ?.trim()
            ?.trimEnd('.')
            ?.lowercase(java.util.Locale.ROOT)
            ?.takeIf(String::isNotEmpty)
            ?: return false
        return compatibilityRequestHosts.any { candidate ->
            val host = candidate.trim().trimEnd('.').lowercase(java.util.Locale.ROOT)
            host.isNotEmpty() && (normalized == host || normalized.endsWith(".$host"))
        }
    }

    private fun headerIgnoreCase(headers: Map<String, String>?, name: String): String? {
        if (headers.isNullOrEmpty()) return null
        headers[name]?.let { return it }
        return headers.entries.firstOrNull { (key, _) -> key.equals(name, ignoreCase = true) }?.value
    }

    private fun normalizePolicyPageHost(policyPageHost: String?): String? {
        val candidate = policyPageHost?.trim()?.takeIf(String::isNotEmpty) ?: return null
        BrowserUriPolicy.normalizeHttpUrl(candidate)?.let { return it }
        if ("://" in candidate || '/' in candidate || '?' in candidate || '#' in candidate) {
            return null
        }
        return BrowserUriPolicy.normalizeHttpUrl("https://$candidate/")
    }
}

internal object SystemWebViewPermissionRules {
    fun mediaPermissionsFor(resources: Array<String>?): Set<SitePermission> {
        if (resources.isNullOrEmpty()) return emptySet()
        return buildSet {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources) {
                add(SitePermission.Camera)
            }
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in resources) {
                add(SitePermission.Microphone)
            }
            if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID in resources) {
                add(SitePermission.ProtectedMedia)
            }
        }
    }

    fun androidResourcesFor(allowed: Set<SitePermission>): Array<String> = buildList {
        if (SitePermission.Camera in allowed) {
            add(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
        }
        if (SitePermission.Microphone in allowed) {
            add(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
        }
        if (SitePermission.ProtectedMedia in allowed) {
            add(PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID)
        }
    }.toTypedArray()
}

internal object SystemWebViewNavigationFailureRules {
    fun kindForErrorCode(errorCode: Int): BrowserEngineFailureKind = when (errorCode) {
        WebViewClient.ERROR_CONNECT,
        WebViewClient.ERROR_TIMEOUT,
        -> BrowserEngineFailureKind.Offline
        WebViewClient.ERROR_HOST_LOOKUP -> BrowserEngineFailureKind.UnknownHost
        WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> BrowserEngineFailureKind.InsecureConnection
        @Suppress("DEPRECATION")
        WebViewClient.ERROR_UNSAFE_RESOURCE -> BrowserEngineFailureKind.DangerousSite
        else -> BrowserEngineFailureKind.Other
    }

    fun failureDescription(
        kind: BrowserEngineFailureKind,
        safeBrowsingBlockedUrl: String?,
        pageUrl: String?,
    ): String = when (kind) {
        BrowserEngineFailureKind.DangerousSite ->
            safeBrowsingBlockedUrl?.takeIf(String::isNotBlank)
                ?: pageUrl?.takeIf(String::isNotBlank)
                ?: DEFAULT_FAILURE_DESCRIPTION
        else -> DEFAULT_FAILURE_DESCRIPTION
    }

    private const val DEFAULT_FAILURE_DESCRIPTION = "System WebView navigation failed"
}
