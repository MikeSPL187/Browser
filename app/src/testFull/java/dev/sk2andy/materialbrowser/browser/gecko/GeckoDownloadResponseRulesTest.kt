package dev.sk2andy.materialbrowser.browser.gecko

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadResponseRules

class GeckoDownloadResponseRulesTest {
    @Test
    fun `blob response without HTTP status is accepted`() {
        assertFalse(
            GeckoDownloadResponseRules.shouldRejectStatus(
                uri = "blob:https://example.com/generated-image",
                statusCode = 0,
                allowHttpErrors = false,
            ),
        )
    }

    @Test
    fun `network response without successful HTTP status is rejected`() {
        assertTrue(
            GeckoDownloadResponseRules.shouldRejectStatus(
                uri = "https://example.com/download",
                statusCode = 0,
                allowHttpErrors = false,
            ),
        )
    }

    @Test
    fun `data URI response without HTTP status is accepted while other non-local schemes are rejected`() {
        assertFalse(
            GeckoDownloadResponseRules.shouldRejectStatus(
                uri = "data:application/octet-stream;base64,AA==",
                statusCode = 0,
                allowHttpErrors = false,
            ),
        )
        assertTrue(
            GeckoDownloadResponseRules.shouldRejectStatus(
                uri = "file:///data/local/secret.txt",
                statusCode = 0,
                allowHttpErrors = false,
            ),
        )
    }

    @Test
    fun `blob HTTP error is rejected`() {
        assertTrue(
            GeckoDownloadResponseRules.shouldRejectStatus(
                uri = "blob:https://example.com/generated-image",
                statusCode = 404,
                allowHttpErrors = false,
            ),
        )
    }

    @Test
    fun `allowed HTTP errors bypass status validation`() {
        assertFalse(
            GeckoDownloadResponseRules.shouldRejectStatus(
                uri = "https://example.com/download",
                statusCode = 404,
                allowHttpErrors = true,
            ),
        )
    }

    @Test
    fun `synthetic content disposition strips quotes, semicolons, and control characters`() {
        org.junit.Assert.assertEquals(
            "attachment; filename=\"report.pdf\"",
            GeckoDownloadResponseRules.syntheticContentDisposition("report.pdf"),
        )
        org.junit.Assert.assertEquals(
            "attachment; filename=\"evil.apk filename=innocent.txt\"",
            GeckoDownloadResponseRules.syntheticContentDisposition("evil.apk\"; filename=\"innocent.txt\"\r\n"),
        )
        org.junit.Assert.assertNull(GeckoDownloadResponseRules.syntheticContentDisposition("\"\r\n;"))
        org.junit.Assert.assertNull(GeckoDownloadResponseRules.syntheticContentDisposition(null))
    }
}
