package dev.sk2andy.materialbrowser.settings

import dev.sk2andy.materialbrowser.shared.settings.SettingLevel
import dev.sk2andy.materialbrowser.ui.SettingsDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRegistryTest {
    @Test
    fun `keys are unique and every setting sits on a page of the registry`() {
        val keys = SettingsRegistry.settings.map { setting -> setting.spec.key }
        assertEquals(keys.size, keys.toSet().size)
        SettingsRegistry.settings.forEach { setting ->
            assertTrue(setting.spec.key, SettingsRegistry.page(setting.spec.destination) != null)
        }
    }

    @Test
    fun `settings shown on their pages are searchable`() {
        val destinations = SettingsRegistry.settings.associate { setting ->
            setting.spec.key to setting.spec.destination
        }
        assertEquals(SettingsDestination.ProtectionAndData, destinations["private_tabs_lock"])
        assertEquals(SettingsDestination.ProtectionAndData, destinations["filter_studio"])
        assertEquals(SettingsDestination.ProtectionAndData, destinations["permission_radar"])
        assertEquals(SettingsDestination.Search, destinations["searxng_instance_url"])
        assertEquals(SettingsDestination.TabsAndGestures, destinations["resident_tab_limit"])
    }

    @Test
    fun `appearance keeps at most seven main settings and folds the rest`() {
        val main = SettingsRegistry.settingsOn(SettingsDestination.Appearance, SettingLevel.Main)
        val advanced =
            SettingsRegistry.settingsOn(SettingsDestination.Appearance, SettingLevel.Advanced)
        assertTrue(main.size in 1..7)
        assertTrue(advanced.isNotEmpty())
        assertTrue(main.none { setting -> setting in advanced })
    }

    @Test
    fun `under v5 the less used protection settings open on the More page`() {
        val protection = SettingsDestination.ProtectionAndData
        listOf("passkeys", "dns_over_https", "webrtc_protection", "filter_studio", "recall", "data_archive_export")
            .forEach { key -> assertEquals(key, SettingsDestination.ProtectionMore, SettingsRegistry.v5Destination(key, protection)) }
        listOf("https_only", "block_ads", "history_save", "private_tabs_lock")
            .forEach { key -> assertEquals(key, protection, SettingsRegistry.v5Destination(key, protection)) }
        SettingsRegistry.settings.forEach { setting ->
            val key = setting.spec.key
            val destination = setting.spec.destination
            val split = setOf(protection, SettingsDestination.Browser, SettingsDestination.TabsAndGestures)
            if (destination !in split) {
                assertEquals(key, destination, SettingsRegistry.v5Destination(key, destination))
            }
        }
    }

    @Test
    fun `under v5 the engine, startup and rarer site settings open on the browser More page`() {
        val browser = SettingsDestination.Browser
        listOf("browser_engine", "startup_animation", "open_home_on_startup", "scroll_bar", "inline_media_player")
            .forEach { key -> assertEquals(key, SettingsDestination.BrowserMore, SettingsRegistry.v5Destination(key, browser)) }
        listOf("video_autoplay", "translation_provider", "external_app_links", "external_link_preview", "page:Browser")
            .forEach { key -> assertEquals(key, browser, SettingsRegistry.v5Destination(key, browser)) }
        SettingsRegistry.settings.filter { setting -> setting.spec.destination == browser }.forEach { setting ->
            val target = SettingsRegistry.v5Destination(setting.spec.key, browser)
            assertTrue(setting.spec.key, target == browser || target == SettingsDestination.BrowserMore)
        }
    }

    @Test
    fun `under v5 tabs keep only what the v5 interface reads`() {
        val tabs = SettingsDestination.TabsAndGestures
        listOf("auto_close_tabs", "automatic_tab_sorting", "closed_tab_undo", "link_long_press_action")
            .forEach { key ->
                assertEquals(key, tabs, SettingsRegistry.v5Destination(key, tabs))
            }
        listOf("resident_tab_limit", "profiles")
            .forEach { key -> assertEquals(key, SettingsDestination.TabsMore, SettingsRegistry.v5Destination(key, tabs)) }
    }
}
