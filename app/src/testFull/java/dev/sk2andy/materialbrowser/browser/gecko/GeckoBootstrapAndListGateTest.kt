package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionSessionIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoBootstrapAndListGateTest {
    @Test
    fun `internal bootstrap url predicate matches only moz-extension bootstrap html`() {
        assertTrue(
            GeckoBootstrapNavigationRules.isInternalBootstrapUrl(
                "moz-extension://1234-abcd/bootstrap.html?token=xyz",
            ),
        )
        assertTrue(
            GeckoBootstrapNavigationRules.isInternalBootstrapUrl(
                "moz-extension://1234-abcd/sub/bootstrap.html#top",
            ),
        )
        assertFalse(
            GeckoBootstrapNavigationRules.isInternalBootstrapUrl(
                "moz-extension://1234-abcd/options.html",
            ),
        )
        assertFalse(
            GeckoBootstrapNavigationRules.isInternalBootstrapUrl(
                "https://example.com/bootstrap.html",
            ),
        )
        assertFalse(GeckoBootstrapNavigationRules.isInternalBootstrapUrl(null))
    }

    @Test
    fun `history filter drops bootstrap entries and ignores mid-bootstrap snapshots`() {
        val bootstrap = "moz-extension://uuid/bootstrap.html?token=abc"
        assertNull(GeckoBootstrapNavigationRules.filterHistory(listOf(bootstrap), 0))
        assertNull(
            GeckoBootstrapNavigationRules.filterHistory(
                listOf(bootstrap, "https://example.com"),
                currentIndex = 0,
            ),
        )
        assertEquals(
            listOf("https://example.com") to 0,
            GeckoBootstrapNavigationRules.filterHistory(
                listOf(bootstrap, "https://example.com"),
                currentIndex = 1,
            ),
        )
        assertEquals(
            listOf("https://a.example", "https://b.example") to 1,
            GeckoBootstrapNavigationRules.filterHistory(
                listOf(bootstrap, "https://a.example", "https://b.example"),
                currentIndex = 2,
            ),
        )
    }

    @Test
    fun `extension list gate rejects stale generations`() {
        val gate = GeckoExtensionListGate()
        val first = gate.nextGeneration()
        assertTrue(gate.isCurrent(first))

        val second = gate.nextGeneration()
        assertFalse(gate.isCurrent(first))
        assertTrue(gate.isCurrent(second))
    }

    @Test
    fun `isolated extension session identity matches when isolationEnabled is propagated`() {
        val hostIdentity = GeckoExtensionSessionIdentity(
            tabId = "tab-1",
            profileId = "work",
            isPrivate = false,
            generation = 1L,
            isolationEnabled = true,
        )
        val boundIdentity = GeckoExtensionSessionIdentity(
            tabId = "tab-1",
            profileId = "work",
            isPrivate = false,
            generation = 1L,
            isolationEnabled = true,
        )
        val mismatchedIdentity = hostIdentity.copy(isolationEnabled = false)

        assertEquals(hostIdentity, boundIdentity)
        assertFalse(hostIdentity == mismatchedIdentity)
    }
}
