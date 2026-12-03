/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.sk2andy.materialbrowser.AppUpdateDialog
import dev.sk2andy.materialbrowser.BrowsingHistoryLifecycle
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.actions.BrowserDownloadManager
import dev.sk2andy.materialbrowser.browser.actions.DownloadActionResult
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequest
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.diagnostics.CrashJournal
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.v5.V5ListGroup
import dev.sk2andy.materialbrowser.ui.v5.V5ListRow
import dev.sk2andy.materialbrowser.ui.v5.V5RowIcon
import dev.sk2andy.materialbrowser.ui.v5.V5RowTrailing
import dev.sk2andy.materialbrowser.ui.v5.V5SheetHeader
import dev.sk2andy.materialbrowser.ui.v5.V5WindowSheet
import dev.sk2andy.materialbrowser.update.AppReleaseChannel
import dev.sk2andy.materialbrowser.update.AvailableAppUpdate
import dev.sk2andy.materialbrowser.update.GitHubAppUpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object V5DiagnosticsTestTags {
    const val AutoUpdatesToggle = "v5_diagnostics_auto_updates"
    const val CheckUpdates = "v5_diagnostics_check_updates"
    const val CrashReports = "v5_diagnostics_crash_reports"
    const val CrashViewerSheet = "v5_diagnostics_crash_sheet"
    const val CrashShare = "v5_diagnostics_crash_share"
    const val CrashCopy = "v5_diagnostics_crash_copy"
    const val CrashClear = "v5_diagnostics_crash_clear"
}

/**
 * Updates & local diagnostics section shown inside About settings:
 * - Opt-out switch for automatic GitHub update checks (persisted in [BrowserSessionStore]).
 * - Manual "Check for updates" trigger.
 * - "Local crash reports" viewer, export/share, copy, and clear backed by [CrashJournal].
 */
@Composable
internal fun V5DiagnosticsSection(
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { BrowserSessionStore.getInstance(context) }
    val journal = remember(context) { CrashJournal(context) }
    val updateChecker = remember { GitHubAppUpdateChecker() }
    val downloadManager = remember(context) { BrowserDownloadManager(context) }

    var autoUpdatesEnabled by rememberSaveable {
        mutableStateOf(store.loadAutoUpdateChecksEnabled())
    }
    var checkingUpdates by remember { mutableStateOf(false) }
    var updateStatusRes by remember { mutableStateOf<Int?>(null) }
    var foundUpdate by remember { mutableStateOf<AvailableAppUpdate?>(null) }

    var crashCount by remember { mutableIntStateOf(0) }
    var crashText by remember { mutableStateOf("") }
    var crashViewerVisible by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(journal, crashViewerVisible) {
        val (count, combined) = withContext(Dispatchers.IO) {
            journal.reportCount() to if (crashViewerVisible) journal.combinedText() else ""
        }
        crashCount = count
        if (crashViewerVisible) crashText = combined
    }

    V5PromptTheme {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space4),
        ) {
            if (BuildConfig.ENABLE_GITHUB_UPDATES) {
                V5ListGroup(
                    header = stringResource(R.string.v5_diagnostics_updates_header),
                    footer = stringResource(R.string.v5_diagnostics_updates_footer),
                    horizontalPadding = 0.dp,
                ) {
                    V5ListRow(
                        title = stringResource(R.string.v5_diagnostics_auto_updates_title),
                        subtitle = stringResource(R.string.v5_diagnostics_auto_updates_summary),
                        icon = V5RowIcon(VolaIcons.Sync),
                        trailing = V5RowTrailing.Toggle(
                            checked = autoUpdatesEnabled,
                            onCheckedChange = { enabled ->
                                autoUpdatesEnabled = enabled
                                store.saveAutoUpdateChecksEnabled(enabled)
                            },
                        ),
                        modifier = Modifier.testTag(V5DiagnosticsTestTags.AutoUpdatesToggle),
                    )
                    V5ListRow(
                        title = stringResource(R.string.v5_diagnostics_check_updates_title),
                        subtitle = when {
                            checkingUpdates -> stringResource(R.string.v5_diagnostics_checking_updates)
                            updateStatusRes != null -> stringResource(checkNotNull(updateStatusRes))
                            else -> null
                        },
                        icon = V5RowIcon(VolaIcons.Download),
                        enabled = !checkingUpdates,
                        onClick = {
                            checkingUpdates = true
                            updateStatusRes = null
                            scope.launch {
                                val releaseChannel = AppReleaseChannel.forBuild(
                                    systemWebViewOnly = BuildConfig.SYSTEM_WEBVIEW_ONLY,
                                    trustsUserCertificates = BuildConfig.TRUST_USER_CERTIFICATES,
                                )
                                val result = updateChecker.findAvailableUpdate(
                                    currentVersionName = BuildConfig.VERSION_NAME,
                                    channel = releaseChannel,
                                )
                                checkingUpdates = false
                                if (result != null) {
                                    foundUpdate = result
                                } else {
                                    updateStatusRes = R.string.v5_diagnostics_up_to_date
                                }
                            }
                        },
                        modifier = Modifier.testTag(V5DiagnosticsTestTags.CheckUpdates),
                    )
                }
            }
            V5ListGroup(
                header = stringResource(R.string.v5_diagnostics_crashes_header),
                footer = stringResource(R.string.v5_diagnostics_crashes_footer),
                horizontalPadding = 0.dp,
            ) {
                V5ListRow(
                    title = stringResource(R.string.v5_diagnostics_crash_reports_title),
                    value = crashCount.toString(),
                    icon = V5RowIcon(VolaIcons.Description),
                    trailing = V5RowTrailing.Chevron,
                    onClick = { crashViewerVisible = true },
                    modifier = Modifier.testTag(V5DiagnosticsTestTags.CrashReports),
                )
            }
        }

        CrashReportsViewerSheet(
            visible = crashViewerVisible,
            reportText = crashText,
            onShare = { shareDiagnosticsText(context, crashText) },
            onCopy = {
                copyDiagnosticsText(context, crashText)
                V5Feedback.show(context, R.string.crash_report_copied)
            },
            onClear = {
                scope.launch {
                    withContext(Dispatchers.IO) { journal.clearAll() }
                    crashCount = 0
                    crashText = ""
                    V5Feedback.show(context, R.string.v5_diagnostics_crashes_cleared)
                }
            },
            onDismiss = { crashViewerVisible = false },
        )

        val pendingUpdate = foundUpdate
        if (pendingUpdate != null) {
            AppUpdateDialog(
                update = pendingUpdate,
                onDismiss = { foundUpdate = null },
                onOpenReleaseNotes = {
                    foundUpdate = null
                    onOpenUrl(pendingUpdate.releaseNotesUrl)
                },
                onDownload = {
                    val result = downloadManager.enqueue(
                        BrowserDownloadRequest(
                            url = pendingUpdate.downloadUrl,
                            fileName = pendingUpdate.fileName,
                            mimeType = AvailableAppUpdate.APK_MIME_TYPE,
                        ),
                    )
                    val message = when (result) {
                        is DownloadActionResult.Enqueued ->
                            resources.getString(R.string.toast_download_started, result.fileName)
                        is DownloadActionResult.HandedOff ->
                            resources.getString(R.string.toast_download_handed_off, result.appName)
                        is DownloadActionResult.Failed -> result.message
                    }
                    V5Feedback.show(context, message)
                    if (result is DownloadActionResult.Enqueued) foundUpdate = null
                },
            )
        }
    }
}

