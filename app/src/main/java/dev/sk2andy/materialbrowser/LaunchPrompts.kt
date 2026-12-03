package dev.sk2andy.materialbrowser

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.sk2andy.materialbrowser.diagnostics.CrashReportPrompt

/** The prompts a launch may bring up once onboarding and release notes are out of the way. */
@Composable
internal fun LaunchPrompts(
    context: Context,
    visible: Boolean,
    onOpenReleaseNotes: (String) -> Boolean,
) {
    var crashReportActive by remember { mutableStateOf(true) }
    CrashReportPrompt(
        visible = visible,
        onActiveChanged = { crashReportActive = it },
    )
    AppUpdatePrompt(
        context = context,
        visible = visible && !crashReportActive,
        onOpenReleaseNotes = onOpenReleaseNotes,
    )
}
