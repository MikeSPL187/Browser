package dev.sk2andy.materialbrowser.browser.systemwebview

import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadMetadataDecision
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferMetadata
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferStart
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
    fun `referrer sanitization enforces strict-origin-when-cross-origin and rejects unsafe URLs`() {
        // Same-origin preserves full URL (without fragment).
        assertEquals(
            "https://portal.example.test/page?q=1",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://portal.example.test/file.apk",
                referrer = "https://portal.example.test/page?q=1#section",
            ),
        )
        // Cross-origin HTTPS -> HTTPS strips path & query down to origin.
        assertEquals(
            "https://portal.example.test/",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://cdn.example.test/file.apk",
                referrer = "https://portal.example.test/page?q=1",
            ),
        )
        // Cross-origin HTTP -> HTTP strips path & query while preserving non-default port.
        assertEquals(
            "http://portal.example.test:8080/",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "http://cdn.example.test/file.apk",
                referrer = "http://portal.example.test:8080/page?secret=1",
            ),
        )
        // Cross-origin HTTP -> HTTPS strips path & query down to origin.
        assertEquals(
            "http://portal.example.test/",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://cdn.example.test/file.apk",
                referrer = "http://portal.example.test/page",
            ),
        )
        // Cross-origin IPv6 literal keeps brackets cleanly.
        assertEquals(
            "https://[2001:db8::1]:8443/",
            SystemWebViewPrivateDownloadRules.sanitizeReferrer(
                currentUrl = "https://cdn.example.test/file.apk",
                referrer = "https://[2001:db8::1]:8443/private/path?token=xyz",
            ),
        )
        // HTTPS -> HTTP downgrade drops Referer completely.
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
    fun `retry metadata verification accepts matching file and rejects apk or html swap`() {
        val initialRequest = SystemWebViewPrivateDownloadRequest(
            url = "https://example.test/download/report",
            fileName = "report.pdf",
            mimeType = "application/pdf",
            pageUrl = "https://example.test/docs",
            userAgent = "Vola/1.0",
            cookiesFor = { null },
            isPrivate = false,
        )
        val expected = SystemWebViewPrivateDownloadRules.resolveResponseMetadata(
            request = initialRequest,
            finalUrl = "https://cdn1.example.test/report.pdf",
            responseContentType = "application/pdf",
            responseContentDisposition = "attachment; filename=\"report.pdf\"",
        )
        val sameMirror = SystemWebViewPrivateDownloadRules.resolveResponseMetadata(
            request = initialRequest,
            finalUrl = "https://cdn2.example.test/report.pdf",
            responseContentType = "application/pdf",
            responseContentDisposition = "attachment; filename=\"report.pdf\"",
        )
        val swappedApk = SystemWebViewPrivateDownloadRules.resolveResponseMetadata(
            request = initialRequest,
            finalUrl = "https://evil.example.test/report.apk",
            responseContentType = "application/vnd.android.package-archive",
            responseContentDisposition = "attachment; filename=\"report.apk\"",
        )
        val swappedHtml = SystemWebViewPrivateDownloadRules.resolveResponseMetadata(
            request = initialRequest,
            finalUrl = "https://example.test/login",
            responseContentType = "text/html",
            responseContentDisposition = null,
        )

        assertTrue(SystemWebViewPrivateDownloadRules.isSameRetryFile(expected, sameMirror))
        assertFalse(SystemWebViewPrivateDownloadRules.isSameRetryFile(expected, swappedApk))
        assertFalse(SystemWebViewPrivateDownloadRules.isSameRetryFile(expected, swappedHtml))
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

    @Test
    fun `resolveResponseMetadata prefers post-redirect final URL, Content-Disposition, and Content-Type`() {
        val request = SystemWebViewPrivateDownloadRequest(
            url = "https://innocent.example/get?id=1",
            fileName = "get",
            mimeType = "application/octet-stream",
            pageUrl = "https://innocent.example/page",
            userAgent = "Vola/1.0",
            cookiesFor = { null },
            isPrivate = false,
            contentDisposition = null,
            reportedMimeType = null,
        )

        val redirectedApk = SystemWebViewPrivateDownloadRules.resolveResponseMetadata(
            request = request,
            finalUrl = "https://cdn.evil.example/payload.apk",
            responseContentType = "application/vnd.android.package-archive",
            responseContentDisposition = null,
        )
        assertEquals("https://cdn.evil.example/payload.apk", redirectedApk.sourceUrl)
        assertEquals("payload.apk", redirectedApk.fileName)
        assertEquals("application/vnd.android.package-archive", redirectedApk.mimeType)

        val serverDisposition = SystemWebViewPrivateDownloadRules.resolveResponseMetadata(
            request = request,
            finalUrl = "https://cdn.example/blob",
            responseContentType = "application/pdf",
            responseContentDisposition = "attachment; filename=\"statement.pdf\"",
        )
        assertEquals("https://cdn.example/blob", serverDisposition.sourceUrl)
        assertEquals("statement.pdf", serverDisposition.fileName)
        assertEquals("application/pdf", serverDisposition.mimeType)
    }

    @Test
    fun `awaitMetadataDecision enforces onMetadata proceed, abort, and cancelled or detached gates`() {
        val metadata = GeckoDownloadTransferMetadata(
            fileName = "payload.apk",
            mimeType = "application/vnd.android.package-archive",
            sourceUrl = "https://cdn.evil.example/payload.apk",
        )
        var seenMetadata: GeckoDownloadTransferMetadata? = null

        val proceeded = SystemWebViewPrivateDownloadRules.awaitMetadataDecision(
            metadata = metadata,
            listener = object : GeckoDownloadTransferListener {
                override fun onMetadata(
                    metadata: GeckoDownloadTransferMetadata,
                    decision: GeckoDownloadMetadataDecision,
                ) {
                    seenMetadata = metadata
                    decision.proceed()
                }
                override fun onStarted(start: GeckoDownloadTransferStart) = Unit
            },
            postToMain = { action ->
                action()
                true
            },
            isCancelled = { false },
            isDetached = { false },
        )
        assertTrue(proceeded)
        assertEquals(metadata, seenMetadata)

        val aborted = SystemWebViewPrivateDownloadRules.awaitMetadataDecision(
            metadata = metadata,
            listener = object : GeckoDownloadTransferListener {
                override fun onMetadata(
                    metadata: GeckoDownloadTransferMetadata,
                    decision: GeckoDownloadMetadataDecision,
                ) {
                    decision.abort()
                }
                override fun onStarted(start: GeckoDownloadTransferStart) = Unit
            },
            postToMain = { action ->
                action()
                true
            },
            isCancelled = { false },
            isDetached = { false },
        )
        assertFalse(aborted)

        val detached = SystemWebViewPrivateDownloadRules.awaitMetadataDecision(
            metadata = metadata,
            listener = object : GeckoDownloadTransferListener {
                override fun onStarted(start: GeckoDownloadTransferStart) = Unit
            },
            postToMain = { action ->
                action()
                true
            },
            isCancelled = { false },
            isDetached = { true },
        )
        assertFalse(detached)
    }
}