@Composable
private fun CrashReportsViewerSheet(
    visible: Boolean,
    reportText: String,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(R.string.v5_diagnostics_crash_reports_title)
    V5WindowSheet(
        visible = visible,
        onDismiss = onDismiss,
        title = title,
        modifier = Modifier.testTag(V5DiagnosticsTestTags.CrashViewerSheet),
    ) {
        V5SheetHeader(title = title, onClose = onDismiss)
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            if (reportText.isBlank()) {
                Text(
                    text = stringResource(R.string.v5_diagnostics_crashes_empty),
                    style = V5Theme.type.callout,
                    color = V5Theme.colors.labelSecondary,
                    modifier = Modifier.padding(horizontal = V5Spacing.marginPhone, vertical = V5Spacing.space3),
                )
            } else {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = V5Spacing.marginPhone)
                        .heightIn(max = V5Sizes.newTabWash)
                        .clip(V5Theme.shapes.s)
                        .background(V5Theme.colors.surface)
                        .verticalScroll(rememberScrollState())
                        .padding(V5Spacing.space3),
                ) {
                    Text(
                        text = reportText,
                        style = V5Theme.type.caption.copy(fontFamily = FontFamily.Monospace),
                        color = V5Theme.colors.label,
                    )
                }
                V5ListGroup {
                    V5ListRow(
                        title = stringResource(R.string.action_share),
                        icon = V5RowIcon(VolaIcons.Share),
                        titleColor = V5Theme.colors.accent,
                        onClick = onShare,
                        modifier = Modifier.testTag(V5DiagnosticsTestTags.CrashShare),
                    )
                    V5ListRow(
                        title = stringResource(R.string.crash_report_copy),
                        icon = V5RowIcon(VolaIcons.ContentCopy),
                        onClick = onCopy,
                        modifier = Modifier.testTag(V5DiagnosticsTestTags.CrashCopy),
                    )
                    V5ListRow(
                        title = stringResource(R.string.v5_diagnostics_crashes_clear),
                        icon = V5RowIcon(VolaIcons.Delete),
                        titleColor = V5Theme.colors.danger,
                        onClick = onClear,
                        modifier = Modifier.testTag(V5DiagnosticsTestTags.CrashClear),
                    )
                }
            }
        }
    }
}

private fun copyDiagnosticsText(context: Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.crash_report_title), text))
}

private fun shareDiagnosticsText(context: Context, text: String) {
    val target = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.crash_report_title))
        .putExtra(Intent.EXTRA_TEXT, text)
    BrowsingHistoryLifecycle.launchTransientExternalActivity(context) {
        context.startActivity(Intent.createChooser(target, null))
    }.onFailure {
        if (it is ActivityNotFoundException || it is SecurityException) {
            copyDiagnosticsText(context, text)
        } else {
            throw it
        }
    }
}
