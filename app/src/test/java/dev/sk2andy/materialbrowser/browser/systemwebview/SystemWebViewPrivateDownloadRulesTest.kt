package dev.sk2andy.materialbrowser.browser.systemwebview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
