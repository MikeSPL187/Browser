package dev.sk2andy.materialbrowser.browser.integration

import dev.sk2andy.materialbrowser.browser.BrowserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingTabRulesTest {
    @Test
    fun `a link from another app never opens in the private session`() {
        assertFalse(IncomingTabRules.OPENS_PRIVATE)
    }

    @Test
    fun `back returns to a regular tab, never across into a private one`() {
        assertEquals("tab", IncomingTabRules.openerTabId("tab", selectedIsPrivate = false))
        assertNull(IncomingTabRules.openerTabId("private", selectedIsPrivate = true))
    }

    @Test
    fun `targetLocalProfileId redirects remote synced active profile to a local profile`() {
        val home = BrowserProfile(id = "candy", emoji = "🏠")
        val work = BrowserProfile(id = "work", emoji = "💼")
        val synced = BrowserProfile(id = "laptop", emoji = "💻", syncedDeviceId = "remote-1")

        // Active local profile stays selected.
        assertEquals(
            "work",
            IncomingTabRules.targetLocalProfileId(
                profiles = listOf(home, work, synced),
                activeProfileId = "work",
                profilesEnabled = true,
            ),
        )

        // Active synced profile falls back to first unlocked local profile.
        assertEquals(
            "candy",
            IncomingTabRules.targetLocalProfileId(
                profiles = listOf(home, work, synced),
                activeProfileId = "laptop",
                profilesEnabled = true,
            ),
        )
        assertEquals(
            "work",
            IncomingTabRules.targetLocalProfileId(
                profiles = listOf(home, work, synced),
                activeProfileId = "laptop",
                profilesEnabled = true,
                lockedProfileIds = setOf("candy"),
            ),
        )

        // If all local profiles are locked, still picks first local profile so unlock flow runs.
        assertEquals(
            "candy",
            IncomingTabRules.targetLocalProfileId(
                profiles = listOf(home, work, synced),
                activeProfileId = "laptop",
                profilesEnabled = true,
                lockedProfileIds = setOf("candy", "work"),
            ),
        )

        // Only synced profiles -> null (refuses to open inside synced profile).
        assertNull(
            IncomingTabRules.targetLocalProfileId(
                profiles = listOf(synced),
                activeProfileId = "laptop",
                profilesEnabled = true,
            ),
        )
    }

    @Test
    fun `resolveBackgroundTabIncognito always clamps incognito to false for synced profiles`() {
        assertTrue(
            IncomingTabRules.resolveBackgroundTabIncognito(
                requestedIncognito = true,
                openerIncognito = false,
                selectedIncognito = false,
                targetIsSynced = false,
            ),
        )
        assertFalse(
            IncomingTabRules.resolveBackgroundTabIncognito(
                requestedIncognito = true,
                openerIncognito = true,
                selectedIncognito = true,
                targetIsSynced = true,
            ),
        )
        assertTrue(
            IncomingTabRules.resolveBackgroundTabIncognito(
                requestedIncognito = null,
                openerIncognito = true,
                selectedIncognito = false,
                targetIsSynced = false,
            ),
        )
        assertFalse(
            IncomingTabRules.resolveBackgroundTabIncognito(
                requestedIncognito = null,
                openerIncognito = true,
                selectedIncognito = false,
                targetIsSynced = true,
            ),
        )
    }
}
