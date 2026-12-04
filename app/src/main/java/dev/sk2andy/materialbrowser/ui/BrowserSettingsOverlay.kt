@file:OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)

package dev.sk2andy.materialbrowser.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.UserScriptSaveOutcome
import dev.sk2andy.materialbrowser.browser.userscript.ToppingCatalogRules
import dev.sk2andy.materialbrowser.browser.userscript.ToppingVerifier
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParser
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptRunAt
import dev.sk2andy.materialbrowser.data.ToppingCatalogRefreshResult
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import kotlin.math.roundToInt

@Composable
internal fun BrowserSettingsOverlay(
    controller: BrowserController,
    visible: Boolean,
    destination: SettingsDestination,
    predictiveBackChannel: PredictiveBackChannel,
    selectedTab: BrowserTab,
    onDestinationChanged: (SettingsDestination) -> Unit,
    onOpenPrivacyXRay: () -> Unit,
    onOpenPermissionRadar: () -> Unit,
    onImportUserScript: () -> Unit,
    onImportFavoriteBookmarks: () -> Unit,
    onOpenFilterStudio: () -> Unit,
    onExportAppData: () -> Unit,
    onImportAppData: () -> Unit,
    onShowGestureOnboarding: () -> Unit,
    onShowReleaseNotes: () -> Unit,
    onClearData: () -> Unit,
    onOpenLegalUrl: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenFirefoxExtensions: (() -> Unit)? = null,
    /** Closes Settings and opens the tab overview, or Favorites (the sync done page, V26). */
    onOpenTabOverview: () -> Unit = {},
    onOpenFavorites: () -> Unit = {},
    snoozedTabCount: Int = 0,
    onOpenSnoozedTabs: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    // Resolved in composition so callbacks show them in the current language.
    val runAtDocumentStartLabel = stringResource(R.string.userscript_run_at_document_start)
    val runAtDocumentEndLabel = stringResource(R.string.userscript_run_at_document_end)
    val userScriptGenericError = stringResource(R.string.userscript_error_generic)
    val userScriptLimitError = stringResource(
        R.string.userscript_error_limit,
        UserScriptParser.MAX_SCRIPTS,
    )
    val toppingCatalogResult = controller.toppingCatalogResult
    val toppingCatalogScripts = controller.userScripts.toList()
    val busyToppingIds = controller.busyToppingIds.toSet()
    val toppingCatalogState = remember(
        toppingCatalogResult,
        controller.isToppingCatalogLoading,
        toppingCatalogScripts,
        busyToppingIds,
    ) {
        fun itemsFor(result: ToppingCatalogRefreshResult): List<ToppingCatalogItem> {
            val catalog = when (result) {
                is ToppingCatalogRefreshResult.Fresh -> result.catalog
                is ToppingCatalogRefreshResult.Cached -> result.catalog
                is ToppingCatalogRefreshResult.Error -> return emptyList()
            }
            return catalog.toppings.map { entry ->
                val installed = toppingCatalogScripts.firstOrNull { script ->
                    script.id == ToppingCatalogRules.stableScriptId(entry.id)
                }
                ToppingCatalogItem(
                    id = entry.id,
                    name = entry.name,
                    description = entry.description,
                    author = entry.author,
                    license = entry.license,
                    version = entry.version,
                    scopes = entry.matches,
                    installed = installed != null,
                    enabled = installed?.enabled == true,
                    updateAvailable = installed != null &&
                        ToppingVerifier.sha256(installed.source.toByteArray()) != entry.sha256,
                    busy = entry.id in busyToppingIds,
                )
            }
        }

        when {
            controller.isToppingCatalogLoading || toppingCatalogResult == null -> {
                ToppingCatalogUiState.Loading
            }
            toppingCatalogResult is ToppingCatalogRefreshResult.Fresh -> {
                ToppingCatalogUiState.Content(itemsFor(toppingCatalogResult))
            }
            toppingCatalogResult is ToppingCatalogRefreshResult.Cached -> {
                ToppingCatalogUiState.Cached(itemsFor(toppingCatalogResult))
            }
            else -> ToppingCatalogUiState.Error()
        }
    }

    // v5 settings take the active profile's accent (V11c).
    val moves = V5Motion.rememberAnimationsEnabled()
    CompositionLocalProvider(ProfileAccentV5 provides controller.v5Accent) {
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.zIndex(20f),
            enter = if (moves) {
                slideInHorizontally(
                    initialOffsetX = { width ->
                        PredictiveBackMotion.entryTranslation(
                            progress = 0f,
                            width = width.toFloat(),
                        ).roundToInt()
                    },
                    animationSpec = tween(
                        durationMillis = PredictiveBackMotion.ENTRY_DURATION_MILLIS,
                        easing = FastOutSlowInEasing,
                    ),
                )
            } else {
                fadeIn(V5Motion.reducedFade())
            },
            exit = when {
                predictiveBackChannel.committed -> ExitTransition.None
                moves -> slideOutHorizontally(
                    targetOffsetX = { width -> width },
                    animationSpec = tween(
                        durationMillis = PredictiveBackMotion.EXIT_DURATION_MILLIS,
                        easing = FastOutSlowInEasing,
                    ),
                )
                else -> fadeOut(V5Motion.reducedFade())
            },
        ) {
            SettingsScreen(
                browserEngineKind = controller.browserEngineKind,
                isDnsOverHttpsSupported = controller.isDnsOverHttpsSupported,
                isHttpsOnlySupported = controller.isHttpsOnlySupported,
                destination = destination,
                appearanceSettings = controller.appearanceSettings,
                downloadSettings = controller.downloadSettings,
                externalDownloadManagers = controller.externalDownloadManagers,
                blockerSettings = controller.blockerSettings,
                webRtcProtectionMode = controller.webRtcProtectionMode,
                privacySignalSettings = controller.privacySignalSettings,
                isAutoDeAmpEnabled = controller.isAutoDeAmpEnabled,
                isPasskeysEnabled = controller.isPasskeysEnabled,
                isPasskeysSupported = controller.isPasskeysSupported,
                isProtectionCardVisible = controller.protectionReport.isCardVisible,
                privateTabsLock = controller.privateTabLockRow(),
                dnsOverHttpsSettings = controller.dnsOverHttpsSettings,
                httpsOnlyMode = controller.httpsOnlyMode,
                inactiveTabLifetime = controller.inactiveTabLifetime,
                archiveInactiveTabs = controller.inactiveTabArchive.enabled,
                snoozedTabCount = snoozedTabCount,
                residentTabLimit = controller.residentTabLimit,
                searchEngine = controller.searchEngine,
                pageTranslationProvider = controller.pageTranslationProvider,
                linkLongPressAction = controller.linkLongPressAction,
                searxngSettings = controller.searxngSettings,
                isAiModeToggleVisible = controller.isAiModeToggleVisible,
                searchSuggestionProvider = controller.searchSuggestionProvider,
                isHistorySuggestionsEnabled = controller.isHistorySuggestionsEnabled,
                isRecallEnabled = controller.isRecallEnabled,
                historyRecordingMode = controller.historyRecordingMode,
                automaticTabSortingEnabled = controller.automaticTabSortingEnabled,
                isClosedTabUndoEnabled = controller.isClosedTabUndoEnabled,
                profilesEnabled = controller.profilesEnabled,
                profiles = controller.profiles,
                activeProfileId = controller.activeProfileId,
                tabCount = controller.activeTabs.size,
                isExternalLinkPreviewEnabled = controller.isExternalLinkPreviewEnabled,
                externalAppLinkHandling = controller.externalAppLinkHandling,
                isFullImmersiveModeEnabled = controller.isFullImmersiveModeEnabled,
                isStartupAnimationEnabled = controller.isStartupAnimationEnabled,
                startupAddressFocusMode = controller.addressBar.startupFocusMode,
                isHttpPasswordAutofillEnabled = controller.isHttpPasswordAutofillEnabled,
                isHttpPasswordAutofillSupported = controller.isHttpPasswordAutofillSupported,
                // Gecko pages sit on the host's native margin (#123): the page-level fallback and
                // its tuning are System WebView's only.
                isSafeAreaFallbackSupported = !controller.usesGeckoEngine,
                isOpenHomeOnStartupEnabled = controller.isOpenHomeOnStartupEnabled,
                isScrollBarEnabled = controller.isScrollBarEnabled,
                isVideoAutoplayBlocked = controller.isVideoAutoplayBlocked,
                isVideoAutoplayBlockingSupported = controller.isVideoAutoplayBlockingSupported,
                inlineMediaPlayerMode = controller.inlineMediaPlayerMode,
                isInlineMediaPlayerSupported = controller.isInlineMediaPlayerSupported,
                developerSettings = controller.developerSettings,
                isDeveloperOptionsUnlocked = controller.isDeveloperOptionsUnlocked,
                isInputDiagnosticsEnabled = controller.isInputDiagnosticsEnabled,
                blockedCount = selectedTab.blockedCount,
                isDefaultBrowser = controller.isDefaultBrowser,
                isUserScriptSupported = controller.isUserScriptSupported,
                userScripts = controller.userScripts.map { script ->
                    UserscriptUiItem(
                        id = script.id,
                        name = script.name,
                        source = script.source,
                        enabled = script.enabled,
                        runAtLabel = when (script.runAt) {
                            UserScriptRunAt.DocumentStart -> runAtDocumentStartLabel
                            UserScriptRunAt.DocumentEnd -> runAtDocumentEndLabel
                        },
                        urlPatterns = script.matchPatterns + script.includePatterns,
                        declaredFrameScope = script.declaredFrameScope,
                        allowedFrameScope = script.allowedFrameScope,
                    )
                },
                toppingCatalogState = toppingCatalogState,
                onDestinationChanged = onDestinationChanged,
                onBrowserEngineKindChanged = controller::updateBrowserEngineKind,
                onAppearanceSettingsChanged = controller::updateAppearanceSettings,
                onDownloadSettingsChanged = controller::updateDownloadSettings,
                onBlockerSettingsChanged = controller::updateBlockerSettings,
                onWebRtcProtectionModeChanged = controller::updateWebRtcProtectionMode,
                onPrivacySignalSettingsChanged = controller::updatePrivacySignalSettings,
                onAutoDeAmpEnabledChanged = controller::updateAutoDeAmpEnabled,
                onPasskeysEnabledChanged = controller::updatePasskeysEnabled,
                onProtectionCardVisibleChanged = controller.protectionReport::updateCardVisible,
                onDnsOverHttpsSettingsChanged = controller::updateDnsOverHttpsSettings,
                onHttpsOnlyModeChanged = controller::updateHttpsOnlyMode,
                onInactiveTabLifetimeChanged = controller::updateInactiveTabLifetime,
                onArchiveInactiveTabsChanged = controller.inactiveTabArchive::updateEnabled,
                onOpenSnoozedTabs = onOpenSnoozedTabs,
                onResidentTabLimitChanged = controller::updateResidentTabLimit,
                onSearchEngineChanged = controller::updateSearchEngine,
                onPageTranslationProviderChanged = controller::updatePageTranslationProvider,
                onLinkLongPressActionChanged = controller::updateLinkLongPressAction,
                onSearxngSettingsChanged = controller::updateSearxngSettings,
                onAiModeToggleVisibleChanged = controller::updateAiModeToggleVisible,
                onSearchSuggestionProviderChanged = controller::updateSearchSuggestionProvider,
                onHistorySuggestionsEnabledChanged =
                    controller::updateHistorySuggestionsEnabled,
                onRecallEnabledChanged = controller::updateRecallEnabled,
                onHistoryRecordingModeChanged = controller::updateHistoryRecordingMode,
                onAutomaticTabSortingEnabledChanged =
                    controller::updateAutomaticTabSortingEnabled,
                onClosedTabUndoEnabledChanged = controller::updateClosedTabUndoEnabled,
                onProfilesEnabledChanged = controller::updateProfilesEnabled,
                onExternalLinkPreviewEnabledChanged =
                    controller::updateExternalLinkPreviewEnabled,
                onExternalAppLinkHandlingChanged = controller::updateExternalAppLinkHandling,
                onFullImmersiveModeEnabledChanged =
                    controller::updateFullImmersiveModeEnabled,
                onStartupAnimationEnabledChanged =
                    controller::updateStartupAnimationEnabled,
                onStartupAddressFocusModeChanged =
                    controller.addressBar::updateStartupFocusMode,
                onHttpPasswordAutofillEnabledChanged =
                    controller::updateHttpPasswordAutofillEnabled,
                onImportFavoriteBookmarks = onImportFavoriteBookmarks,
                onOpenHomeOnStartupEnabledChanged =
                    controller::updateOpenHomeOnStartupEnabled,
                onScrollBarEnabledChanged = controller::updateScrollBarEnabled,
                onVideoAutoplayBlockedChanged = controller::updateVideoAutoplayBlocked,
                onInlineMediaPlayerModeChanged = controller::updateInlineMediaPlayerMode,
                onDeveloperSettingsChanged = controller::updateDeveloperSettings,
                onInputDiagnosticsEnabledChanged = controller::updateInputDiagnosticsEnabled,
                onCopyDeveloperDiagnostics = controller::copyDeveloperDiagnostics,
                onShowGestureOnboarding = onShowGestureOnboarding,
                onShowReleaseNotes = onShowReleaseNotes,
                onUnlockDeveloperOptions = {
                    if (controller.unlockDeveloperOptions()) {
                        Toast.makeText(
                            context,
                            R.string.developer_options_unlocked,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
                onOpenDefaultBrowserSettings = controller::openDefaultBrowserSettings,
                onPrivacyXRay = onOpenPrivacyXRay,
                onPermissionRadar = onOpenPermissionRadar,
                onToggleUserScript = { id, enabled, onResult ->
                    controller.setUserScriptEnabled(id, enabled) { saved ->
                        onResult(
                            if (saved) null
                            else userScriptGenericError,
                        )
                    }
                },
                onSetUserScriptFrameScope = { id, scope, onResult ->
                    controller.setUserScriptFrameScope(id, scope) { saved ->
                        onResult(
                            if (saved) null
                            else userScriptGenericError,
                        )
                    }
                },
                onSaveUserScript = { id, source, onResult ->
                    controller.saveUserScript(id, source) { outcome ->
                        onResult(
                            when (outcome) {
                                UserScriptSaveOutcome.Saved -> null
                                UserScriptSaveOutcome.LimitReached -> userScriptLimitError
                                UserScriptSaveOutcome.Missing,
                                UserScriptSaveOutcome.PersistenceFailed,
                                is UserScriptSaveOutcome.Rejected,
                                is UserScriptSaveOutcome.DependencyFailed,
                                -> userScriptGenericError
                            },
                        )
                    }
                },
                onDeleteUserScript = { id, onResult ->
                    controller.deleteUserScript(id) { deleted ->
                        onResult(
                            if (deleted) null
                            else userScriptGenericError,
                        )
                    }
                },
                onImportUserScript = onImportUserScript,
                onToggleTopping = { id, enabled ->
                    controller.setToppingEnabled(id, enabled) { saved ->
                        if (!saved) {
                            Toast.makeText(
                                context,
                                R.string.topping_catalog_action_error,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                onUpdateTopping = { id ->
                    controller.updateTopping(id) { saved ->
                        if (!saved) {
                            Toast.makeText(
                                context,
                                R.string.topping_catalog_action_error,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                onRefreshToppingCatalog = controller::refreshToppingCatalog,
                onFilterStudio = onOpenFilterStudio,
                onExportAppData = onExportAppData,
                onImportAppData = onImportAppData,
                onClearData = onClearData,
                onOpenLegalUrl = onOpenLegalUrl,
                onDismiss = onDismiss,
                onOpenFirefoxExtensions = onOpenFirefoxExtensions,
                // Translation on the phone (V23): GeckoView only; the home adds it under ui.v5.
                translationSettings = if (controller.browserEngineCapabilities.onDeviceTranslation) {
                    { onBack -> BrowserTranslationSettingsV5(controller, onBack) }
                } else {
                    null
                },
                // The local transfer (V26) does not depend on the engine: both builds have it.
                // Another device's tab opens as an ordinary tab, never a private one (V27 security review).
                syncSettings = { onBack ->
                    BrowserSyncSettingsV5(controller, onBack, onOpenTabOverview, onOpenFavorites) { url ->
                        controller.createTab(initialUrl = url, isIncognito = false)
                        onDismiss()
                    }
                },
                homeProfileCard = {
                    BrowserSettingsProfileCardV5(controller) {
                        onDestinationChanged(SettingsDestination.Sync)
                    }
                },
                modifier = Modifier.predictiveBackSurface(predictiveBackChannel),
            )
        }
    }

}
