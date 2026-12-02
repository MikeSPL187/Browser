package dev.sk2andy.materialbrowser.ui

import dev.sk2andy.materialbrowser.R
import org.junit.Assert.assertEquals
import org.junit.Test

class TabSettingsRulesTest {
    @Test
    fun `slider steps count the stops between the ends`() {
        assertEquals(7, SettingsSliderRules.steps(10..90, 10))
        assertEquals(3, SettingsSliderRules.steps(2..6, 1))
        assertEquals(0, SettingsSliderRules.steps(4..5, 1))
        assertEquals(0, SettingsSliderRules.steps(4..4, 1))
    }

    @Test
    fun `under v5 the page is just Tabs, its other half More`() {
        assertEquals(R.string.settings_section_tabs, TabSettingsRules.title(SettingsLayer.Main))
        assertEquals(R.string.settings_appearance_advanced, TabSettingsRules.title(SettingsLayer.More))
    }
}
