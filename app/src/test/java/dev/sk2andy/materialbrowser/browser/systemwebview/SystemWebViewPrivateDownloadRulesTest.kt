package dev.sk2andy.materialbrowser.browser.systemwebview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemWebViewPrivateDownloadRulesTest {
    @Test
    fun `a redirect resolves against the current address`() {
        assertEquals(
            "https://cdn.example.test/file.zip",
            SystemWebViewPrivateDownloadRules.nextHop(
                "https://example.test/get?id=1",
                "https://cdn.example.test/file.zip",
            ),
        )
        assertEquals(
            "https://example.test/files/file.zip",
            SystemWebViewPrivateDownloadRules.nextHop("https://example.test/get/1", "/files/file.zip"),
        )
    }

    @Test
    fun `a redirect never downgrades, carries credentials or leaves the web`() {
        assertNull(SystemWebViewPrivateDownloadRules.nextHop("https://example.test/a", "http://example.test/a"))
        assertNull(SystemWebViewPrivateDownloadRules.nextHop("https://example.test/a", "https://u:p@example.test/a"))
        assertNull(SystemWebViewPrivateDownloadRules.nextHop("https://example.test/a", "intent://x#Intent;end"))
        assertNull(SystemWebViewPrivateDownloadRules.nextHop("https://example.test/a", null))
        assertEquals(
            "https://example.test/a",
            SystemWebViewPrivateDownloadRules.nextHop("http://example.test/a", "https://example.test/a"),
        )
    }

    @Test
    fun `initial download URL rejects non-http schemes, credentials, and control chars`() {
        assertEquals(
            "https://example.test/file.bin",
            SystemWebViewPrivateDownloadRules.normalizeInitialUrl("https://example.test/file.bin"),
        )
        assertNull(SystemWebViewPrivateDownloadRules.normalizeInitialUrl("file:///data/local/secret"))
        assertNull(SystemWebViewPrivateDownloadRules.normalizeInitialUrl("https://u:p@example.test/file.bin"))
        assertNull(SystemWebViewPrivateDownloadRules.normalizeInitialUrl("https://example.test/file\r\n.bin"))
        assertNull(SystemWebViewPrivateDownloadRules.normalizeInitialUrl("javascript:alert(1)"))
    }

    @Test
    fun `header sanitization rejects CRLF and NUL injection`() {
        assertEquals("session=abc", SystemWebViewPrivateDownloadRules.sanitizeHeaderValue(" session=abc "))
        assertNull(SystemWebViewPrivateDownloadRules.sanitizeHeaderValue("   "))
        assertNull(SystemWebViewPrivateDownloadRules.sanitizeHeaderValue("a=1\r\nX-Injected: yes"))
        assertNull(SystemWebViewPrivateDownloadRules.sanitizeHeaderValue("a=1\nb=2"))
        assertNull(SystemWebViewPrivateDownloadRules.sanitizeHeaderValue("a=1\u0000b=2"))
    }

    @Test
    fun `referrer sanitization enforces no-referrer-when-downgrade and rejects unsafe URLs`() {
        assertEquals(
            "https://portal.example.test/page?q=1",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://cdn.example.test/file.apk",
                referrer = "https://portal.example.test/page?q=1",
            ),
        )
        assertEquals(
            "http://portal.example.test/page",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "http://cdn.example.test/file.apk",
                referrer = "http://portal.example.test/page",
            ),
        )
        assertEquals(
            "http://portal.example.test/page",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://cdn.example.test/file.apk",
                referrer = "http://portal.example.test/page",
            ),
        )
        assertNull(
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "http://cdn.example.test/file.apk",
                referrer = "https://portal.example.test/page",
            ),
        )
        assertNull(
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://cdn.example.test/file.apk",
                referrer = "https://user:pass@portal.example.test/page",
            ),
        )
        assertNull(
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://cdn.example.test/file.apk",
                referrer = "file:///etc/passwd",
            ),
        )
        assertNull(
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "javascript:alert(1)",
                referrer = "https://portal.example.test/page",
            ),
        )
    }

    @Test
    fun `private download request defaults to private with null referrer and supports regular mode`() {
        val defaultPrivate = SystemWebViewPrivateDownloadRequest(
            url = "https://example.test/file.bin",
            fileName = "file.bin",
            mimeType = "application/octet-stream",
            pageUrl = "https://example.test/",
            userAgent = "Vola/1.0",
            cookiesFor = { null },
        )
        assertTrue(defaultPrivate.isPrivate)
        assertNull(defaultPrivate.referrer)

        val regular = SystemWebViewPrivateDownloadRequest(
            url = "https://example.test/app.apk",
            fileName = "app.apk",
            mimeType = "application/vnd.android.package-archive",
            pageUrl = "https://example.test/releases",
            userAgent = "Vola/1.0",
            cookiesFor = { "sid=1" },
            referrer = "https://example.test/releases",
            isPrivate = false,
        )
        assertFalse(regular.isPrivate)
        assertEquals("https://example.test/releases", regular.referrer)
    }
}
