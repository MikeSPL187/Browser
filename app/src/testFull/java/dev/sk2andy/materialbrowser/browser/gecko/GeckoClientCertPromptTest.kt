package dev.sk2andy.materialbrowser.browser.gecko

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoClientCertPromptTest {
    @Test
    fun `parseHostAndPort handles hostnames IPv4 IPv6 and invalid ports`() {
        assertNull(GeckoClientCertRules.parseHostAndPort(""))
        assertNull(GeckoClientCertRules.parseHostAndPort("   "))
        assertNull(GeckoClientCertRules.parseHostAndPort("[]"))
        assertNull(GeckoClientCertRules.parseHostAndPort("[::1"))
        assertNull(GeckoClientCertRules.parseHostAndPort(":8443"))

        assertEquals("mtls.example.com" to -1, GeckoClientCertRules.parseHostAndPort("mtls.example.com"))
        assertEquals("mtls.example.com" to 8443, GeckoClientCertRules.parseHostAndPort("mtls.example.com:8443"))
        assertEquals("192.0.2.10" to 443, GeckoClientCertRules.parseHostAndPort("192.0.2.10:443"))
        assertEquals("::1" to -1, GeckoClientCertRules.parseHostAndPort("[::1]"))
        assertEquals("::1" to 8443, GeckoClientCertRules.parseHostAndPort("[::1]:8443"))
        assertEquals("::1" to -1, GeckoClientCertRules.parseHostAndPort("::1"))

        // Out-of-range or non-numeric ports fall back to -1 (KeyChain unspecified port).
        assertEquals("mtls.example.com" to -1, GeckoClientCertRules.parseHostAndPort("mtls.example.com:0"))
        assertEquals("mtls.example.com" to -1, GeckoClientCertRules.parseHostAndPort("mtls.example.com:65536"))
        assertEquals("mtls.example.com" to -1, GeckoClientCertRules.parseHostAndPort("mtls.example.com:abc"))
        assertEquals("::1" to -1, GeckoClientCertRules.parseHostAndPort("[::1]:99999"))
    }

    @Test
    fun `canPrompt requires active open session live activity and non-blank host`() {
        assertTrue(
            GeckoClientCertRules.canPrompt(
                closed = false,
                active = true,
                hasActivity = true,
                isActivityFinishingOrDestroyed = false,
                host = "mtls.example.com:8443",
            ),
        )
        assertFalse(
            GeckoClientCertRules.canPrompt(
                closed = true,
                active = true,
                hasActivity = true,
                isActivityFinishingOrDestroyed = false,
                host = "mtls.example.com",
            ),
        )
        assertFalse(
            GeckoClientCertRules.canPrompt(
                closed = false,
                active = false,
                hasActivity = true,
                isActivityFinishingOrDestroyed = false,
                host = "mtls.example.com",
            ),
        )
        assertFalse(
            GeckoClientCertRules.canPrompt(
                closed = false,
                active = true,
                hasActivity = false,
                isActivityFinishingOrDestroyed = false,
                host = "mtls.example.com",
            ),
        )
        assertFalse(
            GeckoClientCertRules.canPrompt(
                closed = false,
                active = true,
                hasActivity = true,
                isActivityFinishingOrDestroyed = true,
                host = "mtls.example.com",
            ),
        )
        assertFalse(
            GeckoClientCertRules.canPrompt(
                closed = false,
                active = true,
                hasActivity = true,
                isActivityFinishingOrDestroyed = false,
                host = "   ",
            ),
        )
    }
}
