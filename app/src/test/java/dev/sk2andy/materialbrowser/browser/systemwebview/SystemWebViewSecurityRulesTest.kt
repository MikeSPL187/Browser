package dev.sk2andy.materialbrowser.browser.systemwebview

import android.webkit.PermissionRequest
import android.webkit.WebViewClient
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineFailureKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemWebViewSecurityRulesTest {
    @Test
    fun `resolvePageUrl prefers valid snapshot, then Referer, Origin, and normalized policyPageHost`() {
        assertEquals(
            "https://snapshot.example.test/page?a=1",
            SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = "https://snapshot.example.test/page?a=1",
                requestHeaders = mapOf("Referer" to "https://referer.example.test/"),
                policyPageHost = "policy.example.test",
            ),
        )

        assertEquals(
            "https://referer.example.test/article",
            SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = null,
                requestHeaders = mapOf("referer" to "https://referer.example.test/article"),
                policyPageHost = "policy.example.test",
            ),
        )

        assertEquals(
            "https://origin.example.test",
            SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = "about:blank",
                requestHeaders = mapOf("Referer" to "file:///local", "origin" to "https://origin.example.test"),
                policyPageHost = "policy.example.test",
            ),
        )

        assertEquals(
            "https://policy.example.test/",
            SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = null,
                requestHeaders = mapOf("Origin" to "null"),
                policyPageHost = "policy.example.test",
            ),
        )

        assertEquals(
            "http://already-url.example.test/path",
            SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = null,
                requestHeaders = emptyMap(),
                policyPageHost = "http://already-url.example.test/path",
            ),
        )

        assertNull(
            SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = null,
                requestHeaders = null,
                policyPageHost = "bad host/with/path",
            ),
        )
        assertNull(
            SystemWebViewRequestContextRules.resolvePageUrl(
                snapshotPageUrl = null,
                requestHeaders = null,
                policyPageHost = "javascript:alert(1)",
            ),
        )
    }

    @Test
    fun `mainFrameSnapshotCandidate accepts http and https URLs only`() {
        assertEquals(
            "https://example.test/home",
            SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(" https://example.test/home "),
        )
        assertNull(SystemWebViewRequestContextRules.mainFrameSnapshotCandidate("about:blank"))
        assertNull(SystemWebViewRequestContextRules.mainFrameSnapshotCandidate("file:///data/local"))
        assertNull(SystemWebViewRequestContextRules.mainFrameSnapshotCandidate(null))
    }

    @Test
    fun `observesCompatibilityHost matches exact and subdomain compatibility hosts only`() {
        val compat = setOf("accounts.google.com", "apis.google.com")
        assertTrue(
            SystemWebViewRequestContextRules.observesCompatibilityHost("accounts.google.com", compat),
        )
        assertTrue(
            SystemWebViewRequestContextRules.observesCompatibilityHost("SUB.ACCOUNTS.GOOGLE.COM.", compat),
        )
        assertFalse(
            SystemWebViewRequestContextRules.observesCompatibilityHost("accounts.google.com.evil", compat),
        )
        assertFalse(
            SystemWebViewRequestContextRules.observesCompatibilityHost(null, compat),
        )
    }

    @Test
    fun `permission rules map camera, microphone, and protected media bidirectionally`() {
        val permissions = SystemWebViewPermissionRules.mediaPermissionsFor(
            arrayOf(
                PermissionRequest.RESOURCE_VIDEO_CAPTURE,
                PermissionRequest.RESOURCE_AUDIO_CAPTURE,
                PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID,
                PermissionRequest.RESOURCE_MIDI_SYSEX,
            ),
        )
        assertEquals(
            setOf(
                SitePermission.Camera,
                SitePermission.Microphone,
                SitePermission.ProtectedMedia,
            ),
            permissions,
        )
        assertEquals(emptySet<SitePermission>(), SystemWebViewPermissionRules.mediaPermissionsFor(null))
        assertEquals(emptySet<SitePermission>(), SystemWebViewPermissionRules.mediaPermissionsFor(emptyArray()))
        assertEquals(
            emptySet<SitePermission>(),
            SystemWebViewPermissionRules.mediaPermissionsFor(arrayOf(PermissionRequest.RESOURCE_MIDI_SYSEX)),
        )

        assertArrayEquals(
            arrayOf(
                PermissionRequest.RESOURCE_VIDEO_CAPTURE,
                PermissionRequest.RESOURCE_AUDIO_CAPTURE,
                PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID,
            ),
            SystemWebViewPermissionRules.androidResourcesFor(
                setOf(
                    SitePermission.Camera,
                    SitePermission.Microphone,
                    SitePermission.ProtectedMedia,
                    SitePermission.Location,
                ),
            ),
        )
    }

    @Test
    @Suppress("DEPRECATION")
    fun `navigation failure rules map offline, host, tls, safe browsing, and other errors`() {
        assertEquals(
            BrowserEngineFailureKind.Offline,
            SystemWebViewNavigationFailureRules.kindForErrorCode(WebViewClient.ERROR_CONNECT),
        )
        assertEquals(
            BrowserEngineFailureKind.Offline,
            SystemWebViewNavigationFailureRules.kindForErrorCode(WebViewClient.ERROR_TIMEOUT),
        )
        assertEquals(
            BrowserEngineFailureKind.UnknownHost,
            SystemWebViewNavigationFailureRules.kindForErrorCode(WebViewClient.ERROR_HOST_LOOKUP),
        )
        assertEquals(
            BrowserEngineFailureKind.InsecureConnection,
            SystemWebViewNavigationFailureRules.kindForErrorCode(WebViewClient.ERROR_FAILED_SSL_HANDSHAKE),
        )
        assertEquals(
            BrowserEngineFailureKind.DangerousSite,
            SystemWebViewNavigationFailureRules.kindForErrorCode(WebViewClient.ERROR_UNSAFE_RESOURCE),
        )
        assertEquals(
            BrowserEngineFailureKind.Other,
            SystemWebViewNavigationFailureRules.kindForErrorCode(WebViewClient.ERROR_IO),
        )

        assertEquals(
            "https://phish.example.test/trap",
            SystemWebViewNavigationFailureRules.failureDescription(
                kind = BrowserEngineFailureKind.DangerousSite,
                safeBrowsingBlockedUrl = "https://phish.example.test/trap",
                pageUrl = "https://safe.example.test/",
            ),
        )
        assertEquals(
            "https://fallback.example.test/",
            SystemWebViewNavigationFailureRules.failureDescription(
                kind = BrowserEngineFailureKind.DangerousSite,
                safeBrowsingBlockedUrl = null,
                pageUrl = "https://fallback.example.test/",
            ),
        )
        assertEquals(
            "System WebView navigation failed",
            SystemWebViewNavigationFailureRules.failureDescription(
                kind = BrowserEngineFailureKind.Offline,
                safeBrowsingBlockedUrl = "https://phish.example.test/trap",
                pageUrl = "https://example.test/",
            ),
        )
    }
}
