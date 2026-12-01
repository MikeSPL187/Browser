package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.blocking.RequestBlocker
import dev.sk2andy.materialbrowser.blocking.SortedHostIndex
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.safety.ThreatHostList
import dev.sk2andy.materialbrowser.browser.translation.OnDeviceTranslationRules
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParser
import dev.sk2andy.materialbrowser.data.FaviconFetchRules
import dev.sk2andy.materialbrowser.diagnostics.CrashReportRules
import java.util.Locale
import java.util.concurrent.CompletableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies ASCII protocol, host, scheme, and header normalization stays independent of the device
 * locale (specifically Turkish/Azerbaijani dotted/dotless 'I' folding).
 */
class LocaleRootSafetyTest {
    @Test
    fun `security and protocol rules behave identically under Turkish locale`() = withTurkishLocale {
        assertFalse(BrowserUriPolicy.canOpenExternally("INTENT"))
        assertFalse(BrowserUriPolicy.canOpenExternally("FILE"))
        assertFalse(BrowserUriPolicy.canOpenExternally("JAVASCRIPT"))
        assertFalse(BrowserUriPolicy.canOpenExternally("VBSCRIPT"))
        assertNull(BrowserUriPolicy.normalizeExternalUri("FILE:///etc/passwd"))
        assertNull(BrowserUriPolicy.normalizeExternalUri("JAVASCRIPT:alert(1)"))

        val threats = ThreatHostList(
            CompletableFuture.completedFuture(SortedHostIndex.from("index.example\n".toByteArray())),
        )
        assertTrue(threats.contains("INDEX.EXAMPLE."))
        assertTrue(threats.contains("SUB.INDEX.EXAMPLE"))

        val blocker = RequestBlocker(sequenceOf("ADS.INDEX.EXAMPLE"))
        assertTrue(blocker.shouldBlock("HTTPS://ADS.INDEX.EXAMPLE/script.js", "HTTPS://NEWS.EXAMPLE/"))
        assertTrue(blocker.shouldBlockHosts("ADS.INDEX.EXAMPLE", "NEWS.EXAMPLE"))

        assertTrue(FileChooserRules.acceptsMimeType("IMAGE/PNG", arrayOf("image/*")))
        assertEquals("https://index.example/favicon.ico", FaviconFetchRules.originIconUrl("HTTPS://INDEX.EXAMPLE/page"))
        assertTrue(OnDeviceTranslationRules.sameLanguage("ID-ID", "id"))
        assertTrue(OnDeviceTranslationRules.sameLanguage("EN-US", "en"))
        assertTrue(CrashReportRules.redact("Failed FILE:///tmp/a").contains("file:<address removed>"))
        assertNotNull(UserScriptParser.parseMatchPattern("HTTPS://INDEX.EXAMPLE/*"))
    }

    private fun withTurkishLocale(block: () -> Unit) {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale("tr", "TR"))
        try {
            block()
        } finally {
            Locale.setDefault(previous)
        }
    }
}
