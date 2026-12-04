package dev.sk2andy.materialbrowser.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class AntiFingerprintingRulesTest {
    @Test
    fun `user agent hides Android device OS, browser build, and WebView markers`() {
        val userAgent = "Mozilla/5.0 (Linux; Android 15; Pixel 9 Build/AP4A; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 " +
            "Chrome/138.0.7204.112 Mobile Safari/537.36"

        assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/138.0.0.0 Mobile Safari/537.36",
            AntiFingerprintingRules.reduceUserAgent(userAgent),
        )
    }

    @Test
    fun `reduced user agent remains stable`() {
        val reduced = "Mozilla/5.0 (Linux; Android 10; K) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0.0.0 Mobile Safari/537.36"

        assertEquals(reduced, AntiFingerprintingRules.reduceUserAgent(reduced))
    }

    @Test
    fun `sanitizeBrandVersions strips Android WebView and ensures neutral Chromium brand`() {
        val cleaned = AntiFingerprintingRules.sanitizeBrandVersions(
            brands = listOf(
                UserAgentBrandVersion("Android WebView", "138", "138.0.7204.112"),
                UserAgentBrandVersion("Chromium", "138", "138.0.7204.112"),
                UserAgentBrandVersion("Not)A;Brand", "8", "8.0.0.0"),
            ),
            fallbackMajorVersion = "138",
        )

        assertEquals(
            listOf(
                UserAgentBrandVersion("Chromium", "138", "138.0.0.0"),
                UserAgentBrandVersion("Not)A;Brand", "8", "8.0.0.0"),
            ),
            cleaned,
        )

        val synthesized = AntiFingerprintingRules.sanitizeBrandVersions(
            brands = listOf(UserAgentBrandVersion("Android WebView", "138", "138.0.7204.112")),
            fallbackMajorVersion = "138",
        )
        assertEquals(
            listOf(UserAgentBrandVersion("Chromium", "138", "138.0.0.0")),
            synthesized,
        )
    }

    @Test
    fun `reducedUserAgentMetadata strips hardware model and aligns platform for mobile and desktop`() {
        val rawBrands = listOf(
            UserAgentBrandVersion("Android WebView", "138", "138.0.7204.112"),
            UserAgentBrandVersion("Chromium", "138", "138.0.7204.112"),
        )
        val ua = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 Chrome/138.0.0.0 Mobile Safari/537.36"

        val mobile = AntiFingerprintingRules.reducedUserAgentMetadata(rawBrands, ua, desktop = false)
        assertEquals("Android", mobile.platform)
        assertEquals("10.0.0", mobile.platformVersion)
        assertEquals("", mobile.model)
        assertEquals("", mobile.architecture)
        assertEquals(0, mobile.bitness)
        assertEquals(false, mobile.wow64)
        assertEquals(true, mobile.mobile)
        assertEquals("Mobile", mobile.formFactor)
        assertEquals("138.0.0.0", mobile.fullVersion)
        assertEquals(listOf(UserAgentBrandVersion("Chromium", "138", "138.0.0.0")), mobile.brands)

        val desktop = AntiFingerprintingRules.reducedUserAgentMetadata(rawBrands, ua, desktop = true)
        assertEquals("Linux", desktop.platform)
        assertEquals("", desktop.platformVersion)
        assertEquals("", desktop.model)
        assertEquals("x86", desktop.architecture)
        assertEquals(64, desktop.bitness)
        assertEquals(false, desktop.wow64)
        assertEquals(false, desktop.mobile)
        assertEquals("Desktop", desktop.formFactor)
    }
}
