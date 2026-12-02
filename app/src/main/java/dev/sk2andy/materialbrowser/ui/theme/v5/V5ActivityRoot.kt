package dev.sk2andy.materialbrowser.ui.theme.v5

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import dev.sk2andy.materialbrowser.browser.WorkspaceAccent
import dev.sk2andy.materialbrowser.data.AppearanceSettings
import dev.sk2andy.materialbrowser.ui.V5ProfileRules
import dev.sk2andy.materialbrowser.ui.theme.CandyTheme
import dev.sk2andy.materialbrowser.ui.theme.rememberSystemHighContrast

/**
 * Root theme for Vola activities: preserves legacy [CandyTheme] locals and motion policy for
 * remaining shared/layout readers while elevating [VolaV5Theme] (with system high contrast and
 * reactive [LocalV5AnimationsEnabled]) as the active shell theme.
 */
@Composable
internal fun V5ActivityRoot(
    settings: AppearanceSettings = AppearanceSettings(),
    workspaceAccent: WorkspaceAccent = WorkspaceAccent.Default,
    privateMode: Boolean = false,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val dark = privateMode || settings.usesDarkColors(systemDark)
    val accent = V5ProfileRules.accent(workspaceAccent)
    val highContrast = rememberSystemHighContrast()
    V5Motion.preferenceAnimationsEnabled = settings.animationsEnabled
    SideEffect { V5Motion.preferenceAnimationsEnabled = settings.animationsEnabled }
    CandyTheme(
        settings = settings,
        workspaceAccent = workspaceAccent,
        privateMode = privateMode,
    ) {
        VolaV5Theme(
            dark = dark,
            accent = accent,
            privateBrowsing = privateMode,
            highContrast = highContrast,
            animationsEnabled = settings.animationsEnabled,
            content = content,
        )
    }
}
