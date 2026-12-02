package dev.sk2andy.materialbrowser.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsDestinationTest {
    @Test
    fun subpagesReturnToThePageTheyOpenFrom() {
        assertEquals(SettingsDestination.Userscripts, SettingsDestination.ToppingCatalog.parent)
        assertEquals(SettingsDestination.ProtectionAndData, SettingsDestination.ProtectionMore.parent)
        assertEquals(SettingsDestination.Browser, SettingsDestination.BrowserMore.parent)
        assertEquals(SettingsDestination.TabsAndGestures, SettingsDestination.TabsMore.parent)
    }

    @Test
    fun pagesOfTheHomeReturnToTheHome() {
        listOf(
            SettingsDestination.Home,
            SettingsDestination.Search,
            SettingsDestination.Appearance,
            SettingsDestination.AboutLegal,
        ).forEach { page ->
            assertEquals(SettingsDestination.Home, page.parent)
        }
    }
}
