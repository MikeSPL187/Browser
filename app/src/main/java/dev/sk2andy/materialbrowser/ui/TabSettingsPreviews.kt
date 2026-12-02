package dev.sk2andy.materialbrowser.ui

import androidx.compose.runtime.Composable
import dev.sk2andy.materialbrowser.data.InactiveTabLifetime
import dev.sk2andy.materialbrowser.ui.theme.MaterialBrowserTheme
import dev.sk2andy.materialbrowser.ui.theme.VolaPreviews
import dev.sk2andy.materialbrowser.ui.v5.ProvideV5SettingsSkin

/** V15d-5 under ui.v5: «Tabs» (with «More») and its More page, drawn by the v5 skin. */
@Composable
private fun TabSettingsV5Preview(layer: SettingsLayer) {
    MaterialBrowserTheme {
        ProvideV5SettingsSkin() {
            TabsAndGesturesSettingsPage(
                layer = layer,
                inactiveTabLifetime = InactiveTabLifetime.entries.first { it.maxAgeMillis != null },
                residentTabLimit = 8,
                automaticTabSortingEnabled = false,
                isClosedTabUndoEnabled = true,
                profilesEnabled = true,
                onInactiveTabLifetimeChanged = {},
                onResidentTabLimitChanged = {},
                onAutomaticTabSortingEnabledChanged = {},
                onProfilesEnabledChanged = {},
                onBack = {},
            )
        }
    }
}

@VolaPreviews
@Composable
private fun TabSettingsV5MainPreview() {
    TabSettingsV5Preview(SettingsLayer.Main)
}

@VolaPreviews
@Composable
private fun TabSettingsV5MorePreview() {
    TabSettingsV5Preview(SettingsLayer.More)
}
