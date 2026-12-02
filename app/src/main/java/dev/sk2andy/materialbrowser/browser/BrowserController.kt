package dev.sk2andy.materialbrowser.browser

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Choreographer
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.core.view.doOnPreDraw
import dev.sk2andy.materialbrowser.BuildConfig
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.blocking.BlockerSettings
import dev.sk2andy.materialbrowser.blocking.BundledSitePrivacyDefaults
import dev.sk2andy.materialbrowser.blocking.CandyDecisionAction
import dev.sk2andy.materialbrowser.blocking.FilterRuleBook
import dev.sk2andy.materialbrowser.blocking.CandyHostCanonicalizer
import dev.sk2andy.materialbrowser.blocking.CandyMatcherSnapshot
import dev.sk2andy.materialbrowser.blocking.CandyMatcherSnapshots
import dev.sk2andy.materialbrowser.blocking.CandyPublicSuffixRules
import dev.sk2andy.materialbrowser.blocking.CandyRule
import dev.sk2andy.materialbrowser.blocking.CandyRuleAction
import dev.sk2andy.materialbrowser.blocking.CandyRuleDecision
import dev.sk2andy.materialbrowser.blocking.CandyRuleImport
import dev.sk2andy.materialbrowser.blocking.CandyRuleKind
import dev.sk2andy.materialbrowser.blocking.CandyRuleOrigin
import dev.sk2andy.materialbrowser.blocking.CandyRulePreview
import dev.sk2andy.materialbrowser.blocking.PrivacyRequestSanitizer
import dev.sk2andy.materialbrowser.blocking.PrivacyPolicyRules
import dev.sk2andy.materialbrowser.blocking.PrivacyRuleDecisionAction
import dev.sk2andy.materialbrowser.blocking.PrivacyRuleDecisionSummary
import dev.sk2andy.materialbrowser.blocking.PrivacyRetention
import dev.sk2andy.materialbrowser.blocking.PrivacyXRayRepository
import dev.sk2andy.materialbrowser.blocking.PrivacyXRaySnapshot
import dev.sk2andy.materialbrowser.blocking.SiteExceptionRules
import dev.sk2andy.materialbrowser.blocking.SitePrivacyOverrides
import dev.sk2andy.materialbrowser.browser.protection.BrowserSiteProtection
import dev.sk2andy.materialbrowser.browser.protection.SiteProtectionCounts
import dev.sk2andy.materialbrowser.browser.protection.SiteProtectionPolicy
import dev.sk2andy.materialbrowser.browser.protection.SiteProtectionRules
import dev.sk2andy.materialbrowser.browser.protection.TemporarySitePrivacyOverrides
import dev.sk2andy.materialbrowser.browser.sync.webdav.VolaRemoteSync
import dev.sk2andy.materialbrowser.blocking.SitePrivacyOverrideRules
import dev.sk2andy.materialbrowser.blocking.SiteProtectionState
import dev.sk2andy.materialbrowser.capsule.CapsuleDeletionRules
import dev.sk2andy.materialbrowser.capsule.CapsuleFullCandyTransition
import dev.sk2andy.materialbrowser.capsule.CapsuleFullCandyTransitionRules
import dev.sk2andy.materialbrowser.capsule.CapsuleIconRenderer
import dev.sk2andy.materialbrowser.capsule.CapsuleIntentRules
import dev.sk2andy.materialbrowser.capsule.CapsuleLaunchResolution
import dev.sk2andy.materialbrowser.capsule.CapsuleNavigationDecision
import dev.sk2andy.materialbrowser.capsule.CapsuleNavigationRules
import dev.sk2andy.materialbrowser.capsule.CapsuleShortcutPublisher
import dev.sk2andy.materialbrowser.capsule.SiteCapsule
import dev.sk2andy.materialbrowser.capsule.SiteCapsuleDraft
import dev.sk2andy.materialbrowser.browser.actions.BrowserDownloadManager
import dev.sk2andy.materialbrowser.browser.actions.DownloadActionResult
import dev.sk2andy.materialbrowser.browser.actions.ExternalDownloadManager
import dev.sk2andy.materialbrowser.browser.actions.ExternalDownloadManagerApp
import dev.sk2andy.materialbrowser.browser.actions.PendingDownloadChoice
import dev.sk2andy.materialbrowser.browser.downloads.DownloadRouter
import dev.sk2andy.materialbrowser.browser.downloads.DownloadSafetyGate
import dev.sk2andy.materialbrowser.browser.actions.WebContentActionState
import dev.sk2andy.materialbrowser.browser.actions.WebContentTarget
import dev.sk2andy.materialbrowser.browser.cast.CastMediaCandidate
import dev.sk2andy.materialbrowser.browser.cast.CastMediaIdentity
import dev.sk2andy.materialbrowser.browser.cast.CastMediaRules
import dev.sk2andy.materialbrowser.browser.commands.AddressSuggestionComposer
import dev.sk2andy.materialbrowser.browser.commands.AddressSuggestionItem
import dev.sk2andy.materialbrowser.browser.commands.AndroidCommandCatalog
import dev.sk2andy.materialbrowser.browser.commands.BrowserCommandRegistry
import dev.sk2andy.materialbrowser.browser.commands.CommandContext
import dev.sk2andy.materialbrowser.browser.commands.CommandCookieScope
import dev.sk2andy.materialbrowser.browser.commands.CommandMatcher
import dev.sk2andy.materialbrowser.browser.credentials.HttpAuthPrompt
import dev.sk2andy.materialbrowser.browser.credentials.HttpAuthPromptRules
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineFactory
import dev.sk2andy.materialbrowser.browser.engine.BrowserEngineContentKind
import dev.sk2andy.materialbrowser.browser.engine.BrowserWebContentColorScheme
import dev.sk2andy.materialbrowser.browser.engine.AndroidBrowserEngineSessionPort
import dev.sk2andy.materialbrowser.browser.engine.BrowserEnginePreparedSession
import dev.sk2andy.materialbrowser.browser.engine.GeckoProfileStorageRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowsingData
import dev.sk2andy.materialbrowser.browser.engine.GeckoBrowsingDataReloadRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoCandyTrailHistoryEvent
import dev.sk2andy.materialbrowser.browser.engine.GeckoContextDownloadRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadFailure
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadMetadataDecision
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferMetadata
import dev.sk2andy.materialbrowser.browser.engine.GeckoDownloadTransferStart
import dev.sk2andy.materialbrowser.browser.engine.GeckoExternalDownloadResponse
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionActionKey
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionActionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionChromeHost
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionChromeRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionCreateTabRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionOptionsTarget
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionPopupIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionSessionIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoExtensionUpdateTabRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaCommand
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoIdentity
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHaptic
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHapticPhase
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHapticListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoGestureHapticRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoOpenRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoInlineVideoOpenRequestListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoFullscreenStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoFileUploadStager
import dev.sk2andy.materialbrowser.browser.engine.GeckoMainFrameNavigationRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoNewSessionRequest
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionState
import dev.sk2andy.materialbrowser.browser.engine.GeckoMediaSessionStateListener
import dev.sk2andy.materialbrowser.browser.engine.GeckoNavigationRequestDecision
import dev.sk2andy.materialbrowser.browser.safety.BackToSafety
import dev.sk2andy.materialbrowser.browser.safety.DangerousSiteGuard
import dev.sk2andy.materialbrowser.browser.safety.ota.SignedListOtaScheduler
import dev.sk2andy.materialbrowser.browser.engine.GeckoPictureInPictureRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEvent
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyEventSink
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicy
import dev.sk2andy.materialbrowser.browser.engine.GeckoPrivacyPolicyRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoSessionStateSnapshotRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingHostState
import dev.sk2andy.materialbrowser.browser.engine.GeckoToppingInteractionDelegate
import dev.sk2andy.materialbrowser.browser.engine.GeckoViewInsetHost
import dev.sk2andy.materialbrowser.browser.engine.GeckoViewInsetRules
import dev.sk2andy.materialbrowser.browser.engine.GeckoViewInsets
import dev.sk2andy.materialbrowser.browser.systemwebview.SystemWebViewBrowserEngineFactory
import dev.sk2andy.materialbrowser.browser.integration.AssistantSummaryLauncher
import dev.sk2andy.materialbrowser.browser.integration.AssistantSummaryRequest
import dev.sk2andy.materialbrowser.browser.integration.AssistantSummaryResult
import dev.sk2andy.materialbrowser.browser.integration.BrowserUriPolicy
import dev.sk2andy.materialbrowser.browser.integration.DefaultBrowserRole
import dev.sk2andy.materialbrowser.browser.integration.ExternalAppLauncher
import dev.sk2andy.materialbrowser.browser.integration.ExternalAppHandoffRules
import dev.sk2andy.materialbrowser.browser.integration.ExternalLaunchResult
import dev.sk2andy.materialbrowser.browser.integration.ExternalNavigationGrant
import dev.sk2andy.materialbrowser.browser.integration.ExternalNavigationGrantRules
import dev.sk2andy.materialbrowser.browser.integration.ExternalNavigationPolicy
import dev.sk2andy.materialbrowser.browser.integration.ExternalNavigationRollbackRules
import dev.sk2andy.materialbrowser.browser.integration.ExternalPreviewDownloadGrantRules
import dev.sk2andy.materialbrowser.browser.integration.PageShareLauncher
import dev.sk2andy.materialbrowser.browser.coordinators.DownloadsPermissionsCoordinator
import dev.sk2andy.materialbrowser.browser.coordinators.ExtensionHostCoordinator
import dev.sk2andy.materialbrowser.browser.coordinators.InlineMediaPlayerLabels
import dev.sk2andy.materialbrowser.browser.coordinators.MediaPipCastCoordinator
import dev.sk2andy.materialbrowser.browser.coordinators.PrivacyProtectionCoordinator
import dev.sk2andy.materialbrowser.browser.coordinators.ProtectionRequestContext
import dev.sk2andy.materialbrowser.browser.coordinators.SplitViewSessionCoordinator
import dev.sk2andy.materialbrowser.browser.integration.markedSensitive
import dev.sk2andy.materialbrowser.browser.integration.PageShareRequest
import dev.sk2andy.materialbrowser.browser.integration.PageShareResult
import dev.sk2andy.materialbrowser.browser.integration.PreparedWebAppLaunch
import dev.sk2andy.materialbrowser.browser.permissions.PermissionPrompt
import dev.sk2andy.materialbrowser.browser.permissions.PermissionPromptChoice
import dev.sk2andy.materialbrowser.browser.permissions.PermissionRadarRepository
import dev.sk2andy.materialbrowser.browser.permissions.PermissionRadarSnapshot
import dev.sk2andy.materialbrowser.browser.permissions.PermissionRequestRules
import dev.sk2andy.materialbrowser.browser.permissions.PermissionSiteKey
import dev.sk2andy.materialbrowser.browser.permissions.SitePermission
import dev.sk2andy.materialbrowser.browser.permissions.SitePermissionAccess
import dev.sk2andy.materialbrowser.browser.permissions.SitePermissionDecision
import dev.sk2andy.materialbrowser.browser.suggestions.SearchSuggestionProvider
import dev.sk2andy.materialbrowser.browser.translation.androidOnDeviceTranslationController
import dev.sk2andy.materialbrowser.browser.userscript.ToppingCatalogInstaller
import dev.sk2andy.materialbrowser.browser.userscript.UserScript
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptDependencyResolution
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParseResult
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptGrant
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptMenuCommand
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptOpenTabRequest
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptParser
import dev.sk2andy.materialbrowser.browser.userscript.UserScriptRules
import dev.sk2andy.materialbrowser.shared.topping.ToppingFrameScope
import dev.sk2andy.materialbrowser.shared.transfer.LocalTransferTab
import dev.sk2andy.materialbrowser.data.BrowserChromeScrollDispatchMode
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequest
import dev.sk2andy.materialbrowser.data.BrowserDownloadRequestFactory
import dev.sk2andy.materialbrowser.data.BrowserDownloadSettings
import dev.sk2andy.materialbrowser.data.DeveloperSettings
import dev.sk2andy.materialbrowser.data.AppearanceSettings
import dev.sk2andy.materialbrowser.data.BrowserAppearanceMode
import dev.sk2andy.materialbrowser.data.BrowserSessionStore
import dev.sk2andy.materialbrowser.data.AppDataTransferLock
import dev.sk2andy.materialbrowser.data.BrowsingLibraryRules
import dev.sk2andy.materialbrowser.data.BrowsingHistoryRepository
import dev.sk2andy.materialbrowser.data.CandyTrailRepository
import dev.sk2andy.materialbrowser.data.CandyRuleRepository
import dev.sk2andy.materialbrowser.data.FavoriteBookmarkMergeResult
import dev.sk2andy.materialbrowser.data.FavoriteEntry
import dev.sk2andy.materialbrowser.data.FavoriteLibrary
import dev.sk2andy.materialbrowser.data.FavoriteFaviconRepository
import dev.sk2andy.materialbrowser.data.FavoriteFolderIconStore
import dev.sk2andy.materialbrowser.data.FavoriteMutation
import dev.sk2andy.materialbrowser.data.FaviconRepository
import dev.sk2andy.materialbrowser.data.HistoryClearRequest
import dev.sk2andy.materialbrowser.data.HistoryEntry
import dev.sk2andy.materialbrowser.data.HistoryRecordingMode
import dev.sk2andy.materialbrowser.data.InactiveTabLifetime
import dev.sk2andy.materialbrowser.data.DownloadRuntimeRegistry
import dev.sk2andy.materialbrowser.data.PermissionRadarStore
import dev.sk2andy.materialbrowser.data.PendingCandyTrailRedaction
import dev.sk2andy.materialbrowser.data.ProfileWallpaperStore
import dev.sk2andy.materialbrowser.data.RecallRepository
import dev.sk2andy.materialbrowser.data.SiteCapsuleIconStore
import dev.sk2andy.materialbrowser.data.SiteCapsuleStore
import dev.sk2andy.materialbrowser.data.SnoozeRestoreCoordinator
import dev.sk2andy.materialbrowser.data.SnoozeRestoreRules
import dev.sk2andy.materialbrowser.data.SnoozeRules
import dev.sk2andy.materialbrowser.data.SnoozeMutationRules
import dev.sk2andy.materialbrowser.data.SnoozeRuntimeRegistry
import dev.sk2andy.materialbrowser.data.SnoozeScheduler
import dev.sk2andy.materialbrowser.data.SnoozeUndoRules
import dev.sk2andy.materialbrowser.data.SnoozeUndoToken
import dev.sk2andy.materialbrowser.data.SnoozeWakeNotifier
import dev.sk2andy.materialbrowser.data.SnoozedTab
import dev.sk2andy.materialbrowser.data.SnoozedTabStore
import dev.sk2andy.materialbrowser.data.TabAutoSortingRules
import dev.sk2andy.materialbrowser.data.ClosedTabUndoRules
import dev.sk2andy.materialbrowser.data.ClosedTabUndoToken
import dev.sk2andy.materialbrowser.data.TabDeletionRules
import dev.sk2andy.materialbrowser.data.TabDuplicateRules
import dev.sk2andy.materialbrowser.data.TabPinningRules
import dev.sk2andy.materialbrowser.data.TabStackRules
import dev.sk2andy.materialbrowser.data.TabWebViewStateRepository
import dev.sk2andy.materialbrowser.data.TabPreviewRepository
import dev.sk2andy.materialbrowser.data.TabPreviewCaptureRules
import dev.sk2andy.materialbrowser.data.TabRetentionRules
import dev.sk2andy.materialbrowser.data.TabOverviewMode
import dev.sk2andy.materialbrowser.data.GeckoSessionStateRepository
import dev.sk2andy.materialbrowser.data.ToppingCatalogRefreshResult
import dev.sk2andy.materialbrowser.data.ToppingCatalogRepository
import dev.sk2andy.materialbrowser.data.InactiveTabArchiveRules
import dev.sk2andy.materialbrowser.data.UserScriptRepository
import dev.sk2andy.materialbrowser.data.UserScriptValueStore
import dev.sk2andy.materialbrowser.data.sync.AndroidSyncCacheStore
import dev.sk2andy.materialbrowser.data.sync.AndroidSyncSettingsStore
import dev.sk2andy.materialbrowser.data.sync.AndroidSyncVaultStore
import dev.sk2andy.materialbrowser.data.sync.CandySyncRepository
import dev.sk2andy.materialbrowser.reader.ListenSession
import dev.sk2andy.materialbrowser.reader.ReaderDocument
import dev.sk2andy.materialbrowser.reader.ReaderExtractionFailure
import dev.sk2andy.materialbrowser.reader.ReaderExtractionParser
import dev.sk2andy.materialbrowser.reader.ReaderExtractionResult
import dev.sk2andy.materialbrowser.reader.ReaderLibraryRepository
import dev.sk2andy.materialbrowser.reader.ReaderPageCapture
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommand
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommandType
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineCommands
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineEvent
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineEventType
import dev.sk2andy.materialbrowser.shared.browser.BrowserMenuEntry
import dev.sk2andy.materialbrowser.shared.browser.BrowserMenuLayout
import dev.sk2andy.materialbrowser.shared.browser.BrowserMenuLayoutRules
import dev.sk2andy.materialbrowser.shared.browser.BrowserMenuLocation
import dev.sk2andy.materialbrowser.recall.RecallAccess
import dev.sk2andy.materialbrowser.recall.RecallMatch
import dev.sk2andy.materialbrowser.recall.RecallPageCapture
import dev.sk2andy.materialbrowser.recall.RecallRules
import dev.sk2andy.materialbrowser.sync.SyncConnectionSettings
import dev.sk2andy.materialbrowser.sync.SyncDeviceIconCatalog
import dev.sk2andy.materialbrowser.sync.SyncEnrollmentOutcome
import dev.sk2andy.materialbrowser.sync.SyncPendingMutation
import dev.sk2andy.materialbrowser.sync.SyncProfile
import dev.sk2andy.materialbrowser.sync.SyncRepositoryState
import dev.sk2andy.materialbrowser.sync.SyncTab
import java.io.InputStream
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.cancel
import dev.sk2andy.materialbrowser.browser.engine.engineFlavor

class BrowserController(
    private val activity: Activity,
    private val requestRuntimePermissions: (Set<String>) -> Unit = { permissions ->
        activity.requestPermissions(permissions.toTypedArray(), WEB_PERMISSION_REQUEST_CODE)
    },
    private val launchFileChooser: (Intent) -> Unit = { intent ->
        @Suppress("DEPRECATION")
        activity.startActivityForResult(intent, FILE_CHOOSER_REQUEST_CODE)
    },
    private val requestSnoozeNotificationPermission: () -> Unit = {},
    private val requestDownloadNotificationPermission: () -> Unit = {},
    private val onFullImmersiveModeChanged: (Boolean) -> Unit = {},
    private val onWebContentFullscreenChanged: (Boolean) -> Unit = {},
    private val onMediaStateChanged: () -> Unit = {},
    private val onInlineVideoGestureHaptic: (BrowserGestureHapticFeedback) -> Unit = {},
    private val onBrowserEngineChangeRequested: (AndroidBrowserEngineKind) -> Unit = {},
    private val profileProtectionSupported: () -> Boolean = { false },
    private val authenticateProfile: (
        ProfileAuthenticationPurpose,
        (Boolean) -> Unit,
    ) -> Unit = { _, onResult -> onResult(false) },
    private val externalApps: ExternalAppLauncher = ExternalAppLauncher(activity),
    private val startupBackgroundExecutor: Executor =
        BrowserDispatchers.asExecutor(BrowserDispatchers.singleLane()),
) {
    private val controllerScope = BrowserDispatchers.newControllerScope()
    private val closeAllPrivateTabsCallback: () -> Int = ::closeAllPrivateTabs

    val browserEngineKind: AndroidBrowserEngineKind =
        BrowserSessionStore(activity.applicationContext).loadAndroidBrowserEngineKind()

    internal val browserEngineCapabilities = AndroidBrowserEngineRules.capabilities(
        kind = browserEngineKind,
        systemWebViewToppingsSupported = browserEngineKind != AndroidBrowserEngineKind.SystemWebView ||
            SystemWebViewBrowserEngineFactory.isToppingsSupported(),
    )

    val usesGeckoEngine: Boolean
        get() = browserEngineCapabilities.firefoxExtensions

    val isDnsOverHttpsSupported: Boolean
        get() = browserEngineCapabilities.dnsOverHttps

    val isHttpsOnlySupported: Boolean
        get() = browserEngineCapabilities.httpsOnly

    val isSiteDataDeletionSupported: Boolean
        get() = browserEngineCapabilities.siteDataDeletion

    val supportsPageContentActions: Boolean
        get() = true

    private val isDomainMuteSupported: Boolean
        get() = true

    val tabs = mutableStateListOf<BrowserTab>()
    val tabStackController = TabStacksController(
        allTabs = { tabs },
        activeTabs = { activeTabs },
        persist = { persist() },
    )
    val tabStacks: SnapshotStateList<TabStack>
        get() = tabStackController.stacks
    val tabOrder = TabOrderController(
        tabs = tabs,
        activeTabs = { activeTabs },
        activeProfileId = { activeProfileId },
        automaticSorting = { automaticTabSortingEnabled },
        isEphemeral = { tabId -> isSessionEphemeralTab(tabId) },
        onPinnedChanged = { tabId, pinned -> syncOutbox.enqueuePinned(tabId, pinned) },
        onOrderChanged = { profileId -> syncOutbox.enqueueOrder(profileId) },
        persist = { persist() },
    )
    val profiles = mutableStateListOf<BrowserProfile>()
    val previews = mutableStateMapOf<String, Bitmap>()
    val favicons = mutableStateMapOf<String, Bitmap>()
    val history = mutableStateListOf<HistoryEntry>()
    // Each local profile keeps its own favorites (v5 V11); a synced one shows those persist() keeps.
    private val profileFavorites by lazy {
        ProfileFavorites(
            storage = ProfileFavoritesStore(store),
            ownerOf = { id -> id.takeIf { localProfiles.any { it.id == id } } ?: localProfiles.firstOrNull()?.id ?: id },
            runInBackground = { task -> if (!destroyed) favoriteMutationExecutor.executeIfRunning { task() } },
            post = { task -> mainHandler.post { task() } },
            isDestroyed = { destroyed },
            pruneIcons = { urls, folderIds ->
                favoriteFaviconRepository.prune(urls)
                favoriteFolderIconStore.prune(folderIds) // already on favoriteMutationExecutor
            },
        )
    }
    val favorites: List<FavoriteEntry> get() = profileFavorites.favorites
    val favoriteLibrary: FavoriteLibrary get() = profileFavorites.library
    val privacySnapshots = mutableStateMapOf<String, PrivacyXRaySnapshot>()
    val filterRules = mutableStateListOf<CandyRule>()
    val candyTrails = mutableStateMapOf<String, CandyTrail>()
    val snoozedTabs = mutableStateListOf<SnoozedTab>()
    val siteCapsules = mutableStateListOf<SiteCapsule>()
    internal val userScripts = mutableStateListOf<UserScript>()
    internal val toppingCatalogResult: ToppingCatalogRefreshResult?
        get() = extensionCoordinator.toppingCatalogResult
    internal val isToppingCatalogLoading: Boolean
        get() = extensionCoordinator.isToppingCatalogLoading
    internal val busyToppingIds: List<String>
        get() = extensionCoordinator.busyToppingIds
    val contentActions = WebContentActionState()
    internal val firefoxExtensionActions: SnapshotStateList<GeckoExtensionActionState>
        get() = extensionCoordinator.firefoxExtensionActions
    internal val selectedFirefoxExtensionOptionsTitle: String?
        get() = extensionCoordinator.selectedFirefoxExtensionOptionsTitle
    internal val firefoxExtensionPopupView: View?
        get() = extensionCoordinator.firefoxExtensionPopupView
    internal val firefoxExtensionPopupIdentity: GeckoExtensionPopupIdentity?
        get() = extensionCoordinator.firefoxExtensionPopupIdentity
    val externalDownloadManagers: List<ExternalDownloadManagerApp>
        get() = downloadsCoordinator.externalDownloadManagers
    val activeProfileWallpaperBitmap: Bitmap?
        get() = profileWallpapers.newTab
    val activeProfileTabSwitcherWallpaperBitmap: Bitmap?
        get() = profileWallpapers.tabSwitcher

    private var selectedTabIdState by mutableStateOf("")
    var selectedTabId: String
        get() = selectedTabIdState
        private set(value) {
            if (selectedTabIdState == value) return
            if (findInPageState?.tabId != value) closeFindInPage()
            selectedTabIdState = value
            mediaCoordinator.clearPresentationIfPrivateTabDeselected(value)
        }
    var activeProfileId: String
        get() = activeProfileIdState
        private set(value) {
            activeProfileIdState = value
            profileFavorites.select(value)
        }
    private var activeProfileIdState by mutableStateOf(DEFAULT_PROFILE_ID)
    var profilesEnabled by mutableStateOf(true)
        private set
    private val profileLock = ProfileLock(
        supported = profileProtectionSupported,
        askBiometric = authenticateProfile,
        host = object : ProfileLock.Host {
            override val profiles: List<BrowserProfile> get() = this@BrowserController.profiles
            override val tabs: List<BrowserTab> get() = this@BrowserController.tabs
            override val activeProfileId: String get() = this@BrowserController.activeProfileId
            override val isDestroyed: Boolean get() = destroyed
            override fun suspendTabs(tabIds: Set<String>, hidesSelectedTab: Boolean) =
                suspendLockedTabs(tabIds, hidesSelectedTab)
            override fun resumeSelectedTab() = resumeUnlockedSelectedTab()
            override fun refreshEngineViews() {
                engineViewRevision++
            }
        },
    )
    val isProfileProtectionSupported: Boolean
        get() = profileLock.isSupported
    val lockedProfileIds: Set<String>
        get() = profileLock.lockedIds
    val isActiveProfileLocked: Boolean
        get() = activeProfileId in lockedProfileIds

    /** The selected page is hidden behind a lock: its workspace's or the private tabs'. */
    val isSelectedContentLocked: Boolean
        get() = isActiveProfileLocked || privateTabsLock.hides(selectedTab)
    val hasProtectedProfiles: Boolean
        get() = localBrowserProfiles.any { it.protection != null }
    val canLeaveLockedProfile: Boolean
        get() = isActiveProfileLocked && profiles.any { profile ->
            profile.id != activeProfileId && profile.id !in lockedProfileIds
        }
    var blockerSettings by mutableStateOf(BlockerSettings())
        private set
    var inactiveTabLifetime by mutableStateOf(InactiveTabLifetime.Never)
        private set
    var residentTabLimit by mutableIntStateOf(BrowserSessionResidencyRules.DEFAULT_LIMIT)
        private set
    private val memoryPressure = BrowserMemoryPressure(
        context = activity.applicationContext,
        limit = { residentTabLimit },
        trim = ::trimResidentSessions,
        trimVisualCaches = ::trimVisualCachesOnMemoryPressure,
        postDelayed = { task, delayMillis -> mainHandler.postDelayed(task, delayMillis) },
        removeCallbacks = { task -> mainHandler.removeCallbacks(task) },
    )
    var searchEngine by mutableStateOf(SearchEngine.Google)
        private set
    var pageTranslationProvider by mutableStateOf(PageTranslationProvider.Google)
        private set
    var linkLongPressAction by mutableStateOf(LinkLongPressAction.LinkPeek)
        private set
    var searxngSettings by mutableStateOf(SearxngSettings())
        private set
    var isAiModeToggleVisible by mutableStateOf(false)
        private set
    val isRecallEnabled: Boolean
        get() = recall.isEnabled
    internal var historyRecordingMode by mutableStateOf(HistoryRecordingMode.Enabled)
        private set
    var searchSuggestionProvider by mutableStateOf(defaultSearchSuggestionProvider())
        private set
    var isHistorySuggestionsEnabled by mutableStateOf(true)
        private set
    var dismissResistancePercent by mutableIntStateOf(40)
        private set
    var tabOverviewMode by mutableStateOf(TabOverviewMode.Grid)
        private set
    var tabStackFolderMode by mutableStateOf(TabOverviewMode.Grid)
        private set
    var tabListStartsAtBottom by mutableStateOf(false)
        private set
    var automaticTabSortingEnabled by mutableStateOf(false)
        private set
    var isClosedTabUndoEnabled by mutableStateOf(false)
        private set
    private val closedTabUndo = ClosedTabUndo<Bitmap>(
        postDelayed = { task, delayMillis -> mainHandler.postDelayed(task, delayMillis) },
        removeCallbacks = { task -> mainHandler.removeCallbacks(task) },
        onExpired = { dismissClosedTabUndo() },
    )
    internal val closedTabUndoOffer: ClosedTabUndoToken?
        get() = closedTabUndo.offer
    var isExternalLinkPreviewEnabled by mutableStateOf(false)
        private set
    var externalAppLinkHandling by mutableStateOf(ExternalAppLinkHandling.Default)
        private set
    var externalAppPrompt by mutableStateOf<ExternalAppPrompt?>(null)
        private set
    var browserMenuLayout by mutableStateOf(BrowserMenuLayout.Default)
        private set
    var linkPeekActionLayout by mutableStateOf(LinkPeekActionLayout.Default)
        private set
    internal val findInPageState: FindInPageState?
        get() = findInPage.state
    var isFullImmersiveModeEnabled by mutableStateOf(false)
        private set
    var isStartupAnimationEnabled by mutableStateOf(true)
        private set
    var isHttpPasswordAutofillEnabled by mutableStateOf(false)
        private set
    var isOpenHomeOnStartupEnabled by mutableStateOf(false)
        private set
    var isScrollBarEnabled by mutableStateOf(false)
        private set
    internal var scrollBarRefreshNonce by mutableIntStateOf(0)
        private set
    var isVideoAutoplayBlocked by mutableStateOf(false)
        private set
    var inlineMediaPlayerMode by mutableStateOf(InlineMediaPlayerMode.Default)
        private set
    val isInlineMediaPlayerEnabled: Boolean
        get() = InlineMediaPlayerModeRules.supportsInlinePresentation(inlineMediaPlayerMode)
    var webRtcProtectionMode by mutableStateOf(WebRtcProtectionMode.Default)
        private set
    var privacySignalSettings by mutableStateOf(PrivacySignalSettings.Default)
        private set
    var isAutoDeAmpEnabled by mutableStateOf(true)
        private set
    var dnsOverHttpsSettings by mutableStateOf(DnsOverHttpsRules.Default)
        private set
    var httpsOnlyMode by mutableStateOf(HttpsOnlyMode.Default)
        private set
    var externalLinkPreviewState by mutableStateOf<ExternalLinkPreviewState?>(null)
        private set
    var appearanceSettings by mutableStateOf(AppearanceSettings())
        private set
    var downloadSettings by mutableStateOf(BrowserDownloadSettings())
        private set
    var developerSettings by mutableStateOf(DeveloperSettings())
        private set
    private val browserChromeScrollDispatchModeSelection = AtomicReference(
        BrowserChromeScrollDispatchModeSelection(
            mode = BrowserChromeScrollDispatchMode.Default,
        ),
    )
    var isDeveloperOptionsUnlocked by mutableStateOf(false)
        private set
    var isInputDiagnosticsEnabled by mutableStateOf(
        BrowserInputDiagnostics.isSessionEnabled,
    )
        private set
    val pendingDownloadChoice: PendingDownloadChoice?
        get() = downloadsCoordinator.pendingDownloadChoice
    val downloadSafety: DownloadSafetyGate
        get() = downloadsCoordinator.downloadSafety
    var isDefaultBrowser by mutableStateOf(false)
        private set
    var isOnline by mutableStateOf(true)
        private set
    private val connectivityMonitor = BrowserConnectivityMonitor(
        context = activity.applicationContext,
        onOnlineChanged = { isOnline = it },
    )
    var activeCapsuleId by mutableStateOf<String?>(null)
        private set
    var engineViewRevision by mutableIntStateOf(0)
        private set
    val permissionPrompt: PermissionPrompt?
        get() = downloadsCoordinator.permissionPrompt
    val httpAuthPrompt: HttpAuthPrompt?
        get() = downloadsCoordinator.httpAuthPrompt
    val webPrompt: BrowserWebPrompt?
        get() = downloadsCoordinator.webPrompt
    internal val fullscreenVideoState: FullscreenVideoState?
        get() = mediaCoordinator.fullscreenVideoState
    internal val castMediaCandidate: CastMediaCandidate?
        get() = mediaCoordinator.castMediaCandidate
    val isProfileIsolationSupported: Boolean
        get() = isProfileIsolationSupportedState
    private var isProfileIsolationSupportedState by mutableStateOf(true)

    val canOpenLinkInPrivate: Boolean
        get() = isProfileIsolationSupported && !isSyncedProfile(activeProfileId)
    val isVideoAutoplayBlockingSupported: Boolean
        get() = isVideoAutoplayBlockingSupportedState
    private var isVideoAutoplayBlockingSupportedState by mutableStateOf(true)

    val isInlineMediaPlayerSupported: Boolean
        get() = usesGeckoEngine

    val isHttpPasswordAutofillSupported: Boolean
        get() = browserEngineCapabilities.insecureHttpPasswordManagerSelection

    val isUserScriptSupported: Boolean
        get() = isUserScriptSupportedState
    private var isUserScriptSupportedState by mutableStateOf(false)

    val activeSiteCapsule: SiteCapsule?
        get() = activeCapsuleId?.let { id -> siteCapsules.firstOrNull { it.id == id } }
    val isCapsulePinningSupported: Boolean
        get() = capsuleLibrary.isPinningSupported
    val canCreateSiteCapsule: Boolean
        get() = capsuleLibrary.canCreate
    val selectedFavicon: Bitmap?
        get() = favicons[selectedTabId]
    private val browserChromeScrollStates = mutableMapOf<String, BrowserChromeScrollState>()

    val isBottomBarCompact: Boolean
        get() = addressBar.isCollapsed(selectedTabId)

    internal val selectedWebContentTopBarState: WebContentTopBarState?
        get() = webContentTopBarStates[selectedTabId]

    internal val selectedWebContentStatusBarBackdrop get() = pageSignals.statusBarBackdrop(selectedTabId)

    /** The selected page's theme-color (ARGB) for the v5 bar, or null when it declares none. */
    internal val selectedSiteThemeColor: Int? get() = pageSignals.themeColor(selectedTabId)

    /** Whether the selected page reads as an article (Gecko only); puts «Read» in the v5 capsule. */
    internal val selectedReaderAvailable: Boolean get() = pageSignals.readerAvailable(selectedTabId)

    internal val canMinimizeFullscreenVideo: Boolean
        get() = mediaCoordinator.canMinimizeFullscreenVideo

    internal val isInlineMediaPlayerPresented: Boolean
        get() = mediaCoordinator.isInlineMediaPlayerPresented

    internal val isSelectedWebContentFullscreen: Boolean
        get() = mediaCoordinator.isSelectedWebContentFullscreen

    internal val isSelectedLandscapeWebContentVideo: Boolean
        get() = mediaCoordinator.isSelectedLandscapeWebContentVideo

    internal val isPictureInPictureEligible: Boolean
        get() = mediaCoordinator.isPictureInPictureEligible

    internal val canOpenInlineMediaPlayer: Boolean
        get() = mediaCoordinator.canOpenInlineMediaPlayer

    internal val pictureInPictureAspectRatio: FullscreenVideoAspectRatio
        get() = mediaCoordinator.pictureInPictureAspectRatio

    internal val systemMediaState: BrowserMediaState?
        get() = mediaCoordinator.systemMediaState

    /** The page that owns the system media controls now, as Media3 publishes it. */
    internal fun media3Publication(
        traceSource: String = "BrowserController.media3Publication",
    ): GeckoMediaPlaybackPublication? = mediaCoordinator.media3Publication(traceSource)

    internal fun consumeMedia3PictureInPictureRestore(): Boolean =
        mediaCoordinator.consumeMedia3PictureInPictureRestore()

    internal fun consumeMedia3NavigationReplace(): Boolean =
        mediaCoordinator.consumeMedia3NavigationReplace()

    internal val mayStartMedia3Service: Boolean
        get() = isActivityResumed && !destroyed

    /** Routes a Media3 transport request only to its exact, still-live Gecko owner. */
    internal fun executeMedia3Command(
        owner: GeckoMediaPlaybackOwner,
        command: GeckoMediaPlaybackCommand,
    ) = mediaCoordinator.executeMedia3Command(owner, command)

    @VisibleForTesting
    internal fun reportSelectedGeckoMediaStateForTesting(state: GeckoMediaSessionState) {
        check(usesGeckoEngine)
        reportSelectedBrowserEngineMediaStateForTesting(state)
    }

    @VisibleForTesting
    internal fun reportSelectedBrowserEngineMediaStateForTesting(state: GeckoMediaSessionState) {
        val session = browserEngineSessionFor(selectedTabId)
        onGeckoMediaState(selectedTabId, session, state)
    }

    @VisibleForTesting
    internal fun reportSelectedGeckoFullscreenStateForTesting(fullscreen: Boolean) {
        check(usesGeckoEngine)
        reportSelectedBrowserEngineFullscreenStateForTesting(fullscreen)
    }

    @VisibleForTesting
    internal fun reportSelectedBrowserEngineFullscreenStateForTesting(fullscreen: Boolean) {
        val session = browserEngineSessionFor(selectedTabId)
        onGeckoFullscreenState(selectedTabId, session, fullscreen)
    }

    @VisibleForTesting
    internal fun geckoFullscreenDebugStateForTesting(tabId: String): String =
        mediaCoordinator.fullscreenDebugStateForTesting(tabId)

    @VisibleForTesting
    fun selectedGeckoViewForTesting(): View? = geckoViewBindings.values
        .firstOrNull { binding -> binding.tabId == selectedTabId }
        ?.view

    @VisibleForTesting
    internal fun selectedBrowserBackdropBlurRegionForTesting(): BrowserBackdropBlurRegion? =
        selectedBrowserBackdropBlurRegion

    /** Returns the selected renderer even before Compose has attached its host. */
    @VisibleForTesting
    internal fun selectedBrowserEngineViewForTesting(): View? =
        selectedGeckoViewForTesting()
            ?: if (usesGeckoEngine) {
                null
            } else {
                browserEngineSessionFor(selectedTabId).createView(activity)
            }

    /** Routes a semantic Gecko content-target callback through normal Link Peek handling. */
    @VisibleForTesting
    internal fun dispatchSelectedGeckoContentTargetForTesting(target: WebContentTarget) {
        check(usesGeckoEngine)
        browserEngineSessionFor(selectedTabId).dispatchContentTargetForTesting(target)
    }

    @VisibleForTesting
    fun hasPendingFileChooserForTesting(): Boolean =
        downloadsCoordinator.hasPendingFileChooserForTesting()

    @VisibleForTesting
    fun detectFederatedLoginForTesting(requestUrl: String) =
        privacyCoordinator.detectFederatedLoginForTesting(requestUrl)

    @VisibleForTesting
    fun detectCaptchaForTesting(requestUrl: String) =
        privacyCoordinator.detectCaptchaForTesting(requestUrl)

    @VisibleForTesting
    fun acceptsThirdPartyCookiesForTesting(tabId: String = selectedTabId): Boolean =
        privacyCoordinator.acceptsThirdPartyCookiesForTesting(tabId)

    @VisibleForTesting
    val pendingPopupCountForTesting: Int
        get() = pendingPopupNavigations.size

    @VisibleForTesting
    val transientPopupCountForTesting: Int
        get() = transientPopupTabIds.size

    @VisibleForTesting
    fun selectedTabForTesting(): BrowserTab = selectedTab

    internal fun selectedActivityResultIdentity(): BrowserActivityResultIdentity? {
        val tabId = selectedTabId
        val session = browserEngineSessions[tabId] ?: return null
        val navigationGeneration = navigationGenerations[tabId] ?: return null
        return BrowserActivityResultIdentity(tabId, session, navigationGeneration)
    }

    internal fun isActivityResultIdentityCurrent(
        identity: BrowserActivityResultIdentity,
    ): Boolean = !destroyed &&
        selectedTabId == identity.tabId &&
        browserEngineSessions[identity.tabId] === identity.session &&
        navigationGenerations[identity.tabId] == identity.navigationGeneration

    @VisibleForTesting
    fun residentTabIdsForTesting(): Set<String> = browserEngineSessions.keys.toSet()

    @VisibleForTesting
    val activeLinkPeekPreviewCountForTesting: Int
        get() = geckoLinkPeekBindings.size

    @VisibleForTesting
    fun externalLinkPreviewEngineViewForTesting(): View? =
        externalLinkPreviewRuntime?.binding?.view

    @VisibleForTesting
    fun externalLinkPreviewUsesGeckoForTesting(): Boolean =
        externalLinkPreviewRuntime?.binding is ExternalLinkPreviewEngineBinding.Gecko

    @VisibleForTesting
    val videoAutoplayScriptHandlerCountForTesting: Int
        get() = if (isVideoAutoplayBlocked) browserEngineSessions.size else 0

    @VisibleForTesting
    internal var syncMutationObserverForTesting: ((SyncPendingMutation) -> Unit)?
        get() = syncOutbox.mutationObserverForTesting
        set(value) {
            syncOutbox.mutationObserverForTesting = value
        }

    @VisibleForTesting
    internal fun applySyncRepositoryStateForTesting(state: SyncRepositoryState) {
        applySyncRepositoryState(state)
    }

    @VisibleForTesting
    internal fun dispatchGeckoEngineEventForTesting(event: BrowserEngineEvent) {
        onGeckoEngineEvent(event)
    }

    @VisibleForTesting
    internal fun dispatchSelectedGeckoPrivacyEventForTesting(event: GeckoPrivacyEvent) {
        check(usesGeckoEngine)
        onGeckoPrivacyEvent(selectedTabId, event)
    }

    @VisibleForTesting
    internal fun dispatchExternalLinkPreviewPrivacyEventForTesting(event: GeckoPrivacyEvent) {
        val runtime = requireNotNull(externalLinkPreviewRuntime)
        onExternalLinkPreviewPrivacyEvent(
            sessionId = runtime.sessionId,
            generation = runtime.generation,
            session = runtime.geckoBinding.session,
            event = event,
        )
    }

    /** Routes a main-frame Gecko request through the production navigation callback. */
    @VisibleForTesting
    internal fun dispatchSelectedGeckoNavigationRequestForTesting(
        request: GeckoMainFrameNavigationRequest,
    ): GeckoNavigationRequestDecision {
        check(usesGeckoEngine)
        val tabId = selectedTabId
        return onGeckoNavigationRequest(
            tabId = tabId,
            session = browserEngineSessionFor(tabId),
            request = request,
        )
    }

    @VisibleForTesting
    internal fun installGeckoEngineSessionForTesting(session: AndroidBrowserEngineSessionPort) {
        require(tabs.any { tab -> tab.id == session.tabId })
        removePendingInitialBrowserEngineNavigation(session.tabId)
        browserEngineSessions.put(session.tabId, session)?.execute(BrowserEngineCommands.close())
        onDeviceTranslation.attach(session.tabId, session.pageTranslation())
        connectBrowserEngineScrollListener(session.tabId, session)
    }

    @VisibleForTesting
    internal fun isInitialNavigationWaitingForRendererForTesting(
        tabId: String = selectedTabId,
    ): Boolean {
        val pending = pendingInitialBrowserEngineNavigations[tabId] ?: return false
        return browserEngineSessions[tabId] === pending.session
    }

    private val browserEngineSessions = mutableMapOf<String, AndroidBrowserEngineSessionPort>()
    private val crashedTabs = TabCrashState()
    private val pendingInitialBrowserEngineNavigations =
        mutableMapOf<String, PendingInitialBrowserEngineNavigation>()
    private val geckoViewBindings = mutableMapOf<FrameLayout, GeckoViewBinding>()
    private val geckoViewMutationHosts = mutableSetOf<FrameLayout>()
    private val geckoViewSessionsBeingReleased = mutableSetOf<AndroidBrowserEngineSessionPort>()
    private val pendingGeckoViewAttachRetries =
        mutableMapOf<FrameLayout, PendingGeckoViewAttach>()
    private var isGeckoViewBindingMutationInProgress = false
    private val browserEngineSessionFactoryLazy = lazy<AndroidBrowserEngineFactory>(LazyThreadSafetyMode.NONE) {
        val factory = if (BuildConfig.SYSTEM_WEBVIEW_ONLY) {
            SystemWebViewBrowserEngineFactory(activity)
        } else when (browserEngineKind) {
            AndroidBrowserEngineKind.GeckoView ->
                engineFlavor.createGeckoSessionFactory(activity.applicationContext)
                    ?: SystemWebViewBrowserEngineFactory(activity)
            AndroidBrowserEngineKind.SystemWebView ->
                SystemWebViewBrowserEngineFactory(activity)
        }
        attachEngineFactory(factory)
        factory
    }
    private val browserEngineSessionFactory: AndroidBrowserEngineFactory by browserEngineSessionFactoryLazy
    internal val isMediaLayoutRestorationPending: Boolean
        get() = mediaCoordinator.isMediaLayoutRestorationPending
    private val geckoLinkPeekBindings = mutableMapOf<View, GeckoLinkPeekBinding>()
    private var nextGeckoLinkPeekId = 0L
    private var externalLinkPreviewRuntime: ExternalLinkPreviewRuntime? = null
    private var nextExternalLinkPreviewSessionId = 0L
    private val navigationGenerations = mutableMapOf<String, Int>()
    private val autoDeAmp = AutoDeAmpTracker()
    private val pendingBrowserEngineLoadRequests = mutableMapOf<String, Long>()
    private var nextBrowserEngineLoadRequestId = 0L
    private val automaticNativeTopSafeAreaTabIds = mutableSetOf<String>()
    private val webContentTopBarStates = mutableStateMapOf<String, WebContentTopBarState>()
    private val pageSignals = WebContentPageSignals()
    private val externalNavigationGrants = mutableMapOf<String, ExternalNavigationGrant>()
    private val pendingInitialExternalNavigationGrants =
        mutableMapOf<String, ExternalNavigationGrant>()
    private var pendingExternalAppHandoff: PendingExternalAppHandoff? = null
    private var pendingExternalAppPrompt: PendingExternalAppPrompt? = null
    private var externalAppPromptSequence = 0L
    private var pendingExternalNavigationRollback: ExternalNavigationRollback? = null
    private val navigationSourceTabs = mutableMapOf<String, BrowserTab>()
    private val externalAppNavigationRecoveries =
        mutableMapOf<String, ExternalAppNavigationRecovery>()
    private val pendingConsentCssUrls = mutableMapOf<String, String?>()
    private val pendingPopupNavigations = mutableMapOf<String, PendingPopupNavigation>()
    private val geckoPopupFilter by lazy { dev.sk2andy.materialbrowser.blocking.PopupListFilter.fromAssets(activity.assets) }
    private val pendingPopunderNavigations = mutableMapOf<String, PendingPopunderNavigation>()
    private val transientPopupTabIds = mutableSetOf<String>()
    private var blockedPopupSequence = 0L
    internal var blockedPopupOffer by mutableStateOf<BlockedPopupOffer?>(null)
        private set
    internal val popupPromptOffer: PopupPromptOffer?
        get() = privacyCoordinator.popupPromptOffer
    internal val federatedLoginOffer: FederatedLoginOffer?
        get() = privacyCoordinator.federatedLoginOffer
    internal val captchaCompatibilityOffer: CaptchaCompatibilityOffer?
        get() = privacyCoordinator.captchaCompatibilityOffer
    private val pageTranslation = PageTranslationRecovery(
        object : PageTranslationRecovery.Host<AndroidBrowserEngineSessionPort> {
            override val isDestroyed: Boolean get() = destroyed
            override val selectedTabId: String get() = this@BrowserController.selectedTabId
            override fun tabUrl(tabId: String): String? = tabs.firstOrNull { tab -> tab.id == tabId }?.url
            override fun navigationGeneration(tabId: String): Int = navigationGenerations.getOrDefault(tabId, 0)
            override fun targetLanguage(): String = activity.resources.configuration.locales[0].language
            override fun navigate(url: String) = submitAddress(url)
            override fun session(tabId: String): AndroidBrowserEngineSessionPort? = browserEngineSessions[tabId]
            override fun extractPage(session: AndroidBrowserEngineSessionPort, onComplete: (String?) -> Unit) =
                session.extractPageForReader(onComplete)
            override fun postDelayed(task: () -> Unit, delayMillis: Long) {
                mainHandler.postDelayed(task, delayMillis)
            }
        },
    )
    internal val pageTranslationRecoveryOffer: PageTranslationRecoveryOffer?
        get() = pageTranslation.offer
    private val federatedLoginPopupTabIds = mutableSetOf<String>()
    private val federatedLoginCompatibilityTabIds = mutableSetOf<String>()
    internal val pageUrls = ConcurrentHashMap<String, String>()
    private val historyVisits = mutableMapOf<String, HistoryEntry>() // last saved visit per tab
    private val mainHandler = Handler(Looper.getMainLooper())
    private val startupCoordinator = BrowserStartupCoordinator(
        backgroundExecutor = startupBackgroundExecutor,
        postToMainThread = { task -> mainHandler.post(task) },
        isDestroyed = { destroyed },
    )
    private var hasResumedOnce = false
    private var deferredStaleTabPrunePending = false
    private val findInPage = FindInPageController(
        host = ::isFindInPageSessionCurrent,
        postDelayed = { runnable, delayMillis -> mainHandler.postDelayed(runnable, delayMillis) },
        removeCallbacks = mainHandler::removeCallbacks,
    )
    val syncIconCatalog: SyncDeviceIconCatalog by lazy(LazyThreadSafetyMode.NONE) {
        SyncDeviceIconCatalog.decode(
            activity.assets.open("candy_sync_device_icons_v1.json")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() },
        )
    }
    private val syncRepositoryDelegate = lazy(LazyThreadSafetyMode.NONE) {
        CandySyncRepository(
            settingsStore = AndroidSyncSettingsStore(activity),
            vaultStore = AndroidSyncVaultStore(activity),
            cacheStore = AndroidSyncCacheStore(activity),
            iconCatalog = syncIconCatalog, deferInitialLoad = true,
        )
    }
    private val syncRepository: CandySyncRepository get() = syncRepositoryDelegate.value
    var syncState by mutableStateOf(
        SyncRepositoryState(
            settings = null,
            status = dev.sk2andy.materialbrowser.sync.SyncStatus.Unconfigured,
            profiles = emptyList(),
            pendingCount = 0,
            lastCursor = null,
            lastSuccessAt = null,
        ),
    )
        private set
    private val syncOutbox = SyncTabOutbox(
        send = { mutation ->
            if (syncRepositoryDelegate.isInitialized()) {
                syncRepository.mutate(mutation)
            } else {
                java.util.concurrent.CompletableFuture.completedFuture(
                    dev.sk2andy.materialbrowser.sync.SyncWriteOutcome.Failed(retryable = false),
                )
            }
        },
        mainThread = object : SyncTabOutbox.Scheduler {
            override fun post(task: Runnable) {
                mainHandler.post(task)
            }

            override fun postDelayed(task: Runnable, delayMillis: Long) {
                mainHandler.postDelayed(task, delayMillis)
            }

            override fun cancel(task: Runnable) = mainHandler.removeCallbacks(task)
        },
        host = object : SyncTabOutbox.Host {
            override val tabs: List<BrowserTab> get() = this@BrowserController.tabs
            override val selectedTabId: String get() = this@BrowserController.selectedTabId
            override val syncState: SyncRepositoryState get() = this@BrowserController.syncState
            override val isDestroyed: Boolean get() = destroyed
            override fun isSessionEphemeralTab(tabId: String) = this@BrowserController.isSessionEphemeralTab(tabId)
            override fun syncTargetDeviceId(profileId: String) = this@BrowserController.syncTargetDeviceId(profileId)
            override fun loadRemoteNavigation(tabId: String, url: String) {
                browserEngineSessions[tabId]?.let { session -> loadGeckoWithPrivacy(tabId, session, url) }
            }
        },
    )
    private val fileChooserValidationExecutor = BrowserDispatchers.scopedExecutor(controllerScope)
    private val externalAppLookupExecutor = BrowserDispatchers.scopedExecutor(controllerScope)
    private var automaticExternalAppRequestId = 0L
    private val profileWallpaperExecutor = BrowserDispatchers.scopedExecutor(controllerScope)
    private val historyMutationExecutor = BrowserDispatchers.scopedExecutor(controllerScope)
    private val favoriteMutationExecutor = BrowserDispatchers.scopedExecutor(controllerScope)
    private var isActivityResumed = false
    private var isActivityStarted = false
    private var browsingDataClearPending = false
    @Volatile
    private var destroyed = false
    internal val isDestroyed: Boolean
        get() = destroyed
    private var previewContentBottomInWindowPx: Int? = null
    private var selectedBrowserBackdropBlurRegion: BrowserBackdropBlurRegion? = null
    private val pendingGeckoPreviewCaptures = mutableMapOf<String, PendingGeckoPreviewCapture>()
    @VisibleForTesting
    var previewCaptureRequestCountForTesting = 0
        private set
    private var lastWindowInsets: WindowInsetsCompat? = null
    private var contentFrame = BrowserContentFrame.None
    private var contentFrameDynamicBottomPx = 0
    private var contentFrameCoveredBottomPx = 0
    private var browserChromeOwnsIme = false
    private val candyTrailHistoryBindings = mutableMapOf<String, CandyTrailHistoryBinding>()
    private val pendingCandyTrailTargets = mutableMapOf<String, String>()
    private val candyTrailGenerations = mutableMapOf<String, Int>()
    private val capsuleTabIds = mutableMapOf<String, String>()
    private val pendingRecallProfileDeletions = mutableSetOf<String>()

    /** Restored tabs of workspaces whose stored entry is unreadable: saved back, never shown. */
    private var unreadableWorkspaceTabs = emptyList<BrowserTab>()
    private var createdFallbackBlankTabId: String? = null

    /** Bumps when a workspace deletion fails; the browser screen answers with a snackbar. */
    var workspaceDeletionFailures by mutableIntStateOf(0)
        private set
    private val pendingProfileIsolationChanges = mutableSetOf<String>()
    var activeCapsuleTabId: String? = null
        private set
    private val pendingCandyTrailRestoreIds = mutableSetOf<String>()
    private val suppressedCandyTrailTabIds = mutableSetOf<String>()
    private val candyTrailRedactionsDuringRestore = mutableListOf<PendingCandyTrailRedaction>()
    private var isCandyTrailRestoreInProgress = false
    private var candyTrailEpoch = 0
    internal val store = BrowserSessionStore(
        context = activity.applicationContext,
        defaultResidentTabLimit = adaptiveDefaultResidentTabLimit(),
    )
    val addressBar = AddressBarController(
        store = store,
        host = object : AddressBarController.Host {
            override val selectedTabId: String
                get() = this@BrowserController.selectedTabId
            override val selectedTab: BrowserTab
                get() = this@BrowserController.selectedTab

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { it.id == tabId }

            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? =
                browserEngineSessions[tabId]

            override fun navigationGeneration(tabId: String): Int =
                navigationGenerations.getOrDefault(tabId, 0)

            override fun isPageImeVisible(): Boolean = this@BrowserController.isPageImeVisible()

            override fun onDockPlacementChanging() = collapseBottomBar()

            override fun suggestionSources(): AddressSuggestionSources {
                if (isHistorySuggestionsEnabled && !startupCoordinator.isHistoryApplied) {
                    startupCoordinator.ensureHistoryApplied(
                        loadHistory = historyRepository::snapshot,
                        applyHistory = ::showHistory,
                    )
                }
                return AddressSuggestionSources(
                    activeTabs = activeTabs,
                    otherWorkspaceTabs = tabs.filter { tab ->
                        profilesEnabled && tab.profileId != activeProfileId &&
                            tab.profileId !in lockedProfileIds && tab.id !in transientPopupTabIds
                    },
                    history = history,
                    favorites = favorites,
                    includeHistory = isHistorySuggestionsEnabled,
                )
            }
        },
        postDelayed = { runnable, delayMillis -> mainHandler.postDelayed(runnable, delayMillis) },
        removeCallbacks = mainHandler::removeCallbacks,
    )
    val essentials = androidEssentialsController(
        context = activity.applicationContext,
        handler = mainHandler,
        localProfileIds = { localProfiles.map(BrowserProfile::id) },
        favoriteLibrary = { favoriteLibrary },
    )
    val dangerousSites = DangerousSiteGuard(activity.applicationContext) {
        favorites.map(FavoriteEntry::url) +
            localProfiles.flatMap { profile -> essentials.entriesFor(profile.id).map { it.url } }
    }
    val protectionReport = androidProtectionReportController(activity.applicationContext, mainHandler)
    internal val hiddenDistractions = androidHiddenDistractionsController(
        activity.applicationContext,
        mainHandler,
        { browserEngineSessions[it]?.pageDistractions() },
        ::refreshGeckoContentTopInsetPolicies,
    )
    internal val onDeviceTranslation = androidOnDeviceTranslationController(activity.applicationContext) {
        browserEngineSessionFactory.translationModels
    }
    private val historyRepository = BrowsingHistoryRepository.get(activity.applicationContext)
    private val recallRepository = RecallRepository.get(activity.applicationContext)
    private val recall = RecallAccess(
        saveEnabled = store::saveRecallEnabled,
        search = recallRepository::search,
        clearInBackground = { onCleared ->
            historyMutationExecutor.executeIfRunning {
                val cleared = recallRepository.clear()
                mainHandler.post { onCleared(cleared) }
            }
        },
        host = object : RecallAccess.Host {
            override val isDestroyed: Boolean get() = destroyed
            override val isBrowsingDataClearPending: Boolean get() = browsingDataClearPending
            override val isHistorySuggestionsEnabled: Boolean
                get() = this@BrowserController.isHistorySuggestionsEnabled
            override val selectedTab: BrowserTab get() = this@BrowserController.selectedTab
            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { tab -> tab.id == tabId }
        },
    )
    private val snoozedTabStore = SnoozedTabStore(activity.applicationContext)
    private val snoozeScheduler = SnoozeScheduler(activity.applicationContext)
    val inactiveTabArchive = InactiveTabArchive(store, snoozedTabStore, snoozedTabs) { tab ->
        !isSyncedProfile(tab.profileId) && !isSessionEphemeralTab(tab.id)
    }
    val privateTabsLock = PrivateTabsLock(
        loadEnabled = store::loadPrivateTabsLockEnabled,
        saveEnabled = store::savePrivateTabsLockEnabled,
        tabs = { tabs },
        selectedTab = { selectedTab },
        canAuthenticate = { isProfileProtectionSupported },
        authenticate = ::requestProfileAuthentication,
        suspendTabs = ::suspendLockedTabs,
        resumeSelectedTab = ::resumeUnlockedSelectedTab,
    )
    val siteDataDeletion = SiteDataDeletion(
        clearSiteData = { domain, done -> browserEngineSessionFactory.clearSiteData(domain, done) },
        selectedBaseDomain = { SiteDomainRules.domainForUrl(selectedTab.url) },
        selectedPageReloadable = {
            SiteDataDeletionRules.pageReloadable(destroyed, isSelectedContentLocked, isActivityStarted)
        },
        reloadSelected = ::reload,
        postDelayed = { task, delayMillis -> mainHandler.postDelayed(task, delayMillis) },
        removeCallbacks = { task -> mainHandler.removeCallbacks(task) },
    )
    private val snoozeRestoreCallback: (Long) -> Unit = { nowMillis ->
        mainHandler.post {
            if (!destroyed) restoreDueSnoozedTabs(nowMillis)
        }
    }
    private val mutedDomains = ProfileSiteDomains(store::loadMutedDomains, store::saveMutedDomains)
    private val extensionTabMuteOverrides = mutableMapOf<String, Boolean>()
    private val desktopViewDomains = ProfileSiteDomains(store::loadDesktopViewDomains, store::saveDesktopViewDomains)
    private val alwaysBlockPopupDomains =
        ProfileSiteDomains(store::loadAlwaysBlockPopupDomains, store::saveAlwaysBlockPopupDomains)
    private val siteDomainSettings = listOf(mutedDomains, desktopViewDomains, alwaysBlockPopupDomains)
    private val previewRepository = TabPreviewRepository.get(activity.applicationContext)
    private val previewCache = TabPreviewCacheCoordinator.forBitmaps(
        images = previews,
        repository = previewRepository,
        canAcceptRestored = { tabId ->
            val tab = tabs.firstOrNull { it.id == tabId }
            tab != null && !tab.isIncognito && !isSessionEphemeralTab(tabId)
        },
        isDestroyed = { destroyed },
        postToMainThread = { task -> mainHandler.post(task) },
    )
    private val faviconRepository = FaviconRepository.get(activity.applicationContext)
    private val tabFavicons = faviconRepository.let { repository ->
        TabFavicons(
            images = favicons,
            store = object : TabFavicons.Store<Bitmap> {
                override fun restore(tabIds: Set<String>, onLoaded: (String, Bitmap) -> Unit) =
                    repository.restore(tabIds, onLoaded)
                override fun save(tabId: String, icon: Bitmap) = repository.save(tabId, icon)
                override fun delete(tabId: String) = repository.delete(tabId)
                override fun clear() = repository.clear()
                override fun fetch(pageUrl: String, shouldFetch: () -> Boolean, onLoaded: (Bitmap?) -> Unit) =
                    repository.fetch(pageUrl, shouldFetch, onLoaded)
            },
            isRecycled = Bitmap::isRecycled,
            recycle = Bitmap::recycle,
            host = object : TabFavicons.Host<AndroidBrowserEngineSessionPort> {
                override val isDestroyed: Boolean get() = destroyed
                override val fetchesIcons: Boolean get() = usesGeckoEngine
                override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { it.id == tabId }
                override fun isSessionOnly(tabId: String): Boolean = isSessionEphemeralTab(tabId)
                override fun session(tabId: String): AndroidBrowserEngineSessionPort? = browserEngineSessions[tabId]
                override fun navigationGeneration(tabId: String): Int = navigationGenerations.getOrDefault(tabId, 0)
                override fun postToMainThread(task: () -> Unit) {
                    mainHandler.post(task)
                }
            },
        )
    }
    private val favoriteFaviconRepository = FavoriteFaviconRepository.get(activity.applicationContext)
    private val favoriteFolderIconStore = FavoriteFolderIconStore(activity.applicationContext)
    private val candyTrailRepository = CandyTrailRepository.get(activity.applicationContext)
    private val capsuleLibrary = SiteCapsuleLibrary(
        capsules = siteCapsules,
        store = object : SiteCapsuleLibrary.Store {
            private val file = SiteCapsuleStore(activity)
            override fun load(): List<SiteCapsule> = file.load()
            override fun save(capsules: List<SiteCapsule>) = file.save(capsules)
        },
        icons = object : SiteCapsuleLibrary.Icons<Bitmap> {
            private val files = SiteCapsuleIconStore(activity)
            override fun load(capsuleId: String) = files.load(capsuleId)
            override fun loadSource(capsuleId: String) = files.loadSource(capsuleId)
            override fun loadCustom(capsuleId: String) = files.loadCustom(capsuleId)
            override fun save(capsuleId: String, icon: Bitmap) = files.save(capsuleId, icon)
            override fun saveSource(capsuleId: String, icon: Bitmap) = files.saveSource(capsuleId, icon)
            override fun saveCustom(capsuleId: String, icon: Bitmap) = files.saveCustom(capsuleId, icon)
            override fun delete(capsuleId: String) = files.delete(capsuleId)
            override fun cleanup(knownCapsuleIds: Set<String>) = files.cleanup(knownCapsuleIds)
        },
        shortcuts = object : SiteCapsuleLibrary.Shortcuts<Bitmap> {
            private val publisher = CapsuleShortcutPublisher(activity)
            override fun isPinningSupported() = publisher.isPinningSupported()
            override fun requestPin(capsule: SiteCapsule, icon: Bitmap) = publisher.requestPin(capsule, icon)
            override fun update(capsule: SiteCapsule, icon: Bitmap) = publisher.update(capsule, icon)
            override fun isPinned(capsule: SiteCapsule) = publisher.isPinned(capsule)
            override fun disable(capsule: SiteCapsule) =
                publisher.disable(capsule, activity.getString(R.string.capsule_shortcut_deleted))
            override fun reportUsed(capsule: SiteCapsule) = publisher.reportUsed(capsule)
        },
        renderIcon = CapsuleIconRenderer::render,
        sameImage = Bitmap::sameAs,
        newId = { UUID.randomUUID().toString() },
        now = System::currentTimeMillis,
    )
    private val profileWallpaperStore = ProfileWallpaperStore(activity.applicationContext)
    private val profileWallpapers = ProfileWallpaperLoader(
        background = profileWallpaperExecutor,
        postToMainThread = { task -> mainHandler.post(task) },
        load = profileWallpaperStore::load,
        recycle = Bitmap::recycle,
        host = object : ProfileWallpaperLoader.Host {
            override val activeLocalProfile: BrowserProfile?
                get() = localProfiles.firstOrNull { it.id == activeProfileId }
            override val activeProfileId: String get() = this@BrowserController.activeProfileId
            override val isDestroyed: Boolean get() = destroyed
            override fun forgetMissing(
                profileId: String,
                target: ProfileWallpaperTarget,
                wallpaper: ProfileWallpaper,
            ) {
                val index = profiles.indexOfFirst { candidate -> candidate.id == profileId }
                if (index < 0) return
                if (profiles[index].wallpaperFor(target) != wallpaper) return
                profiles[index] = profiles[index].withWallpaper(target, null)
                persist()
            }
        },
    )
    private val candyRuleRepository = CandyRuleRepository.get(activity.applicationContext)
    private val userScriptRepository = UserScriptRepository.get(activity.applicationContext)

    @VisibleForTesting
    internal var externalDownloadDiscoveryForTesting: ((BrowserDownloadRequest?) -> List<ExternalDownloadManagerApp>)? = null

    @VisibleForTesting
    internal fun dispatchSelectedDownloadResponseForTesting(response: GeckoExternalDownloadResponse) {
        onGeckoDownloadResponse(selectedTabId, browserEngineSessionFor(selectedTabId), response)
    }

    /** Exercises the deferred-download seam after the preview navigation grant is accepted. */
    @VisibleForTesting
    internal fun dispatchAuthorizedExternalPreviewDownloadForTesting(response: GeckoExternalDownloadResponse) {
        val runtime = requireNotNull(externalLinkPreviewRuntime)
        val request = requireNotNull(
            BrowserEngineDownloadRules.request(response.metadata, externalLinkPreviewState?.currentUrl),
        )
        routeExternalPreviewDownload(runtime, response, request)
    }

    @VisibleForTesting
    internal fun dispatchExternalPreviewEventForTesting(event: BrowserEngineEvent) {
        val runtime = requireNotNull(externalLinkPreviewRuntime)
        onExternalLinkPreviewGeckoEvent(runtime.sessionId, runtime.generation, runtime.geckoBinding.session, event)
    }

    private val assistantSummary = AssistantSummaryLauncher(activity)
    private val pageShare = PageShareLauncher(activity)
    private val commandCatalog = AndroidCommandCatalog(activity)
    private val matcherSnapshot = AtomicReference(CandyMatcherSnapshot.Empty)
    private val incognitoMatcherSnapshot = AtomicReference(CandyMatcherSnapshot.Empty)
    private val filterBook = FilterRuleBook(
        rules = filterRules,
        importedGroup = { activity.getString(R.string.filter_group_imported) },
        subscriptionGroup = { activity.getString(R.string.filter_group_subscription) },
        newId = { UUID.randomUUID().toString() },
        now = System::currentTimeMillis,
        onChanged = ::onFilterRulesChanged,
    )

    @Volatile
    private var workerSettings = store.loadBlockerSettings()

    private val mediaCoordinator = MediaPipCastCoordinator(
        host = object : MediaPipCastCoordinator.Host {
            override val selectedTabId: String get() = this@BrowserController.selectedTabId
            override val selectedTab: BrowserTab get() = this@BrowserController.selectedTab
            override val lockedProfileIds: Set<String> get() = this@BrowserController.lockedProfileIds
            override val isActivityResumed: Boolean get() = this@BrowserController.isActivityResumed
            override val isActivityStarted: Boolean get() = this@BrowserController.isActivityStarted
            override val isDestroyed: Boolean get() = destroyed
            override val isAppDataTransferActive: Boolean get() = AppDataTransferLock.isActive(activity.applicationContext)
            override val hasExternalLinkPreview: Boolean get() = externalLinkPreviewState != null
            override val isActiveProfileLocked: Boolean get() = this@BrowserController.isActiveProfileLocked
            override val usesGeckoEngine: Boolean get() = this@BrowserController.usesGeckoEngine
            override val isInlineMediaPlayerSupported: Boolean get() = this@BrowserController.isInlineMediaPlayerSupported
            override val inlineMediaPlayerMode: InlineMediaPlayerMode get() = this@BrowserController.inlineMediaPlayerMode
            override val isWindowInPictureInPictureMode: Boolean get() = activity.isInPictureInPictureMode
            override val lastWindowInsets: WindowInsetsCompat? get() = this@BrowserController.lastWindowInsets
            override val geckoViewBindings: MutableMap<FrameLayout, GeckoViewBinding> get() = this@BrowserController.geckoViewBindings

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { candidate -> candidate.id == tabId }
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = browserEngineSessions[tabId]
            override fun navigationGeneration(tabId: String): Int? = navigationGenerations[tabId]
            override fun selectTab(tabId: String) = this@BrowserController.selectTab(tabId)
            override fun requestProfileSelection(profileId: String, onComplete: (Boolean) -> Unit) {
                this@BrowserController.requestProfileSelection(profileId, onComplete)
            }
            override fun releaseGeckoView(session: AndroidBrowserEngineSessionPort, view: View) =
                this@BrowserController.releaseGeckoView(session, view)
            override fun dispatchCurrentWindowInsets(view: View, tabId: String, isInsideSafeDrawingHost: Boolean) =
                this@BrowserController.dispatchCurrentWindowInsets(view, tabId, isInsideSafeDrawingHost)
            override fun applyWindowInsetsForTab(tabId: String, safeDrawingPresentationView: View?) {
                lastWindowInsets?.let { insets ->
                    geckoViewBindings.values
                        .filter { binding -> binding.tabId == tabId }
                        .forEach { binding ->
                            applyGeckoWindowInsets(
                                view = binding.view,
                                tabId = binding.tabId,
                                insets = insets,
                                isInsideSafeDrawingHost = binding.view === safeDrawingPresentationView ||
                                    isFullscreenVideoInsideSafeDrawingHost(binding.view),
                            )
                        }
                }
            }
            override fun updatePrivacyPolicy(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                onReady: () -> Unit,
            ) {
                geckoPrivacyPolicyFor(tabId)?.let { policy ->
                    session.updatePrivacyPolicy(policy, onReady = onReady)
                } ?: onReady()
            }
            override fun onWebContentFullscreenChanged(fullscreen: Boolean) =
                this@BrowserController.onWebContentFullscreenChanged(fullscreen)
            override fun onMediaStateChanged() = this@BrowserController.onMediaStateChanged()
            override fun onInlineVideoGestureHaptic(feedback: BrowserGestureHapticFeedback) =
                this@BrowserController.onInlineVideoGestureHaptic(feedback)
            override fun scheduleResidentSessionTrim() = this@BrowserController.scheduleResidentSessionTrim()
            override fun postOnWindowAnimation(block: () -> Unit) {
                activity.window.decorView.postOnAnimation(block)
            }
            override fun postDelayed(runnable: Runnable, delayMillis: Long) {
                mainHandler.postDelayed(runnable, delayMillis)
            }
            override fun removeCallbacks(runnable: Runnable) = mainHandler.removeCallbacks(runnable)
            override fun bumpEngineViewRevision() {
                engineViewRevision++
            }
        },
    )

    private val extensionCoordinator = ExtensionHostCoordinator(
        appContext = activity.applicationContext,
        userScriptRepository = userScriptRepository,
        toppingCatalogRepository = ToppingCatalogRepository.get(activity.applicationContext),
        host = object : ExtensionHostCoordinator.Host {
            override val isDestroyed: Boolean get() = destroyed
            override val usesGeckoEngine: Boolean get() = this@BrowserController.usesGeckoEngine
            override val selectedTabId: String get() = this@BrowserController.selectedTabId
            override val selectedTab: BrowserTab get() = this@BrowserController.selectedTab
            override val activeProfileId: String get() = this@BrowserController.activeProfileId
            override val automaticTabSortingEnabled: Boolean get() = this@BrowserController.automaticTabSortingEnabled
            override val tabs: List<BrowserTab> get() = this@BrowserController.tabs
            override val userScripts: MutableList<UserScript> get() = this@BrowserController.userScripts
            override val tabOrder: TabOrderController get() = this@BrowserController.tabOrder
            override val isEngineFactoryInitialized: Boolean get() = browserEngineSessionFactoryLazy.isInitialized()
            override val engineFactory: AndroidBrowserEngineFactory get() = browserEngineSessionFactory

            override fun popupHostContext(): Context = activity
            override fun hasEngineSession(tabId: String): Boolean = browserEngineSessions.containsKey(tabId)
            override fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort = browserEngineSessionFor(tabId)
            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { candidate -> candidate.id == tabId }
            override fun createTab(isIncognito: Boolean, openerTabId: String?): String =
                this@BrowserController.createTab(isIncognito = isIncognito, openerTabId = openerTabId)
            override fun createUrlTab(url: String, isIncognito: Boolean, openerTabId: String?): String =
                this@BrowserController.createTab(initialUrl = url, isIncognito = isIncognito, openerTabId = openerTabId)
            override fun createBackgroundTab(
                initialUrl: String,
                openerTabId: String?,
                isIncognito: Boolean,
                transientPopup: Boolean,
            ): String? = this@BrowserController.createBackgroundTab(
                initialUrl = initialUrl,
                openerTabId = openerTabId,
                isIncognito = isIncognito,
                transientPopup = transientPopup,
            )
            override fun removeTransientPopupMark(tabId: String) {
                transientPopupTabIds.remove(tabId)
            }
            override fun selectTab(tabId: String) = this@BrowserController.selectTab(tabId)
            override fun closeTab(tabId: String) {
                this@BrowserController.closeTab(tabId)
            }
            override fun setExtensionTabMuted(tabId: String, muted: Boolean): Boolean =
                this@BrowserController.setExtensionTabMuted(tabId, muted)
            override fun updateEngineUserScripts(scripts: List<UserScript>) =
                startupCoordinator.updateUserScripts(scripts)
            override fun onUserScriptSupportChanged(supported: Boolean) {
                isUserScriptSupportedState = supported
            }
            override fun postToMainThread(task: () -> Unit) {
                mainHandler.post(task)
            }
        },
    )

    private val privacyCoordinator = PrivacyProtectionCoordinator(
        bundledSitePrivacyDefaults = BundledSitePrivacyDefaults.load(activity.applicationContext),
        decidePopup = { targetUrl, openerUrl -> geckoPopupFilter.decidePopup(targetUrl, openerUrl) },
        preloadPopupFilter = { geckoPopupFilter.preload() },
        initialPermanentSiteExceptions = store.loadPermanentSiteExceptions(),
        initialPermanentSitePrivacyOverrides = store.loadSitePrivacyOverrides(),
        host = object : PrivacyProtectionCoordinator.Host {
            override val isDestroyed: Boolean get() = destroyed
            override val usesGeckoEngine: Boolean get() = this@BrowserController.usesGeckoEngine
            override val selectedTabId: String get() = this@BrowserController.selectedTabId
            override val selectedTab: BrowserTab get() = this@BrowserController.selectedTab
            override val tabs: List<BrowserTab> get() = this@BrowserController.tabs
            override val filterRules: MutableList<CandyRule> get() = this@BrowserController.filterRules
            override val privacySnapshots: MutableMap<String, PrivacyXRaySnapshot> get() = this@BrowserController.privacySnapshots
            override val workerSettings: BlockerSettings get() = this@BrowserController.workerSettings
            override val privacySignalSettings: PrivacySignalSettings get() = this@BrowserController.privacySignalSettings
            override val appearanceSettings: AppearanceSettings get() = this@BrowserController.appearanceSettings
            override val developerSettings: DeveloperSettings get() = this@BrowserController.developerSettings
            override val isScrollBarEnabled: Boolean get() = this@BrowserController.isScrollBarEnabled
            override val isInlineMediaPlayerSupported: Boolean get() = this@BrowserController.isInlineMediaPlayerSupported
            override val inlineMediaPlayerMode: InlineMediaPlayerMode get() = this@BrowserController.inlineMediaPlayerMode
            override val filterBook: FilterRuleBook get() = this@BrowserController.filterBook
            override val protectionReport: ProtectionReportController get() = this@BrowserController.protectionReport
            override val hiddenDistractions: HiddenDistractionsController get() = this@BrowserController.hiddenDistractions

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { candidate -> candidate.id == tabId }
            override fun pageUrl(tabId: String): String? = pageUrls[tabId]
            override fun navigationGeneration(tabId: String): Int? = navigationGenerations[tabId]
            override fun isProfileProtected(profileId: String): Boolean = profileForId(profileId)?.protection != null
            override fun isSessionEphemeralTab(tabId: String): Boolean = this@BrowserController.isSessionEphemeralTab(tabId)
            override fun isAlwaysBlockPopupsEnabled(tab: BrowserTab, pageUrl: String?): Boolean =
                this@BrowserController.isAlwaysBlockPopupsEnabled(tab, pageUrl)
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = browserEngineSessions[tabId]
            override fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort = browserEngineSessionFor(tabId)
            override fun activeEngineSessions(): Map<String, AndroidBrowserEngineSessionPort> = browserEngineSessions
            override fun contentTopInsetPx(tabId: String): Int = geckoContentTopInsetPx(tabId)
            override fun applyWindowInsetsForTab(tabId: String) {
                lastWindowInsets?.let { insets ->
                    geckoViewBindings.values
                        .filter { binding -> binding.tabId == tabId }
                        .forEach { binding ->
                            applyGeckoWindowInsets(binding.view, binding.tabId, insets)
                        }
                }
            }
            override fun updateTabBlockedCount(tabId: String, blockedCount: Int) =
                updateTab(tabId) { it.copy(blockedCount = blockedCount) }
            override fun currentTabBlockedCount(tabId: String): Int =
                tabs.firstOrNull { candidate -> candidate.id == tabId }?.blockedCount ?: 0
            override fun isEngineRendererCurrent(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                navigationGeneration: Int?,
                requireSelected: Boolean,
            ): Boolean = isGeckoRendererCurrent(tabId, session, navigationGeneration, requireSelected)
            override fun supportsFingerprintingException(host: String): Boolean =
                this@BrowserController.supportsFingerprintingException(host)
            override fun updateFingerprintingExceptions(hosts: Set<String>) =
                startupCoordinator.updateFingerprintingProtectionExceptions(hosts)
            override fun updateBlockerState(settings: BlockerSettings) {
                this@BrowserController.blockerSettings = settings
                this@BrowserController.workerSettings = settings
                store.saveBlockerSettings(settings)
            }
            override fun updatePrivacySignalState(settings: PrivacySignalSettings) {
                this@BrowserController.privacySignalSettings = settings
                store.savePrivacySignalSettings(settings)
            }
            override fun updateStartupBlockThirdPartyCookies(blocked: Boolean) =
                startupCoordinator.updateBlockThirdPartyCookies(blocked)
            override fun updateStartupGlobalPrivacyControl(enabled: Boolean) =
                startupCoordinator.updateGlobalPrivacyControl(enabled)
            override fun savePermanentSiteExceptions(exceptions: Map<String, Set<String>>) =
                store.savePermanentSiteExceptions(exceptions)
            override fun saveSitePrivacyOverrides(overrides: Map<String, Map<String, SitePrivacyOverrides>>) =
                store.saveSitePrivacyOverrides(overrides)
            override fun refreshAuxiliaryPoliciesForBlocker() =
                this@BrowserController.refreshAuxiliaryPoliciesForBlocker()
            override fun refreshAuxiliaryPoliciesForPrivacySignals(revision: Long, isCurrentRevision: () -> Boolean) =
                this@BrowserController.refreshAuxiliaryPoliciesForPrivacySignals(isCurrentRevision)
            override fun builtinFilterRuleLabel(): String = activity.getString(R.string.filter_rule_builtin)
            override fun inlineMediaPlayerLabels(): InlineMediaPlayerLabels = InlineMediaPlayerLabels(
                actionLabel = activity.getString(R.string.action_open_candy_player),
                playLabel = activity.getString(R.string.action_candy_player_play),
                pauseLabel = activity.getString(R.string.action_candy_player_pause),
                seekLabel = activity.getString(R.string.action_candy_player_seek),
                enterFullscreenLabel = activity.getString(R.string.cd_expand_fullscreen_video),
                exitFullscreenLabel = activity.getString(R.string.cd_minimize_fullscreen_video),
                closeLabel = activity.getString(R.string.cd_close_fullscreen_video),
                showControlsLabel = activity.getString(R.string.action_candy_player_show_controls),
                hideControlsLabel = activity.getString(R.string.action_candy_player_hide_controls),
            )
            override fun postToMainThread(task: () -> Unit) {
                mainHandler.post(task)
            }
            override fun postDelayed(runnable: Runnable, delayMillis: Long) {
                mainHandler.postDelayed(runnable, delayMillis)
            }
            override fun removeCallbacks(runnable: Runnable) = mainHandler.removeCallbacks(runnable)
        },
    )

    private val downloadsCoordinator = DownloadsPermissionsCoordinator(
        appContext = activity.applicationContext,
        fileChooserValidationExecutor = fileChooserValidationExecutor,
        host = object : DownloadsPermissionsCoordinator.Host {
            override val tabs: List<BrowserTab> get() = this@BrowserController.tabs
            override val selectedTabId: String get() = this@BrowserController.selectedTabId
            override val isActivityResumed: Boolean get() = this@BrowserController.isActivityResumed
            override val isActivityStarted: Boolean get() = this@BrowserController.isActivityStarted
            override val isDestroyed: Boolean get() = destroyed
            override val usesGeckoEngine: Boolean get() = this@BrowserController.usesGeckoEngine
            override val downloadSettings: BrowserDownloadSettings get() = this@BrowserController.downloadSettings
            override val externalDownloadDiscoveryForTesting: ((BrowserDownloadRequest?) -> List<ExternalDownloadManagerApp>)?
                get() = this@BrowserController.externalDownloadDiscoveryForTesting

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { candidate -> candidate.id == tabId }
            override fun pageUrl(tabId: String): String? = pageUrls[tabId]
            override fun navigationGeneration(tabId: String): Int? = navigationGenerations[tabId]
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = browserEngineSessions[tabId]
            override fun referrerFor(tabId: String): String? = this@BrowserController.referrerFor(tabId)
            override fun isDangerousDownloadUrl(url: String): Boolean = dangerousSites.isDangerousDownload(url)
            override fun isEngineRendererCurrent(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                navigationGeneration: Int?,
                requireSelected: Boolean,
            ): Boolean = isGeckoRendererCurrent(tabId, session, navigationGeneration, requireSelected)
            override fun requestDownloadNotificationPermission() =
                this@BrowserController.requestDownloadNotificationPermission()
            override fun requestRuntimePermissions(permissions: Set<String>) =
                this@BrowserController.requestRuntimePermissions(permissions)
            override fun launchFileChooser(intent: Intent) = this@BrowserController.launchFileChooser(intent)
            override fun hasRuntimePermission(permission: String): Boolean =
                this@BrowserController.hasRuntimePermission(permission)
            override fun isSafeFileChooserResult(
                uri: Uri,
                acceptTypes: Array<String>,
                allowedCaptureUri: Uri?,
            ): Boolean = this@BrowserController.isSafeFileChooserResult(uri, acceptTypes, allowedCaptureUri)
            override fun launchWebShare(shareUri: String?, title: String?, message: String?): Boolean =
                PageShareRequest.createWebShare(shareUri, title, message)
                    ?.let(pageShare::launch) == PageShareResult.Launched
            override fun clearExternalNavigationAuthorization(tabId: String) =
                this@BrowserController.clearExternalNavigationAuthorization(tabId)
            override fun scheduleResidentSessionTrim() = this@BrowserController.scheduleResidentSessionTrim()
            override fun dismissPopupPromptsFor(tabId: String) =
                privacyCoordinator.popupPromptOffers.dismissFor(tabId)
            override fun onPopupPrompt(
                tabId: String,
                session: AndroidBrowserEngineSessionPort,
                generation: Int?,
                request: BrowserEngineWebPromptRequest,
            ) = privacyCoordinator.popupPromptOffers.onPrompt(tabId, session, generation, request)
            override fun showDownloadResult(result: DownloadActionResult) =
                this@BrowserController.showDownloadResult(result)
            override fun downloadStartFailedMessage(): String =
                activity.getString(R.string.error_download_start_failed)
            override fun postToMainThread(task: () -> Unit) {
                mainHandler.post(task)
            }
        },
    )

    private val splitSessionCoordinator = SplitViewSessionCoordinator(
        appContext = activity.applicationContext,
        host = object : SplitViewSessionCoordinator.Host {
            override val isDestroyed: Boolean get() = destroyed
            override val usesGeckoEngine: Boolean get() = this@BrowserController.usesGeckoEngine
            override val isActivityResumed: Boolean get() = this@BrowserController.isActivityResumed
            override val browsingDataClearPending: Boolean get() = this@BrowserController.browsingDataClearPending
            override val isActiveProfileLocked: Boolean get() = this@BrowserController.isActiveProfileLocked
            override val selectedTabId: String get() = this@BrowserController.selectedTabId
            override val activeTabs: List<BrowserTab> get() = this@BrowserController.activeTabs
            override val residentTabLimit: Int get() = this@BrowserController.residentTabLimit
            override val activeEngineSessionIds: Set<String> get() = browserEngineSessions.keys

            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { candidate -> candidate.id == tabId }
            override fun engineSession(tabId: String): AndroidBrowserEngineSessionPort? = browserEngineSessions[tabId]
            override fun isSyncedProfile(profileId: String): Boolean = this@BrowserController.isSyncedProfile(profileId)
            override fun isSessionEphemeralTab(tabId: String): Boolean = this@BrowserController.isSessionEphemeralTab(tabId)
            override fun isTabHiddenByPrivateLock(tab: BrowserTab?): Boolean = privateTabsLock.hides(tab)
            override fun selectTab(tabId: String) = this@BrowserController.selectTab(tabId)
            override fun touchTab(tabId: String, nowMillis: Long) = this@BrowserController.touchTab(tabId, nowMillis)
            override fun detachBrowserEngineView(container: FrameLayout) =
                this@BrowserController.detachBrowserEngineView(container)
            override fun attachSplitCompanionGeckoView(
                container: FrameLayout,
                onContentPresented: (String) -> Unit,
            ): View? = attachSelectedGeckoView(
                container = container,
                onContentPresented = onContentPresented,
                backdropCaptureEnabled = false,
                companion = true,
            )
            override fun dispatchWindowInsets() {
                lastWindowInsets?.let(::dispatchWindowInsetsToAttachedEngineViews)
            }
            override fun closeEngineSession(tabId: String) = closeBrowserEngineSession(tabId)
            override fun ensureEngineSession(tabId: String): AndroidBrowserEngineSessionPort = browserEngineSessionFor(tabId)
            override fun markTabStoppedLoading(tabId: String) = updateTab(tabId) { it.copy(isLoading = false) }
            override fun bumpEngineViewRevision() {
                engineViewRevision++
            }
            override fun extraProtectedResidentTabIds(): Set<String> =
                this@BrowserController.extraProtectedResidentTabIds()
            override fun postToMainThread(task: () -> Unit) {
                mainHandler.post(task)
            }
            override fun postDelayed(task: Runnable, delayMillis: Long) {
                mainHandler.postDelayed(task, delayMillis)
            }
            override fun removeCallbacks(task: Runnable) = mainHandler.removeCallbacks(task)
        },
        nowElapsedRealtime = SystemClock::elapsedRealtime,
    )

    val splitView: SplitViewController
        get() = splitSessionCoordinator.splitView
    internal val temporarySiteExceptions
        get() = privacyCoordinator.temporarySiteExceptions
    internal var permanentSiteExceptions: Map<String, Set<String>>
        get() = privacyCoordinator.permanentSiteExceptions
        set(value) {
            privacyCoordinator.permanentSiteExceptions = value
        }
    internal var siteExceptionRevision: Int
        get() = privacyCoordinator.siteExceptionRevision
        set(value) {
            privacyCoordinator.siteExceptionRevision = value
        }
    internal val siteProtection = BrowserSiteProtection(this)

    val selectedTab: BrowserTab
        get() = tabs.firstOrNull { it.id == selectedTabId }
            ?: activeTabs.firstOrNull()
            ?: tabs.first()

    internal val selectedUserScriptMenuCommands: List<UserScriptMenuCommand>
        get() = extensionCoordinator.selectedUserScriptMenuCommands

    internal fun invokeUserScriptMenuCommand(command: UserScriptMenuCommand) =
        extensionCoordinator.invokeUserScriptMenuCommand(command)

    val activeTabs: List<BrowserTab>
        get() = tabs.filter { tab ->
            tab.profileId == activeProfileId && tab.id !in transientPopupTabIds
        }.let { activeTabs ->
            if (automaticTabSortingEnabled) {
                TabAutoSortingRules.orderedTabs(activeTabs, selectedTabId)
            } else {
                activeTabs
            }
        }

    private val localProfiles: List<BrowserProfile>
        get() = profiles.filterNot(BrowserProfile::isSynced)

    val localBrowserProfiles: List<BrowserProfile>
        get() = localProfiles

    private fun profileForId(profileId: String): BrowserProfile? =
        profiles.firstOrNull { it.id == profileId }

    private fun isSyncedProfile(profileId: String): Boolean =
        profiles.any { it.id == profileId && it.isSynced }

    private fun syncTargetDeviceId(profileId: String): String? {
        profiles.firstOrNull { it.id == profileId }?.syncedDeviceId?.let { return it }
        val state = syncState
        val currentDeviceId = state.currentDeviceId ?: return null
        val configuredProfileId = state.settings?.localProfileId
            ?.takeIf { candidate -> localProfiles.any { it.id == candidate } }
            ?: activeProfileId.takeIf { candidate -> localProfiles.any { it.id == candidate } }
            ?: localProfiles.firstOrNull()?.id
        return currentDeviceId.takeIf { configuredProfileId == profileId }
    }

    private fun isSyncTargetProfile(profileId: String): Boolean =
        syncTargetDeviceId(profileId) != null

    /** A local workspace this device syncs as; it can't be deleted while it is bound. */
    fun isBoundSyncProfile(profileId: String): Boolean =
        !isSyncedProfile(profileId) && syncTargetDeviceId(profileId) != null

    val canToggleSelectedDomainMute: Boolean
        get() = supportsPageContentActions && canToggleDomainMute(selectedTabId)

    val isSelectedDomainMuted: Boolean
        get() = isDomainMuted(selectedTabId)

    val canToggleSelectedDesktopView: Boolean
        get() = canToggleDesktopView(selectedTabId)

    val isSelectedDesktopView: Boolean
        get() = isDesktopView(selectedTabId)

    val canCreatePrivateTabInActiveProfile: Boolean
        get() = canOpenLinkInPrivate

    val canSnoozeSelectedTab: Boolean
        get() = selectedTab.url != BLANK_URL && canSnoozeTab(selectedTab.id)

    /** Whether [snoozeTab] may store the tab at all: not private, synced or session-only. */
    fun canSnoozeTab(tabId: String): Boolean = tabs.firstOrNull { it.id == tabId }
        ?.let { tab -> !tab.isIncognito && !isSyncedProfile(tab.profileId) && !isSessionEphemeralTab(tab.id) } == true

    fun canToggleDomainMute(tabId: String): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        val pageUrl = pageUrls[tabId] ?: tab.url
        return isDomainMuteSupported && DomainMuteRules.domainForUrl(pageUrl) != null
    }

    fun isDomainMuted(tabId: String): Boolean {
        siteExceptionRevision
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        return isDomainMuted(tab, pageUrls[tabId] ?: tab.url)
    }

    fun canToggleAlwaysBlockPopups(tabId: String): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        val pageUrl = pageUrls[tabId] ?: tab.url
        return PopupSiteRules.domainForUrl(pageUrl) != null
    }

    fun isAlwaysBlockPopupsEnabled(tabId: String): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        return isAlwaysBlockPopupsEnabled(tab, pageUrls[tabId] ?: tab.url)
    }

    fun canToggleDesktopView(tabId: String): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        val pageUrl = pageUrls[tabId] ?: tab.url
        return DesktopSiteRules.domainForUrl(pageUrl) != null
    }

    fun isDesktopView(tabId: String): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        return isDesktopView(tab, pageUrls[tabId] ?: tab.url)
    }

    fun permissionRadarSnapshot(
        tabId: String = selectedTabId,
        requestedOrigin: String? = null,
    ): PermissionRadarSnapshot = downloadsCoordinator.permissionRadarSnapshot(tabId, requestedOrigin)

    fun hasPermissionActivity(tabId: String = selectedTabId): Boolean =
        downloadsCoordinator.hasPermissionActivity(tabId)

    fun setSitePermissionDecision(
        tabId: String,
        origin: String,
        permission: SitePermission,
        decision: SitePermissionDecision,
    ): Boolean = downloadsCoordinator.setSitePermissionDecision(tabId, origin, permission, decision)

    fun resetSitePermissions(tabId: String, origin: String): Boolean =
        downloadsCoordinator.resetSitePermissions(tabId, origin)

    fun respondToPermissionPrompt(promptId: Long, choice: PermissionPromptChoice) =
        downloadsCoordinator.respondToPermissionPrompt(promptId, choice)

    fun onPermissionPromptShown(promptId: Long) =
        downloadsCoordinator.onPermissionPromptShown(promptId)

    fun respondToHttpAuthPrompt(promptId: Long, username: String, password: String) =
        downloadsCoordinator.respondToHttpAuthPrompt(promptId, username, password)

    fun cancelHttpAuthPrompt(promptId: Long) =
        downloadsCoordinator.cancelHttpAuthPrompt(promptId)

    fun confirmWebPrompt(promptId: Long, value: String? = null) =
        downloadsCoordinator.confirmWebPrompt(promptId, value)

    fun cancelWebPrompt(promptId: Long) = downloadsCoordinator.cancelWebPrompt(promptId)

    fun onRuntimePermissionResult(results: Map<String, Boolean>) =
        downloadsCoordinator.onRuntimePermissionResult(results)

    fun onFileChooserResult(resultCode: Int, data: Intent?) =
        downloadsCoordinator.onFileChooserResult(resultCode, data)

    fun privacySnapshot(tabId: String): PrivacyXRaySnapshot =
        privacyCoordinator.privacySnapshot(tabId)

    fun siteCertificate(tabId: String): SiteCertificate? = browserEngineSessions[tabId]?.siteCertificate()

    fun filterRule(ruleId: String): CandyRule? = filterBook.find(ruleId)

    fun filterRulesFor(tabId: String): List<CandyRule> =
        filterBook.rulesFor(isPrivate = tabs.firstOrNull { it.id == tabId }?.isIncognito == true)

    fun filterSubscriptionRulesFor(tabId: String): List<CandyRule> =
        filterBook.subscriptionRulesFor(isPrivate = tabs.firstOrNull { it.id == tabId }?.isIncognito == true)

    fun filterStudioTestUrl(tabId: String): String =
        pageUrls[tabId] ?: tabs.firstOrNull { it.id == tabId }?.url.orEmpty()

    fun testFilterRule(tabId: String, requestHostOrUrl: String): CandyRuleDecision? {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return null
        val requestUrl = if (CandyHostCanonicalizer.webHost(requestHostOrUrl) != null) {
            requestHostOrUrl
        } else {
            CandyHostCanonicalizer.canonicalHost(requestHostOrUrl)?.let { "https://$it/" }
                ?: return null
        }
        return matcherFor(tab.isIncognito).decide(
            requestUrl = requestUrl,
            pageUrl = filterStudioTestUrl(tabId),
            profileId = tab.profileId,
            isForMainFrame = false,
        )
    }

    fun siteProtectionState(tabId: String): SiteProtectionState =
        privacyCoordinator.siteProtectionState(tabId)

    fun addFilterRuleFromXRay(
        tabId: String,
        requestHost: String,
        action: CandyRuleAction,
        siteScoped: Boolean,
    ): CandyRule? {
        if (action == CandyRuleAction.Cosmetic) return null
        val tab = tabs.firstOrNull { it.id == tabId } ?: return null
        val safeRequestHost = CandyHostCanonicalizer.canonicalHost(requestHost) ?: return null
        val firstPartyHost = if (siteScoped) {
            val pageHost = CandyHostCanonicalizer.webHost(filterStudioTestUrl(tabId)) ?: return null
            CandyPublicSuffixRules.registrableDomain(pageHost) ?: return null
        } else {
            null
        }
        val candidate = CandyRule.new(
            action = action,
            kind = if (siteScoped) CandyRuleKind.HostPair else CandyRuleKind.RequestHost,
            requestHost = safeRequestHost,
            firstPartyHost = firstPartyHost,
            group = activity.getString(
                if (tab.isIncognito) R.string.filter_group_private else R.string.filter_group_xray,
            ),
            origin = CandyRuleOrigin.PrivacyXRay,
        )
        return addFilterRule(candidate, temporary = tab.isIncognito)
    }

    fun addFilterRule(candidate: CandyRule, temporary: Boolean = selectedTab.isIncognito): CandyRule? =
        filterBook.add(candidate, temporary)

    fun setFilterRuleActive(ruleId: String, active: Boolean): Boolean = filterBook.setActive(ruleId, active)

    fun updateFilterRule(candidate: CandyRule): CandyRule? = filterBook.update(candidate)

    fun deleteFilterRule(ruleId: String): Boolean {
        if (!filterBook.delete(ruleId)) return false
        privacySnapshots.replaceAll { _, snapshot ->
            snapshot.copy(
                domains = snapshot.domains.map { domain ->
                    if (domain.ruleDecision?.ruleId == ruleId) {
                        domain.copy(
                            ruleDecision = domain.ruleDecision.copy(
                                label = activity.getString(R.string.filter_rule_deleted),
                            ),
                        )
                    } else {
                        domain
                    }
                },
            )
        }
        return true
    }

    fun importFilterRules(text: String): CandyRulePreview = CandyRuleImport.parse(text)

    fun applyFilterImport(preview: CandyRulePreview): Int =
        filterBook.applyImport(preview, profiles.map(BrowserProfile::id), temporary = selectedTab.isIncognito)

    fun applyFilterSubscription(sourceUrl: String, preview: CandyRulePreview): Int =
        filterBook.applySubscription(
            sourceUrl = sourceUrl,
            preview = preview,
            profileIds = profiles.map(BrowserProfile::id),
            temporary = selectedTab.isIncognito,
        )

    fun exportFilterRules(): String = filterBook.export()

    internal fun onFirstFrameRendered() {
        startupCoordinator.onFirstFrameRendered(::persist) { browserEngineSessionFactory }
        SignedListOtaScheduler.scheduleIfNeeded(activity.applicationContext)
    }

    private fun retainedSessionStateTabIds(): Set<String> =
        (tabs.asSequence() + unreadableWorkspaceTabs + snoozedTabs.asSequence().map(SnoozedTab::tab))
            .filterNot(BrowserTab::isIncognito)
            .mapTo(linkedSetOf(), BrowserTab::id)

    private fun attachEngineFactory(factory: AndroidBrowserEngineFactory) {
        extensionCoordinator.attachExtensionHost(factory)
        startupCoordinator.attachEngine(factory.asPolicyTarget())
    }

    init {
        downloadsCoordinator.clearOrphansAsync()
        extensionCoordinator.loadInitialUserScripts()
        webRtcProtectionMode = store.loadWebRtcProtectionMode()
        privacySignalSettings = store.loadPrivacySignalSettings()
        isAutoDeAmpEnabled = store.loadAutoDeAmpEnabled()
        dnsOverHttpsSettings = store.loadDnsOverHttpsSettings()
        httpsOnlyMode = store.loadHttpsOnlyMode()
        val nowMillis = System.currentTimeMillis()
        blockerSettings = workerSettings
        inactiveTabLifetime = store.loadInactiveTabLifetime()
        searxngSettings = store.loadSearxngSettings()
        residentTabLimit = store.loadResidentTabLimit()
        searchEngine = store.loadSearchEngine()
        pageTranslationProvider = store.loadPageTranslationProvider()
        linkLongPressAction = store.loadLinkLongPressAction()
        linkPeekActionLayout = store.loadLinkPeekActionLayout()
        browserMenuLayout = store.loadBrowserMenuLayout()
        isAiModeToggleVisible = store.loadAiModeToggleVisible()
        recall.restore(store.loadRecallEnabled())
        historyRecordingMode = historyRepository.recordingMode()
        if (!isRecallEnabled) recallRepository.clearAsync()
        searchSuggestionProvider = store.loadSearchSuggestionProvider(
            fallback = defaultSearchSuggestionProvider(),
        )
        isHistorySuggestionsEnabled = store.loadHistorySuggestionsEnabled()
        dismissResistancePercent = store.loadDismissResistancePercent()
        tabOverviewMode = store.loadTabOverviewMode()
        tabStackFolderMode = store.loadTabStackFolderMode()
        tabListStartsAtBottom = store.loadTabListStartsAtBottom()
        automaticTabSortingEnabled = store.loadAutomaticTabSortingEnabled()
        isClosedTabUndoEnabled = store.loadClosedTabUndoEnabled()
        addressBar.restore()
        isExternalLinkPreviewEnabled = store.loadExternalLinkPreviewEnabled()
        externalAppLinkHandling = store.loadExternalAppLinkHandling()
        isFullImmersiveModeEnabled = store.loadFullImmersiveModeEnabled()
        isStartupAnimationEnabled = store.loadStartupAnimationEnabled()
        isHttpPasswordAutofillEnabled = store.loadHttpPasswordAutofillEnabled()
        isOpenHomeOnStartupEnabled = store.loadOpenHomeOnStartupEnabled()
        isScrollBarEnabled = store.loadScrollBarEnabled()
        inlineMediaPlayerMode = store.loadInlineMediaPlayerMode()
        isDeveloperOptionsUnlocked = store.loadDeveloperOptionsUnlocked()
        developerSettings = store.loadDeveloperSettings()
        publishBrowserChromeScrollDispatchMode(
            developerSettings.browserChromeScrollDispatchMode,
        )
        isProfileIsolationSupportedState = usesGeckoEngine ||
            SystemWebViewBrowserEngineFactory.supportsMultiProfile()
        isVideoAutoplayBlocked =
            isVideoAutoplayBlockingSupported && store.loadVideoAutoplayBlocked()
        appearanceSettings = store.loadAppearanceSettings()
        downloadSettings = store.loadDownloadSettings()
        downloadsCoordinator.refreshManagers()
        store.clearLegacyWebContentEdgeToEdgePreference()
        profilesEnabled = store.loadProfilesEnabled()
        isDefaultBrowser = DefaultBrowserRole.isHeld(activity)
        val storedProfiles = StartupTimeline.section("LoadProfiles") { store.loadStoredProfiles() }
        val restoredActiveProfileId = storedProfiles.activeProfileId
        profiles += storedProfiles.profiles.take(MAX_PROFILES)
        profileLock.restore()
        val restoredProfileIds = profiles.mapTo(mutableSetOf(), BrowserProfile::id)
        capsuleLibrary.restore(restoredProfileIds, storedProfiles.hasUnreadableEntries)
        if (!storedProfiles.hasUnreadableEntries) {
            privacyCoordinator.pruneForRestoredProfiles(restoredProfileIds)
        }
        siteDomainSettings.forEach { it.keepProfiles(restoredProfileIds, storedProfiles.hasUnreadableEntries) }
        startupCoordinator.seedInitialEnginePolicies(
            blockThirdPartyCookies = workerSettings.blockThirdPartyCookies,
            webRtcProtectionMode = webRtcProtectionMode,
            dnsOverHttpsSettings = dnsOverHttpsSettings,
            httpsOnlyMode = httpsOnlyMode,
            globalPrivacyControlEnabled = privacySignalSettings.globalPrivacyControlEnabled,
            fingerprintingExceptions = privacyCoordinator.fingerprintingExceptionHosts(),
            webContentColorScheme = appearanceSettings.appearanceMode.toEngineColorScheme(),
            forceDarkWebsites = appearanceSettings.forceDarkWebsites,
            webContentFontSizeFactor = appearanceSettings.webContentFontSizePercent / 100f,
        )
        activeProfileId = if (profilesEnabled) {
            restoredActiveProfileId.takeIf { id -> profiles.any { it.id == id } }
        } else {
            null
        } ?: profiles.first().id
        val configuredWallpapers = profiles.flatMapTo(hashSetOf()) { profile ->
            buildList {
                if (profile.newTabWallpaper != null) {
                    add(profile.id to ProfileWallpaperTarget.NewTab)
                }
                if (profile.tabSwitcherWallpaper != null) {
                    add(profile.id to ProfileWallpaperTarget.TabSwitcher)
                }
            }
        }
        profileWallpaperExecutor.executeIfRunning {
            profileWallpaperStore.migrateLegacy(
                configuredWallpapers.mapTo(hashSetOf()) { (profileId, _) -> profileId },
            )
            profileWallpaperStore.cleanup(configuredWallpapers)
        }
        profileWallpapers.refreshNewTab()
        val (restoredTabs, restoredSelection) = StartupTimeline.section("LoadTabs") { store.loadTabs(nowMillis) }
        StartupTimeline.section("LoadFavorites") { profileFavorites.select(activeProfileId) }
        StartupTimeline.section("RestoreEssentials") { essentials.restore() }
        StartupTimeline.section("RestoreProtectionReport") { protectionReport.restore() }
        val profileIds = profiles.mapTo(mutableSetOf(), BrowserProfile::id)
        val restoredOwners = WorkspaceRestoreRules.assignOwners(
            tabs = restoredTabs.take(MAX_TABS),
            profileIds = profileIds,
            fallbackProfileId = profiles.first().id,
            storedProfilesUnreadable = storedProfiles.hasUnreadableEntries,
        )
        tabs += restoredOwners.live
        unreadableWorkspaceTabs = restoredOwners.held
        if (activeTabs.isEmpty()) {
            val fallbackTab = newTabState(nowMillis = nowMillis)
            tabs += fallbackTab
            createdFallbackBlankTabId = fallbackTab.id
        }
        val rememberedSelection = profiles.first { it.id == activeProfileId }.selectedTabId
        selectedTabId = rememberedSelection
            ?.takeIf { id -> activeTabs.any { it.id == id } }
            ?: restoredSelection?.takeIf { id -> activeTabs.any { it.id == id } }
            ?: activeTabs.first().id
        rememberSelectedTab(activeProfileId, selectedTabId)
        if (
            staleTabIds(nowMillis).isNotEmpty() &&
            InactiveTabArchiveRules.applies(inactiveTabLifetime, inactiveTabArchive.enabled)
        ) {
            deferredStaleTabPrunePending = true
        } else {
            pruneStaleTabs(nowMillis, persistChanges = false)
        }
        touchTab(selectedTabId, nowMillis)
        tabStacks += store.loadTabStacks(tabs)
        restorePersistedPreviews()
        tabFavicons.restore(
            tabs.asSequence().filterNot(BrowserTab::isIncognito).mapTo(linkedSetOf(), BrowserTab::id),
        )
        SnoozeRuntimeRegistry.register(snoozeRestoreCallback)
        PrivateTabsRuntimeRegistry.register(closeAllPrivateTabsCallback)
        activity.window?.decorView?.let { decorView ->
            decorView.doOnPreDraw { decorView.postOnAnimation { if (!destroyed) onFirstFrameRendered() } }
        }
        startupCoordinator.startBackgroundLoads(
            usesGeckoEngine = usesGeckoEngine,
            loadFilterRules = candyRuleRepository::load,
            applyFilterRules = { loadedRules ->
                if (loadedRules.isNotEmpty() && filterRules.isEmpty()) {
                    filterRules += loadedRules
                    rebuildCandyMatcher()
                    if (usesGeckoEngine && browserEngineSessions.isNotEmpty()) {
                        browserEngineSessions.forEach { (tabId, session) ->
                            geckoPrivacyPolicyFor(tabId)?.let(session::updatePrivacyPolicy)
                        }
                    }
                }
            },
            loadSnoozedTabs = snoozedTabStore::load,
            applySnoozedTabs = { loadedSnoozed ->
                if (loadedSnoozed.isNotEmpty() && snoozedTabs.isEmpty()) {
                    snoozedTabs += loadedSnoozed
                    restoreDueSnoozedTabs(System.currentTimeMillis())
                }
            },
            processPendingTrailRedactions = candyTrailRepository::processPendingRedactions,
            pruneGeckoSessionStates = { splitSessionCoordinator.pruneGeckoStates(retainedSessionStateTabIds()) },
            pruneWebViewSessionStates = { splitSessionCoordinator.pruneWebViewStates(retainedSessionStateTabIds()) },
            onSnoozedAndTrailsSettled = {
                if (deferredStaleTabPrunePending) {
                    deferredStaleTabPrunePending = false
                    pruneStaleTabs(System.currentTimeMillis(), persistChanges = true)
                }
                restorePersistedCandyTrails()
                snoozeScheduler.schedule(snoozedTabs, System.currentTimeMillis())
            },
            loadHistory = historyRepository::snapshot,
            applyHistory = { loadedHistory ->
                if (loadedHistory.isNotEmpty() && history.isEmpty()) {
                    history += loadedHistory
                }
            },
        )
    }

    /** Split View's other tab in its own card; it stays active while the selected tab is too. */
    fun attachSplitCompanionView(
        container: FrameLayout,
        onContentPresented: (String) -> Unit,
    ): View? = splitSessionCoordinator.attachSplitCompanionView(container, onContentPresented)

    /** Follows the screen: the companion pane plays while the activity is in front. */
    fun setSplitCompanionActive(active: Boolean) =
        splitSessionCoordinator.setSplitCompanionActive(active)

    private val isSplitCompanionLocked: Boolean
        get() = splitSessionCoordinator.isSplitCompanionLocked

    /** Opens Split View next to [companionTabId], or the most recent other page. */
    fun openSplitView(companionTabId: String? = null): Boolean =
        splitSessionCoordinator.openSplitView(companionTabId)

    fun restoreSplitView(companionTabId: String?): Boolean =
        splitSessionCoordinator.restoreSplitView(companionTabId)

    fun activateSplitCompanion() = splitSessionCoordinator.activateSplitCompanion()

    fun updateSplitCompanionFrame(frame: BrowserContentFrame) =
        splitSessionCoordinator.updateSplitCompanionFrame(frame)

    private fun backdropBlurRegionFor(tabId: String): BrowserBackdropBlurRegion? =
        selectedBrowserBackdropBlurRegion.takeIf { tabId == selectedTabId }

    fun attachSelectedBrowserEngineView(
        container: FrameLayout,
        backdropCaptureEnabled: Boolean = false,
        onContentPresented: ((String) -> Unit)? = null,
    ): View? {
        if (browsingDataClearPending || isActiveProfileLocked) {
            container.removeAllViews()
            return null
        }
        return attachSelectedGeckoView(
            container = container,
            onContentPresented = onContentPresented,
            backdropCaptureEnabled = backdropCaptureEnabled,
        )
    }

    internal fun requestSelectedBrowserEngineFocus(): Boolean {
        if (browserChromeOwnsIme) return false
        val binding = selectedAttachedBrowserEngineBinding() ?: return false
        val selectedView = binding.view
        if (selectedView.hasFocus()) return false
        return binding.session.requestEngineFocus(selectedView)
    }

    internal fun dispatchGenericMotionEventToSelectedBrowserEngine(
        event: MotionEvent,
    ): Boolean {
        val binding = selectedAttachedBrowserEngineBinding() ?: return false
        return binding.session.dispatchEngineGenericMotionEvent(binding.view, event)
    }

    internal fun replayFirstKeyStrokeToSelectedBrowserEngine(event: KeyEvent): Boolean {
        val binding = selectedAttachedBrowserEngineBinding() ?: return false
        val selectedView = binding.view
        val downEvent = KeyEvent(event)
        val upEvent = KeyEvent.changeAction(event, KeyEvent.ACTION_UP)
        selectedView.postOnAnimation {
            binding.session.dispatchEngineKeyEvent(selectedView, downEvent)
            binding.session.dispatchEngineKeyEvent(selectedView, upEvent)
        }
        return true
    }

    private fun selectedAttachedBrowserEngineBinding(): GeckoViewBinding? = geckoViewBindings.values
        .firstOrNull { binding -> binding.tabId == selectedTabId }
        ?.takeIf { binding -> binding.view.isAttachedToWindow }

    /** Attaches the selected tab, or with [companion] Split View's other tab, to [container]. */
    private fun attachSelectedGeckoView(
        container: FrameLayout,
        onContentPresented: ((String) -> Unit)?,
        backdropCaptureEnabled: Boolean,
        companion: Boolean = false,
    ): View? {
        val tabId = if (companion) {
            splitView.companionTabId ?: return null.also { detachBrowserEngineView(container) }
        } else {
            selectedTabId
        }
        if (crashedTabs.isCrashed(tabId)) return null.also { detachBrowserEngineView(container) }
        val selectedSessionIsBeingReleased =
            browserEngineSessions[tabId] in geckoViewSessionsBeingReleased
        if (isGeckoViewBindingMutationInProgress || selectedSessionIsBeingReleased) {
            if (!isGeckoViewBindingMutationInProgress || container !in geckoViewMutationHosts) {
                scheduleGeckoViewAttachRetry(
                    container = container,
                    onContentPresented = onContentPresented,
                    backdropCaptureEnabled = backdropCaptureEnabled,
                )
            }
            val binding = geckoViewBindings[container]
            return binding?.view?.takeIf { view -> binding.tabId == tabId && view.parent === container }
        }
        isGeckoViewBindingMutationInProgress = true
        geckoViewMutationHosts += container
        return try {
            attachSelectedGeckoViewOnce(
                container = container,
                onContentPresented = onContentPresented,
                backdropCaptureEnabled = backdropCaptureEnabled,
                tabId = tabId,
            )?.also {
                // A session made at attach starts inactive: run it as tab selection does (#123, H7).
                if (isActivityResumed && (companion || externalLinkPreviewState == null && !isSelectedContentLocked)) {
                    browserEngineSessions[tabId]?.setActive(true)
                }
            }
        } finally {
            geckoViewMutationHosts.clear()
            isGeckoViewBindingMutationInProgress = false
        }
    }

    private fun scheduleGeckoViewAttachRetry(
        container: FrameLayout,
        onContentPresented: ((String) -> Unit)?,
        backdropCaptureEnabled: Boolean,
    ) {
        val pending = pendingGeckoViewAttachRetries[container]
        val retryToken = pending?.token ?: Any()
        pendingGeckoViewAttachRetries[container] = PendingGeckoViewAttach(
            token = retryToken,
            onContentPresented = onContentPresented,
            backdropCaptureEnabled = backdropCaptureEnabled,
        )
        if (pending != null) return
        container.post {
            val request = pendingGeckoViewAttachRetries[container]
                ?.takeIf { candidate -> candidate.token === retryToken }
                ?: return@post
            pendingGeckoViewAttachRetries.remove(container)
            if (!destroyed && container.isAttachedToWindow) {
                attachSelectedGeckoView(
                    container = container,
                    onContentPresented = request.onContentPresented,
                    backdropCaptureEnabled = request.backdropCaptureEnabled,
                    companion = container === splitSessionCoordinator.splitCompanionContainer,
                )
            }
        }
    }

    private fun attachSelectedGeckoViewOnce(
        container: FrameLayout,
        onContentPresented: ((String) -> Unit)?,
        backdropCaptureEnabled: Boolean,
        tabId: String,
    ): View? {
        fun awaitContent(binding: GeckoViewBinding) {
            if (onContentPresented == null) return
            binding.session.awaitContentPresented {
                container.post {
                    if (
                        geckoViewBindings[container] === binding &&
                        binding.tabId == tabId &&
                        binding.view.parent === container
                    ) {
                        onContentPresented(binding.tabId)
                    }
                }
            }
        }

        val current = geckoViewBindings[container]
        current
            ?.takeIf { binding -> binding.tabId == tabId }
            ?.session
            ?.let { session ->
                session.setBackdropCaptureEnabled(backdropCaptureEnabled)
                session.setBackdropBlurRegion(backdropBlurRegionFor(tabId))
            }
        if (current?.tabId == tabId && current.view.parent === container) {
            runPendingInitialNavigationWhenViewReady(current)
            awaitContent(current)
            return current.view
        }
        val presentation = mediaCoordinator.geckoMediaPresentation
        val presentationHost = fullscreenVideoState?.host
        if (
            current?.view === presentation?.view &&
            presentationHost == FullscreenVideoHost.Overlay
        ) {
            return current?.view
        }
        if (
            presentation?.tabId == tabId &&
            presentationHost == FullscreenVideoHost.Overlay
        ) {
            container.removeAllViews()
            return null
        }
        if (
            presentation?.tabId == tabId &&
            presentationHost == FullscreenVideoHost.BrowserViewport
        ) {
            val transferablePresentation = geckoViewBindings.entries.firstOrNull { (_, binding) ->
                binding.tabId == tabId &&
                    binding.session === presentation.session &&
                    binding.view === presentation.view
            }
            if (transferablePresentation != null) {
                val binding = transferablePresentation.value
                current?.takeIf { currentBinding -> currentBinding.view !== binding.view }
                    ?.let { currentBinding ->
                        geckoViewBindings.remove(container)
                        releaseGeckoView(currentBinding.session, currentBinding.view)
                    }
                binding.view.removeFromParentWithoutFocusHandoff()
                geckoViewBindings.remove(transferablePresentation.key)
                container.removeAllViews()
                container.addView(
                    binding.view,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
                geckoViewBindings[container] = binding
                dispatchCurrentWindowInsets(binding.view, binding.tabId)
                runPendingInitialNavigationWhenViewReady(binding)
                awaitContent(binding)
                return binding.view
            }
        }
        if (current?.tabId == tabId && current.view.parent == null) {
            container.removeAllViews()
            attachGeckoViewBinding(container, current)
            dispatchCurrentWindowInsets(current.view, current.tabId)
            runPendingInitialNavigationWhenViewReady(current)
            awaitContent(current)
            return current.view
        }
        current?.let { binding ->
            releaseGeckoView(binding.session, binding.view)
            geckoViewBindings.remove(container)
        }
        container.removeAllViews()
        val engineSession = browserEngineSessionFor(tabId)
        engineSession.setBackdropCaptureEnabled(backdropCaptureEnabled)
        engineSession.setBackdropBlurRegion(backdropBlurRegionFor(tabId))
        val transferable = geckoViewBindings.entries.firstOrNull { (host, binding) ->
            host !== container &&
                binding.tabId == tabId &&
                binding.session === engineSession &&
                binding.view !== mediaCoordinator.geckoMediaPresentation?.view
        }
        if (transferable != null) {
            val sourceContainer = transferable.key
            val binding = transferable.value
            geckoViewMutationHosts += sourceContainer
            binding.view.removeFromParentWithoutFocusHandoff()
            geckoViewBindings.remove(sourceContainer)
            attachGeckoViewBinding(container, binding)
            dispatchCurrentWindowInsets(binding.view, binding.tabId)
            runPendingInitialNavigationWhenViewReady(binding)
            awaitContent(binding)
            return binding.view
        }
        val mediaPresentationOwnsRenderer = mediaCoordinator.geckoMediaPresentation?.let { presentation ->
            presentation.tabId == tabId &&
                presentation.session === engineSession &&
                geckoViewBindings.values.any { binding ->
                    binding.tabId == tabId &&
                        binding.session === engineSession &&
                        binding.view === presentation.view
                }
        } == true
        if (mediaPresentationOwnsRenderer) return null
        val view = engineSession.createView(container.context)
        val binding = GeckoViewBinding(
            tabId = tabId,
            session = engineSession,
            view = view,
        )
        attachGeckoViewBinding(container, binding)
        dispatchCurrentWindowInsets(view, tabId)
        runPendingInitialNavigationWhenViewReady(binding)
        awaitContent(binding)
        return view
    }

    private fun runPendingInitialNavigationWhenViewReady(binding: GeckoViewBinding) {
        val pending = pendingInitialBrowserEngineNavigations[binding.tabId]
            ?.takeIf { candidate -> candidate.session === binding.session }
            ?: return
        val command = pending.command ?: return
        pending.observeLayout(binding.view) { view ->
            if (
                pendingInitialBrowserEngineNavigations[binding.tabId] !== pending ||
                browserEngineSessions[binding.tabId] !== binding.session
            ) {
                pending.stopObservingLayout()
                return@observeLayout
            }
            if (
                !view.isAttachedToWindow ||
                view.width <= 0 ||
                view.height <= 0 ||
                geckoViewBindings.values.none { candidate -> candidate === binding }
            ) return@observeLayout
            removePendingInitialBrowserEngineNavigation(binding.tabId)
            pending.session.execute(command)
        }
    }

    private fun setPendingInitialBrowserEngineNavigation(
        tabId: String,
        pending: PendingInitialBrowserEngineNavigation,
    ) {
        pendingInitialBrowserEngineNavigations.put(tabId, pending)?.stopObservingLayout()
    }

    private fun removePendingInitialBrowserEngineNavigation(
        tabId: String,
    ): PendingInitialBrowserEngineNavigation? =
        pendingInitialBrowserEngineNavigations.remove(tabId)?.also { pending ->
            pending.stopObservingLayout()
        }

    /** Registers ownership before addView can synchronously re-enter Compose's AndroidView update. */
    private fun attachGeckoViewBinding(
        container: FrameLayout,
        binding: GeckoViewBinding,
    ) {
        geckoViewBindings[container] = binding
        try {
            container.addView(
                binding.view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        } catch (failure: RuntimeException) {
            if (geckoViewBindings[container] === binding) {
                geckoViewBindings.remove(container)
                releaseGeckoView(binding.session, binding.view)
            }
            throw failure
        }
    }

    private fun releaseGeckoView(
        session: AndroidBrowserEngineSessionPort,
        view: View,
    ) {
        geckoViewSessionsBeingReleased += session
        try {
            session.releaseView(view)
        } finally {
            geckoViewSessionsBeingReleased -= session
        }
    }

    fun onWindowInsetsChanged(insets: WindowInsetsCompat) {
        val previousInsets = lastWindowInsets
        lastWindowInsets = insets
        val isPageImeVisible = AddressBarAutoDockRules.shouldProbeForImeState(
            isImeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()),
            browserChromeOwnsIme = browserChromeOwnsIme,
        )
        val wasPageImeVisible = AddressBarAutoDockRules.shouldProbeForImeState(
            isImeVisible = previousInsets?.isVisible(WindowInsetsCompat.Type.ime()) == true,
            browserChromeOwnsIme = browserChromeOwnsIme,
        )
        if (isPageImeVisible) {
            addressBar.scheduleAutoDockProbe(
                tabId = selectedTab.id,
                url = selectedTab.url,
                requiresPageIme = true,
            )
        } else if (wasPageImeVisible) {
            addressBar.cancelAutoDockProbe()
        }
        if (
            browserChromeOwnsIme &&
            previousInsets != null &&
            hasSameNonImeInsets(previousInsets, insets)
        ) {
            return
        }
        // Compose owns the root inset listener. AndroidView children do not receive that
        // callback, so forward every change to the active engine views.
        dispatchWindowInsetsToAttachedEngineViews(insets)
        if (
            previousInsets?.getInsets(SAFE_AREA_INSET_TYPES)?.top !=
            insets.getInsets(SAFE_AREA_INSET_TYPES).top
        ) {
            refreshGeckoContentTopInsetPolicies()
        }
        if (
            FullscreenVideoRules.isMediaLayoutRestorationInsetReady(
                isImeVisible = insets.isVisible(WindowInsetsCompat.Type.ime()),
                isStatusBarVisible = insets.isVisible(WindowInsetsCompat.Type.statusBars()),
                statusBarTopInset = insets
                    .getInsets(WindowInsetsCompat.Type.statusBars())
                    .top,
            )
        ) {
            mediaCoordinator.startMediaLayoutRestoration()
        }
    }

    fun setBrowserChromeOwnsIme(ownsIme: Boolean) {
        if (browserChromeOwnsIme == ownsIme) return
        browserChromeOwnsIme = ownsIme
        if (ownsIme) {
            addressBar.cancelAutoDockProbe()
        } else if (isPageImeVisible()) {
            addressBar.scheduleAutoDockProbe(
                tabId = selectedTab.id,
                url = selectedTab.url,
                requiresPageIme = true,
            )
        }
        val insets = lastWindowInsets ?: return
        dispatchWindowInsetsToAttachedEngineViews(insets)
    }

    /**
     * Where the browser screen places the page card. Only the selected-tab host of the browser
     * screen is framed; fullscreen content, video and link previews stay edge to edge.
     */
    fun updateContentFrame(frame: BrowserContentFrame) {
        if (contentFrame == frame) return
        val topChanged = contentFrame.topPx != frame.topPx
        contentFrame = frame
        lastWindowInsets?.let(::dispatchWindowInsetsToAttachedEngineViews)
        // Page policies carry the top inset for the CSS and script safe-area fallbacks.
        if (topChanged) refreshGeckoContentTopInsetPolicies()
    }

    /** Whether the page card can grow under a compacting address bar without resizing the page. */
    val supportsDynamicContentFrame: Boolean
        get() = usesGeckoEngine

    /**
     * The bottom part of the page card the expanded address bar may cover, [maxPx] tall, and how
     * much of it it covers now. The engine keeps bottom-fixed page elements above [coveredPx].
     */
    fun updateContentFrameCoveredBottom(maxPx: Int, coveredPx: Int) {
        val max = maxPx.coerceAtLeast(0)
        val covered = coveredPx.coerceIn(0, max)
        if (contentFrameDynamicBottomPx == max && contentFrameCoveredBottomPx == covered) return
        contentFrameDynamicBottomPx = max
        contentFrameCoveredBottomPx = covered
        geckoViewBindings.values.forEach { binding ->
            if (binding.view.isAttachedToWindow) applyDynamicContentFrame(binding.view)
        }
    }

    private fun applyDynamicContentFrame(view: View) {
        val framed = view !== mediaCoordinator.geckoMediaPresentation?.view
        (view as? BrowserDynamicToolbarHost)?.updateDynamicToolbar(
            maxHeightPx = if (framed) contentFrameDynamicBottomPx else 0,
            coveredPx = if (framed) contentFrameCoveredBottomPx else 0,
        )
    }

    private fun dispatchWindowInsetsToAttachedEngineViews(insets: WindowInsetsCompat) {
        geckoViewBindings.values.forEach { binding ->
            if (binding.view.isAttachedToWindow) {
                applyGeckoWindowInsets(
                    view = binding.view,
                    tabId = binding.tabId,
                    insets = insets,
                    isInsideSafeDrawingHost = mediaCoordinator.isFullscreenVideoInsideSafeDrawingHost(binding.view),
                )
            }
        }
        geckoLinkPeekBindings.values.forEach { binding ->
            if (binding.view.isAttachedToWindow) {
                applyGeckoWindowInsets(
                    view = binding.view,
                    tabId = null,
                    insets = insets,
                    isInsideSafeDrawingHost = true,
                )
            }
        }
        externalLinkPreviewRuntime?.binding?.view
            ?.takeIf(View::isAttachedToWindow)
            ?.let { view -> applyGeckoWindowInsets(view, tabId = null, insets) }
    }

    fun detachBrowserEngineView(container: FrameLayout) {
        pendingGeckoViewAttachRetries.remove(container)
        if (isGeckoViewBindingMutationInProgress) {
            if (container !in geckoViewMutationHosts) {
                mainHandler.post { if (!destroyed) detachBrowserEngineView(container) }
            }
            return
        }
        isGeckoViewBindingMutationInProgress = true
        geckoViewMutationHosts += container
        try {
            val binding = geckoViewBindings[container]
            if (binding?.view === mediaCoordinator.geckoMediaPresentation?.view) {
                container.removeAllViews()
                return
            }
            geckoViewBindings.remove(container)?.let { detached ->
                releaseGeckoView(detached.session, detached.view)
            }
            container.removeAllViews()
        } finally {
            geckoViewMutationHosts.clear()
            isGeckoViewBindingMutationInProgress = false
        }
    }

    internal fun fullscreenVideoPlacement(
        videoOnlyPresentation: Boolean,
    ): FullscreenVideoPlacement? = mediaCoordinator.fullscreenVideoPlacement(videoOnlyPresentation)

    internal fun attachFullscreenVideoView(
        container: FrameLayout,
        isInsideSafeDrawingHost: Boolean = false,
    ) = mediaCoordinator.attachFullscreenVideoView(container, isInsideSafeDrawingHost)

    internal fun detachFullscreenVideoView(container: FrameLayout) =
        mediaCoordinator.detachFullscreenVideoView(container)

    internal fun minimizeFullscreenVideo() = mediaCoordinator.minimizeFullscreenVideo()

    internal fun expandFullscreenVideo() = mediaCoordinator.expandFullscreenVideo()

    internal fun exitFullscreenVideo() = mediaCoordinator.exitFullscreenVideo()

    internal fun exitSelectedWebContentFullscreen(): Boolean =
        mediaCoordinator.exitSelectedWebContentFullscreen()

    internal fun openInlineMediaPlayer(requestedIdentity: GeckoInlineVideoIdentity? = null) =
        mediaCoordinator.openInlineMediaPlayer(requestedIdentity)

    internal fun prepareForPictureInPicture(
        onPrepared: ((FullscreenVideoBounds?) -> Unit)? = null,
    ) = mediaCoordinator.prepareForPictureInPicture(onPrepared)

    fun cancelPictureInPictureTransition(onPresentationRestored: () -> Unit = {}) =
        mediaCoordinator.cancelPictureInPictureTransition(onPresentationRestored)

    fun onPictureInPictureModeChanged(inPictureInPicture: Boolean) =
        mediaCoordinator.onPictureInPictureModeChanged(inPictureInPicture)

    fun completePictureInPictureReturn(onPresentationRestored: () -> Unit = {}) =
        mediaCoordinator.completePictureInPictureReturn(onPresentationRestored)

    /** Builds an ephemeral Gecko renderer without registering a tab or writing history. */
    internal fun createLinkPeekPreviewView(
        url: String,
        onProgressChanged: (Int) -> Unit,
        onCommittedUrlChanged: (String) -> Unit,
        onStatusChanged: (LinkPeekPreviewStatus) -> Unit = {},
        onTitleChanged: (String?) -> Unit = {},
    ): View {
        val safeUrl = requireNotNull(BrowserUriPolicy.normalizeHttpUrl(url))
        val sourceTab = tabs.first { it.id == selectedTabId }
        val decision = LinkPeekPreviewRules.navigationDecision(safeUrl, dangerousSites::check)
        if (decision is LinkPeekNavigationDecision.Block) {
            // Nothing loads: no engine session, only the card's warning.
            mainHandler.post { onStatusChanged(LinkPeekPreviewStatus.Blocked(decision.site)) }
            return View(activity)
        }
        return createGeckoLinkPeekPreview(
            sourceTab = sourceTab,
            url = safeUrl,
            onProgressChanged = onProgressChanged,
            onCommittedUrlChanged = onCommittedUrlChanged,
            onStatusChanged = onStatusChanged,
            onTitleChanged = onTitleChanged,
        )
    }

    fun releaseLinkPeekPreviewView(view: View) {
        geckoLinkPeekBindings.remove(view)?.let { binding ->
            releaseGeckoView(binding.session, binding.view)
            binding.session.execute(BrowserEngineCommands.close())
            return
        }
    }

    private fun createGeckoLinkPeekPreview(
        sourceTab: BrowserTab,
        url: String,
        onProgressChanged: (Int) -> Unit,
        onCommittedUrlChanged: (String) -> Unit,
        onStatusChanged: (LinkPeekPreviewStatus) -> Unit,
        onTitleChanged: (String?) -> Unit,
    ): View {
        val previewTabId = "link-peek-${++nextGeckoLinkPeekId}"
        var binding: GeckoLinkPeekBinding? = null
        val initialContext = protectionRequestContextFor(sourceTab, url)
        lateinit var session: AndroidBrowserEngineSessionPort
        session = browserEngineSessionFactory.create(
            tabId = previewTabId,
            profileId = sourceTab.profileId,
            isolationEnabled = profileForId(sourceTab.profileId)?.isolationEnabled == true,
            isPrivate = sourceTab.isIncognito,
            contentKind = BrowserEngineContentKind.LinkPeek,
            privacyPolicy = geckoPrivacyPolicyFor(
                tab = sourceTab,
                pageUrl = url,
                context = initialContext,
            ),
            privacyEventSink = GeckoPrivacyEventSink { },
            eventSink = { event ->
                event.address?.let(BrowserUriPolicy::normalizeHttpUrl)?.let { committedUrl ->
                    binding?.committedUrl = committedUrl
                    binding?.title = event.title?.takeIf(String::isNotBlank)
                    session.setDesktopMode(isDesktopView(sourceTab, committedUrl))
                    session.updatePrivacyPolicy(
                        geckoPrivacyPolicyFor(
                            tab = sourceTab,
                            pageUrl = committedUrl,
                            context = protectionRequestContextFor(sourceTab, committedUrl),
                        ),
                    )
                    onCommittedUrlChanged(committedUrl)
                }
                binding?.let { it.moveTo(LinkPeekPreviewRules.statusAfter(it.status, event, it.committedUrl)) }
                when (event.type) {
                    BrowserEngineEventType.NavigationStarted -> {
                        binding?.isLoading = true
                        binding?.progress = 0
                        onProgressChanged(0)
                    }
                    BrowserEngineEventType.NavigationCommitted,
                    BrowserEngineEventType.NavigationFailed,
                    BrowserEngineEventType.Crashed,
                    BrowserEngineEventType.Closed,
                    -> {
                        binding?.isLoading = false
                        binding?.progress = 100
                        onProgressChanged(100)
                    }
                    BrowserEngineEventType.StateChanged -> Unit
                }
            },
        )
        val view = session.createView(activity).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            isEnabled = false
            isLongClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        session.setVideoAutoplayBlocked(isVideoAutoplayBlocked)
        session.setDesktopMode(isDesktopView(sourceTab, url))
        binding = GeckoLinkPeekBinding(
            sourceTabId = sourceTab.id,
            contentRevision = contentActions.revision,
            session = session,
            view = view,
            committedUrl = url,
            onStatusChanged = onStatusChanged,
            onTitleChanged = onTitleChanged,
        ).also { created ->
            session.setNavigationRequestListener { request ->
                created.navigationRequest(request.url, dangerousSites::check)
            }
        }
        geckoLinkPeekBindings[view] = binding
        dispatchCurrentWindowInsets(view, tabId = null, isInsideSafeDrawingHost = true)
        session.execute(BrowserEngineCommands.load(url))
        return view
    }

    fun openExternalLinkPreview(
        url: String,
        allowInitialAppHandoff: Boolean = false,
        restoredAppHandoffExpirationElapsedRealtime: Long? = null,
    ): Boolean {
        val safeUrl = ExternalLinkPreviewRules.safeCurrentUrl(url) ?: return false
        if (dangerousSites.check(safeUrl) != null) return false
        val nowElapsedRealtime = SystemClock.elapsedRealtime()
        val appHandoffExpiration = restoredAppHandoffExpirationElapsedRealtime
            ?.takeIf { expiration -> expiration >= nowElapsedRealtime }
            ?: if (allowInitialAppHandoff) {
                nowElapsedRealtime + ExternalNavigationGrantRules.MAX_LIFETIME_MILLIS
            } else {
                null
            }
        val targetProfileId = ExternalLinkPreviewRules.targetProfileId(
            localBrowserProfiles, profilesEnabled, requestedProfileId = null, activeProfileId, lockedProfileIds,
        ) ?: return false
        closeFindInPage()
        contentActions.dismiss()
        releaseExternalLinkPreviewRuntime(resumeSelectedTab = false)
        minimizeGeckoMediaForTabDeparture(selectedTabId)
        browserEngineSessions[selectedTabId]?.setActive(false)

        val sessionId = ++nextExternalLinkPreviewSessionId
        externalLinkPreviewState = ExternalLinkPreviewState(
            sessionId = sessionId,
            generation = 0,
            currentUrl = safeUrl,
            targetProfileId = targetProfileId,
            appHandoffExpiresAtElapsedRealtime = appHandoffExpiration,
        )
        return true
    }

    fun prepareExternalLinkPreview(sessionId: Long): Boolean {
        externalLinkPreviewRuntime?.let { runtime ->
            return runtime.sessionId == sessionId
        }
        val state = externalLinkPreviewState?.takeIf { it.sessionId == sessionId }
            ?: return false
        if (state.targetProfileId in lockedProfileIds) return false
        createExternalLinkPreviewRuntime(state)
        return true
    }

    fun selectExternalLinkPreviewProfile(sessionId: Long, profileId: String): Boolean {
        val current = externalLinkPreviewState?.takeIf { it.sessionId == sessionId }
            ?: return false
        val targetProfileId = ExternalLinkPreviewRules.targetProfileId(
            localBrowserProfiles, profilesEnabled, requestedProfileId = profileId, activeProfileId, lockedProfileIds,
        ) ?: return false
        if (targetProfileId == current.targetProfileId) return false
        val safeUrl = ExternalLinkPreviewRules.safeCurrentUrl(current.currentUrl) ?: return false
        releaseExternalLinkPreviewRuntime(resumeSelectedTab = false)
        val updatedState = current.copy(
            generation = current.generation + 1,
            currentUrl = safeUrl,
            targetProfileId = targetProfileId,
            appHandoffExpiresAtElapsedRealtime = null,
            progress = 0,
            isLoading = true,
            canGoBack = false,
            isContentReady = false,
        )
        createExternalLinkPreviewRuntime(updatedState)
        return true
    }

    fun dismissExternalLinkPreview(sessionId: Long? = null): Boolean {
        val state = externalLinkPreviewState ?: return false
        if (sessionId != null && state.sessionId != sessionId) return false
        releaseExternalLinkPreviewRuntime(resumeSelectedTab = true)
        return true
    }

    fun goBackInExternalLinkPreview(sessionId: Long): Boolean {
        val runtime = externalLinkPreviewRuntime
            ?.takeIf { it.sessionId == sessionId }
            ?: return false
        if (externalLinkPreviewState?.canGoBack != true) return false
        val binding = runtime.geckoBinding
        runtime.downloadGrant = null
        externalNavigationGrants.remove(runtime.policyTab.id)
        clearExternalLinkPreviewAppHandoff(sessionId)
        binding.session.historyUrlAtOffset(-1)?.let { targetUrl ->
            binding.session.setDesktopMode(isDesktopView(runtime.policyTab, targetUrl))
        }
        binding.session.execute(BrowserEngineCommands.stop())
        binding.session.execute(BrowserEngineCommands.back())
        return true
    }

    fun commitExternalLinkPreview(
        sessionId: Long,
        onComplete: (ExternalLinkPreviewCommitResult) -> Unit,
    ) {
        val state = externalLinkPreviewState?.takeIf { it.sessionId == sessionId }
            ?: return onComplete(ExternalLinkPreviewCommitResult.MissingPreview)
        val targetProfileId = ExternalLinkPreviewRules.targetProfileId(
            profiles = localBrowserProfiles,
            profilesEnabled = profilesEnabled,
            requestedProfileId = state.targetProfileId,
            activeProfileId = activeProfileId,
        ) ?: return onComplete(ExternalLinkPreviewCommitResult.MissingPreview)
        if (targetProfileId in lockedProfileIds ||
            profilesEnabled && targetProfileId != activeProfileId
        ) {
            requestProfileSelection(targetProfileId) { selected ->
                onComplete(
                    if (selected) commitExternalLinkPreviewNow(sessionId)
                    else ExternalLinkPreviewCommitResult.MissingPreview,
                )
            }
        } else {
            onComplete(commitExternalLinkPreviewNow(sessionId))
        }
    }

    private fun commitExternalLinkPreviewNow(sessionId: Long): ExternalLinkPreviewCommitResult {
        val state = externalLinkPreviewState?.takeIf { it.sessionId == sessionId }
            ?: return ExternalLinkPreviewCommitResult.MissingPreview
        pruneStaleTabs()
        if (tabs.size >= MAX_TABS) {
            showTabLimitReached()
            return ExternalLinkPreviewCommitResult.TabLimitReached
        }
        val safeUrl = ExternalLinkPreviewRules.safeCurrentUrl(state.currentUrl)
            ?: return ExternalLinkPreviewCommitResult.MissingPreview
        val targetProfileId = ExternalLinkPreviewRules.targetProfileId(
            profiles = localBrowserProfiles,
            profilesEnabled = profilesEnabled,
            requestedProfileId = state.targetProfileId,
            activeProfileId = activeProfileId,
        ) ?: return ExternalLinkPreviewCommitResult.MissingPreview
        if (targetProfileId in lockedProfileIds ||
            profilesEnabled && targetProfileId != activeProfileId
        ) {
            return ExternalLinkPreviewCommitResult.MissingPreview
        }
        val previousTabId = selectedTabId
        val tabId = createTab(
            initialUrl = safeUrl,
            isIncognito = false,
            openerTabId = previousTabId,
        )
        return if (tabId == previousTabId) {
            ExternalLinkPreviewCommitResult.TabLimitReached
        } else {
            releaseExternalLinkPreviewRuntime(resumeSelectedTab = false)
            if (isActivityResumed) {
                browserEngineSessions[selectedTabId]?.setActive(true)
            }
            ExternalLinkPreviewCommitResult.Opened(tabId)
        }
    }

    fun attachExternalLinkPreview(
        container: FrameLayout,
        backdropCaptureEnabled: Boolean = false,
    ) {
        val runtime = externalLinkPreviewRuntime ?: run {
            container.removeAllViews()
            return
        }
        runtime.geckoBinding.session.setBackdropCaptureEnabled(backdropCaptureEnabled)
        runtime.geckoBinding.session.setBackdropBlurRegion(runtime.backdropBlurRegion)
        val view = runtime.binding.view
        if (view.parent === container && container.childCount == 1) return
        view.removeFromParentWithoutFocusHandoff()
        container.removeAllViews()
        container.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )
        dispatchCurrentWindowInsets(view, tabId = null)
        startExternalLinkPreviewIfReady(runtime)
        if (isActivityResumed) {
            runtime.geckoBinding.session.setActive(true)
        }
    }

    fun detachExternalLinkPreview(container: FrameLayout) {
        externalLinkPreviewRuntime
            ?.takeIf { runtime -> runtime.binding.view.parent === container }
            ?.geckoBinding
            ?.session
            ?.setActive(false)
        container.removeAllViews()
    }

    fun shareExternalLinkPreview(sessionId: Long) {
        val state = externalLinkPreviewState?.takeIf { it.sessionId == sessionId } ?: return
        val request = PageShareRequest.create(url = state.currentUrl, title = "") ?: return
        if (pageShare.launch(request) == PageShareResult.Unsupported) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_no_matching_app),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun openExternalLinkPreviewFindInPage(sessionId: Long): Boolean {
        val runtime = externalLinkPreviewRuntime?.takeIf { it.sessionId == sessionId } ?: return false
        findInPage.open(runtime.policyTab.id, runtime.geckoBinding.session, runtime.generation, resetOptions = false, rememberQuery = !runtime.policyTab.isIncognito)
        return true
    }

    val isExternalLinkPreviewDesktopView: Boolean
        get() {
            val runtime = externalLinkPreviewRuntime ?: return false
            return isDesktopView(runtime.policyTab, externalLinkPreviewState?.currentUrl)
        }

    fun setExternalLinkPreviewDesktopView(sessionId: Long, enabled: Boolean): Boolean {
        val runtime = externalLinkPreviewRuntime
            ?.takeIf { it.sessionId == sessionId }
            ?: return false
        val state = externalLinkPreviewState ?: return false
        val domain = DesktopSiteRules.domainForUrl(state.currentUrl) ?: return false
        if (!desktopViewDomains.set(runtime.policyTab.profileId, isPrivate = false, domain, enabled)) return false
        reloadDesktopViewDomain(runtime.policyTab.profileId, isIncognito = false, domain = domain)
        recreateExternalLinkPreviewRuntime(state)
        return true
    }

    private fun recreateExternalLinkPreviewRuntime(state: ExternalLinkPreviewState) {
        releaseExternalLinkPreviewRuntime(resumeSelectedTab = false)
        createExternalLinkPreviewRuntime(
            state.copy(
                generation = state.generation + 1,
                appHandoffExpiresAtElapsedRealtime = null,
                progress = 0,
                isLoading = true,
                canGoBack = false,
            ),
        )
    }

    private fun createExternalLinkPreviewRuntime(state: ExternalLinkPreviewState) {
        val policyTab = BrowserTab(
            id = "external-preview-${state.sessionId}",
            lastAccessedAt = System.currentTimeMillis(),
            profileId = state.targetProfileId,
            url = state.currentUrl,
            isLoading = true,
        )
        createExternalLinkPreviewGeckoRuntime(state, policyTab)
    }

    private fun createExternalLinkPreviewGeckoRuntime(
        state: ExternalLinkPreviewState,
        policyTab: BrowserTab,
    ) {
        val requestContext = protectionRequestContextFor(policyTab, state.currentUrl)
        privacyCoordinator.setProtectionContext(policyTab.id, requestContext)
        lateinit var session: AndroidBrowserEngineSessionPort
        session = browserEngineSessionFactory.create(
            tabId = policyTab.id,
            profileId = policyTab.profileId,
            isolationEnabled = profileForId(policyTab.profileId)?.isolationEnabled == true,
            isPrivate = false,
            contentKind = BrowserEngineContentKind.ExternalPreview,
            privacyPolicy = geckoPrivacyPolicyFor(
                tab = policyTab,
                pageUrl = state.currentUrl,
                context = requestContext,
                topInsetPx = externalLinkPreviewContentTopInsetPx(),
                navigationGeneration = state.generation,
            ),
            privacyEventSink = GeckoPrivacyEventSink { event ->
                mainHandler.post {
                    onExternalLinkPreviewPrivacyEvent(
                        sessionId = state.sessionId,
                        generation = state.generation,
                        session = session,
                        event = event,
                    )
                }
            },
            eventSink = { event ->
                mainHandler.post {
                    onExternalLinkPreviewGeckoEvent(
                        sessionId = state.sessionId,
                        generation = state.generation,
                        session = session,
                        event = event,
                    )
                }
            },
        )
        session.setNavigationRequestListener { request ->
            onExternalLinkPreviewGeckoNavigationRequest(
                sessionId = state.sessionId,
                generation = state.generation,
                session = session,
                request = request,
            )
        }
        session.setDownloadResponseListener { response ->
            val runtime = currentExternalLinkPreviewGeckoRuntime(
                sessionId = state.sessionId,
                generation = state.generation,
                session = session,
            ) ?: return@setDownloadResponseListener response.close()
            val metadata = response.metadata
            val nowElapsedRealtime = SystemClock.elapsedRealtime()
            if (!ExternalPreviewDownloadGrantRules.canConsume(
                    grant = runtime.downloadGrant,
                    url = metadata.url,
                    nowElapsedRealtime = nowElapsedRealtime,
                )
            ) return@setDownloadResponseListener response.close()
            val request = BrowserEngineDownloadRules.request(
                response = metadata,
                referrer = externalLinkPreviewState?.currentUrl,
            ) ?: return@setDownloadResponseListener response.close()
            if (!BrowserDownloadRequestFactory.isAndroidPackage(request)) {
                return@setDownloadResponseListener response.close()
            }
            runtime.downloadGrant = null
            externalNavigationGrants.remove(runtime.policyTab.id)
            routeExternalPreviewDownload(runtime, response, request)
        }
        session.setDesktopMode(isDesktopView(policyTab, state.currentUrl))
        val view = session.createView(activity)
        val runtime = ExternalLinkPreviewRuntime(
            sessionId = state.sessionId,
            generation = state.generation,
            policyTab = policyTab,
            binding = ExternalLinkPreviewEngineBinding.Gecko(
                session = session,
                view = view,
            ),
        )
        externalLinkPreviewRuntime = runtime
        externalLinkPreviewState = state.copy(isContentReady = true)
        view.doOnAttach { startExternalLinkPreviewIfReady(runtime) }
    }

    private fun routeExternalPreviewDownload(
        runtime: ExternalLinkPreviewRuntime,
        response: GeckoExternalDownloadResponse,
        request: BrowserDownloadRequest,
    ) {
        val session = runtime.geckoBinding.session
        val navigationRevision = runtime.downloadNavigationRevision
        val isSourceCurrent = {
            currentExternalLinkPreviewGeckoRuntime(runtime.sessionId, runtime.generation, session) === runtime &&
                runtime.downloadNavigationRevision == navigationRevision
        }
        downloadsCoordinator.downloadRouter.route(
            request = request,
            tabId = runtime.policyTab.id,
            builtInDownload = {
                if (isSourceCurrent()) {
                    response.start(
                        object : GeckoDownloadTransferListener {
                            override fun onStarted(start: GeckoDownloadTransferStart) {
                                showDownloadResult(DownloadActionResult.Enqueued(start.id.toLong(), start.fileName))
                                mainHandler.post {
                                    if (isSourceCurrent()) dismissExternalLinkPreview(runtime.sessionId)
                                }
                            }

                            override fun onFailed(reason: GeckoDownloadFailure) {
                                showDownloadResult(DownloadActionResult.Failed(
                                    activity.getString(R.string.error_download_start_failed),
                                ))
                            }
                        },
                    )
                } else {
                    response.close()
                }
                null
            },
            releaseResponse = {
                response.close()
                if (isSourceCurrent()) dismissExternalLinkPreview(runtime.sessionId)
            },
            isSourceCurrent = isSourceCurrent,
        )?.let(::showDownloadResult)
    }

    private fun onExternalLinkPreviewGeckoEvent(
        sessionId: Long,
        generation: Int,
        session: AndroidBrowserEngineSessionPort,
        event: BrowserEngineEvent,
    ) {
        val runtime = currentExternalLinkPreviewGeckoRuntime(
            sessionId = sessionId,
            generation = generation,
            session = session,
        ) ?: return
        if (event.type == BrowserEngineEventType.NavigationStarted) {
            invalidateExternalAppPromptForNavigation(runtime.policyTab.id)
        }
        val state = externalLinkPreviewState ?: return
        if (event.type == BrowserEngineEventType.NavigationStarted) runtime.downloadNavigationRevision++
        val wasSafeAreaForced = isExternalLinkPreviewSafeAreaForced(runtime.binding.view)
        val safeUrl = ExternalLinkPreviewRules.safeCurrentUrl(event.address)
        if (event.type == BrowserEngineEventType.NavigationStarted &&
            findInPage.engineSession === session
        ) {
            closeFindInPage()
        }
        if (event.type == BrowserEngineEventType.NavigationStarted && safeUrl != null) {
            val requestContext = protectionRequestContextFor(runtime.policyTab, safeUrl)
            privacyCoordinator.setProtectionContext(runtime.policyTab.id, requestContext)
            session.updatePrivacyPolicy(
                policy = geckoPrivacyPolicyFor(
                    tab = runtime.policyTab,
                    pageUrl = safeUrl,
                    context = requestContext,
                    topInsetPx = externalLinkPreviewContentTopInsetPx(),
                    navigationGeneration = generation,
                ),
                reloadOnCookiePermissionChange = true,
            )
        }
        if (event.type == BrowserEngineEventType.NavigationCommitted && safeUrl != null) {
            if (
                clearExternalNavigationGrantForCallback(
                    tabId = runtime.policyTab.id,
                    callbackUrl = safeUrl,
                    currentBrowserUrl = safeUrl,
                )
            ) {
                clearExternalLinkPreviewAppHandoff(sessionId)
            }
        }
        externalLinkPreviewState = when (event.type) {
            BrowserEngineEventType.NavigationStarted -> state.copy(
                currentUrl = safeUrl ?: state.currentUrl,
                progress = 0,
                isLoading = true,
                canGoBack = event.canGoBack,
            )
            BrowserEngineEventType.NavigationCommitted,
            BrowserEngineEventType.NavigationFailed,
            -> state.copy(
                currentUrl = safeUrl ?: state.currentUrl,
                progress = 100,
                isLoading = false,
                canGoBack = event.canGoBack,
            )
            BrowserEngineEventType.StateChanged -> state.copy(
                currentUrl = safeUrl ?: state.currentUrl,
                canGoBack = event.canGoBack,
            )
            BrowserEngineEventType.Crashed,
            BrowserEngineEventType.Closed,
            -> {
                releaseExternalLinkPreviewRuntime(resumeSelectedTab = false, clearState = false)
                state.copy(progress = 100, isLoading = false, isContentReady = false, canGoBack = false)
            }
        }
        if (
            event.type == BrowserEngineEventType.NavigationCommitted ||
            event.type == BrowserEngineEventType.NavigationFailed
        ) {
            completeExternalNavigationRollback(runtime.policyTab.id)
        }
        if (externalLinkPreviewRuntime === runtime && wasSafeAreaForced != isExternalLinkPreviewSafeAreaForced(runtime.binding.view)) {
            dispatchCurrentWindowInsets(runtime.binding.view, tabId = null)
        }
    }

    private fun onExternalLinkPreviewGeckoNavigationRequest(
        sessionId: Long,
        generation: Int,
        session: AndroidBrowserEngineSessionPort,
        request: GeckoMainFrameNavigationRequest,
    ): GeckoNavigationRequestDecision {
        val runtime = currentExternalLinkPreviewGeckoRuntime(sessionId, generation, session)
            ?: return GeckoNavigationRequestDecision.Deny
        val safeHttpUrl = ExternalLinkPreviewRules.safeCurrentUrl(request.url)
        if (safeHttpUrl != null && dangerousSites.check(safeHttpUrl) != null) {
            return GeckoNavigationRequestDecision.Deny
        }
        if (safeHttpUrl != null && runtime.pendingInternalNavigationUrl == safeHttpUrl) {
            runtime.pendingInternalNavigationUrl = null
            return GeckoNavigationRequestDecision.Allow
        }
        val scheme = runCatching { Uri.parse(request.url).scheme }.getOrNull()?.lowercase(java.util.Locale.ROOT)
        val nowElapsedRealtime = SystemClock.elapsedRealtime()
        if (safeHttpUrl != null) {
            runtime.downloadGrant = if (request.hasUserGesture) {
                ExternalPreviewDownloadGrantRules.start(
                    url = safeHttpUrl,
                    nowElapsedRealtime = nowElapsedRealtime,
                )
            } else {
                runtime.downloadGrant?.let { grant ->
                    ExternalPreviewDownloadGrantRules.followRedirect(
                        grant = grant,
                        url = safeHttpUrl,
                        isForMainFrame = true,
                        isRedirect = request.isRedirect,
                        nowElapsedRealtime = nowElapsedRealtime,
                    )
                }
            }
            updateExternalNavigationGrant(
                tabId = runtime.policyTab.id,
                url = safeHttpUrl,
                sourceUrl = externalLinkPreviewState?.currentUrl ?: runtime.policyTab.url,
                isForMainFrame = true,
                hasGesture = request.hasUserGesture,
                isRedirect = request.isRedirect,
                nowElapsedRealtime = nowElapsedRealtime,
            )
            val hasUserNavigationGrant = ExternalNavigationGrantRules.isActive(
                externalNavigationGrants[runtime.policyTab.id],
                nowElapsedRealtime,
            )
            val handoffGrant = externalNavigationGrants[runtime.policyTab.id]
            val shouldAttemptExternalLaunch = ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = scheme,
                isForMainFrame = true,
                hasGesture = request.hasUserGesture,
                isRedirect = request.isRedirect,
                hasUserNavigationGrant = hasUserNavigationGrant,
                currentPageUrl = externalLinkPreviewState?.currentUrl
                    ?: runtime.policyTab.url,
                targetUrl = safeHttpUrl,
            )
            val source = runtime.externalAppHandoffSource()
            val appNavigationHandling = if (shouldAttemptExternalLaunch) {
                prepareExternalAppNavigation(
                    requestUrl = request.url,
                    safeHttpUrl = safeHttpUrl,
                    webTargetUrl = safeHttpUrl,
                    source = source,
                    grant = handoffGrant,
                    isRedirect = request.isRedirect,
                )
            } else {
                ExternalAppNavigationHandling.Unavailable
            }
            if (appNavigationHandling == ExternalAppNavigationHandling.Prompted) {
                clearExternalLinkPreviewAppHandoff(sessionId)
                return GeckoNavigationRequestDecision.Deny
            }
            if (appNavigationHandling == ExternalAppNavigationHandling.Automatic) {
                clearExternalLinkPreviewAppHandoff(sessionId)
                postAutomaticExternalAppLaunch(
                    requestUrl = request.url,
                    safeHttpUrl = safeHttpUrl,
                    webTargetUrl = safeHttpUrl,
                    source = source,
                    grant = handoffGrant,
                    isRedirect = request.isRedirect,
                )
                return GeckoNavigationRequestDecision.Deny
            }
            session.setDesktopMode(isDesktopView(runtime.policyTab, safeHttpUrl))
            return GeckoNavigationRequestDecision.Allow
        }
        val hasUserNavigationGrant = ExternalNavigationGrantRules.isActive(
            externalNavigationGrants[runtime.policyTab.id],
            nowElapsedRealtime,
        )
        val handoffGrant = externalNavigationGrants[runtime.policyTab.id]
        if (
            !ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = scheme,
                isForMainFrame = true,
                hasGesture = request.hasUserGesture,
                isRedirect = request.isRedirect,
                hasUserNavigationGrant = hasUserNavigationGrant,
            )
        ) return GeckoNavigationRequestDecision.Deny
        externalNavigationGrants.remove(runtime.policyTab.id)
        clearExternalLinkPreviewAppHandoff(sessionId)
        val requestUri = Uri.parse(request.url)
        val webTargetUrl = externalApps.webTargetUrl(requestUri)
        val source = runtime.externalAppHandoffSource()
        return when (
            prepareExternalAppNavigation(
                requestUrl = request.url,
                safeHttpUrl = null,
                webTargetUrl = webTargetUrl,
                source = source,
                grant = handoffGrant,
                isRedirect = request.isRedirect,
            )
        ) {
            ExternalAppNavigationHandling.Prompted,
            ExternalAppNavigationHandling.Unavailable,
            -> GeckoNavigationRequestDecision.Deny
            ExternalAppNavigationHandling.Automatic -> {
                postAutomaticExternalAppLaunch(
                    requestUrl = request.url,
                    safeHttpUrl = null,
                    webTargetUrl = webTargetUrl,
                    source = source,
                    grant = handoffGrant,
                    isRedirect = request.isRedirect,
                )
                GeckoNavigationRequestDecision.Deny
            }
        }
    }

    private fun currentExternalLinkPreviewGeckoRuntime(
        sessionId: Long,
        generation: Int,
        session: AndroidBrowserEngineSessionPort,
    ): ExternalLinkPreviewRuntime? {
        val runtime = externalLinkPreviewRuntime ?: return null
        if (destroyed || !ExternalLinkPreviewRules.isCurrent(
                state = externalLinkPreviewState,
                sessionId = sessionId,
                generation = generation,
            ) || runtime.sessionId != sessionId || runtime.generation != generation ||
            runtime.geckoBinding.session !== session || runtime.policyTab.id != session.tabId
        ) return null
        return runtime
    }

    private fun ExternalLinkPreviewRuntime.externalAppHandoffSource() =
        ExternalAppHandoffSource.Preview(
            sessionId = sessionId,
            generation = generation,
            profileId = policyTab.profileId,
            session = geckoBinding.session,
        )

    private fun onExternalLinkPreviewPrivacyEvent(
        sessionId: Long,
        generation: Int,
        session: AndroidBrowserEngineSessionPort,
        event: GeckoPrivacyEvent,
    ) {
        if (!event.isCloudflareChallengeResponse) return
        val runtime = currentExternalLinkPreviewGeckoRuntime(
            sessionId = sessionId,
            generation = generation,
            session = session,
        ) ?: return
        val state = externalLinkPreviewState ?: return
        val currentHost = PrivacyRequestSanitizer.webHost(state.currentUrl) ?: return
        val responseHost = PrivacyRequestSanitizer.webHost(event.requestUrl) ?: return
        val observedPageHost = event.pageUrl?.let(PrivacyRequestSanitizer::webHost) ?: return
        if (responseHost != currentHost || observedPageHost != currentHost) return
        commitExternalLinkPreview(runtime.sessionId) { }
    }

    private fun navigateExternalLinkPreviewGecko(
        runtime: ExternalLinkPreviewRuntime,
        url: String,
    ) {
        val safeUrl = ExternalLinkPreviewRules.safeCurrentUrl(url) ?: return
        val binding = runtime.geckoBinding
        if (externalLinkPreviewRuntime !== runtime) return
        runtime.pendingInternalNavigationUrl = safeUrl
        binding.session.setDesktopMode(isDesktopView(runtime.policyTab, safeUrl))
        binding.session.execute(BrowserEngineCommands.stop())
        binding.session.execute(BrowserEngineCommands.load(safeUrl))
    }

    private fun startExternalLinkPreviewIfReady(runtime: ExternalLinkPreviewRuntime) {
        if (
            runtime !== externalLinkPreviewRuntime ||
            runtime.hasStarted ||
            !runtime.binding.view.isAttachedToWindow
        ) return
        runtime.hasStarted = true
        val state = externalLinkPreviewState?.takeIf { it.sessionId == runtime.sessionId } ?: return
        runtime.downloadGrant = ExternalPreviewDownloadGrantRules.start(
            url = state.currentUrl,
            nowElapsedRealtime = SystemClock.elapsedRealtime(),
        )
        state.appHandoffExpiresAtElapsedRealtime?.let { expiration ->
            val grant = ExternalNavigationGrant(
                currentUrl = state.currentUrl,
                expiresAtElapsedRealtime = expiration,
            )
            if (ExternalNavigationGrantRules.isActive(grant, SystemClock.elapsedRealtime())) {
                externalNavigationGrants[runtime.policyTab.id] = grant
            }
        }
        val binding = runtime.geckoBinding
        runtime.pendingInternalNavigationUrl = state.currentUrl
        binding.session.setActive(isActivityResumed)
        binding.session.execute(BrowserEngineCommands.load(state.currentUrl))
    }

    private fun clearExternalLinkPreviewAppHandoff(sessionId: Long) {
        val state = externalLinkPreviewState?.takeIf { it.sessionId == sessionId } ?: return
        if (state.appHandoffExpiresAtElapsedRealtime != null) {
            externalLinkPreviewState = state.copy(appHandoffExpiresAtElapsedRealtime = null)
        }
    }

    private fun releaseExternalLinkPreviewRuntime(resumeSelectedTab: Boolean, clearState: Boolean = true) {
        val runtime = externalLinkPreviewRuntime
        if (
            pendingExternalAppPrompt?.source is ExternalAppHandoffSource.Preview &&
            pendingExternalAppPrompt?.source?.policyTabId() == runtime?.policyTab?.id
        ) {
            pendingExternalAppPrompt = null
            externalAppPrompt = null
        }
        if (findInPage.engineSession === runtime?.geckoBinding?.session) closeFindInPage()
        externalLinkPreviewRuntime = null
        if (clearState) externalLinkPreviewState = null
        runtime?.policyTab?.id?.let { policyTabId ->
            externalNavigationGrants.remove(policyTabId)
            if (pendingExternalNavigationRollback?.tabId == policyTabId) {
                pendingExternalNavigationRollback = null
            }
            privacyCoordinator.removeProtectionContext(policyTabId)
        }
        runtime?.geckoBinding?.let { binding ->
            (binding.view.parent as? ViewGroup)?.removeView(binding.view)
            binding.session.setBackdropBlurRegion(null)
            binding.session.setActive(false)
            releaseGeckoView(binding.session, binding.view)
            binding.session.execute(BrowserEngineCommands.close())
        }
        if (resumeSelectedTab && isActivityResumed && !isSelectedContentLocked) {
            browserEngineSessions[selectedTabId]?.setActive(true)
        }
    }

    private fun dispatchCurrentWindowInsets(
        view: View,
        tabId: String?,
        isInsideSafeDrawingHost: Boolean = false,
    ) {
        // A newly bound GeckoView can attach after the root traversal owned by Compose.
        view.doOnAttach { attachedView ->
            fun applyCurrentInsets() {
                val insets = ViewCompat.getRootWindowInsets(attachedView) ?: lastWindowInsets
                if (insets != null) {
                    applyGeckoWindowInsets(
                        view = attachedView,
                        tabId = tabId,
                        insets = insets,
                        isInsideSafeDrawingHost = isInsideSafeDrawingHost,
                    )
                }
            }
            applyCurrentInsets()
            if (!isInsideSafeDrawingHost) {
                attachedView.post {
                    if (attachedView.isAttachedToWindow) applyCurrentInsets()
                }
            }
        }
    }

    private fun applyGeckoWindowInsets(
        view: View,
        tabId: String?,
        insets: WindowInsetsCompat,
        isInsideSafeDrawingHost: Boolean = false,
    ) {
        val effectiveInsets = if (browserChromeOwnsIme) {
            WindowInsetsCompat.Builder(insets)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .setVisible(WindowInsetsCompat.Type.ime(), false)
                .build()
        } else {
            insets
        }
        val safeArea = effectiveInsets.getInsets(SAFE_AREA_INSET_TYPES).toGeckoViewInsets().let {
            if (tabId != null && isActiveFirefoxExtensionOptionsPage(tabId)) {
                it.copy(top = 0)
            } else {
                it
            }
        }
        val isFullscreenContent = tabId != null &&
            mediaCoordinator.isTabContentFullscreen(tabId)
        val forceNativeSafeArea = if (tabId != null) {
            usesNativeSafeArea(tabId)
        } else {
            isExternalLinkPreviewSafeAreaForced(view)
        }
        val nativeTopHeaderSafeArea = tabId != null &&
            webContentTopBarStates.containsKey(tabId)
        val forceNativeTopSafeArea = tabId != null && (
            tabId in automaticNativeTopSafeAreaTabIds ||
                nativeTopHeaderSafeArea
        )
        val layout = GeckoViewInsetRules.resolve(
            safeArea = safeArea,
            forceNativeSafeArea = forceNativeSafeArea,
            forceNativeTopSafeArea = developerSettings.forceSafeAreaFallback ||
                forceNativeTopSafeArea,
            isFullscreenContent = isFullscreenContent,
            isInsideSafeDrawingHost = isInsideSafeDrawingHost ||
                (isFullscreenContent && mediaCoordinator.isFullscreenVideoInsideSafeDrawingHost(view)),
            useNativeCssSafeArea = usesGeckoEngine,
            keyboardBottomInsetPx = if (usesGeckoEngine) {
                effectiveInsets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            } else {
                0
            },
            nativeTopHeaderSafeArea = nativeTopHeaderSafeArea,
            hostFrame = if (tabId != null && view !== mediaCoordinator.geckoMediaPresentation?.view) {
                val frame = if (tabId == splitView.companionTabId) {
                    splitSessionCoordinator.splitCompanionFrame
                } else {
                    contentFrame
                }
                frame.toGeckoViewInsets()
            } else {
                GeckoViewInsets.Zero
            },
        )
        (view.layoutParams as? FrameLayout.LayoutParams)?.let { layoutParams ->
            if (
                layoutParams.leftMargin != 0 ||
                layoutParams.topMargin != 0 ||
                layoutParams.rightMargin != 0 ||
                layoutParams.bottomMargin != 0
            ) {
                layoutParams.setMargins(0, 0, 0, 0)
                view.layoutParams = layoutParams
            }
        }
        // The outer host always fills the edge-to-edge window. Its inner GeckoView either receives
        // GeckoView 155's current root safe area or native margins for the keyboard/site override.
        (view as? GeckoViewInsetHost)?.updateInsets(layout, effectiveInsets)
        if (tabId != null) applyDynamicContentFrame(view)
    }

    private fun isFullscreenVideoInsideSafeDrawingHost(view: View): Boolean =
        mediaCoordinator.isFullscreenVideoInsideSafeDrawingHost(view)

    private fun BrowserContentFrame.toGeckoViewInsets(): GeckoViewInsets = GeckoViewInsets(
        left = leftPx,
        top = topPx,
        right = rightPx,
        bottom = bottomPx,
    )

    private fun Insets.toGeckoViewInsets(): GeckoViewInsets = GeckoViewInsets(
        left = left,
        top = top,
        right = right,
        bottom = bottom,
    )

    private fun hasSameNonImeInsets(
        previous: WindowInsetsCompat,
        current: WindowInsetsCompat,
    ): Boolean = NON_IME_INSET_TYPES.all { type ->
        previous.getInsets(type) == current.getInsets(type) &&
            previous.isVisible(type) == current.isVisible(type)
    }

    fun submitAddress(
        input: String,
        searchMode: SearchMode = SearchMode.Web,
        // A search suggestion stays a search: a server's «intent://…» never opens an app.
        forceSearch: Boolean = false,
    ) {
        if (browsingDataClearPending) return
        addressBar.resetCollapsed(selectedTabId)
        pendingExternalAppHandoff = null
        clearExternalNavigationAuthorization(selectedTabId)
        val externalUri = BrowserUriPolicy.normalizeExternalUri(input)?.takeUnless { forceSearch }?.let(Uri::parse)
        val externalResult = externalUri?.let { uri ->
            val tab = selectedTab
            val source = ExternalAppHandoffSource.Tab(
                tabId = tab.id,
                profileId = tab.profileId,
                isPrivate = tab.isIncognito,
                session = browserEngineSessions[tab.id],
            )
            if (
                prepareExternalAppNavigation(
                    requestUrl = uri.toString(),
                    safeHttpUrl = null,
                    webTargetUrl = externalApps.webTargetUrl(uri),
                    source = source,
                    grant = null,
                    isRedirect = false,
                ) == ExternalAppNavigationHandling.Prompted
            ) return
            externalApps.open(uri)
        }
        val target = when (val result = externalResult) {
            ExternalLaunchResult.Launched -> {
                showExternalAppOpenedToast()
                return
            }
            ExternalLaunchResult.AppChooserShown -> return
            is ExternalLaunchResult.OpenInBrowser -> result.url
            ExternalLaunchResult.Unsupported -> {
                Toast.makeText(activity, activity.getString(R.string.toast_no_matching_app), Toast.LENGTH_SHORT).show()
                return
            }
            null -> {
                if (
                    searchEngine == SearchEngine.SearXNG &&
                    (forceSearch || AddressResolver.isSearchQuery(input)) &&
                    SearxngRules.normalizedInstanceUrl(searxngSettings.instanceUrl) == null
                ) {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.toast_searxng_instance_required),
                        Toast.LENGTH_SHORT,
                    ).show()
                    return
                }
                AddressResolver.resolve(
                    input = input,
                    searchEngine = searchEngine,
                    searchMode = searchMode,
                    searxngInstanceUrl = searxngSettings.instanceUrl,
                    forceSearch = forceSearch,
                )
            }
        }
        activeCapsuleForTab(selectedTabId)?.let { capsule ->
            if (
                CapsuleNavigationRules.decide(capsule, target) ==
                CapsuleNavigationDecision.OpenInFullCandy
            ) {
                openCapsuleTargetInFullCandy(selectedTabId, target)
                return
            }
        }
        val tabId = selectedTabId
        val existingSession = browserEngineSessions[tabId]
        // WebView loads a typed address without asking the guard: the old warning goes here.
        dangerousSites.dismiss(tabId)
        updateTab(tabId) {
            it.copy(
                url = target,
                title = "",
                isLoading = target != BLANK_URL,
                progress = 0,
                error = null,
                failureKind = null,
                httpStatusCode = null,
            )
        }
        syncOutbox.markLocalNavigationPending(tabId, target)
        if (target == BLANK_URL) {
            closeBrowserEngineSession(tabId)
        } else if (existingSession == null) {
            browserEngineSessionFor(tabId)
        } else {
            loadGeckoWithPrivacy(tabId, existingSession, target)
        }
    }

    /** «Back to safety» on the warning: the page the engine still shows, or no tab without one. */
    fun backToSafety(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId }
        val page = when (val next = dangerousSites.backToSafety(tabId)) {
            BackToSafety.CloseTab -> return closeTab(tabId)
            is BackToSafety.ShowPage -> next.url
            null -> {
                if (tab?.failureKind != dev.sk2andy.materialbrowser.shared.browser.BrowserEngineFailureKind.DangerousSite) return
                val hasSafePage = (tab.url.startsWith("https://") || tab.url.startsWith("http://")) && tab.url != tab.error
                if (!hasSafePage) return closeTab(tabId)
                updateTab(tabId) { it.copy(isLoading = false, error = null, failureKind = null, httpStatusCode = null) }
                persist()
                return
            }
        }
        if (tab?.url == page) return
        // A typed address took the tab before the engine was asked; the engine never left [page].
        pageUrls[tabId] = page
        syncOutbox.pendingLocalNavigationUrls.remove(tabId)
        updateProtectionRequestContext(tabId, page)
        updateTab(tabId) { it.copy(url = page, isLoading = false, progress = 100, error = null, failureKind = null, httpStatusCode = null) }
        persist()
    }

    fun openUrl(
        url: String,
        inNewTab: Boolean = false,
        authorizeInitialExternalNavigation: Boolean = false,
    ): Boolean {
        leaveSiteCapsule()
        if (inNewTab) {
            val previousTabId = selectedTabId
            return createTab(
                initialUrl = url,
                openerTabId = previousTabId,
                authorizeInitialExternalNavigation = authorizeInitialExternalNavigation,
            ) != previousTabId
        }
        submitAddress(url)
        return true
    }

    fun openHistoryEntry(
        url: String,
        profileId: String,
        onComplete: (Boolean) -> Unit,
    ) {
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return onComplete(false)
        val targetProfileId = profileId.takeIf { id -> profiles.any { it.id == id } }
            ?: return onComplete(false)
        if (targetProfileId in lockedProfileIds ||
            profilesEnabled && targetProfileId != activeProfileId
        ) {
            requestProfileSelection(targetProfileId) { selected ->
                onComplete(selected && openHistoryEntryNow(safeUrl))
            }
        } else {
            onComplete(openHistoryEntryNow(safeUrl))
        }
    }

    private fun openHistoryEntryNow(safeUrl: String): Boolean {
        if (selectedTab.isIncognito) {
            createTab(initialUrl = safeUrl, isIncognito = false)
        } else {
            openUrl(safeUrl)
        }
        return true
    }

    fun openFavorite(url: String): Boolean {
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        if (selectedTab.isIncognito) {
            val previousTabId = selectedTabId
            return createTab(initialUrl = safeUrl, isIncognito = false) != previousTabId
        }
        return openUrl(safeUrl)
    }

    internal fun applyHistoryClearRequests(requests: List<HistoryClearRequest>) {
        if (requests.isEmpty()) return
        val tabsById = (tabs + snoozedTabs.map { snoozed -> snoozed.tab })
            .associateBy(BrowserTab::id)
        val redactions = requests.mapIndexedNotNull { index, request ->
            val tabIds = tabsById.values.asSequence()
                .filterNot(BrowserTab::isIncognito)
                .filter { tab -> tab.profileId in request.profileIds }
                .mapTo(linkedSetOf(), BrowserTab::id)
            if (tabIds.isEmpty()) return@mapIndexedNotNull null
            PendingCandyTrailRedaction(
                id = "activity-result-$index",
                tabIds = tabIds,
                sinceInclusiveMillis = request.sinceInclusiveMillis,
                untilExclusiveMillis = request.untilExclusiveMillis,
            )
        }
        applyCandyTrailRedactions(redactions, tabsById)
    }

    private fun applyCandyTrailRedactions(
        redactions: List<PendingCandyTrailRedaction>,
        tabsById: Map<String, BrowserTab> =
            (tabs + snoozedTabs.map { snoozed -> snoozed.tab }).associateBy(BrowserTab::id),
    ) {
        if (redactions.isEmpty()) return
        if (isCandyTrailRestoreInProgress) candyTrailRedactionsDuringRestore += redactions
        var changed = false
        candyTrails.toMap().forEach { (tabId, trail) ->
            val tab = tabsById[tabId]?.takeUnless(BrowserTab::isIncognito) ?: return@forEach
            val matchingRedactions = redactions.filter { redaction -> tabId in redaction.tabIds }
            if (matchingRedactions.isEmpty()) return@forEach
            val retained = matchingRedactions.fold(trail) { current, redaction ->
                CandyTrailRules.removeVisitedRange(
                    trail = current,
                    sinceInclusiveMillis = redaction.sinceInclusiveMillis,
                    untilExclusiveMillis = redaction.untilExclusiveMillis,
                )
            }
            if (retained == trail) return@forEach
            changed = true
            val retainedNodeIds = retained.nodes.mapTo(mutableSetOf(), CandyTrailNode::id)
            candyTrailHistoryBindings[tabId]?.let { binding ->
                candyTrailHistoryBindings[tabId] = CandyTrailHistoryReconciler.retainNodeIds(
                    binding = binding,
                    retainedNodeIds = retainedNodeIds,
                )
            }
            pendingCandyTrailTargets[tabId]?.takeUnless(retainedNodeIds::contains)?.let {
                pendingCandyTrailTargets.remove(tabId)
            }
            if (trail.currentNodeId !in retainedNodeIds) suppressedCandyTrailTabIds += tabId
            setCandyTrail(tab, retained)
        }
        if (changed) reconcileCandyTrailForks(System.currentTimeMillis())
    }

    fun resolveCapsuleLaunch(action: String?, capsuleId: String?): CapsuleLaunchResolution =
        CapsuleIntentRules.resolve(action, capsuleId, siteCapsules)

    fun openSiteCapsule(capsuleId: String, navigateToStart: Boolean = true): Boolean {
        val capsule = siteCapsules.firstOrNull { it.id == capsuleId } ?: return false
        if (profiles.none { it.id == capsule.profileId }) return false
        if (activeProfileId != capsule.profileId || capsule.profileId in lockedProfileIds) {
            requestProfileSelection(capsule.profileId) { selected ->
                if (selected) openSiteCapsule(capsuleId, navigateToStart)
            }
            return true
        }
        val rememberedTab = capsuleTabIds[capsule.id]
            ?.let { tabId -> activeTabs.firstOrNull { it.id == tabId && !it.isIncognito } }
        val matchingSelectedTab = selectedTab.takeIf { tab ->
            !tab.isIncognito &&
                tab.profileId == capsule.profileId &&
                (tab.isFreshBlankTab || tab.url == capsule.startUrl)
        }
        val targetTab = rememberedTab ?: matchingSelectedTab ?: run {
            val previousTabId = selectedTabId
            val createdTabId = createTab(isIncognito = false)
            if (createdTabId == previousTabId && !selectedTab.isFreshBlankTab) return false
            selectedTab
        }
        if (selectedTabId != targetTab.id) selectTab(targetTab.id)
        activeCapsuleId = capsule.id
        activeCapsuleTabId = targetTab.id
        capsuleTabIds[capsule.id] = targetTab.id
        capsuleLibrary.reportUsed(capsule)
        if (navigateToStart && targetTab.url != capsule.startUrl) submitAddress(capsule.startUrl)
        return true
    }

    fun restoreSiteCapsule(capsuleId: String, tabId: String?): Boolean {
        val capsule = siteCapsules.firstOrNull { it.id == capsuleId } ?: return false
        val targetTab = tabId?.let { restoredId -> tabs.firstOrNull { it.id == restoredId } }
            ?: return false
        if (targetTab.isIncognito || targetTab.profileId != capsule.profileId) return false
        if (targetTab.url != BLANK_URL &&
            CapsuleNavigationRules.decide(capsule, targetTab.url) !=
            CapsuleNavigationDecision.StayInCapsule
        ) {
            return false
        }
        if (activeProfileId != capsule.profileId || capsule.profileId in lockedProfileIds) {
            requestProfileSelection(capsule.profileId) { selected ->
                if (selected) restoreSiteCapsule(capsuleId, tabId)
            }
            return true
        }
        if (selectedTabId != targetTab.id) selectTab(targetTab.id)
        activeCapsuleId = capsule.id
        activeCapsuleTabId = targetTab.id
        capsuleTabIds[capsule.id] = targetTab.id
        capsuleLibrary.reportUsed(capsule)
        if (targetTab.url == BLANK_URL) submitAddress(capsule.startUrl)
        return true
    }

    fun leaveSiteCapsule() {
        activeCapsuleId = null
        activeCapsuleTabId = null
    }

    fun openSiteCapsuleInFullCandy() {
        val capsule = activeSiteCapsule ?: return
        val transition = CapsuleFullCandyTransitionRules.resolve(
            capsule = capsule,
            activeCapsuleTabId = activeCapsuleTabId,
            selectedTabId = selectedTabId,
            selectedProfileId = selectedTab.profileId,
            selectedTabIsPrivate = selectedTab.isIncognito,
        )
        if (transition !is CapsuleFullCandyTransition.KeepCurrentTab) return
        leaveSiteCapsule()
    }

    fun openNormalHomeFromInvalidCapsule() {
        leaveSiteCapsule()
        if (selectedTab.isIncognito) {
            updateTab(selectedTabId) {
                it.copy(
                    title = "",
                    url = BLANK_URL,
                    progress = 0,
                    isLoading = false,
                    canGoBack = false,
                    canGoForward = false,
                    blockedCount = 0,
                    error = null,
                    failureKind = null,
                    httpStatusCode = null,
                )
            }
            setBlankTabIncognito(false)
            clearExternalNavigationAuthorization(selectedTabId)
            closeBrowserEngineSession(selectedTabId)

        } else if (!selectedTab.isFreshBlankTab) {
            val previousTabId = selectedTabId
            if (createTab(BLANK_URL, isIncognito = false) == previousTabId) {
                submitAddress(BLANK_URL)
            }
        }
    }

    fun openNormalHome(): Boolean {
        if (isActiveProfileLocked) return false
        leaveSiteCapsule()
        StartupHomeRules.reusableBlankTabId(activeTabs)?.let { tabId ->
            if (selectedTabId != tabId) selectTab(tabId)
            return true
        }
        val previousTabId = selectedTabId
        return createTab(BLANK_URL, isIncognito = false) != previousTabId
    }

    fun upsertSiteCapsule(
        draft: SiteCapsuleDraft,
        sourceFavicon: Bitmap? = null,
        customIcon: Bitmap? = null,
    ): CapsuleSaveResult {
        val existing = draft.id?.let(capsuleLibrary::find)
        if (
            draft.profileId in lockedProfileIds ||
            existing?.profileId in lockedProfileIds
        ) return CapsuleSaveResult.Invalid
        return capsuleLibrary.upsert(
            draft = draft,
            isProfileValid = profiles.any { it.id == draft.profileId } && !isSyncedProfile(draft.profileId),
            multiProfileSupported = isProfileIsolationSupported,
            sourceFavicon = sourceFavicon,
            customIcon = customIcon,
        )
    }

    fun deleteSiteCapsule(capsuleId: String, deleteDedicatedProfileConfirmed: Boolean): Boolean {
        val capsule = siteCapsules.firstOrNull { it.id == capsuleId } ?: return false
        if (capsule.profileId in lockedProfileIds) return false
        val plan = CapsuleDeletionRules.plan(capsule, siteCapsules.filterNot { it.id == capsuleId }, deleteDedicatedProfileConfirmed)
        if (plan.deleteDedicatedProfile) {
            val addedDefault = profiles.size == 1 && profiles.single().id != DEFAULT_PROFILE_ID
            if (addedDefault) profiles += DEFAULT_BROWSER_PROFILE
            if (!deleteProfile(capsule.profileId, capsuleId)) {
                if (addedDefault) profiles.removeAll { it.id == DEFAULT_PROFILE_ID }
                return false
            }
        }
        return finishSiteCapsuleDeletion(capsuleId)
    }

    fun deleteSiteCapsuleAsync(capsuleId: String, deleteDedicatedProfileConfirmed: Boolean, onComplete: (Boolean) -> Unit) {
        val capsule = siteCapsules.firstOrNull { it.id == capsuleId }
        if (capsule == null || capsule.profileId in lockedProfileIds) return onComplete(false)
        val plan = CapsuleDeletionRules.plan(capsule, siteCapsules.filterNot { it.id == capsuleId }, deleteDedicatedProfileConfirmed)
        if (!plan.deleteDedicatedProfile) return onComplete(finishSiteCapsuleDeletion(capsuleId))
        val addedDefault = profiles.size == 1 && profiles.single().id != DEFAULT_PROFILE_ID
        if (addedDefault) profiles += DEFAULT_BROWSER_PROFILE
        deleteProfileAsync(capsule.profileId, capsuleId) { deleted ->
            if (!deleted && addedDefault) profiles.removeAll { it.id == DEFAULT_PROFILE_ID }
            onComplete(deleted && finishSiteCapsuleDeletion(capsuleId))
        }
    }

    private fun finishSiteCapsuleDeletion(capsuleId: String): Boolean {
        val capsule = siteCapsules.firstOrNull { it.id == capsuleId } ?: return false
        if (capsule.profileId in lockedProfileIds) return false
        if (activeCapsuleId == capsuleId) leaveSiteCapsule()
        capsuleTabIds.remove(capsuleId)
        return capsuleLibrary.remove(capsuleId)
    }

    fun siteCapsuleSourceIcon(capsuleId: String): Bitmap? {
        val capsule = siteCapsules.firstOrNull { it.id == capsuleId } ?: return null
        if (capsule.profileId in lockedProfileIds) return null
        return capsuleLibrary.sourceIcon(capsuleId)
    }

    fun siteCapsuleCustomIcon(capsuleId: String): Bitmap? {
        val capsule = siteCapsules.firstOrNull { it.id == capsuleId } ?: return null
        if (capsule.profileId in lockedProfileIds) return null
        return capsuleLibrary.customIcon(capsuleId)
    }

    fun siteCapsuleRenderedIcon(capsuleId: String): Bitmap? = capsuleLibrary.renderedIcon(capsuleId)

    internal fun refreshToppingCatalog() = extensionCoordinator.refreshToppingCatalog()

    internal fun setToppingEnabled(
        toppingId: String,
        enabled: Boolean,
        onComplete: (Boolean) -> Unit = {},
    ) = extensionCoordinator.setToppingEnabled(toppingId, enabled, onComplete)

    internal fun updateTopping(
        toppingId: String,
        onComplete: (Boolean) -> Unit = {},
    ) = extensionCoordinator.updateTopping(toppingId, onComplete)

    internal fun saveUserScript(
        id: String?,
        source: String,
        onComplete: (UserScriptSaveOutcome) -> Unit,
    ) = extensionCoordinator.saveUserScript(id, source, onComplete)

    internal fun setUserScriptEnabled(
        id: String,
        enabled: Boolean,
        onComplete: (Boolean) -> Unit = {},
    ) = extensionCoordinator.setUserScriptEnabled(id, enabled, onComplete)

    internal fun setUserScriptFrameScope(
        id: String,
        allowedFrameScope: ToppingFrameScope,
        onComplete: (Boolean) -> Unit = {},
    ) = extensionCoordinator.setUserScriptFrameScope(id, allowedFrameScope, onComplete)

    internal fun deleteUserScript(id: String, onComplete: (Boolean) -> Unit = {}) =
        extensionCoordinator.deleteUserScript(id, onComplete)

    private fun reassignSiteCapsules(
        sourceProfileId: String,
        fallbackProfile: BrowserProfile,
        excludedCapsuleId: String? = null,
    ) = capsuleLibrary.reassign(sourceProfileId, fallbackProfile.id, excludedCapsuleId)

    fun hasTabCapacity(nowMillis: Long = System.currentTimeMillis()): Boolean =
        tabs.size - staleTabIds(nowMillis).size < MAX_TABS

    fun prepareTabCreation(
        targetProfileId: String = activeProfileId,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        pruneStaleTabs(nowMillis)
        val requiredTabCount = if (
            targetProfileId != activeProfileId && tabs.none { it.profileId == targetProfileId }
        ) {
            2
        } else {
            1
        }
        return tabs.size <= MAX_TABS - requiredTabCount
    }

    fun createTab(
        initialUrl: String = BLANK_URL,
        isIncognito: Boolean = selectedTab.isIncognito,
        openerTabId: String? = null,
        authorizeInitialExternalNavigation: Boolean = false,
    ): String {
        if (browsingDataClearPending) return selectedTabId
        val nowMillis = System.currentTimeMillis()
        if (!prepareTabCreation(nowMillis = nowMillis)) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_tab_limit_reached, MAX_TABS),
                Toast.LENGTH_SHORT,
            ).show()
            return selectedTabId
        }
        if (activeCapsuleTabId != null) leaveSiteCapsule()
        clearPermissionActivity(selectedTabId)
        touchTab(selectedTabId, nowMillis)
        val resolvedUrl = if (initialUrl == BLANK_URL) {
            BLANK_URL
        } else {
            AddressResolver.resolve(
                input = initialUrl,
                searchEngine = searchEngine,
                searxngInstanceUrl = searxngSettings.instanceUrl,
            )
        }
        val tab = newTabState(
            url = resolvedUrl,
            nowMillis = nowMillis,
            isIncognito = isIncognito && !isSyncedProfile(activeProfileId),
            openerTabId = openerTabId,
        )
        if (authorizeInitialExternalNavigation) {
            ExternalNavigationGrantRules.start(
                url = resolvedUrl,
                nowElapsedRealtime = SystemClock.elapsedRealtime(),
            )?.let { grant ->
                pendingInitialExternalNavigationGrants[tab.id] = grant
            }
        }
        tabs += tab
        syncOutbox.markTabPending(tab)
        updateSelectedTabId(tab.id)
        rememberSelectedTab(activeProfileId, tab.id)
        syncOutbox.enqueueTab(tab.id)
        persist()
        return tab.id
    }

    fun duplicateSelectedTab(): String? {
        val sourceTab = selectedTab
        if (sourceTab.url == BLANK_URL) return null
        val duplicateTabId = createTab(
            initialUrl = sourceTab.url,
            isIncognito = sourceTab.isIncognito,
        )
        return duplicateTabId.takeUnless { it == sourceTab.id }
    }

    fun createBackgroundTab(
        initialUrl: String,
        openerTabId: String? = null,
        isIncognito: Boolean? = null,
        transientPopup: Boolean = false,
    ): String? {
        pruneStaleTabs()
        if (tabs.size >= MAX_TABS) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_tab_limit_reached, MAX_TABS),
                Toast.LENGTH_SHORT,
            ).show()
            return null
        }
        val openerTab = openerTabId?.let { id -> tabs.firstOrNull { tab -> tab.id == id } }
        val resolvedUrl = if (initialUrl == BLANK_URL) {
            BLANK_URL
        } else {
            AddressResolver.resolve(
                input = initialUrl,
                searchEngine = searchEngine,
                searxngInstanceUrl = searxngSettings.instanceUrl,
            )
        }
        val tab = newTabState(
            url = resolvedUrl,
            nowMillis = System.currentTimeMillis(),
            isIncognito = isIncognito ?: openerTab?.isIncognito ?: selectedTab.isIncognito,
            openerTabId = openerTabId,
            profileId = openerTab?.profileId ?: activeProfileId,
        )
        tabs += tab
        if (!transientPopup) {
            syncOutbox.markTabPending(tab)
            syncOutbox.enqueueTab(tab.id)
        }
        if (transientPopup) transientPopupTabIds += tab.id
        persist()
        if (!transientPopup) {
            contentActions.requestAddressBarPulse()
            contentActions.dismiss()
        }
        return tab.id
    }

    /**
     * Opens tabs received from another phone (V26) unloaded, in one new group named after the
     * sending device, within the tab limit. Returns the opened tabs' ids (for undo); they load when shown.
     */
    internal fun openTransferredTabs(transferred: List<LocalTransferTab>, deviceName: String): List<String> {
        pruneStaleTabs()
        val now = System.currentTimeMillis()
        val opened = transferred.take((MAX_TABS - tabs.size).coerceAtLeast(0)).map { item ->
            newTabState(url = item.url, nowMillis = now).copy(title = item.title, isLoading = false)
        }
        if (opened.isEmpty()) return emptyList()
        tabs += opened
        opened.forEach { tab ->
            syncOutbox.markTabPending(tab)
            syncOutbox.enqueueTab(tab.id)
        }
        persist()
        tabStackController.create(opened.map(BrowserTab::id), deviceName.trim(), TabStackColor.Grape)
        return opened.map(BrowserTab::id)
    }

    fun openBlockedPopup(token: Long) {
        val offer = blockedPopupOffer?.takeIf { it.token == token } ?: return
        val tab = tabs.firstOrNull { it.id == offer.popupTabId } ?: run {
            blockedPopupOffer = null
            return
        }
        val view = browserEngineSessions[tab.id] ?: run {
            blockedPopupOffer = null
            closeTab(tab.id)
            return
        }
        if (tab.profileId != activeProfileId || tab.profileId in lockedProfileIds) {
            requestProfileSelection(tab.profileId) { selected ->
                if (selected) openBlockedPopup(token)
            }
            return
        }
        blockedPopupOffer = null
        transientPopupTabIds.remove(tab.id)
        if (!FederatedLoginRules.isProviderNavigation(offer.targetUrl)) {
            federatedLoginCompatibilityTabIds.remove(tab.id)
        }
        updateTab(tab.id) { current -> current.startingLoad(url = offer.targetUrl) }
        tabs.firstOrNull { it.id == tab.id }?.let(syncOutbox::markTabPending)
        syncOutbox.scheduleNavigation(tab.id)
        loadGeckoWithPrivacy(tab.id, view, offer.targetUrl)
        selectTab(tab.id)
    }

    fun dismissBlockedPopup(token: Long) {
        val offer = blockedPopupOffer?.takeIf { it.token == token } ?: return
        blockedPopupOffer = null
        closeTab(offer.popupTabId)
    }

    fun allowPopupPrompt(token: Long) = privacyCoordinator.allowPopupPrompt(token)

    fun dismissPopupPrompt(token: Long) = privacyCoordinator.dismissPopupPrompt(token)

    fun showFederatedLoginOptions(token: Long) = privacyCoordinator.showFederatedLoginOptions(token)

    fun respondToFederatedLoginOffer(
        token: Long,
        choice: FederatedLoginPromptChoice,
    ) = privacyCoordinator.respondToFederatedLoginOffer(token, choice)

    fun revokeFederatedLoginCompatibility(tabId: String): Boolean =
        privacyCoordinator.revokeFederatedLoginCompatibility(tabId)

    fun showCaptchaCompatibilityOptions(token: Long) =
        privacyCoordinator.showCaptchaCompatibilityOptions(token)

    fun respondToCaptchaCompatibilityOffer(
        token: Long,
        choice: CaptchaCompatibilityPromptChoice,
    ) = privacyCoordinator.respondToCaptchaCompatibilityOffer(token, choice)

    fun revokeThirdPartyCookieCompatibility(tabId: String): Boolean =
        privacyCoordinator.revokeThirdPartyCookieCompatibility(tabId)

    fun createProfile(
        emoji: String,
        isolationEnabled: Boolean = false,
        name: String = "",
        accent: WorkspaceAccent = WorkspaceAccent.Default,
    ): String? {
        if (!profilesEnabled) return null
        if (localProfiles.size >= MAX_PROFILES) {
            Toast.makeText(
                activity,
                activity.resources.getQuantityString(
                    R.plurals.toast_profile_limit_reached,
                    MAX_PROFILES,
                    MAX_PROFILES,
                ),
                Toast.LENGTH_SHORT,
            ).show()
            return null
        }
        if (tabs.size >= MAX_TABS) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_tab_limit_reached, MAX_TABS),
                Toast.LENGTH_SHORT,
            ).show()
            return null
        }
        val profile = BrowserProfileRules.create(
            draft = BrowserProfileDraft(
                emoji = emoji,
                isolationRequested = isolationEnabled,
                name = name,
                accent = accent,
            ),
            profileId = UUID.randomUUID().toString(),
            isolationSupported = isProfileIsolationSupported,
        ) ?: return null
        dismissClosedTabUndo()
        val previousTabId = selectedTabId
        clearPermissionActivity(previousTabId)
        touchTab(previousTabId, System.currentTimeMillis())
        profiles += profile
        activeProfileId = profile.id
        profileWallpapers.refreshNewTab()
        val tab = newTabState()
        tabs += tab
        updateSelectedTabId(tab.id)
        rememberSelectedTab(profile.id, tab.id)
        persist()
        return profile.id
    }

    fun selectProfile(profileId: String): Boolean {
        if (!profilesEnabled) return false
        if (profileId == activeProfileId || profiles.none { it.id == profileId }) return false
        if (profileId in lockedProfileIds) return false
        return selectProfileNow(profileId)
    }

    fun requestProfileSelection(profileId: String, onComplete: (Boolean) -> Unit): Boolean {
        if (destroyed) return false
        if (profiles.none { profile -> profile.id == profileId }) {
            mainHandler.post { if (!destroyed) onComplete(false) }
            return true
        }
        if (profileId == activeProfileId) {
            if (!isActiveProfileLocked) {
                mainHandler.post { if (!destroyed) onComplete(true) }
            } else {
                if (!profileLock.canAuthenticate) {
                    mainHandler.post { if (!destroyed) onComplete(false) }
                    return true
                }
                requestProfileAuthentication(ProfileAuthenticationPurpose.Unlock) { authenticated ->
                    if (authenticated) unlockProfile(profileId)
                    onComplete(authenticated)
                }
            }
            return true
        }
        if (!profilesEnabled) {
            mainHandler.post { if (!destroyed) onComplete(false) }
            return true
        }
        if (profileId !in lockedProfileIds) {
            val selected = selectProfileNow(profileId)
            mainHandler.post { if (!destroyed) onComplete(selected) }
            return true
        }
        if (!profileLock.canAuthenticate) {
            mainHandler.post { if (!destroyed) onComplete(false) }
            return true
        }
        requestProfileAuthentication(ProfileAuthenticationPurpose.Unlock) { authenticated ->
            if (!authenticated) {
                onComplete(false)
                return@requestProfileAuthentication
            }
            unlockProfile(profileId)
            onComplete(selectProfileNow(profileId))
        }
        return true
    }

    fun requestProfileAccess(profileId: String, onComplete: (Boolean) -> Unit): Boolean {
        if (destroyed) return false
        if (profiles.none { profile -> profile.id == profileId }) {
            mainHandler.post { if (!destroyed) onComplete(false) }
            return true
        }
        if (profileId !in lockedProfileIds) {
            mainHandler.post { if (!destroyed) onComplete(true) }
            return true
        }
        requestProfileAuthentication(ProfileAuthenticationPurpose.Unlock) { authenticated ->
            if (!authenticated || profiles.none { profile -> profile.id == profileId }) {
                onComplete(false)
                return@requestProfileAuthentication
            }
            unlockProfile(profileId)
            onComplete(profileId !in lockedProfileIds)
        }
        return true
    }

    private fun selectProfileNow(profileId: String): Boolean {
        if (!profilesEnabled || browsingDataClearPending) return false
        if (profileId == activeProfileId || profiles.none { it.id == profileId }) return false
        if (activeCapsuleId != null) leaveSiteCapsule()
        dismissClosedTabUndo()
        val previousTabId = selectedTabId
        clearPermissionActivity(previousTabId)
        touchTab(previousTabId, System.currentTimeMillis())
        rememberSelectedTab(activeProfileId, previousTabId)
        activeProfileId = profileId
        profileWallpapers.refreshNewTab()
        releaseActiveProfileTabSwitcherWallpaper()
        val profile = profiles.first { it.id == profileId }
        val targetTab = profile.selectedTabId
            ?.let { tabId -> tabs.firstOrNull { it.id == tabId && it.profileId == profileId } }
            ?: activeTabs.maxByOrNull(BrowserTab::lastAccessedAt)
            ?: newTabState().also(tabs::add)
        updateSelectedTabId(targetTab.id)
        touchTab(targetTab.id, System.currentTimeMillis())
        rememberSelectedTab(profileId, targetTab.id)
        persist()
        return true
    }

    fun retryActiveProfileAuthentication() {
        if (!isActiveProfileLocked) return
        requestProfileAuthentication(ProfileAuthenticationPurpose.Unlock) { authenticated ->
            if (authenticated) unlockProfile(activeProfileId)
        }
    }

    fun leaveLockedProfile(): Boolean {
        if (!isActiveProfileLocked) return false
        val targetProfileId = (
            localProfiles.firstOrNull { it.id != activeProfileId && it.id !in lockedProfileIds }
                ?: profiles.firstOrNull { it.id != activeProfileId && it.id !in lockedProfileIds }
            )?.id ?: return false
        if (!profilesEnabled) {
            profilesEnabled = true
            store.saveProfilesEnabled(true)
        }
        return selectProfileNow(targetProfileId)
    }

    fun updateProfileProtection(
        profileId: String,
        protection: ProfileProtection?,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val index = profiles.indexOfFirst { profile -> profile.id == profileId }
        if (index < 0) {
            onComplete(false)
            return
        }
        val current = profiles[index]
        val candidate = BrowserProfileRules.updateProtection(
            profile = current,
            protection = protection,
            protectionSupported = isProfileProtectionSupported,
        )
        if (candidate == null) {
            onComplete(false)
            return
        }
        requestProfileAuthentication(ProfileAuthenticationPurpose.Configure) { authenticated ->
            if (!authenticated) {
                onComplete(false)
                return@requestProfileAuthentication
            }
            val currentIndex = profiles.indexOfFirst { profile -> profile.id == profileId }
            if (currentIndex < 0 || profiles[currentIndex] != current || destroyed) {
                onComplete(false)
                return@requestProfileAuthentication
            }
            profiles[currentIndex] = candidate
            protectionReport.onWorkspaceProtectionChanged(current.protection != null, candidate.protection != null)
            if (candidate.protection == null) {
                profileLock.forget(profileId)
            } else {
                unlockProfile(profileId)
            }
            persist()
            onComplete(true)
        }
    }

    fun authenticateProtectedProfilesForExport(onComplete: (Boolean) -> Unit) {
        if (!hasProtectedProfiles) {
            onComplete(true)
            return
        }
        requestProfileAuthentication(ProfileAuthenticationPurpose.Export, onComplete)
    }

    private fun requestProfileAuthentication(
        purpose: ProfileAuthenticationPurpose,
        onComplete: (Boolean) -> Unit,
    ) = profileLock.authenticate(purpose, onComplete)

    private fun unlockProfile(profileId: String) = profileLock.unlock(profileId)

    /** The selected page comes back after a lock: its view reattaches and, in front, it runs. */
    private fun resumeUnlockedSelectedTab() {
        engineViewRevision++
        if (!isActivityResumed || isSelectedContentLocked) return
        if (externalLinkPreviewState == null) browserEngineSessions[selectedTabId]?.setActive(true)
        externalLinkPreviewRuntime?.geckoBinding?.session?.setActive(true)
        if (isActivityStarted) VolaRemoteSync.attach(activity.applicationContext, this)
        retryExternalNavigationRollbackAfterResume()
    }

    fun updateProfileEmoji(profileId: String, emoji: String): Boolean {
        if (profileId in lockedProfileIds) return false
        val index = profiles.indexOfFirst { it.id == profileId }
        if (index < 0) return false
        val updatedProfile = BrowserProfileRules.updateEmoji(
            profile = profiles[index],
            emoji = emoji,
        ) ?: return false
        profiles[index] = updatedProfile
        persist()
        return true
    }

    fun updateProfileName(profileId: String, name: String): Boolean =
        updateLocalProfile(profileId) { profile -> BrowserProfileRules.updateName(profile, name) }

    fun updateProfileAccent(profileId: String, accent: WorkspaceAccent): Boolean =
        updateLocalProfile(profileId) { profile ->
            BrowserProfileRules.updateAccent(profile, accent)
        }

    private fun updateLocalProfile(
        profileId: String,
        update: (BrowserProfile) -> BrowserProfile?,
    ): Boolean {
        if (profileId in lockedProfileIds) return false
        val index = profiles.indexOfFirst { it.id == profileId }
        if (index < 0) return false
        profiles[index] = update(profiles[index]) ?: return false
        persist()
        return true
    }

    fun updateProfileWallpaper(
        profileId: String,
        wallpaperTarget: ProfileWallpaperTarget,
        wallpaper: ProfileWallpaper?,
    ): Boolean {
        if (isSyncedProfile(profileId) || profileId in lockedProfileIds) return false
        val index = profiles.indexOfFirst { it.id == profileId }
        if (index < 0) return false
        profiles[index] = profiles[index].withWallpaper(
            target = wallpaperTarget,
            wallpaper = wallpaper?.let(ProfileWallpaperRules::sanitize),
        )
        persist()
        return true
    }

    fun releaseActiveProfileWallpaperForEditing(profileId: String) = profileWallpapers.releaseForEditing(profileId)

    fun restoreActiveProfileWallpapersAfterEditing() = profileWallpapers.restoreAfterEditing()

    fun loadActiveProfileTabSwitcherWallpaper(onReady: () -> Unit = {}) = profileWallpapers.loadTabSwitcher(onReady)

    fun releaseActiveProfileTabSwitcherWallpaper() = profileWallpapers.releaseTabSwitcher()

    fun setProfileIsolation(profileId: String, enabled: Boolean): Boolean {
        if (
            profileId in lockedProfileIds ||
            profileId in pendingRecallProfileDeletions ||
            profileId in pendingProfileIsolationChanges
        ) return false
        val current = profiles.firstOrNull { it.id == profileId } ?: return false
        if (current.isolationEnabled && !enabled && !BuildConfig.SYSTEM_WEBVIEW_ONLY) return false
        return applyProfileIsolation(profileId, enabled)
    }

    fun setProfileIsolationAsync(
        profileId: String,
        enabled: Boolean,
        onComplete: (Boolean) -> Unit,
    ) {
        if (profileId in lockedProfileIds || profileId in pendingRecallProfileDeletions ||
            !pendingProfileIsolationChanges.add(profileId)
        ) {
            onComplete(false)
            return
        }
        val current = profiles.firstOrNull { it.id == profileId }
        if (current == null || BrowserProfileRules.updateIsolation(
                profile = current,
                enabled = enabled,
                isolationSupported = isProfileIsolationSupported,
            ) == null
        ) {
            pendingProfileIsolationChanges.remove(profileId)
            onComplete(false)
            return
        }
        if (!current.isolationEnabled || BuildConfig.SYSTEM_WEBVIEW_ONLY) {
            val result = applyProfileIsolation(profileId, enabled)
            pendingProfileIsolationChanges.remove(profileId)
            onComplete(result)
            return
        }
        historyMutationExecutor.executeIfRunning {
            val pushCleared = awaitPushCleanup {
                engineFlavor.webPush.removeProfileSubscriptions(
                    activity.applicationContext,
                    profileId,
                )
            }
            mainHandler.post {
                val result = pushCleared && !destroyed &&
                    profiles.firstOrNull { it.id == profileId }?.isolationEnabled == true &&
                    applyProfileIsolation(profileId, enabled)
                pendingProfileIsolationChanges.remove(profileId)
                onComplete(result)
            }
        }
    }

    private fun applyProfileIsolation(profileId: String, enabled: Boolean): Boolean {
        val index = profiles.indexOfFirst { it.id == profileId }
        if (index < 0) return false
        val updatedProfile = BrowserProfileRules.updateIsolation(
            profile = profiles[index],
            enabled = enabled,
            isolationSupported = isProfileIsolationSupported,
        ) ?: return false
        val affectedTabIds = GeckoProfileStorageRules.affectedTabIds(tabs, profileId)
        profiles[index] = updatedProfile
        recreateEngineSessions(affectedTabIds)
        externalLinkPreviewState
            ?.takeIf { it.targetProfileId == profileId }
            ?.let(::recreateExternalLinkPreviewRuntime)
        persist()
        return true
    }

    fun deleteProfile(profileId: String, excludedCapsuleId: String? = null): Boolean {
        if (profileId in pendingProfileIsolationChanges) return false
        if (!BuildConfig.SYSTEM_WEBVIEW_ONLY &&
            profiles.firstOrNull { it.id == profileId }?.isolationEnabled == true
        ) return false
        return deleteProfileInternal(
            profileId = profileId,
            excludedCapsuleId = excludedCapsuleId,
            recallAlreadyDeleted = false,
        )
    }

    fun deleteProfileAsync(
        profileId: String,
        excludedCapsuleId: String? = null,
        onComplete: (Boolean) -> Unit,
    ) {
        val complete: (Boolean) -> Unit = { deleted ->
            if (!deleted) workspaceDeletionFailures++
            onComplete(deleted)
        }
        if (!canDeleteProfile(profileId) || profileId in pendingProfileIsolationChanges ||
            !pendingRecallProfileDeletions.add(profileId)
        ) {
            complete(false)
            return
        }
        val finish: (Boolean) -> Unit = { deleted ->
            pendingRecallProfileDeletions.remove(profileId)
            complete(deleted)
        }
        val isolated = profiles.firstOrNull { it.id == profileId }?.isolationEnabled == true
        if (!isolated || BuildConfig.SYSTEM_WEBVIEW_ONLY) {
            deleteProfileRecallThenCommit(profileId, excludedCapsuleId, finish)
            return
        }
        // Steps that can still fail run before Recall, which can't be restored once deleted.
        historyMutationExecutor.executeIfRunning {
            val pushCleared = awaitPushCleanup {
                engineFlavor.webPush.removeProfileSubscriptions(
                    activity.applicationContext,
                    profileId,
                )
            }
            mainHandler.post {
                if (pushCleared && !destroyed && canDeleteProfile(profileId) &&
                    profiles.firstOrNull { it.id == profileId }?.isolationEnabled == true
                ) {
                    deleteProfileRecallThenCommit(profileId, excludedCapsuleId, finish)
                } else {
                    finish(false)
                }
            }
        }
    }

    private fun deleteProfileRecallThenCommit(
        profileId: String,
        excludedCapsuleId: String?,
        finish: (Boolean) -> Unit,
    ) {
        recallRepository.deleteProfilesAsync(setOf(profileId)) { deleted ->
            finish(
                deleted && !destroyed && canDeleteProfile(profileId) && deleteProfileInternal(
                    profileId = profileId,
                    excludedCapsuleId = excludedCapsuleId,
                    recallAlreadyDeleted = true,
                ),
            )
        }
    }

    /** The settings sheet offers «Delete» on the same terms [deleteProfileAsync] accepts it. */
    fun canDeleteProfile(profileId: String): Boolean =
        !browsingDataClearPending && profiles.any { it.id == profileId } && !isSyncedProfile(profileId) &&
            !isBoundSyncProfile(profileId) && profileId !in lockedProfileIds &&
            deletionFallbackProfile(profileId) != null

    private fun deletionFallbackProfile(profileId: String): BrowserProfile? =
        WorkspaceDeletionRules.fallbackProfileId(
            localProfileIds = localProfiles.map(BrowserProfile::id),
            activeProfileId = activeProfileId,
            deletedProfileId = profileId,
        )?.let { id -> localProfiles.firstOrNull { it.id == id } }

    private fun deleteProfileInternal(
        profileId: String,
        excludedCapsuleId: String?,
        recallAlreadyDeleted: Boolean,
    ): Boolean {
        if (
            browsingDataClearPending ||
            localProfiles.size <= 1 ||
            isSyncedProfile(profileId) ||
            isBoundSyncProfile(profileId) ||
            profileId in lockedProfileIds
        ) {
            return false
        }
        val profileIndex = profiles.indexOfFirst { it.id == profileId }
        if (profileIndex < 0) return false
        if (closedTabUndoOffer?.tab?.profileId == profileId) dismissClosedTabUndo()
        val fallbackProfile = deletionFallbackProfile(profileId) ?: return false
        val removedProfileTrailTabIds = (
            tabs.asSequence() + snoozedTabs.asSequence().map { snoozed -> snoozed.tab }
        )
            .filter { tab -> tab.profileId == profileId && !tab.isIncognito }
            .mapTo(linkedSetOf(), BrowserTab::id)
        val previewToRecreate = externalLinkPreviewState
            ?.takeIf { it.targetProfileId == profileId }
            ?.copy(targetProfileId = fallbackProfile.id)
        if (previewToRecreate != null) {
            releaseExternalLinkPreviewRuntime(resumeSelectedTab = false)
        }
        val movedTabIds = GeckoProfileStorageRules.affectedTabIds(tabs, profileId)
        // Native context deletion requires every session in that context to be closed first.
        dismissFirefoxExtensionPopup()
        contentActions.dismiss()
        destroyLinkPeekPreviewSessions()
        movedTabIds.forEach(::closeBrowserEngineSession)
        val removedProfile = profiles[profileIndex]
        if (GeckoProfileStorageRules.requiresContextDeletion(removedProfile.isolationEnabled) &&
            !browserEngineSessionFactory.requestProfileDataDeletion(profileId)
        ) return false
        val historyMutation = historyRepository.clearProfiles(
            profileIds = setOf(profileId),
            trailTabIds = removedProfileTrailTabIds,
            recallAlreadyDeleted = recallAlreadyDeleted,
        )
        if (!historyMutation.committed) return false
        startupCoordinator.markHistoryMutated()
        if (historyMutation.history.size != history.size) {
            history.clear()
            history += historyMutation.history
        }
        reassignSiteCapsules(profileId, fallbackProfile, excludedCapsuleId)
        profileFavorites.forget(profileId)
        hiddenDistractions.forgetProfile(profileId)
        removedProfileTrailTabIds.forEach(splitSessionCoordinator::deletePersistedStates)
        movedTabIds.forEach(extensionTabMuteOverrides::remove)
        movedTabIds.forEach(::clearPrivacyDataForTab)
        filterBook.forgetProfile(profileId)
        privacyCoordinator.deleteProfileData(profileId)
        siteDomainSettings.forEach { domains -> domains.forgetProfile(profileId) }
        downloadsCoordinator.permissionRepository.removeProfile(profileId)
        downloadsCoordinator.permissionAccess.touch()
        val movedTabs = GeckoProfileStorageRules.movedTabs(
            tabs = tabs,
            sourceProfileId = profileId,
            targetProfileId = fallbackProfile.id,
        )
        tabs.clear()
        tabs += movedTabs
        val reassignedSnoozed = snoozedTabs.map { snoozed ->
            if (snoozed.tab.profileId == profileId) {
                snoozed.copy(tab = snoozed.tab.copy(profileId = fallbackProfile.id))
            } else {
                snoozed
            }
        }
        if (snoozedTabStore.save(reassignedSnoozed)) {
            startupCoordinator.markSnoozedTabsMutated()
            snoozedTabs.clear()
            snoozedTabs += reassignedSnoozed
        }
        movedTabIds.forEach { tabId ->
            privacyCoordinator.updateProtectionRequestContext(tabId, pageUrls[tabId])
        }
        profiles.removeAt(profileIndex)
        essentials.forgetProfile(profileId)
        profileLock.forget(profileId)
        profileWallpaperExecutor.executeIfRunning { profileWallpaperStore.delete(profileId) }
        val profileTrailRedactions = store.loadPendingCandyTrailRedactions().filter { redaction ->
            redaction.tabIds.any(removedProfileTrailTabIds::contains)
        }
        applyCandyTrailRedactions(profileTrailRedactions)
        candyTrailRepository.processPendingRedactions()
        if (profileId == activeProfileId) {
            activeProfileId = fallbackProfile.id
            profileWallpapers.refreshNewTab()
            loadActiveProfileTabSwitcherWallpaper()
        }
        val fallbackTabs = tabs.filter { it.profileId == fallbackProfile.id }
        tabOrder.replaceProfileTabs(fallbackProfile.id, TabPinningRules.orderedTabs(fallbackTabs))
        // A remote active workspace stays active; only a local fallback takes over the selection.
        val fallbackSelection = if (activeProfileId != fallbackProfile.id) null else {
            selectedTabId.takeIf { selectedId ->
                tabs.any { it.id == selectedId && it.profileId == fallbackProfile.id }
            } ?: fallbackProfile.selectedTabId?.takeIf { selectedId ->
                tabs.any { it.id == selectedId && it.profileId == fallbackProfile.id }
            } ?: activeTabs.firstOrNull()?.id
        }
        if (fallbackSelection != null) {
            updateSelectedTabId(fallbackSelection)
            rememberSelectedTab(fallbackProfile.id, fallbackSelection)
        }
        reconcileCandyTrailForks(System.currentTimeMillis())
        persist()
        previewToRecreate?.let(::createExternalLinkPreviewRuntime)
        return true
    }

    fun moveTabToProfile(tabId: String, profileId: String): Boolean {
        if (!profilesEnabled) return false
        val sourceTab = tabs.firstOrNull { it.id == tabId } ?: return false
        if (isSessionEphemeralTab(tabId)) return false
        if (
            sourceTab.profileId == profileId ||
            profileId in lockedProfileIds ||
            profiles.none { it.id == profileId }
        ) return false
        val targetIsSynced = isSyncedProfile(profileId)
        val targetSyncs = isSyncTargetProfile(profileId)
        if (sourceTab.isIncognito && targetIsSynced) return false
        if (sourceTab.profileId == activeProfileId && activeTabs.size == 1 && tabs.size >= MAX_TABS) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_tab_limit_reached, MAX_TABS),
                Toast.LENGTH_SHORT,
            ).show()
            return false
        }
        val sourceIndex = activeTabs.indexOfFirst { it.id == tabId }
        if (isSyncTargetProfile(sourceTab.profileId)) syncOutbox.enqueueClose(sourceTab)
        val movedTab = sourceTab.copy(
            profileId = profileId,
            isIncognito = sourceTab.isIncognito && !targetIsSynced,
            blockedCount = 0,
            syncCandyId = if (targetSyncs && !sourceTab.isIncognito) {
                sourceTab.syncCandyId ?: UUID.randomUUID().toString()
            } else {
                null
            },
        )
        if (tabId == selectedTabId) clearPermissionActivity(tabId)
        clearPrivacyDataForTab(tabId)
        if (GeckoProfileStorageRules.contextChanged(sourceTab, movedTab)) {
            closeBrowserEngineSession(tabId)
            splitSessionCoordinator.deletePersistedStates(tabId)
        }
        updateTab(tabId) { movedTab }
        updateProtectionRequestContext(tabId, pageUrls[tabId])

        tabOrder.replaceProfileTabs(
            profileId,
            TabPinningRules.orderedTabs(tabs.filter { it.profileId == profileId }),
        )
        if (targetSyncs && !movedTab.isIncognito) {
            syncOutbox.markTabPending(movedTab)
            syncOutbox.enqueueTab(movedTab.id)
        }
        if (tabId == selectedTabId) {
            updateSelectedTabId(
                activeTabs.getOrNull(sourceIndex.coerceAtMost(activeTabs.lastIndex))?.id
                    ?: newTabState(isIncognito = sourceTab.isIncognito).also(tabs::add).id,
            )
            touchTab(selectedTabId, System.currentTimeMillis())
            rememberSelectedTab(activeProfileId, selectedTabId)
        }
        reconcileCandyTrailForks(System.currentTimeMillis())
        persist()
        return true
    }

    fun compatibleMoveTargetProfiles(tabId: String): List<BrowserProfile> {
        if (!profilesEnabled || isSessionEphemeralTab(tabId)) return emptyList()
        val sourceTab = tabs.firstOrNull { tab -> tab.id == tabId } ?: return emptyList()
        return profiles.filter { profile ->
            profile.id != sourceTab.profileId &&
                profile.id !in lockedProfileIds &&
                (!sourceTab.isIncognito || !profile.isSynced)
        }
    }

    fun downloadContextImage() {
        val tabId = currentContentActionTabId() ?: return
        val imageUrl = contentActions.target?.imageUrl ?: return
        requestContextDownload(tabId, imageUrl)
    }

    fun downloadContextLink() {
        val tabId = currentContentActionTabId() ?: return
        val linkUrl = contentActions.target?.linkUrl ?: return
        requestContextDownload(tabId, linkUrl)
    }

    private fun requestContextDownload(tabId: String, url: String) {
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return
        val request = BrowserDownloadRequestFactory.create(
            url = safeUrl,
            referrer = referrerFor(tabId),
        ) ?: return
        val session = browserEngineSessionFor(tabId)
        val generation = navigationGenerations[tabId]
        val sourceUrl = tabs.firstOrNull { it.id == tabId }?.url
        val isSourceCurrent = {
            isGeckoRendererCurrent(tabId, session, generation) &&
                tabs.firstOrNull { it.id == tabId }?.url == sourceUrl
        }
        var reported = false
        fun report(result: DownloadActionResult) {
            if (reported) return
            reported = true
            showDownloadResult(result)
        }
        fun reportFailure() = report(
            DownloadActionResult.Failed(activity.getString(R.string.error_download_start_failed)),
        )
        contentActions.dismiss()
        val result = downloadsCoordinator.downloadRouter.route(
            request = request,
            tabId = tabId,
            builtInDownload = {
                if (isSourceCurrent()) {
                    val cancellation = session.startContextDownload(
                        request = GeckoContextDownloadRequest(safeUrl, referrer = request.referrer),
                        listener = object : GeckoDownloadTransferListener {
                            override fun onMetadata(
                                metadata: GeckoDownloadTransferMetadata,
                                decision: GeckoDownloadMetadataDecision,
                            ) {
                                // The link only guessed the name and type; the response tells the truth.
                                val final = BrowserDownloadRequest(metadata.sourceUrl, metadata.fileName, metadata.mimeType)
                                val save = { if (isSourceCurrent()) decision.proceed() else decision.abort() }
                                if (!downloadsCoordinator.downloadSafety.holdFinal(request, final, save, decision::abort)) {
                                    decision.proceed()
                                }
                            }

                            override fun onStarted(start: GeckoDownloadTransferStart) {
                                report(DownloadActionResult.Enqueued(start.id.toLong(), start.fileName))
                            }

                            override fun onFailed(reason: GeckoDownloadFailure) = reportFailure()
                        },
                    )
                    if (cancellation == null) reportFailure()
                }
                null
            },
            isSourceCurrent = isSourceCurrent,
        )
        result?.let(::report)
    }

    private fun contextActionSourceTab(): BrowserTab? {
        val tabId = contentActions.sourceTabId ?: selectedTabId
        if (tabId != selectedTabId) return null
        return tabs.firstOrNull { tab -> tab.id == tabId }
    }

    private fun contextLinkSourceTab(): BrowserTab? = contextActionSourceTab()
        ?.takeIf { contentActions.target?.linkUrl != null }

    val canPersistContextLink: Boolean
        get() = contextLinkSourceTab()?.isIncognito == false

    val contextLinkSourceTabId: String?
        get() = contextLinkSourceTab()?.id

    val canSnoozeContextLink: Boolean
        get() = contextLinkSourceTab()?.let { tab ->
            !tab.isIncognito &&
                !isSyncedProfile(tab.profileId) &&
                !isSessionEphemeralTab(tab.id)
        } == true

    private fun currentContentActionTabId(): String? {
        contextActionSourceTab()?.let { tab -> return tab.id }
        contentActions.dismiss()
        return null
    }

    fun confirmDownloadChoice(managerId: String?) = downloadsCoordinator.confirmDownloadChoice(managerId)

    fun dismissDownloadChoice() = downloadsCoordinator.dismissDownloadChoice()

    fun openContextLinkInBackground() {
        val url = contentActions.target?.openLinkInBackgroundAction()?.url ?: return
        openContextLinkInBackground(url)
    }

    fun openContextLinkInBackground(url: String): Boolean {
        val sourceTab = contextLinkSourceTab() ?: return false
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        contentActions.dismiss()
        if (createBackgroundTab(safeUrl, openerTabId = sourceTab.id) != null) {
            contentActions.requestLinkPeekNewTabPulse()
            return true
        }
        return false
    }

    fun openContextLinkInForeground(url: String): Boolean {
        val sourceTab = contextLinkSourceTab() ?: return false
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        contentActions.dismiss()
        val tabId = createTab(
            initialUrl = safeUrl,
            isIncognito = sourceTab.isIncognito,
            openerTabId = sourceTab.id,
        )
        return tabId != sourceTab.id && selectedTabId == tabId
    }

    /**
     * Opens the link a v5 preview shows in a new tab next to its source, behind it or [foreground].
     * A live Gecko preview moves into the tab as it is, with no reload; the tab's history,
     * protection and extensions take it over. Otherwise the tab loads [url] itself.
     */
    fun openLinkPreviewInNewTab(previewView: View?, url: String, foreground: Boolean): Boolean {
        val sourceTab = contextLinkSourceTab() ?: return false
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        val binding = previewView?.let(geckoLinkPeekBindings::get)?.takeIf { binding ->
            binding.sourceTabId == sourceTab.id &&
                binding.contentRevision == contentActions.revision &&
                binding.committedUrl == safeUrl &&
                LinkPeekPreviewRules.canHandOver(binding.status)
        }
        val tabId = createBackgroundTab(
            initialUrl = if (binding == null) safeUrl else BLANK_URL,
            openerTabId = sourceTab.id,
            isIncognito = sourceTab.isIncognito,
        ) ?: return false
        if (binding != null) adoptLinkPeekPreview(binding, tabId, safeUrl)
        activeTabs.indexOfFirst { tab -> tab.id == sourceTab.id }
            .takeIf { index -> index >= 0 }
            ?.let { index -> tabOrder.positionCreatedTab(tabId, index + 1) }
        if (foreground) selectTab(tabId) else contentActions.requestLinkPeekNewTabPulse()
        return true
    }

    private fun adoptLinkPeekPreview(binding: GeckoLinkPeekBinding, tabId: String, url: String) {
        geckoLinkPeekBindings.remove(binding.view)
        releaseGeckoView(binding.session, binding.view)
        val tab = tabs.first { candidate -> candidate.id == tabId }
        val adopted = browserEngineSessionFactory.prepareAdoption(
            tabId = tabId,
            preview = binding.session,
            profileId = tab.profileId,
            isolationEnabled = profileForId(tab.profileId)?.isolationEnabled == true,
            isPrivate = tab.isIncognito,
        )
        if (adopted) {
            browserEngineSessionFor(tabId).announceAdoptedPage()
        } else {
            binding.session.execute(BrowserEngineCommands.close())
        }
        // A preview not yet at its page keeps loading it, or the tab loads it: either way, show it.
        if (tabs.first { it.id == tabId }.url == BLANK_URL) updateTab(tabId) { it.startingLoad(url = url) }
        persist()
    }

    private fun handleWebContentLongPress(target: WebContentTarget, tabId: String) {
        val outcome = LinkLongPressRules.outcome(
            action = linkLongPressAction,
            hasLinkTarget = target.linkUrl != null,
            canOpenInPrivate = canOpenLinkInPrivate,
        )
        contentActions.requestLongPressActionHaptic()
        when (outcome) {
            LinkLongPressOutcome.ShowContext -> contentActions.show(target, tabId)
            LinkLongPressOutcome.CopyLink -> {
                contentActions.dismiss()
                copyLink(requireNotNull(target.linkUrl))
            }
            LinkLongPressOutcome.Share -> {
                contentActions.dismiss()
                shareLink(requireNotNull(target.linkUrl))
            }
            LinkLongPressOutcome.DownloadLink -> {
                contentActions.show(target, tabId)
                downloadContextLink()
            }
            LinkLongPressOutcome.OpenInNewTabInBackground -> {
                contentActions.dismiss()
                createBackgroundTab(requireNotNull(target.linkUrl), openerTabId = tabId)
            }
            LinkLongPressOutcome.OpenInNewTabInForeground -> {
                contentActions.dismiss()
                val sourceTab = tabs.firstOrNull { tab -> tab.id == tabId } ?: return
                createTab(
                    initialUrl = requireNotNull(target.linkUrl),
                    isIncognito = sourceTab.isIncognito,
                    openerTabId = tabId,
                )
            }
            LinkLongPressOutcome.OpenInPrivateTabInBackground -> {
                if (!openLinkInPrivateBackground(requireNotNull(target.linkUrl))) {
                    contentActions.show(target, tabId)
                }
            }
            LinkLongPressOutcome.OpenInPrivateTabInForeground -> {
                if (!openLinkInPrivate(requireNotNull(target.linkUrl))) {
                    contentActions.show(target, tabId)
                }
            }
        }
    }

    fun openLinkInPrivateBackground(url: String): Boolean {
        if (!canOpenLinkInPrivate) return false
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        val openerTabId = selectedTabId
        contentActions.dismiss()
        return createBackgroundTab(
            initialUrl = safeUrl,
            openerTabId = openerTabId,
            isIncognito = true,
        ) != null
    }

    fun openLinkInPrivate(url: String): Boolean {
        if (!canOpenLinkInPrivate) return false
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return false
        val openerTabId = selectedTabId
        contentActions.dismiss()
        val tabId = createTab(
            initialUrl = safeUrl,
            isIncognito = true,
            openerTabId = openerTabId,
        )
        return tabId != openerTabId && selectedTab.isIncognito
    }

    fun openDefaultBrowserSettings() {
        if (!DefaultBrowserRole.request(activity)) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_default_browser_selection_unavailable),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun openSelectedPageExternally() = openPageExternally(selectedTabId)

    fun translateSelectedPage() = pageTranslation.translate(selectedTab.id, selectedTab.url, pageTranslationProvider)

    internal fun recoverPageTranslation(token: Long) = pageTranslation.recover(token)

    internal fun dismissPageTranslationRecovery(token: Long) = pageTranslation.dismiss(token)

    private fun showExternalAppOpenedToast() {
        Toast.makeText(
            activity,
            activity.getString(R.string.toast_opening_external_app),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun prepareExternalAppNavigation(
        requestUrl: String,
        safeHttpUrl: String?,
        webTargetUrl: String?,
        source: ExternalAppHandoffSource,
        grant: ExternalNavigationGrant?,
        isRedirect: Boolean,
    ): ExternalAppNavigationHandling {
        val isPrivate = (source as? ExternalAppHandoffSource.Tab)?.isPrivate == true
        val handling = ExternalAppLinkHandling.forSource(externalAppLinkHandling, isPrivate)
        // Only a link Android itself would open in an app leaves the page (canOpenWebUrlExternally).
        if (
            safeHttpUrl != null &&
            !externalApps.canOpenWebUrlExternally(safeHttpUrl)
        ) return ExternalAppNavigationHandling.Unavailable
        if (handling == ExternalAppLinkHandling.Automatic) return ExternalAppNavigationHandling.Automatic
        val destination = BrowserUriPolicy.displayHttpHost(webTargetUrl)
            .ifBlank { runCatching { Uri.parse(requestUrl).scheme }.getOrNull().orEmpty() }
            .ifBlank { activity.getString(R.string.external_app_prompt_fallback_destination) }
        val prompt = ExternalAppPrompt(
            id = ++externalAppPromptSequence,
            destination = destination,
        )
        pendingExternalAppPrompt = PendingExternalAppPrompt(
            prompt = prompt,
            requestUrl = requestUrl,
            safeHttpUrl = safeHttpUrl,
            webTargetUrl = webTargetUrl,
            source = source,
            grant = grant,
            isRedirect = isRedirect,
            sourceNavigationGeneration = currentExternalAppSourceNavigationGeneration(source),
            sourcePageUrl = currentExternalAppSourcePageUrl(source),
        )
        externalAppPrompt = prompt
        externalNavigationGrants.remove(source.policyTabId())
        return ExternalAppNavigationHandling.Prompted
    }

    private fun postAutomaticExternalAppLaunch(
        requestUrl: String,
        safeHttpUrl: String?,
        webTargetUrl: String?,
        source: ExternalAppHandoffSource,
        grant: ExternalNavigationGrant?,
        isRedirect: Boolean,
    ) {
        val requestId = ++automaticExternalAppRequestId
        val sourceNavigationGeneration = currentExternalAppSourceNavigationGeneration(source)
        val sourcePageUrl = currentExternalAppSourcePageUrl(source)
        externalNavigationGrants.remove(source.policyTabId())
        scheduleExternalNavigationRollback(
            source = source,
            navigationGeneration = sourceNavigationGeneration,
            grant = grant,
            isRedirect = isRedirect,
        )
        fun completeLaunch(prepared: PreparedWebAppLaunch?) {
            if (requestId != automaticExternalAppRequestId) return
            if (
                destroyed ||
                externalAppLinkHandling != ExternalAppLinkHandling.Automatic ||
                !isExternalAppSourceSnapshotCurrent(
                    source = source,
                    navigationGeneration = sourceNavigationGeneration,
                    pageUrl = sourcePageUrl,
                )
            ) {
                clearExternalNavigationRollback(source)
                clearExternalAppNavigationRecovery(source)
                return
            }
            val result = if (safeHttpUrl != null) {
                prepared?.let(externalApps::openWebUrlInChosenApp)
                    ?: ExternalLaunchResult.Unsupported
            } else {
                externalApps.open(Uri.parse(requestUrl))
            }
            when (result) {
                ExternalLaunchResult.Launched,
                ExternalLaunchResult.AppChooserShown,
                -> {
                    pendingExternalAppHandoff = ExternalAppHandoffRules.start(
                        targetUrl = webTargetUrl,
                        nowElapsedRealtime = SystemClock.elapsedRealtime(),
                    )?.let { handoff ->
                        PendingExternalAppHandoff(match = handoff, source = source)
                    }
                    if (result == ExternalLaunchResult.Launched) showExternalAppOpenedToast()
                }
                is ExternalLaunchResult.OpenInBrowser -> {
                    clearExternalNavigationRollback(source)
                    clearExternalAppNavigationRecovery(source)
                    openExternalAppFallback(source, result.url)
                }
                ExternalLaunchResult.Unsupported -> {
                    clearExternalNavigationRollback(source)
                    clearExternalAppNavigationRecovery(source)
                    if (safeHttpUrl != null) {
                        openExternalAppFallback(source, safeHttpUrl)
                    } else {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.toast_no_matching_app),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            }
        }
        mainHandler.post {
            if (destroyed) return@post
            if (safeHttpUrl == null) {
                completeLaunch(null)
            } else {
                externalAppLookupExecutor.executeIfRunning {
                    val prepared = runCatching {
                        externalApps.prepareWebUrlInChosenApp(safeHttpUrl)
                    }.getOrNull()
                    mainHandler.post { completeLaunch(prepared) }
                }
            }
        }
    }

    fun confirmExternalAppPrompt(promptId: Long) {
        val pending = pendingExternalAppPrompt?.takeIf { it.prompt.id == promptId } ?: return
        pendingExternalAppPrompt = null
        externalAppPrompt = null
        if (!isExternalAppPromptCurrent(pending)) return
        scheduleExternalNavigationRollback(pending)
        val result = if (pending.safeHttpUrl != null) {
            externalApps.openWebUrlExternally(pending.safeHttpUrl)
        } else {
            externalApps.open(Uri.parse(pending.requestUrl))
        }
        when (result) {
            ExternalLaunchResult.Launched,
            ExternalLaunchResult.AppChooserShown,
            -> {
                pendingExternalAppHandoff = ExternalAppHandoffRules.start(
                    targetUrl = pending.webTargetUrl,
                    nowElapsedRealtime = SystemClock.elapsedRealtime(),
                )?.let { handoff ->
                    PendingExternalAppHandoff(match = handoff, source = pending.source)
                }
                if (result == ExternalLaunchResult.Launched) showExternalAppOpenedToast()
            }
            is ExternalLaunchResult.OpenInBrowser -> {
                clearExternalNavigationRollback(pending.source)
                openExternalAppFallback(pending.source, result.url)
            }
            ExternalLaunchResult.Unsupported -> {
                if (pending.safeHttpUrl != null) {
                    clearExternalNavigationRollback(pending.source)
                    openExternalAppFallback(pending.source, pending.safeHttpUrl)
                } else {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.toast_no_matching_app),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    fun dismissExternalAppPrompt(promptId: Long? = null) {
        val pending = pendingExternalAppPrompt ?: return
        if (promptId != null && pending.prompt.id != promptId) return
        pendingExternalAppPrompt = null
        externalAppPrompt = null
        if (isExternalAppPromptCurrent(pending)) {
            scheduleExternalNavigationRollback(pending)
        }
    }

    private fun scheduleExternalNavigationRollback(pending: PendingExternalAppPrompt) {
        scheduleExternalNavigationRollback(
            source = pending.source,
            navigationGeneration = pending.sourceNavigationGeneration,
            grant = pending.grant,
            isRedirect = pending.isRedirect,
        )
    }

    private fun scheduleExternalNavigationRollback(
        source: ExternalAppHandoffSource,
        navigationGeneration: Int,
        grant: ExternalNavigationGrant?,
        isRedirect: Boolean,
    ) {
        when (source) {
            is ExternalAppHandoffSource.Tab -> source.session?.let { session ->
                scheduleExternalNavigationRollback(
                    tabId = source.tabId,
                    session = session,
                    navigationGeneration = navigationGeneration,
                    grant = grant,
                    isRedirect = isRedirect,
                )
            }
            is ExternalAppHandoffSource.Preview -> scheduleExternalNavigationRollback(
                tabId = source.policyTabId(),
                session = source.session,
                navigationGeneration = source.generation,
                grant = grant,
                isRedirect = isRedirect,
            )
        }
    }

    private fun isExternalAppPromptCurrent(pending: PendingExternalAppPrompt): Boolean =
        isExternalAppSourceSnapshotCurrent(
            source = pending.source,
            navigationGeneration = pending.sourceNavigationGeneration,
            pageUrl = pending.sourcePageUrl,
        )

    private fun isExternalAppSourceSnapshotCurrent(
        source: ExternalAppHandoffSource,
        navigationGeneration: Int,
        pageUrl: String?,
    ): Boolean = isExternalAppSourceCurrent(source) &&
        currentExternalAppSourceNavigationGeneration(source) == navigationGeneration &&
        currentExternalAppSourcePageUrl(source) == pageUrl

    private fun currentExternalAppSourceNavigationGeneration(
        source: ExternalAppHandoffSource,
    ): Int = when (source) {
        is ExternalAppHandoffSource.Tab ->
            navigationGenerations.getOrDefault(source.tabId, 0)
        is ExternalAppHandoffSource.Preview -> source.generation
    }

    private fun currentExternalAppSourcePageUrl(source: ExternalAppHandoffSource): String? =
        when (source) {
            is ExternalAppHandoffSource.Tab -> {
                val recovery = externalAppNavigationRecoveries[source.tabId]
                if (
                    source.session != null &&
                    recovery?.restored == true &&
                    recovery.session === source.session &&
                    recovery.navigationGeneration == navigationGenerations[source.tabId]
                ) {
                    recovery.targetUrl
                } else {
                    pageUrls[source.tabId]
                        ?: tabs.firstOrNull { tab -> tab.id == source.tabId }?.url
                }
            }
            is ExternalAppHandoffSource.Preview -> externalLinkPreviewState
                ?.takeIf { state -> state.sessionId == source.sessionId }
                ?.currentUrl
        }

    private fun rememberExternalAppNavigationRecovery(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        targetUrl: String,
    ) {
        val sourceUrl = BrowserUriPolicy.normalizeHttpUrl(session.historyUrlAtOffset(0)) ?: return
        if (ExternalNavigationRollbackRules.isAtSource(sourceUrl, targetUrl)) return
        val currentTab = tabs.firstOrNull { tab -> tab.id == tabId } ?: return
        val sourceTab = listOfNotNull(navigationSourceTabs[tabId], currentTab)
            .firstOrNull { tab -> ExternalNavigationRollbackRules.isAtSource(tab.url, sourceUrl) }
            ?: currentTab.copy(
                url = sourceUrl,
                title = "",
                isLoading = false,
                progress = 100,
                error = null,
                failureKind = null,
                httpStatusCode = null,
            )
        externalAppNavigationRecoveries[tabId] = ExternalAppNavigationRecovery(
            session = session,
            targetUrl = targetUrl,
            sourceTab = sourceTab,
            navigationGeneration = navigationGenerations.getOrDefault(tabId, 0),
        )
    }

    private fun clearExternalAppNavigationRecovery(source: ExternalAppHandoffSource) {
        if (source is ExternalAppHandoffSource.Tab) {
            externalAppNavigationRecoveries.remove(source.tabId)
        }
    }

    private fun restoreExternalAppNavigationSource(event: BrowserEngineEvent): Boolean {
        val recovery = externalAppNavigationRecoveries[event.tabId] ?: return false
        if (
            browserEngineSessions[event.tabId] !== recovery.session ||
            navigationGenerations[event.tabId] != recovery.navigationGeneration ||
            event.address != recovery.targetUrl ||
            !ExternalNavigationRollbackRules.isAtSource(
                recovery.sourceTab.url,
                recovery.session.historyUrlAtOffset(0),
            )
        ) {
            externalAppNavigationRecoveries.remove(event.tabId)
            return false
        }
        recovery.restored = true
        navigationSourceTabs.remove(event.tabId)
        syncOutbox.forgetNavigation(event.tabId)
        pageUrls[event.tabId] = recovery.sourceTab.url
        updateTab(event.tabId) { tab ->
            tab.copy(
                url = recovery.sourceTab.url,
                title = recovery.sourceTab.title,
                isLoading = false,
                progress = 100,
                canGoBack = recovery.sourceTab.canGoBack,
                canGoForward = recovery.sourceTab.canGoForward,
                error = null,
                failureKind = null,
                httpStatusCode = recovery.sourceTab.httpStatusCode,
            )
        }
        persist()
        return true
    }

    private fun clearExternalNavigationRollback(source: ExternalAppHandoffSource) {
        val session = source.engineSession() ?: return
        if (
            pendingExternalNavigationRollback?.let { rollback ->
                rollback.tabId == source.policyTabId() &&
                    rollback.session === session
            } == true
        ) {
            pendingExternalNavigationRollback = null
        }
    }

    private fun invalidateExternalAppPromptForNavigation(policyTabId: String) {
        if (pendingExternalAppPrompt?.source?.policyTabId() != policyTabId) return
        pendingExternalAppPrompt = null
        externalAppPrompt = null
    }

    private fun openExternalAppFallback(source: ExternalAppHandoffSource, url: String) {
        when (source) {
            is ExternalAppHandoffSource.Tab -> if (isExternalAppSourceCurrent(source)) {
                openUrl(url)
            }
            is ExternalAppHandoffSource.Preview -> currentExternalLinkPreviewGeckoRuntime(
                sessionId = source.sessionId,
                generation = source.generation,
                session = source.session,
            )?.let { runtime -> navigateExternalLinkPreviewGecko(runtime, url) }
        }
    }

    private fun isExternalAppSourceCurrent(source: ExternalAppHandoffSource): Boolean = when (source) {
        is ExternalAppHandoffSource.Tab -> {
            val tab = tabs.firstOrNull { candidate -> candidate.id == source.tabId }
            tab?.profileId == source.profileId &&
                tab.isIncognito == source.isPrivate &&
                selectedTabId == source.tabId &&
                activeProfileId == source.profileId &&
                externalLinkPreviewState == null &&
                browserEngineSessions[source.tabId] === source.session
        }
        is ExternalAppHandoffSource.Preview -> currentExternalLinkPreviewGeckoRuntime(
            sessionId = source.sessionId,
            generation = source.generation,
            session = source.session,
        ) != null
    }

    private fun ExternalAppHandoffSource.policyTabId(): String = when (this) {
        is ExternalAppHandoffSource.Tab -> tabId
        is ExternalAppHandoffSource.Preview -> "external-preview-$sessionId"
    }

    private fun ExternalAppHandoffSource.engineSession(): AndroidBrowserEngineSessionPort? =
        when (this) {
            is ExternalAppHandoffSource.Tab -> session
            is ExternalAppHandoffSource.Preview -> session
        }

    private fun updateExternalNavigationGrant(
        tabId: String,
        url: String,
        sourceUrl: String?,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        isRedirect: Boolean,
        nowElapsedRealtime: Long,
    ) {
        val updatedGrant = if (isForMainFrame && hasGesture) {
            ExternalNavigationGrantRules.start(
                url = url,
                nowElapsedRealtime = nowElapsedRealtime,
                sourceUrl = sourceUrl,
            )
        } else {
            externalNavigationGrants[tabId]?.let { grant ->
                ExternalNavigationGrantRules.followRedirect(
                    grant = grant,
                    url = url,
                    isForMainFrame = isForMainFrame,
                    isRedirect = isRedirect,
                    nowElapsedRealtime = nowElapsedRealtime,
                )
            }
        }
        if (updatedGrant == null) externalNavigationGrants.remove(tabId)
        else externalNavigationGrants[tabId] = updatedGrant
    }

    private fun scheduleExternalNavigationRollback(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        navigationGeneration: Int,
        grant: ExternalNavigationGrant?,
        isRedirect: Boolean,
    ) {
        val sourceUrl = grant?.sourceUrl?.takeIf { isRedirect } ?: return
        val rollback = ExternalNavigationRollback(
            tabId = tabId,
            session = session,
            navigationGeneration = navigationGeneration,
            sourceUrl = sourceUrl,
        )
        pendingExternalNavigationRollback = rollback
        rollback.session.execute(BrowserEngineCommands.stop())
        retryExternalNavigationRollback(rollback)
    }

    private fun completeExternalNavigationRollback(
        rollback: ExternalNavigationRollback,
        clearIfStillAtSource: Boolean = false,
    ) {
        if (pendingExternalNavigationRollback !== rollback) return
        val currentNavigationGeneration = navigationGenerations.getOrDefault(rollback.tabId, 0)
        val regularSessionIsCurrent = browserEngineSessions[rollback.tabId] === rollback.session &&
            (
                currentNavigationGeneration == rollback.navigationGeneration ||
                    rollback.restoringSource &&
                    currentNavigationGeneration == rollback.navigationGeneration + 1
                )
        val previewSessionIsCurrent = externalLinkPreviewRuntime?.let { runtime ->
            runtime.policyTab.id == rollback.tabId &&
                runtime.geckoBinding.session === rollback.session &&
                runtime.generation == rollback.navigationGeneration
        } == true
        if (!regularSessionIsCurrent && !previewSessionIsCurrent) {
            pendingExternalNavigationRollback = null
            return
        }
        if (
            ExternalNavigationRollbackRules.isAtSource(
                sourceUrl = rollback.sourceUrl,
                currentUrl = rollback.session.historyUrlAtOffset(0),
            )
        ) {
            if (rollback.restoringSource) {
                pendingExternalNavigationRollback = null
                rollback.session.execute(
                    BrowserEngineCommands.replaceHistory(rollback.sourceUrl),
                )
            } else if (clearIfStillAtSource) {
                pendingExternalNavigationRollback = null
            }
            return
        }
        if (rollback.restoringSource) return
        val previousUrl = rollback.session.historyUrlAtOffset(-1)
        if (
            ExternalNavigationRollbackRules.canGoBackToSource(
                sourceUrl = rollback.sourceUrl,
                previousUrl = previousUrl,
            )
        ) {
            rollback.restoringSource = true
            rollback.session.execute(BrowserEngineCommands.back())
        }
    }

    private fun retryExternalNavigationRollbackAfterResume() {
        val rollback = pendingExternalNavigationRollback ?: return
        retryExternalNavigationRollback(rollback)
    }

    private fun retryExternalNavigationRollback(rollback: ExternalNavigationRollback) {
        mainHandler.post {
            completeExternalNavigationRollback(rollback)
        }
        EXTERNAL_NAVIGATION_ROLLBACK_RESUME_RETRY_DELAYS_MILLIS.forEach { delayMillis ->
            mainHandler.postDelayed(
                {
                    completeExternalNavigationRollback(
                        rollback = rollback,
                        clearIfStillAtSource = delayMillis ==
                            EXTERNAL_NAVIGATION_ROLLBACK_RESUME_RETRY_DELAYS_MILLIS.last(),
                    )
                },
                delayMillis,
            )
        }
    }

    private fun completeExternalNavigationRollback(tabId: String) {
        val rollback = pendingExternalNavigationRollback?.takeIf { it.tabId == tabId } ?: return
        completeExternalNavigationRollback(rollback)
    }

    private fun clearExternalNavigationGrantForCallback(
        tabId: String,
        callbackUrl: String?,
        currentBrowserUrl: String?,
        nowElapsedRealtime: Long = SystemClock.elapsedRealtime(),
    ): Boolean {
        val grant = externalNavigationGrants[tabId] ?: return false
        if (
            ExternalNavigationGrantRules.shouldClearForMainFrameCallback(
                grant = grant,
                callbackUrl = callbackUrl,
                currentBrowserUrl = currentBrowserUrl,
                nowElapsedRealtime = nowElapsedRealtime,
            )
        ) {
            externalNavigationGrants.remove(tabId)
            return true
        }
        return false
    }

    private fun clearExternalNavigationAuthorization(tabId: String) {
        externalNavigationGrants.remove(tabId)
        pendingInitialExternalNavigationGrants.remove(tabId)
        navigationSourceTabs.remove(tabId)
        externalAppNavigationRecoveries.remove(tabId)
        if (pendingExternalNavigationRollback?.tabId == tabId) {
            pendingExternalNavigationRollback = null
        }
    }

    private fun activatePendingInitialExternalNavigationGrant(
        tabId: String,
        pageUrl: String,
        nowElapsedRealtime: Long = SystemClock.elapsedRealtime(),
    ) {
        val pendingGrant = pendingInitialExternalNavigationGrants.remove(tabId) ?: return
        if (
            pendingGrant.currentUrl == BrowserUriPolicy.normalizeHttpUrl(pageUrl) &&
            ExternalNavigationGrantRules.isActive(pendingGrant, nowElapsedRealtime)
        ) {
            externalNavigationGrants[tabId] = pendingGrant
        }
    }

    fun openPageExternally(tabId: String) {
        if (destroyed) return
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        val url = tab.url
        if (url == BLANK_URL) return
        val profileId = tab.profileId
        val isPrivate = tab.isIncognito
        val selectedTabIdAtLookup = selectedTabId
        val activeProfileIdAtLookup = activeProfileId
        val navigationGeneration = navigationGenerations.getOrDefault(tabId, 0)
        externalAppLookupExecutor.executeIfRunning {
            val prepared = runCatching {
                externalApps.prepareWebUrlInChosenApp(url)
            }.getOrNull()
            mainHandler.post {
                if (
                    destroyed ||
                    selectedTabId != selectedTabIdAtLookup ||
                    activeProfileId != activeProfileIdAtLookup ||
                    navigationGenerations.getOrDefault(tabId, 0) != navigationGeneration ||
                    tabs.none { current ->
                        current.id == tabId && current.url == url &&
                            current.profileId == profileId && current.isIncognito == isPrivate
                    }
                ) return@post
                when (prepared?.let(externalApps::openWebUrlInChosenApp)) {
                    ExternalLaunchResult.Launched,
                    ExternalLaunchResult.AppChooserShown,
                    -> Unit
                    is ExternalLaunchResult.OpenInBrowser,
                    ExternalLaunchResult.Unsupported,
                    null,
                    -> Toast.makeText(
                        activity,
                        activity.getString(R.string.toast_no_external_app),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    internal fun openReturnedExternalAppLink(url: String): Boolean {
        val pending = pendingExternalAppHandoff ?: return false
        pendingExternalAppHandoff = null
        val nowElapsedRealtime = SystemClock.elapsedRealtime()
        val returnedUrl = ExternalAppHandoffRules.returnedUrl(
            handoff = pending.match,
            url = url,
            nowElapsedRealtime = nowElapsedRealtime,
        ) ?: return false
        return when (val source = pending.source) {
            is ExternalAppHandoffSource.Preview -> {
                val runtime = externalLinkPreviewRuntime?.takeIf { candidate ->
                    candidate.sessionId == source.sessionId &&
                        candidate.generation == source.generation &&
                        candidate.policyTab.profileId == source.profileId &&
                        candidate.geckoBinding.session === source.session
                } ?: return true
                if (
                    pendingExternalNavigationRollback?.let { rollback ->
                        rollback.tabId == runtime.policyTab.id &&
                            rollback.session === source.session
                    } == true
                ) {
                    pendingExternalNavigationRollback = null
                }
                externalNavigationGrants.remove(runtime.policyTab.id)
                clearExternalLinkPreviewAppHandoff(runtime.sessionId)
                navigateExternalLinkPreviewGecko(runtime, returnedUrl)
                true
            }
            is ExternalAppHandoffSource.Tab -> {
                val tab = tabs.firstOrNull { candidate -> candidate.id == source.tabId }
                val sourceIsCurrent = tab?.profileId == source.profileId &&
                    tab.isIncognito == source.isPrivate &&
                    selectedTabId == source.tabId &&
                    activeProfileId == source.profileId &&
                    externalLinkPreviewState == null &&
                    browserEngineSessions[source.tabId] === source.session
                if (!sourceIsCurrent) return true
                if (
                    pendingExternalNavigationRollback?.let { rollback ->
                        rollback.tabId == source.tabId && rollback.session === source.session
                    } == true
                ) {
                    pendingExternalNavigationRollback = null
                }
                submitAddress(returnedUrl)
                true
            }
        }
    }

    fun summarizeSelectedPageWithAssistant() = summarizePageWithAssistant(selectedTabId)

    fun summarizePageWithAssistant(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        val request = AssistantSummaryRequest.create(
            url = tab.url,
            title = tab.title,
            instruction = activity.getString(R.string.assistant_summary_prompt),
        ) ?: return
        if (assistantSummary.launch(request) == AssistantSummaryResult.Unsupported) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_assistant_unavailable),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun extractSelectedPageForReader(onResult: (ReaderExtractionResult) -> Unit) =
        readerCapture.extractSelected(onResult)

    fun saveSelectedPageToReader(onResult: (ReaderExtractionResult) -> Unit) =
        readerCapture.saveSelected(onResult)

    private val readerCapture = ReaderPageCapture(
        object : ReaderPageCapture.Host<AndroidBrowserEngineSessionPort> {
            override val isDestroyed: Boolean get() = destroyed
            override val selectedTab: BrowserTab get() = this@BrowserController.selectedTab
            override fun tab(tabId: String): BrowserTab? = tabs.firstOrNull { tab -> tab.id == tabId }
            override fun navigationGeneration(tabId: String): Int = navigationGenerations.getOrDefault(tabId, 0)
            override fun session(tabId: String): AndroidBrowserEngineSessionPort? = browserEngineSessions[tabId]
            override fun extractPage(session: AndroidBrowserEngineSessionPort, onComplete: (String?) -> Unit) =
                session.extractPageForReader(onComplete)
            override fun saveToLibrary(document: ReaderDocument, onSaved: (Boolean) -> Unit) =
                ReaderLibraryRepository.get(activity.applicationContext).saveSnapshotWithResult(
                    document = document,
                    progress = 0f,
                    isPrivate = false,
                ) { snapshot -> onSaved(snapshot != null) }
        },
    )

    fun saveLinkPeekToReader(
        previewView: View,
        expectedUrl: String,
        onResult: (ReaderExtractionResult) -> Unit,
    ) {
        val safeExpectedUrl = BrowserUriPolicy.normalizeHttpUrl(expectedUrl)
        val binding = geckoLinkPeekBindings[previewView]
        val sourceTab = binding?.sourceTabId?.let { sourceTabId ->
            tabs.firstOrNull { tab -> tab.id == sourceTabId }
        }
        if (
            safeExpectedUrl == null ||
            binding == null ||
            sourceTab == null ||
            sourceTab.isIncognito
        ) {
            onResult(ReaderExtractionResult.Failure(ReaderExtractionFailure.UnsupportedPage))
            return
        }
        if (
            binding.isLoading ||
            binding.progress < 100 ||
            !isCurrentLinkPeekPreview(previewView, binding, safeExpectedUrl)
        ) {
            onResult(ReaderExtractionResult.Failure(ReaderExtractionFailure.InvalidResponse))
            return
        }

        binding.session.extractPageForReader { rawResult ->
            if (!isCurrentLinkPeekPreview(previewView, binding, safeExpectedUrl)) {
                onResult(ReaderExtractionResult.Failure(ReaderExtractionFailure.InvalidResponse))
                return@extractPageForReader
            }
            val result = ReaderExtractionParser.parseJson(rawResult)
            val document = (result as? ReaderExtractionResult.Success)?.document
            if (
                document == null ||
                BrowserUriPolicy.normalizeHttpUrl(document.sourceUrl) != safeExpectedUrl
            ) {
                onResult(
                    result.takeIf { document == null }
                        ?: ReaderExtractionResult.Failure(
                            ReaderExtractionFailure.InvalidResponse,
                        ),
                )
                return@extractPageForReader
            }
            ReaderLibraryRepository.get(activity.applicationContext).saveSnapshotWithResult(
                document = document,
                progress = 0f,
                isPrivate = false,
            ) { snapshot ->
                if (snapshot == null) {
                    onResult(
                        ReaderExtractionResult.Failure(
                            ReaderExtractionFailure.InvalidResponse,
                        ),
                    )
                    return@saveSnapshotWithResult
                }
                if (isCurrentLinkPeekPreview(previewView, binding, safeExpectedUrl)) {
                    contentActions.dismiss()
                }
                onResult(result)
            }
        }
    }

    private fun isCurrentLinkPeekPreview(
        previewView: View,
        binding: GeckoLinkPeekBinding,
        expectedUrl: String,
    ): Boolean = !destroyed &&
        geckoLinkPeekBindings[previewView] === binding &&
        contentActions.isLinkPeekVisible &&
        contentActions.revision == binding.contentRevision &&
        (contentActions.sourceTabId ?: selectedTabId) == binding.sourceTabId &&
        selectedTabId == binding.sourceTabId &&
        tabs.firstOrNull { tab -> tab.id == binding.sourceTabId }?.isIncognito == false &&
        binding.committedUrl == expectedUrl &&
        !binding.isLoading

    fun openFindInPage(): Boolean {
        val tab = selectedTab
        if (tab.url == BLANK_URL) return false
        val session = browserEngineSessions[tab.id] ?: return false
        val generation = navigationGenerations.getOrDefault(tab.id, 0)
        findInPage.open(tab.id, session, generation, resetOptions = true, rememberQuery = !tab.isIncognito)
        return true
    }

    private fun isFindInPageSessionCurrent(session: FindInPageSession): Boolean {
        val previewRuntime = externalLinkPreviewRuntime
        if (
            previewRuntime?.policyTab?.id == session.tabId &&
            previewRuntime.geckoBinding.session === session.engineSession
        ) {
            return previewRuntime.generation == session.navigationGeneration &&
                ExternalLinkPreviewRules.isCurrent(
                    state = externalLinkPreviewState,
                    sessionId = previewRuntime.sessionId,
                    generation = previewRuntime.generation,
                )
        }
        return selectedTabId == session.tabId &&
            browserEngineSessions[session.tabId] === session.engineSession &&
            navigationGenerations.getOrDefault(session.tabId, 0) == session.navigationGeneration
    }

    fun updateFindInPageQuery(query: String) = findInPage.updateQuery(query)

    fun findNextInPage(forward: Boolean): Boolean = findInPage.findNext(forward)

    /** Whether the find bar can offer match case and whole word for the page being searched. */
    internal val supportsFindInPageOptions: Boolean
        get() = findInPage.supportsOptions

    internal fun updateFindInPageOptions(options: FindInPageOptions) =
        findInPage.updateOptions(options)

    fun closeFindInPage() = findInPage.close()

    fun shareSelectedPage() = sharePage(selectedTabId)

    fun copyLink(url: String) {
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return
        val label = activity.getString(R.string.external_link_preview_copy_label)
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText(label, safeUrl).markedSensitive(selectedTab.isIncognito),
        )
        Toast.makeText(activity, R.string.toast_link_copied, Toast.LENGTH_SHORT).show()
    }

    fun shareLink(url: String) {
        val request = PageShareRequest.create(url = url, title = "") ?: return
        if (pageShare.launch(request) == PageShareResult.Unsupported) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_no_matching_app),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun sharePage(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        val request = PageShareRequest.create(
            url = tab.url,
            title = tab.title,
        ) ?: return
        if (pageShare.launch(request) == PageShareResult.Unsupported) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_no_matching_app),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun printSelectedPage() = printPage(selectedTabId)

    internal fun clickFirefoxExtensionAction(key: GeckoExtensionActionKey): Boolean =
        extensionCoordinator.clickFirefoxExtensionAction(key)

    internal fun openSelectedFirefoxExtensionOptionsPage(
        target: GeckoExtensionOptionsTarget,
    ): Boolean = extensionCoordinator.openSelectedFirefoxExtensionOptionsPage(target)

    internal fun dismissFirefoxExtensionPopup() =
        extensionCoordinator.dismissFirefoxExtensionPopup()

    fun printPage(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.url == BLANK_URL) return
        if (browserEngineSessions[tab.id]?.printPage() != true) showPrintingUnavailable()
    }

    private fun showPrintingUnavailable() =
        Toast.makeText(activity, activity.getString(R.string.toast_printing_unavailable), Toast.LENGTH_SHORT).show()

    /** [tabId]'s page rendered to a PDF by the engine (canvas «MenuV2»); null when it could not. */
    fun savePageAsPdf(tabId: String, onResult: (InputStream?) -> Unit) =
        browserEngineSessions[tabId]?.savePageAsPdf(onResult) ?: onResult(null)

    fun selectTab(tabId: String) {
        if (browsingDataClearPending || activeTabs.none { it.id == tabId }) return
        if (activeCapsuleTabId != null && activeCapsuleTabId != tabId) leaveSiteCapsule()
        val nowMillis = System.currentTimeMillis()
        touchTab(selectedTabId, nowMillis)
        touchTab(tabId, nowMillis)
        splitSessionCoordinator.markAccessed(tabId)
        scheduleResidentSessionTrim()
        pruneStaleTabs(nowMillis)
        if (tabId == selectedTabId) {
            persist()
            return
        }
        clearPermissionActivity(selectedTabId)
        updateSelectedTabId(tabId)
        rememberSelectedTab(activeProfileId, tabId)
        previewCache.touch(tabId)
        previewCache.ensureRestored(
            TabPreviewCacheRules.initialRestoreTabIds(
                orderedTabIds = activeTabs.filterNot(BrowserTab::isIncognito).map(BrowserTab::id),
                selectedTabId = tabId,
            ),
        )
        mediaCoordinator.notifyMediaStateChanged()
        persist()
    }

    fun selectAdjacentTab(forward: Boolean): Boolean {
        val activeTabIds = activeTabs.map(BrowserTab::id)
        val targetTabId = BrowserHardwareInputRules.adjacentTabId(
            tabIds = activeTabIds,
            selectedTabId = selectedTabId,
            forward = forward,
        ) ?: return false
        selectTab(targetTabId)
        return selectedTabId == targetTabId
    }

    fun openSnoozedWakeTab(tabId: String): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId && !it.isIncognito } ?: return false
        if (tab.profileId != activeProfileId || tab.profileId in lockedProfileIds) {
            requestProfileSelection(tab.profileId) { selected ->
                if (selected) openSnoozedWakeTabNow(tabId)
            }
            return true
        }
        return openSnoozedWakeTabNow(tabId)
    }

    private fun openSnoozedWakeTabNow(tabId: String): Boolean {
        if (activeTabs.none { tab -> tab.id == tabId && !tab.isIncognito }) return false
        selectTab(tabId)
        return selectedTabId == tabId
    }

    fun switchToOpenTab(tabId: String): Boolean {
        if (tabId == selectedTabId || activeTabs.none { it.id == tabId }) return false
        val blankSourceTabId = selectedTab.takeIf(BrowserTab::isFreshBlankTab)?.id
        selectTab(tabId)
        blankSourceTabId?.let(::closeTab)
        return true
    }

    fun setBlankTabIncognito(enabled: Boolean): Boolean {
        val tab = selectedTab
        if (isSyncedProfile(tab.profileId)) return false
        if (tab.url != BLANK_URL || tab.isIncognito == enabled) return false
        if (enabled && !isProfileIsolationSupported) {
            Toast.makeText(
                activity,
                activity.getString(R.string.toast_incognito_unsupported),
                Toast.LENGTH_SHORT,
            ).show()
            return false
        }
        val wasLastIncognitoTab = tab.isIncognito && tabs.count(BrowserTab::isIncognito) == 1
        if (wasLastIncognitoTab) prepareIncognitoProfileForRemoval()
        removeTabResources(tab.id, preserveFaviconGeneration = true)
        updateTab(tab.id) {
            it.copy(
                isIncognito = enabled,
                title = "",
                progress = 0,
                isLoading = false,
                canGoBack = false,
                canGoForward = false,
                blockedCount = 0,
                error = null,
                failureKind = null,
                httpStatusCode = null,
                syncCandyId = when {
                    enabled -> null
                    isBoundSyncProfile(it.profileId) ->
                        it.syncCandyId ?: UUID.randomUUID().toString()
                    else -> it.syncCandyId
                },
            )
        }
        if (wasLastIncognitoTab) clearIncognitoProfile()
        reconcileCandyTrailForks(System.currentTimeMillis())
        engineViewRevision++
        persist()
        return true
    }

    fun closeTab(tabId: String) = closeTab(tabId, offerUndo = false)

    fun closeTabFromUser(tabId: String) = closeTab(tabId, offerUndo = true)

    private fun closeTab(tabId: String, offerUndo: Boolean) {
        if (browsingDataClearPending) return
        val nowMillis = System.currentTimeMillis()
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return
        val closingTab = tabs[index]
        if (!TabDeletionRules.canDelete(closingTab)) return
        val canUndo = ClosedTabUndoRules.canOffer(offerUndo, isClosedTabUndoEnabled, isSessionEphemeralTab(tabId),
            isSyncedProfile(closingTab.profileId), hiddenByLock = privateTabsLock.hides(closingTab))
        if (offerUndo) dismissClosedTabUndo()
        val closedAtMillis = android.os.SystemClock.elapsedRealtime()
        val originalTrail = candyTrails[tabId]
        val originalPreview = previews[tabId]
        val originalFavicon = favicons[tabId]
        val originalStack = tabStacks.firstOrNull { tabId in it.tabIds }
        val wasSelected = selectedTabId == tabId
        val originalTabIds = tabs.mapTo(hashSetOf(), BrowserTab::id)
        syncOutbox.enqueueClose(closingTab)
        if (activeCapsuleTabId == tabId) leaveSiteCapsule()
        val closesLastIncognitoTab =
            closingTab.isIncognito && tabs.count(BrowserTab::isIncognito) == 1
        if (closesLastIncognitoTab) prepareIncognitoProfileForRemoval()
        val profileIndex = activeTabs.indexOfFirst { it.id == tabId }
        val openerTabId = closingTab.openerTabId
        removeTabResources(tabId, preserveRestorableState = canUndo)
        tabs.removeAt(index)
        if (selectedTabId == tabId) {
            updateSelectedTabId(
                openerTabId?.takeIf { openerId -> activeTabs.any { it.id == openerId } }
                    ?: activeTabs.getOrNull(profileIndex.coerceAtMost(activeTabs.lastIndex))?.id
                    ?: newTabState(
                        nowMillis = nowMillis,
                        isIncognito = closingTab.isIncognito,
                    ).also(tabs::add).id,
            )
            touchTab(selectedTabId, nowMillis)
            rememberSelectedTab(activeProfileId, selectedTabId)
            syncOutbox.markTabPending(selectedTab)
        }
        // Also when a fresh private tab replaced the last one: the closed session's data must go.
        if (closesLastIncognitoTab) clearIncognitoProfile()
        reconcileCandyTrailForks(nowMillis)
        persist()
        if (canUndo) {
            closedTabUndo.keep(
                token = ClosedTabUndoToken(
                    tab = closingTab,
                    originalIndex = index,
                    wasSelected = wasSelected,
                    selectedTabIdAfterClose = selectedTabId,
                    replacementTabId = tabs.firstOrNull { it.id !in originalTabIds }?.id,
                    closedAtMillis = closedAtMillis,
                ),
                snapshot = ClosedTabUndo.Snapshot(
                    trail = originalTrail,
                    preview = originalPreview,
                    favicon = originalFavicon,
                    stack = originalStack,
                    stackAfterClose = originalStack?.let { original ->
                        tabStacks.firstOrNull { it.id == original.id }
                    },
                ),
            )
        }
    }

    internal fun undoClosedTab(token: ClosedTabUndoToken): Boolean {
        val snapshot = closedTabUndo.snapshotFor(token)
        if (snapshot == null || !isClosedTabUndoEnabled || destroyed) return false
        if (profiles.none { it.id == token.tab.profileId }) return false
        val result = ClosedTabUndoRules.restore(
            tabs = tabs,
            selectedTabId = selectedTabId,
            activeProfileId = activeProfileId,
            token = token,
            nowMillis = android.os.SystemClock.elapsedRealtime(),
        ) ?: return false
        result.removedReplacementTabId?.let(::removeTabResources)
        tabs.clear()
        tabs += result.tabs
        snapshot.stack?.let { original ->
            tabStacks.replaceWith(
                TabStackRules.restoreSnoozedMember(
                    stacks = tabStacks,
                    tabs = tabs,
                    restoredTabId = token.tab.id,
                    originalStack = original,
                    stackAfterSnooze = snapshot.stackAfterClose,
                ),
            )
        }
        snapshot.trail?.let { candyTrails[token.tab.id] = it }
        snapshot.preview?.takeUnless(Bitmap::isRecycled)?.let { previewCache.put(token.tab.id, it) }
        snapshot.favicon?.takeUnless(Bitmap::isRecycled)?.let { tabFavicons.store(token.tab.id, it) }
        closedTabUndo.clear()
        updateSelectedTabId(result.selectedTabId)
        rememberSelectedTab(activeProfileId, selectedTabId)
        reconcileCandyTrailForks(System.currentTimeMillis())
        restoreSnoozedCandyTrail(token.tab)
        syncOutbox.markTabPending(token.tab)
        syncOutbox.enqueueTab(token.tab.id, forceOpen = true)
        syncOutbox.enqueueOrder(token.tab.profileId)
        persist()
        return true
    }

    internal fun dismissClosedTabUndo(token: ClosedTabUndoToken? = closedTabUndoOffer) {
        if (token == null || token != closedTabUndoOffer) return
        splitSessionCoordinator.deletePersistedStates(token.tab.id)
        candyTrailRepository.delete(token.tab.id)
        previewRepository.delete(token.tab.id)
        closedTabUndo.clear()
    }

    fun closeAllTabs(): Int {
        dismissClosedTabUndo()
        val tabIds = TabDeletionRules.deletableTabIds(activeTabs)
        if (tabIds.isEmpty()) return 0
        removeTabs(
            tabIds = tabIds,
            nowMillis = System.currentTimeMillis(),
            persistChanges = true,
        )
        return tabIds.size
    }

    internal fun closeAllPrivateTabs(): Int {
        val tabIds = tabs.asSequence()
            .filter(BrowserTab::isIncognito)
            .mapTo(linkedSetOf(), BrowserTab::id)
        if (tabIds.isEmpty()) return 0
        dismissClosedTabUndo()
        removeTabs(
            tabIds = tabIds,
            nowMillis = System.currentTimeMillis(),
            persistChanges = true,
        )
        return tabIds.size
    }

    internal val selectedRootTabBackDecision: RootTabBackDecision
        get() = RootTabBackRules.decide(
            tabs = activeTabs,
            selectedTabId = selectedTabId,
        )

    internal fun performSelectedRootTabBack(): RootTabBackDecision {
        val decision = selectedRootTabBackDecision
        if (decision != RootTabBackDecision.DelegateToSystem) {
            closeTabFromUser(selectedTabId)
        }
        return decision
    }

    fun snoozeContextLink(
        url: String,
        title: String?,
        wakeAtMillis: Long,
    ): SnoozeUndoToken? {
        val sourceTabId = contextLinkSourceTab()?.id ?: return null
        return snoozeContextLink(
            url = url,
            title = title,
            wakeAtMillis = wakeAtMillis,
            sourceTabId = sourceTabId,
        )
    }

    fun snoozeContextLink(
        url: String,
        title: String?,
        wakeAtMillis: Long,
        sourceTabId: String,
    ): SnoozeUndoToken? = snoozeContextLink(
        url = url,
        title = title,
        wakeAtMillis = wakeAtMillis,
        sourceTabId = sourceTabId,
        nowMillis = System.currentTimeMillis(),
    )

    @VisibleForTesting
    internal fun snoozeContextLink(
        url: String,
        title: String?,
        wakeAtMillis: Long,
        sourceTabId: String,
        nowMillis: Long,
    ): SnoozeUndoToken? {
        if (selectedTabId != sourceTabId) return null
        val sourceTab = tabs.firstOrNull { tab -> tab.id == sourceTabId } ?: return null
        if (
            sourceTab.isIncognito ||
            isSyncedProfile(sourceTab.profileId) ||
            isSessionEphemeralTab(sourceTab.id)
        ) return null
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return null
        val snoozedTab = newTabState(
            url = safeUrl,
            nowMillis = nowMillis,
            isIncognito = false,
            openerTabId = sourceTab.id,
            profileId = sourceTab.profileId,
        ).copy(
            title = title.orEmpty().trim().take(MAX_CONTEXT_LINK_TITLE_CHARS).ifEmpty {
                AddressResolver.displayText(safeUrl)
            },
        )
        if (!SnoozeRules.canSnooze(snoozedTab, wakeAtMillis, nowMillis)) return null
        val appliedSnoozedTab = SnoozedTab(
            tab = snoozedTab,
            wakeAtMillis = wakeAtMillis,
            createdAtMillis = nowMillis,
        )
        val updatedSnoozed = (snoozedTabs + appliedSnoozedTab)
            .sortedWith(compareBy<SnoozedTab>({ it.wakeAtMillis }, { it.tab.id }))
        if (!store.saveTabsAndSnoozedImmediately(
                tabs = persistableTabs(tabs),
                selectedTabId = selectedTabId,
                snoozedTabs = updatedSnoozed,
            )
        ) return null

        snoozedTabs.clear()
        snoozedTabs += updatedSnoozed
        startupCoordinator.markSnoozedTabsMutated()
        snoozeScheduler.schedule(updatedSnoozed, nowMillis)
        runCatching(requestSnoozeNotificationPermission)
        contentActions.dismiss()
        return SnoozeUndoToken(
            tabId = snoozedTab.id,
            appliedSnoozedTab = appliedSnoozedTab,
            originalIndex = (tabs.indexOfFirst { tab -> tab.id == sourceTab.id } + 1)
                .coerceAtLeast(0),
            originalSelectedTabId = selectedTabId,
            selectedTabIdAfterSnooze = selectedTabId,
            replacementTabId = null,
            touchedTabBefore = null,
            touchedTabAfter = null,
        )
    }

    fun snoozeTab(
        tabId: String,
        wakeAtMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): SnoozeUndoToken? {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index < 0) return null
        val tab = tabs[index]
        if (isSyncedProfile(tab.profileId)) return null
        if (isSessionEphemeralTab(tabId)) return null
        if (!SnoozeRules.canSnooze(tab, wakeAtMillis, nowMillis)) return null
        val originalTabStack = tabStacks.firstOrNull { tabId in it.tabIds }
        val updatedSnoozed = (snoozedTabs.filterNot { it.tab.id == tabId } +
            SnoozedTab(tab, wakeAtMillis, nowMillis))
            .sortedWith(compareBy<SnoozedTab>({ it.wakeAtMillis }, { it.tab.id }))
        val profileIndex = activeTabs.indexOfFirst { it.id == tabId }
        val openerTabId = tab.openerTabId
        val updatedTabs = tabs.toMutableList().apply { removeAt(index) }
        val originalSelection = selectedTabId
        var updatedSelection = selectedTabId
        var replacementTabId: String? = null
        var touchedTabBefore: BrowserTab? = null
        var touchedTabAfter: BrowserTab? = null
        if (selectedTabId == tabId) {
            val activeRemaining = updatedTabs.filter { it.profileId == activeProfileId }
            updatedSelection = openerTabId
                ?.takeIf { openerId -> activeRemaining.any { it.id == openerId } }
                ?: activeRemaining.getOrNull(
                    profileIndex.coerceAtMost(activeRemaining.lastIndex),
                )?.id
                ?: newTabState(nowMillis = nowMillis).also { replacement ->
                    replacementTabId = replacement.id
                    updatedTabs += replacement
                }.id
            val selectedIndex = updatedTabs.indexOfFirst { it.id == updatedSelection }
            if (selectedIndex >= 0) {
                touchedTabBefore = updatedTabs[selectedIndex]
                touchedTabAfter = updatedTabs[selectedIndex].copy(
                    lastAccessedAt = nowMillis,
                )
                updatedTabs[selectedIndex] = touchedTabAfter
            }
        }
        if (!store.saveTabsAndSnoozedImmediately(
                tabs = persistableTabs(updatedTabs),
                selectedTabId = updatedSelection,
                snoozedTabs = updatedSnoozed,
            )
        ) return null

        syncOutbox.enqueueClose(tab)
        if (activeCapsuleTabId == tabId) leaveSiteCapsule()
        removeTabRuntimeForSnooze(tab)
        tabs.clear()
        tabs += updatedTabs
        snoozedTabs.clear()
        snoozedTabs += updatedSnoozed
        startupCoordinator.markSnoozedTabsMutated()
        if (selectedTabId == tabId) {
            updateSelectedTabId(updatedSelection)
            rememberSelectedTab(activeProfileId, selectedTabId)
        }
        reconcileCandyTrailForks(nowMillis)
        persist()
        snoozeScheduler.schedule(snoozedTabs, nowMillis)
        runCatching(requestSnoozeNotificationPermission)
        return SnoozeUndoToken(
            tabId = tabId,
            appliedSnoozedTab = updatedSnoozed.first { it.tab.id == tabId },
            originalIndex = index,
            originalSelectedTabId = originalSelection,
            selectedTabIdAfterSnooze = updatedSelection,
            replacementTabId = replacementTabId,
            touchedTabBefore = touchedTabBefore,
            touchedTabAfter = touchedTabAfter,
            originalTabStack = originalTabStack,
            tabStackAfterSnooze = originalTabStack?.let { original ->
                tabStacks.firstOrNull { it.id == original.id }
            },
        )
    }

    fun undoSnooze(
        token: SnoozeUndoToken,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val result = SnoozeUndoRules.undo(
            tabs = tabs,
            selectedTabId = selectedTabId,
            snoozedTabs = snoozedTabs,
            token = token,
            maxTabs = MAX_TABS,
        ) ?: return false
        if (!profilesEnabled && result.restoredTab.profileId != profiles.first().id) return false
        if (!store.saveTabsAndSnoozedImmediately(
                tabs = persistableTabs(result.tabs),
                selectedTabId = result.selectedTabId,
                snoozedTabs = result.snoozedTabs,
            )
        ) return false

        result.removedReplacementTabId?.let(::removeTabResources)
        tabs.clear()
        tabs += result.tabs
        token.originalTabStack?.let { originalStack ->
            val restoredStacks = TabStackRules.restoreSnoozedMember(
                stacks = tabStacks,
                tabs = tabs,
                restoredTabId = result.restoredTab.id,
                originalStack = originalStack,
                stackAfterSnooze = token.tabStackAfterSnooze,
            )
            tabStacks.clear()
            tabStacks += restoredStacks
        }
        snoozedTabs.clear()
        snoozedTabs += result.snoozedTabs
        startupCoordinator.markSnoozedTabsMutated()
        updateSelectedTabId(result.selectedTabId)
        if (selectedTabId == result.restoredTab.id) activeProfileId = result.restoredTab.profileId
        rememberSelectedTab(activeProfileId, selectedTabId)
        reconcileCandyTrailForks(nowMillis)
        restoreSnoozedCandyTrail(result.restoredTab)
        syncOutbox.markTabPending(result.restoredTab)
        syncOutbox.enqueueTab(result.restoredTab.id)
        persist()
        snoozeScheduler.schedule(result.snoozedTabs, nowMillis)
        return true
    }

    fun rescheduleSnoozedTab(
        tabId: String,
        wakeAtMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val updated = SnoozeMutationRules.rescheduled(
            tabs = snoozedTabs,
            tabId = tabId,
            wakeAtMillis = wakeAtMillis,
            nowMillis = nowMillis,
        ) ?: return false
        if (!snoozedTabStore.save(updated)) return false
        startupCoordinator.markSnoozedTabsMutated()
        snoozedTabs.clear()
        snoozedTabs += updated
        snoozeScheduler.schedule(updated, nowMillis)
        return true
    }

    fun openSnoozedTabNow(
        tabId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        val snoozed = snoozedTabs.firstOrNull { it.tab.id == tabId } ?: return false
        if (!profilesEnabled && snoozed.tab.profileId != profiles.first().id) return false
        val result = SnoozeRestoreRules.restoreDue(
            tabs = tabs,
            snoozedTabs = listOf(snoozed.copy(wakeAtMillis = nowMillis)),
            profiles = profiles,
            activeProfileId = activeProfileId,
            nowMillis = nowMillis,
            maxTabs = MAX_TABS,
        )
        if (tabId !in result.completedTabIds || result.tabs.none { it.id == tabId }) return false
        val restoredTab = result.tabs.first { it.id == tabId }
        val remaining = SnoozeMutationRules.deleted(snoozedTabs, tabId) ?: return false
        if (!store.saveTabsAndSnoozedImmediately(
                tabs = persistableTabs(result.tabs),
                selectedTabId = tabId,
                snoozedTabs = remaining,
            )
        ) return false
        tabs.clear()
        tabs += result.tabs
        activeProfileId = restoredTab.profileId
        updateSelectedTabId(tabId)
        rememberSelectedTab(activeProfileId, tabId)
        snoozedTabs.clear()
        snoozedTabs += remaining
        startupCoordinator.markSnoozedTabsMutated()
        reconcileCandyTrailForks(nowMillis)
        restoreSnoozedCandyTrail(restoredTab)
        syncOutbox.markTabPending(restoredTab)
        syncOutbox.enqueueTab(restoredTab.id)
        persist()
        snoozeScheduler.schedule(remaining, nowMillis)
        return true
    }

    fun deleteSnoozedTab(tabId: String): Boolean {
        val remaining = SnoozeMutationRules.deleted(snoozedTabs, tabId) ?: return false
        if (!snoozedTabStore.save(remaining)) return false
        startupCoordinator.markSnoozedTabsMutated()
        snoozedTabs.clear()
        snoozedTabs += remaining
        candyTrails.remove(tabId)
        candyTrailGenerations.remove(tabId)
        candyTrailRepository.delete(tabId)
        reconcileCandyTrailForks(System.currentTimeMillis())
        splitSessionCoordinator.deletePersistedStates(tabId)
        snoozeScheduler.schedule(remaining)
        return true
    }

    fun candyTrail(tabId: String): CandyTrail = candyTrails[tabId] ?: CandyTrail(tabId)

    fun forkCandyTrailNode(tabId: String, nodeId: String): String? {
        val nowMillis = System.currentTimeMillis()
        touchTab(tabId, nowMillis)
        pruneStaleTabs(nowMillis)
        val originTab = activeTabs.firstOrNull { it.id == tabId } ?: return null
        val trail = candyTrails[tabId] ?: return null
        val node = trail.nodes.firstOrNull { it.id == nodeId } ?: return null
        if (!CandyTrailForkRules.canCreateFork(tabs.size, MAX_TABS)) {
            showTabLimitReached()
            return null
        }
        val destinationTab = newTabState(
            url = node.url,
            nowMillis = nowMillis,
            isIncognito = originTab.isIncognito,
        ).copy(title = node.title.ifBlank { AddressResolver.displayText(node.url) })
        val forkedTrail = CandyTrailForkRules.create(
            trail = trail,
            originTab = originTab.toCandyTrailForkTab(),
            originNodeId = nodeId,
            destinationTab = destinationTab.toCandyTrailForkTab(),
            createdAt = nowMillis,
        ) ?: return null

        touchTab(selectedTabId, nowMillis)
        tabs += destinationTab
        setCandyTrail(originTab, forkedTrail)
        updateSelectedTabId(destinationTab.id)
        rememberSelectedTab(activeProfileId, destinationTab.id)
        persist()
        return destinationTab.id
    }

    fun activateCandyTrailFork(tabId: String, forkId: String): String? {
        val nowMillis = System.currentTimeMillis()
        touchTab(tabId, nowMillis)
        pruneStaleTabs(nowMillis)
        val originTab = activeTabs.firstOrNull { it.id == tabId } ?: return null
        val trail = candyTrails[tabId] ?: return null
        val fork = trail.forks.firstOrNull { it.id == forkId } ?: return null
        val openDestination = fork.destinationTabId?.let { destinationId ->
            activeTabs.firstOrNull { destination ->
                destination.id == destinationId &&
                    destination.profileId == originTab.profileId &&
                    destination.isIncognito == originTab.isIncognito
            }
        }
        if (openDestination != null) {
            selectTab(openDestination.id)
            return openDestination.id
        }
        if (!CandyTrailForkRules.canCreateFork(tabs.size, MAX_TABS)) {
            showTabLimitReached()
            return null
        }
        val destinationTab = newTabState(
            url = fork.url,
            nowMillis = nowMillis,
            isIncognito = originTab.isIncognito,
        ).copy(title = fork.title.ifBlank { AddressResolver.displayText(fork.url) })
        val reopenedTrail = CandyTrailForkRules.reopen(
            trail = trail,
            forkId = forkId,
            originTab = originTab.toCandyTrailForkTab(),
            destinationTab = destinationTab.toCandyTrailForkTab(),
            reopenedAt = nowMillis,
        ) ?: return null

        touchTab(selectedTabId, nowMillis)
        tabs += destinationTab
        setCandyTrail(originTab, reopenedTrail)
        updateSelectedTabId(destinationTab.id)
        rememberSelectedTab(activeProfileId, destinationTab.id)
        persist()
        return destinationTab.id
    }

    fun navigateToCandyTrailNode(tabId: String, nodeId: String): Boolean {
        val tab = activeTabs.firstOrNull { it.id == tabId } ?: return false
        val trail = candyTrails[tabId] ?: return false
        val node = trail.nodes.firstOrNull { it.id == nodeId } ?: return false
        val selectedTrail = CandyTrailRules.selectNode(trail, nodeId, System.currentTimeMillis())
            ?: return false
        setCandyTrail(tab, selectedTrail)
        pendingCandyTrailTargets[tabId] = nodeId
        selectTab(tabId)

        val existingSession = browserEngineSessions[tabId]
        val binding = candyTrailHistoryBindings[tabId] ?: CandyTrailHistoryBinding()
        val targetIndex = CandyTrailHistoryReconciler.indexOfNode(binding, nodeId)
        updateTab(tabId) {
            it.copy(url = node.url, title = node.title, isLoading = true, progress = 0)
        }
        if (existingSession == null) {
            browserEngineSessionFor(tabId)
        } else if (targetIndex != null && targetIndex != binding.currentIndex) {
            pendingBrowserEngineLoadRequests.remove(tabId)
            existingSession.goToHistoryIndex(targetIndex)
        } else if (targetIndex == binding.currentIndex && pageUrls[tabId] == node.url) {
            pendingCandyTrailTargets.remove(tabId)
            updateTab(tabId) { current -> current.copy(isLoading = false, progress = 100) }
        } else {
            loadGeckoWithPrivacy(tabId, existingSession, node.url)
        }
        return true
    }

    fun goBack() {
        if (isActiveFirefoxExtensionOptionsPage(selectedTabId)) {
            closeTab(selectedTabId)
            return
        }
        if (!selectedTab.canGoBack) return
        val session = browserEngineSessions[selectedTabId] ?: return
        pendingBrowserEngineLoadRequests.remove(selectedTabId)
        val capsule = activeCapsuleForTab(selectedTabId)
        val targetUrl = session.historyUrlAtOffset(-1)
        if (
            capsule != null &&
            targetUrl != null &&
            CapsuleNavigationRules.decide(capsule, targetUrl) ==
            CapsuleNavigationDecision.OpenInFullCandy
        ) {
            leaveSiteCapsule()
        }
        session.execute(BrowserEngineCommands.back())
    }
    fun goForward() {
        if (!selectedTab.canGoForward) return
        pendingBrowserEngineLoadRequests.remove(selectedTabId)
        val binding = candyTrailHistoryBindings[selectedTabId]
        binding?.entries?.getOrNull(binding.currentIndex + 1)?.nodeId?.let { targetNodeId ->
            pendingCandyTrailTargets[selectedTabId] = targetNodeId
        }
        browserEngineSessions[selectedTabId]?.execute(BrowserEngineCommands.forward())
    }
    fun reload() {
        if (selectedTab.url == BLANK_URL) return // A new tab has no page; reloading would only start a session.
        pendingBrowserEngineLoadRequests.remove(selectedTabId)
        updateTab(selectedTabId) { it.startingLoad() }
        val session = browserEngineSessionFor(selectedTabId)
        val pending = pendingInitialBrowserEngineNavigations[selectedTabId]
        if (pending?.session !== session) session.execute(BrowserEngineCommands.reload())
    }

    internal fun reloadSelectedPageAfterExtensionChange() {
        if (!usesGeckoEngine) return
        pendingBrowserEngineLoadRequests.remove(selectedTabId)
        browserEngineSessions[selectedTabId]?.execute(BrowserEngineCommands.reload())
    }

    fun retryFailedPage(): Boolean {
        val tabId = selectedTabId
        val existingSession = browserEngineSessions[tabId]
        val failedTab = selectedTab
        val command = FailedPageRetryRules.commandFor(failedTab) ?: return false
        updateTab(tabId) { it.startingLoad() }
        if (existingSession == null) {
            browserEngineSessionFor(tabId, commandOnCreate = command)
        } else {
            pendingBrowserEngineLoadRequests.remove(tabId)
            existingSession.execute(command)
        }
        return true
    }

    fun stopLoading() {
        removePendingInitialBrowserEngineNavigation(selectedTabId)
        pendingBrowserEngineLoadRequests.remove(selectedTabId)
        browserEngineSessions[selectedTabId]?.execute(BrowserEngineCommands.stop())
        updateTab(selectedTabId) { it.copy(isLoading = false) }
    }

    fun clearCacheAndReload(onComplete: (Boolean) -> Unit): Boolean {
        val tabId = selectedTabId
        if (selectedTab.url == BLANK_URL) return false
        clearGeckoBrowsingDataAndReload(
            tabId = tabId,
            data = GeckoBrowsingData.AllCaches,
            onComplete = onComplete,
        )
        return true
    }

    fun clearCookiesAndReload(onComplete: (Boolean) -> Unit): Boolean {
        val tabId = selectedTabId
        if (selectedTab.url == BLANK_URL) return false
        clearGeckoBrowsingDataAndReload(
            tabId = tabId,
            data = GeckoBrowsingData.Cookies,
            onComplete = onComplete,
        )
        return true
    }

    private fun clearGeckoBrowsingDataAndReload(
        tabId: String,
        data: GeckoBrowsingData,
        onComplete: (Boolean) -> Unit,
    ) {
        clearExternalNavigationAuthorization(tabId)
        val session = browserEngineSessionFor(tabId)
        val navigationGeneration = navigationGenerations[tabId]
        val capturedUrl = pageUrls[tabId] ?: selectedTab.url
        browserEngineSessionFactory.clearBrowsingData(data) { cleared ->
            if (!cleared) {
                onComplete(false)
                return@clearBrowsingData
            }
            val currentTab = tabs.firstOrNull { tab -> tab.id == tabId }
            val unchanged = GeckoBrowsingDataReloadRules.canReload(
                capturedUrl = capturedUrl,
                currentUrl = currentTab?.let { tab -> pageUrls[tabId] ?: tab.url },
                capturedNavigationGeneration = navigationGeneration,
                currentNavigationGeneration = navigationGenerations[tabId],
                sameSession = browserEngineSessions[tabId] === session,
            )
            if (unchanged) {
                updateTab(tabId) { tab -> tab.startingLoad() }
                session.execute(BrowserEngineCommands.reload())
            }
            onComplete(unchanged)
        }
    }

    val commandCookieScope: CommandCookieScope
        get() = CommandCookieScope.AllBrowserProfiles

    fun addressSuggestionItems(
        query: String,
        searchQueries: List<String> = emptyList(),
        recallMatches: List<RecallMatch> = emptyList(),
        limit: Int = 10,
    ): List<AddressSuggestionItem> {
        if (RecallRules.isExplicitCommand(query)) {
            return AddressSuggestionComposer.compose(
                query = query,
                navigation = emptyList(),
                commands = emptyList(),
                searchQueries = emptyList(),
                recallMatches = recallMatches,
                limit = limit,
            )
        }
        val duplicateTabIds = TabDuplicateRules.tabIdsToClose(activeTabs, selectedTabId)
        val canCreateTab = hasTabCapacity()
        val canMoveSelectedTab = activeTabs.size > 1 || canCreateTab
        val definitions = BrowserCommandRegistry.commands(
            CommandContext(
                selectedTab = selectedTab,
                profiles = profiles,
                activeProfileId = activeProfileId,
                profilesEnabled = profilesEnabled,
                duplicateTabIds = duplicateTabIds,
                canCreateTab = canCreateTab,
                canCreateIncognitoTab = canCreateTab &&
                    isProfileIsolationSupported &&
                    !isSyncedProfile(activeProfileId),
                canMoveSelectedTab = canMoveSelectedTab,
                hasLoadedPage = selectedTab.url != BLANK_URL,
                canClearCookies = true,
            ),
        )
        val commandMatches = CommandMatcher.match(
            query = query,
            commands = commandCatalog.localize(definitions, commandCookieScope),
            limit = if (CommandMatcher.isExplicitCommandQuery(query)) definitions.size else limit,
        )
        val navigationMatches = if (CommandMatcher.isExplicitCommandQuery(query)) {
            emptyList()
        } else {
            addressBar.navigationSuggestions(query, limit)
        }
        return AddressSuggestionComposer.compose(
            query = query,
            navigation = navigationMatches,
            commands = commandMatches,
            searchQueries = searchQueries,
            recallMatches = recallMatches,
            limit = if (CommandMatcher.isExplicitCommandQuery(query)) definitions.size else limit,
        )
    }

    fun searchRecallForAddress(query: String, onComplete: (List<RecallMatch>) -> Unit) =
        recall.searchFromAddress(query, onComplete)

    fun closeDuplicateTabs(confirmedTabIds: List<String>): Int {
        val currentlyClosable = TabDuplicateRules.tabIdsToClose(activeTabs, selectedTabId).toSet()
        val closeIds = confirmedTabIds.filter(currentlyClosable::contains)
        if (closeIds.isEmpty()) return 0
        val removedIncognitoTab = tabs.any { it.id in closeIds && it.isIncognito }
        tabs.filter { it.id in closeIds }.forEach(syncOutbox::enqueueClose); closeIds.forEach(::removeTabResources)
        tabs.removeAll { it.id in closeIds }
        if (removedIncognitoTab && tabs.none(BrowserTab::isIncognito)) clearIncognitoProfile()
        reconcileCandyTrailForks(System.currentTimeMillis())
        persist()
        return closeIds.size
    }

    val isSelectedTabFavorite: Boolean
        get() = !selectedTab.isIncognito && BrowsingLibraryRules.isFavorite(favorites, selectedTab.url)

    fun isFavorite(url: String): Boolean = BrowsingLibraryRules.isFavorite(favorites, url)

    internal fun importFavoriteBookmarks(
        imported: List<FavoriteEntry>,
        onComplete: (FavoriteBookmarkMergeResult?) -> Unit,
    ) = profileFavorites.import(imported, onComplete)

    fun toggleFavorite(tabId: String = selectedTabId): FavoriteMutation? {
        if (profileFavorites.importInFlight) return null
        val tab = tabs.firstOrNull { it.id == tabId } ?: return null
        if (tab.isIncognito || tab.url == BLANK_URL) return null
        val mutation = profileFavorites.toggle(tab.url, tab.title, System.currentTimeMillis())
        if (mutation?.added == true) {
            favoriteFaviconRepository.capture(tab.url, favicons[tabId])
        }
        return mutation
    }

    fun toggleContextLinkFavorite(url: String, title: String?): FavoriteMutation? {
        if (profileFavorites.importInFlight) return null
        val sourceTab = contextLinkSourceTab() ?: return null
        if (sourceTab.isIncognito) return null
        val safeUrl = BrowserUriPolicy.normalizeHttpUrl(url) ?: return null
        val mutation = profileFavorites.toggle(safeUrl, title.orEmpty(), System.currentTimeMillis())
        if (mutation != null) {
            if (mutation.added) favoriteFaviconRepository.capture(safeUrl, bitmap = null)
            contentActions.dismiss()
        }
        return mutation
    }

    fun undoFavorite(mutation: FavoriteMutation): Boolean {
        if (!profileFavorites.undo(mutation)) return false
        // A favorite brought back by undo gets its icon again.
        if (!mutation.added) mutation.before.firstOrNull { entry -> mutation.applied.none { it.url == entry.url } }
            ?.let { entry -> favoriteFaviconRepository.capture(entry.url, bitmap = null) }
        return true
    }

    fun expandBottomBar() {
        addressBar.setCollapsed(selectedTabId, false)
    }

    private fun collapseBottomBar() {
        addressBar.setCollapsed(selectedTabId, true)
    }

    fun updateExternalLinkPreviewEnabled(enabled: Boolean) {
        if (isExternalLinkPreviewEnabled == enabled) return
        isExternalLinkPreviewEnabled = enabled
        store.saveExternalLinkPreviewEnabled(enabled)
        if (!enabled) dismissExternalLinkPreview()
    }

    fun updateExternalAppLinkHandling(handling: ExternalAppLinkHandling) {
        if (externalAppLinkHandling == handling) return
        externalAppLinkHandling = handling
        store.saveExternalAppLinkHandling(handling)
        dismissExternalAppPrompt()
    }

    fun updateLinkLongPressAction(action: LinkLongPressAction) {
        if (linkLongPressAction == action) return
        linkLongPressAction = action
        store.saveLinkLongPressAction(action)
    }

    fun updateBrowserMenuLocation(
        entry: BrowserMenuEntry,
        location: BrowserMenuLocation,
    ) {
        val updated = BrowserMenuLayoutRules.update(browserMenuLayout, entry, location)
        if (updated == browserMenuLayout) return
        browserMenuLayout = updated
        store.saveBrowserMenuLayout(updated)
    }

    fun updateLinkPeekActionLayout(layout: LinkPeekActionLayout) {
        val normalized = LinkPeekActionLayoutRules.normalize(layout)
        if (linkPeekActionLayout == normalized) return
        linkPeekActionLayout = normalized
        store.saveLinkPeekActionLayout(normalized)
    }

    fun updateFullImmersiveModeEnabled(enabled: Boolean) {
        if (isFullImmersiveModeEnabled == enabled) return
        isFullImmersiveModeEnabled = enabled
        store.saveFullImmersiveModeEnabled(enabled)
        onFullImmersiveModeChanged(enabled)
    }

    fun updateStartupAnimationEnabled(enabled: Boolean) {
        if (isStartupAnimationEnabled == enabled) return
        isStartupAnimationEnabled = enabled
        store.saveStartupAnimationEnabled(enabled)
    }

    fun updateHttpPasswordAutofillEnabled(enabled: Boolean) {
        if (enabled && !isHttpPasswordAutofillSupported) return
        if (isHttpPasswordAutofillEnabled == enabled) return
        isHttpPasswordAutofillEnabled = enabled
        store.saveHttpPasswordAutofillEnabled(enabled)
        browserEngineSessions.values.forEach { session ->
            session.setHttpPasswordManagerSelectionEnabled(enabled)
        }
    }

    fun updateOpenHomeOnStartupEnabled(enabled: Boolean) {
        if (isOpenHomeOnStartupEnabled == enabled) return
        isOpenHomeOnStartupEnabled = enabled
        store.saveOpenHomeOnStartupEnabled(enabled)
    }

    fun updateScrollBarEnabled(enabled: Boolean) {
        if (isScrollBarEnabled == enabled) return
        isScrollBarEnabled = enabled
        store.saveScrollBarEnabled(enabled)
        browserEngineSessions.values.forEach { session ->
            session.setNativeVerticalScrollBarEnabled(!enabled)
        }
        if (usesGeckoEngine) refreshGeckoContentTopInsetPolicies()
    }

    fun unlockDeveloperOptions(): Boolean {
        if (isDeveloperOptionsUnlocked) return false
        isDeveloperOptionsUnlocked = true
        store.saveDeveloperOptionsUnlocked(true)
        return true
    }

    fun updateDeveloperSettings(settings: DeveloperSettings) {
        val normalized = settings.normalized()
        if (developerSettings == normalized) return
        val safeAreaModeChanged =
            developerSettings.forceSafeAreaFallback != normalized.forceSafeAreaFallback
        developerSettings = normalized
        publishBrowserChromeScrollDispatchMode(normalized.browserChromeScrollDispatchMode)
        store.saveDeveloperSettings(normalized)
        refreshDeveloperSafeAreaConfiguration(safeAreaModeChanged)
    }

    fun updateInputDiagnosticsEnabled(enabled: Boolean) {
        if (isInputDiagnosticsEnabled == enabled) return
        BrowserInputDiagnostics.setSessionEnabled(enabled)
        isInputDiagnosticsEnabled = enabled
    }

    fun copyDeveloperDiagnostics() {
        val report = DeveloperDiagnosticsReport.render(
            DeveloperDiagnosticsSnapshot(
                appVersion = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE.toLong(),
                buildType = BuildConfig.BUILD_TYPE,
                sdkInt = Build.VERSION.SDK_INT,
                engine = browserEngineKind,
                engineVersion = browserEngineSessionFactory.runtimeVersionName,
                activeTabCount = activeTabs.size,
                rendererSessionCount = browserEngineSessions.size,
                fullscreenActive = fullscreenVideoState != null,
                externalPreviewActive = externalLinkPreviewState != null,
                inputDiagnosticsEnabled = isInputDiagnosticsEnabled,
                developerSettings = developerSettings,
            ),
        )
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText(
                activity.getString(R.string.developer_options_copy_diagnostics),
                report,
            ),
        )
        Toast.makeText(
            activity,
            R.string.developer_options_diagnostics_copied,
            Toast.LENGTH_SHORT,
        ).show()
    }

    internal fun selectedBrowserEngineScrollMetrics(): BrowserEngineScrollMetrics? =
        browserEngineSessions[selectedTabId]?.scrollMetrics()

    internal fun scrollSelectedBrowserEngineToVerticalOffset(offsetPx: Int): Boolean {
        val session = browserEngineSessions[selectedTabId] ?: return false
        session.scrollToVerticalOffset(offsetPx.coerceAtLeast(0))
        return true
    }

    internal fun scrollSelectedBrowserEngineByVerticalOffset(deltaPx: Int): Boolean {
        val session = browserEngineSessions[selectedTabId] ?: return false
        session.scrollByVerticalOffset(deltaPx)
        return true
    }

    fun updateVideoAutoplayBlocked(blocked: Boolean) {
        if (blocked && !isVideoAutoplayBlockingSupported) return
        if (isVideoAutoplayBlocked == blocked) return
        isVideoAutoplayBlocked = blocked
        store.saveVideoAutoplayBlocked(blocked)
        browserEngineSessions.values.forEach { session ->
            session.setVideoAutoplayBlocked(blocked)
        }
    }

    fun updateInlineMediaPlayerMode(mode: InlineMediaPlayerMode) {
        if (!isInlineMediaPlayerSupported || inlineMediaPlayerMode == mode) return
        val shouldEndInlinePresentation =
            !InlineMediaPlayerModeRules.supportsInlinePresentation(mode)
        inlineMediaPlayerMode = mode
        if (shouldEndInlinePresentation) {
            mediaCoordinator.cancelPendingInlineMediaPlayerOpen()
            browserEngineSessions.values.forEach { session ->
                session.setInlineVideoPresentation(
                    identity = null,
                    expected = false,
                    onResult = {},
                )
            }
        }
        store.saveInlineMediaPlayerMode(mode)
        mediaCoordinator.onInlineModeChanged(shouldEndInlinePresentation)
        refreshGeckoContentTopInsetPolicies()
    }

    @VisibleForTesting
    internal fun updateInlineMediaPlayerEnabled(enabled: Boolean) {
        updateInlineMediaPlayerMode(
            if (enabled) {
                InlineMediaPlayerMode.ButtonInlineAndFullscreen
            } else {
                InlineMediaPlayerMode.ButtonFullscreen
            },
        )
    }

    fun updateWebRtcProtectionMode(mode: WebRtcProtectionMode) {
        if (webRtcProtectionMode == mode) return
        webRtcProtectionMode = mode
        store.saveWebRtcProtectionMode(mode)
        startupCoordinator.updateWebRtcProtectionMode(mode)
    }

    fun updatePrivacySignalSettings(settings: PrivacySignalSettings) =
        privacyCoordinator.updatePrivacySignalSettings(settings)

    fun updateAutoDeAmpEnabled(enabled: Boolean) {
        if (isAutoDeAmpEnabled == enabled) return
        isAutoDeAmpEnabled = enabled
        store.saveAutoDeAmpEnabled(enabled)
    }

    fun updateDnsOverHttpsSettings(settings: DnsOverHttpsSettings) {
        if (!isDnsOverHttpsSupported) return
        val sanitized = DnsOverHttpsRules.sanitize(settings)
        if (dnsOverHttpsSettings == sanitized) return
        dnsOverHttpsSettings = sanitized
        store.saveDnsOverHttpsSettings(sanitized)
        startupCoordinator.updateDnsOverHttpsSettings(sanitized)
    }

    fun updateHttpsOnlyMode(mode: HttpsOnlyMode) {
        if (!isHttpsOnlySupported || httpsOnlyMode == mode) return
        httpsOnlyMode = mode
        store.saveHttpsOnlyMode(mode)
        startupCoordinator.updateHttpsOnlyMode(mode)
    }

    fun updateBrowserEngineKind(kind: AndroidBrowserEngineKind) {
        if (kind == browserEngineKind) return
        // The restart kills this process, which owns streamed downloads.
        if (DownloadRuntimeRegistry.activeTransferIds().isNotEmpty()) {
            Toast.makeText(
                activity,
                R.string.settings_browser_engine_change_blocked_by_downloads,
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        // Tabs must be on disk before the engine flips and the process is killed.
        persist()
        val tabsSaved = store.saveTabsImmediately(persistableTabs(tabs), selectedTabId)
        if (!tabsSaved || !store.flush()) {
            Toast.makeText(
                activity,
                R.string.settings_browser_engine_change_save_failed,
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        if (!store.saveAndroidBrowserEngineKind(kind)) return
        if (!BuildConfig.SYSTEM_WEBVIEW_ONLY) {
            engineFlavor.webPush.onBrowserEngineChanged(activity.applicationContext, kind)
        }
        onBrowserEngineChangeRequested(kind)
    }

    fun updateAppearanceSettings(settings: AppearanceSettings) {
        val normalized = settings.normalized()
        if (appearanceSettings == normalized) return
        val animationsChanged = appearanceSettings.animationsEnabled != normalized.animationsEnabled
        val fontSizeChanged =
            appearanceSettings.webContentFontSizePercent != normalized.webContentFontSizePercent
        val webContentAppearanceChanged =
            appearanceSettings.appearanceMode != normalized.appearanceMode ||
                appearanceSettings.forceDarkWebsites != normalized.forceDarkWebsites
        if (animationsChanged) {
            privacyCoordinator.bumpAnimationPolicyRevision()
        }
        appearanceSettings = normalized
        store.saveAppearanceSettings(normalized)
        if (animationsChanged) applyAnimationPolicyToActiveSessions()
        if (webContentAppearanceChanged) applyWebContentAppearance(normalized)
        if (fontSizeChanged) {
            startupCoordinator.updateWebContentFontSizeFactor(
                normalized.webContentFontSizePercent / 100f,
            )
            browserEngineSessions[selectedTabId]?.execute(BrowserEngineCommands.reload())
        }
    }

    private fun applyAnimationPolicyToActiveSessions() =
        privacyCoordinator.applyAnimationPolicyToActiveSessions()

    fun configureSync(settings: SyncConnectionSettings): Boolean =
        settings.localProfileId
            ?.takeIf { profileId -> localProfiles.any { it.id == profileId } }
            ?.let { syncRepository.configure(settings) }
            ?: false

    fun enrollSync(
        serverPassword: CharArray,
        passphrase: CharArray,
        onComplete: (SyncEnrollmentOutcome) -> Unit,
    ) {
        syncRepository.enroll(serverPassword, passphrase).whenComplete { outcome, _ ->
            mainHandler.post {
                if (!destroyed) {
                    onComplete(outcome ?: SyncEnrollmentOutcome.Failed)
                    if (outcome == SyncEnrollmentOutcome.Enrolled) syncRepository.refresh()
                }
            }
        }
    }

    fun refreshSync() {
        syncRepository.refresh()
    }

    fun onAppearanceConfigurationChanged() {
        val externalPreview = externalLinkPreviewState
        if (browserEngineSessionFactoryLazy.isInitialized()) {
            browserEngineSessionFactory.onConfigurationChanged(activity.resources.configuration)
        }
        applyWebContentAppearance(appearanceSettings)
        if (geckoLinkPeekBindings.isNotEmpty()) {
            contentActions.dismiss()
        }
        destroyLinkPeekPreviewSessions()
        if (usesGeckoEngine) {
            browserEngineSessions.values.forEach { session ->
                session.execute(BrowserEngineCommands.reload())
            }
        } else {
            recreateSystemWebViewSessionsForAppearance()
        }
        if (externalPreview != null) recreateExternalLinkPreviewRuntime(externalPreview)
    }

    private fun applyWebContentAppearance(settings: AppearanceSettings) {
        startupCoordinator.updateWebContentAppearance(
            colorScheme = settings.appearanceMode.toEngineColorScheme(),
            forceDarkWebsites = settings.forceDarkWebsites,
        )
    }

    fun updateDownloadSettings(settings: BrowserDownloadSettings) {
        val normalized = settings.normalized()
        if (downloadSettings == normalized) return
        downloadSettings = normalized
        store.saveDownloadSettings(normalized)
    }

    fun updateProfilesEnabled(enabled: Boolean) {
        if (profilesEnabled == enabled) return
        dismissClosedTabUndo()
        val first = profiles.first().id
        // Off goes back to the first profile; a locked one opens with the fingerprint first (V-05).
        if (!enabled && activeProfileId != first && first in lockedProfileIds) {
            requestProfileSelection(first) { selected -> if (selected && profilesEnabled) applyProfilesEnabled(false) }
        } else if (enabled || activeProfileId == first || selectProfile(first)) applyProfilesEnabled(enabled)
    }

    private fun applyProfilesEnabled(enabled: Boolean) {
        profilesEnabled = enabled
        store.saveProfilesEnabled(enabled)
        externalLinkPreviewState?.takeIf { !enabled && it.targetProfileId != profiles.first().id }
            ?.copy(targetProfileId = profiles.first().id)?.let(::recreateExternalLinkPreviewRuntime)
    }

    fun prepareTabOverview(onReady: () -> Unit = {}) {
        pruneStaleTabs()
        previewCache.ensureRestored(
            TabPreviewCacheRules.restoreOrderAroundSelection(
                orderedTabIds = activeTabs.filterNot(BrowserTab::isIncognito).map(BrowserTab::id),
                selectedTabId = selectedTabId,
            ),
        )
        refreshSelectedTabPreview(onReady)
    }

    fun refreshSelectedTabPreview(onReady: () -> Unit = {}) {
        captureVisiblePreview(selectedTabId, onComplete = onReady)
    }

    fun refreshSelectedTabPreviewBeforeDeparture(onReady: () -> Unit = {}) {
        captureVisiblePreview(
            selectedTabId,
            onComplete = onReady,
            acceptAfterDeparture = true,
        )
    }

    fun setPreviewContentBottomInWindowPx(bottomPx: Int) {
        previewContentBottomInWindowPx = bottomPx.takeIf { it > 0 }
    }

    internal fun setSelectedBrowserBackdropBlurRegion(region: BrowserBackdropBlurRegion?) {
        if (selectedBrowserBackdropBlurRegion == region) return
        selectedBrowserBackdropBlurRegion = region
        browserEngineSessions[selectedTabId]?.setBackdropBlurRegion(region)
    }

    internal fun setExternalLinkPreviewBackdropBlurRegion(
        sessionId: Long,
        region: BrowserBackdropBlurRegion?,
    ) {
        val runtime = externalLinkPreviewRuntime
            ?.takeIf { candidate -> candidate.sessionId == sessionId }
            ?: return
        if (runtime.backdropBlurRegion == region) return
        runtime.backdropBlurRegion = region
        runtime.geckoBinding.session.setBackdropBlurRegion(region)
    }

    fun previewTopInsetPx(tabId: String): Int = if (
        !developerSettings.forceSafeAreaFallback &&
        !isSafeAreaForced(tabId) &&
        tabId !in automaticNativeTopSafeAreaTabIds &&
        !webContentTopBarStates.containsKey(tabId)
    ) {
        0
    } else {
        val safeTop = lastWindowInsets?.getInsets(SAFE_AREA_INSET_TYPES)?.top ?: 0
        // A framed page card already starts below the status bar.
        (safeTop - contentFrame.topPx).coerceAtLeast(0)
    }

    fun updateBlockerSettings(settings: BlockerSettings) =
        privacyCoordinator.updateBlockerSettings(settings)

    fun pauseSiteProtection(tabId: String, persistently: Boolean): Boolean =
        siteProtection.pause(tabId, persistently)

    fun resumeSiteProtection(tabId: String): Boolean = siteProtection.resume(tabId)

    fun setCookieBannerRemovalDisabled(tabId: String, disabled: Boolean): Boolean =
        privacyCoordinator.setCookieBannerRemovalDisabled(tabId, disabled)

    fun setForceVerticalScrolling(tabId: String, enabled: Boolean): Boolean =
        privacyCoordinator.setForceVerticalScrolling(tabId, enabled)

    fun setForcePageZooming(tabId: String, enabled: Boolean): Boolean =
        privacyCoordinator.setForcePageZooming(tabId, enabled)

    fun setForceSafeArea(tabId: String, enabled: Boolean): Boolean =
        privacyCoordinator.setForceSafeArea(tabId, enabled)

    internal fun updateSitePrivacyOverrides(
        tabId: String,
        reloadAffectedPages: Boolean = true,
        persistently: Boolean = true,
        transform: (SitePrivacyOverrides, String) -> SitePrivacyOverrides,
    ): Boolean = privacyCoordinator.updateSitePrivacyOverrides(
        tabId = tabId,
        reloadAffectedPages = reloadAffectedPages,
        persistently = persistently,
        transform = transform,
    )

    private fun refreshAuxiliaryPoliciesForBlocker() {
        geckoLinkPeekBindings.values.forEach { binding ->
            val sourceTab = tabs.firstOrNull { tab -> tab.id == binding.sourceTabId }
                ?: return@forEach
            val pageUrl = binding.committedUrl
            binding.session.updatePrivacyPolicy(
                geckoPrivacyPolicyFor(
                    tab = sourceTab,
                    pageUrl = pageUrl,
                    context = privacyCoordinator.protectionRequestContextFor(sourceTab, pageUrl),
                ),
            )
        }
        externalLinkPreviewRuntime?.let { runtime ->
            val pageUrl = externalLinkPreviewState?.currentUrl ?: runtime.policyTab.url
            runtime.geckoBinding.session.updatePrivacyPolicy(
                geckoPrivacyPolicyFor(
                    tab = runtime.policyTab,
                    pageUrl = pageUrl,
                    context = privacyCoordinator.protectionRequestContextFor(runtime.policyTab, pageUrl),
                ),
            )
        }
    }

    private fun refreshAuxiliaryPoliciesForPrivacySignals(isCurrentRevision: () -> Boolean) {
        geckoLinkPeekBindings.forEach { (view, binding) ->
            val sourceTab = tabs.firstOrNull { tab -> tab.id == binding.sourceTabId }
                ?: return@forEach
            val pageUrl = BrowserUriPolicy.normalizeHttpUrl(binding.committedUrl)
                ?: return@forEach
            binding.session.updatePrivacyPolicy(
                geckoPrivacyPolicyFor(
                    tab = sourceTab,
                    pageUrl = pageUrl,
                    context = privacyCoordinator.protectionRequestContextFor(sourceTab, pageUrl),
                ),
            ) {
                if (isCurrentRevision() && geckoLinkPeekBindings[view] === binding) {
                    binding.session.execute(BrowserEngineCommands.reload())
                }
            }
        }
        val previewRuntime = externalLinkPreviewRuntime
        val previewState = externalLinkPreviewState
        if (previewRuntime != null && previewState?.sessionId == previewRuntime.sessionId) {
            val pageUrl = ExternalLinkPreviewRules.safeCurrentUrl(previewState.currentUrl)
                ?: return
            previewRuntime.geckoBinding.session.updatePrivacyPolicy(
                geckoPrivacyPolicyFor(
                    tab = previewRuntime.policyTab,
                    pageUrl = pageUrl,
                    context = privacyCoordinator.protectionRequestContextFor(previewRuntime.policyTab, pageUrl),
                    topInsetPx = externalLinkPreviewContentTopInsetPx(),
                    navigationGeneration = previewRuntime.generation,
                ),
            ) {
                if (
                    externalLinkPreviewRuntime === previewRuntime &&
                    isCurrentRevision() &&
                    externalLinkPreviewState?.sessionId == previewRuntime.sessionId
                ) {
                    previewRuntime.geckoBinding.session.execute(BrowserEngineCommands.reload())
                }
            }
        }
    }

    fun updateInactiveTabLifetime(lifetime: InactiveTabLifetime) {
        inactiveTabLifetime = lifetime
        store.saveInactiveTabLifetime(lifetime)
        pruneStaleTabs()
    }

    fun updateResidentTabLimit(limit: Int) {
        residentTabLimit = BrowserSessionResidencyRules.normalizedLimit(limit)
        store.saveResidentTabLimit(residentTabLimit)
        scheduleResidentSessionTrim()
    }

    fun updateSearchEngine(engine: SearchEngine) {
        searchEngine = engine
        store.saveSearchEngine(engine)
    }

    fun updatePageTranslationProvider(provider: PageTranslationProvider) {
        pageTranslationProvider = provider
        store.savePageTranslationProvider(provider)
    }

    fun updateSearxngSettings(settings: SearxngSettings) {
        searxngSettings = SearxngRules.sanitize(settings)
        store.saveSearxngSettings(searxngSettings)
    }

    fun updateAiModeToggleVisible(visible: Boolean) {
        isAiModeToggleVisible = visible
        store.saveAiModeToggleVisible(visible)
    }

    fun updateRecallEnabled(enabled: Boolean) = recall.requestEnabled(enabled)

    internal fun updateHistoryRecordingMode(mode: HistoryRecordingMode) {
        if (historyRecordingMode == mode) return
        if (historyRepository.setRecordingMode(mode)) historyRecordingMode = mode
    }

    fun updateSearchSuggestionProvider(provider: SearchSuggestionProvider) {
        searchSuggestionProvider = provider
        store.saveSearchSuggestionProvider(provider)
    }

    fun updateHistorySuggestionsEnabled(enabled: Boolean) {
        isHistorySuggestionsEnabled = enabled
        store.saveHistorySuggestionsEnabled(enabled)
    }

    fun updateDismissResistancePercent(percent: Int) {
        dismissResistancePercent = percent.coerceIn(10, 90)
        store.saveDismissResistancePercent(dismissResistancePercent)
    }

    fun updateTabOverviewMode(mode: TabOverviewMode) {
        tabOverviewMode = mode
        store.saveTabOverviewMode(mode)
    }

    fun updateTabStackFolderMode(mode: TabOverviewMode) {
        tabStackFolderMode = mode
        store.saveTabStackFolderMode(mode)
    }

    fun updateTabListStartsAtBottom(enabled: Boolean) {
        tabListStartsAtBottom = enabled
        store.saveTabListStartsAtBottom(enabled)
    }

    fun updateAutomaticTabSortingEnabled(enabled: Boolean) {
        automaticTabSortingEnabled = enabled
        store.saveAutomaticTabSortingEnabled(enabled)
        persist()
    }

    fun updateClosedTabUndoEnabled(enabled: Boolean) {
        isClosedTabUndoEnabled = enabled
        store.saveClosedTabUndoEnabled(enabled)
        if (!enabled) dismissClosedTabUndo()
    }

    fun setSelectedDomainMuted(muted: Boolean): Boolean = setDomainMuted(selectedTabId, muted)

    fun setAlwaysBlockPopups(tabId: String, enabled: Boolean): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        val pageUrl = pageUrls[tabId] ?: tab.url
        val domain = PopupSiteRules.domainForUrl(pageUrl) ?: return false
        if (isAlwaysBlockPopupsEnabled(tab, pageUrl) == enabled) return false
        alwaysBlockPopupDomains.set(tab.profileId, tab.isIncognito, domain, enabled)
        return true
    }

    fun setDomainMuted(tabId: String, muted: Boolean): Boolean {
        if (!isDomainMuteSupported) return false
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        val pageUrl = pageUrls[tabId] ?: tab.url
        val domain = DomainMuteRules.domainForUrl(pageUrl) ?: return false
        if (isDomainMuted(tab, pageUrl) == muted) return false
        mutedDomains.set(tab.profileId, tab.isIncognito, domain, muted)
        refreshDomainMuteForProfile(tab.profileId, tab.isIncognito)
        return true
    }

    fun setSelectedDesktopView(enabled: Boolean): Boolean =
        setDesktopView(selectedTabId, enabled)

    fun canExportAppData(): Boolean = tabs.none(BrowserTab::isIncognito)

    fun setDesktopView(tabId: String, enabled: Boolean): Boolean {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return false
        val pageUrl = pageUrls[tabId] ?: tab.url
        val domain = DesktopSiteRules.domainForUrl(pageUrl) ?: return false
        if (isDesktopView(tab, pageUrl) == enabled) return false
        desktopViewDomains.set(tab.profileId, tab.isIncognito, domain, enabled)
        reloadDesktopViewDomain(
            profileId = tab.profileId,
            isIncognito = tab.isIncognito,
            domain = domain,
        )
        return true
    }

    fun clearBrowsingData() {
        dismissClosedTabUndo()
        if (browsingDataClearPending) return
        browsingDataClearPending = true
        downloadsCoordinator.cancelPendingForClearBrowsingData()
        extensionCoordinator.dismissFirefoxExtensionPopup()
        releaseExternalLinkPreviewRuntime(resumeSelectedTab = false)
        destroyLinkPeekPreviewSessions()
        browserEngineSessionFactory.clearAllData { cleared ->
            if (destroyed) return@clearAllData
            if (!cleared) {
                completeBrowsingDataClear(false)
                return@clearAllData
            }
            historyMutationExecutor.executeIfRunning {
                val pushCleared = BuildConfig.SYSTEM_WEBVIEW_ONLY ||
                    awaitPushCleanup { engineFlavor.webPush.clearAllData(activity.applicationContext) }
                mainHandler.post { completeBrowsingDataClear(pushCleared) }
            }
        }
    }

    private fun completeBrowsingDataClear(cleared: Boolean) {
        if (destroyed) return
        if (!cleared) {
            browsingDataClearPending = false
            Toast.makeText(activity, R.string.history_clear_failed, Toast.LENGTH_SHORT).show()
            engineViewRevision++
            return
        }
        browserEngineSessions.keys.toList().forEach(::closeBrowserEngineSession)
        downloadsCoordinator.releaseAllStagedUploads()
        finishClearingBrowsingData()
        engineViewRevision++
    }

    private fun finishClearingBrowsingData() {
        downloadsCoordinator.onBrowsingDataCleared()
        tabs.forEach { tab -> privacyCoordinator.updateProtectionRequestContext(tab.id, pageUrls[tab.id] ?: tab.url) }
        privacyCoordinator.clearAllForBrowsingData()
        filterBook.privateHits.clear()
        startupCoordinator.markFilterRulesMutated()
        if (filterRules.any { it.hitCount > 0 }) {
            filterRules.indices.forEach { index ->
                filterRules[index] = filterRules[index].copy(hitCount = 0)
            }
            savePersistentFilterRules()
        }
        protectionReport.clear()
        hiddenDistractions.clearAll()
        siteDomainSettings.forEach(ProfileSiteDomains::clearAll)
        ReaderLibraryRepository.get(activity.applicationContext).clearReadingProgress()
        ListenSession.get(activity.applicationContext).close()
        clearIncognitoProfile()
        tabs.indices.forEach { index ->
            tabs[index] = tabs[index].copy(blockedCount = 0, canGoBack = false, canGoForward = false)
        }
        startupCoordinator.markHistoryMutated()
        historyMutationExecutor.executeIfRunning {
            val mutation = historyRepository.clear()
            mainHandler.post {
                if (!destroyed) {
                    if (mutation.committed) {
                        startupCoordinator.markHistoryMutated()
                        history.clear()
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.toast_browsing_data_cleared),
                            Toast.LENGTH_SHORT,
                        ).show()
                    } else {
                        Toast.makeText(
                            activity,
                            activity.getString(R.string.history_clear_failed),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    browsingDataClearPending = false
                    engineViewRevision++
                }
            }
        }
        startupCoordinator.markSnoozedTabsMutated()
        snoozedTabs.clear()
        snoozedTabStore.save(emptyList())
        snoozeScheduler.schedule(emptyList())
        previewCache.clear()
        tabFavicons.clearAll()
        candyTrailEpoch++
        candyTrailGenerations.clear()
        candyTrailHistoryBindings.clear()
        pendingCandyTrailTargets.clear()
        pendingCandyTrailRestoreIds.clear()
        candyTrailRedactionsDuringRestore.clear()
        isCandyTrailRestoreInProgress = false
        suppressedCandyTrailTabIds += tabs.map(BrowserTab::id)
        candyTrails.clear()
        candyTrailRepository.clear()
        closeFindInPage(); findInPage.clearHistory()
        splitSessionCoordinator.clearPersistedStates()
    }

    fun onPause() {
        stopInlineVideoGestureHaptic()
        protectionReport.flush()
        addressBar.cancelAutoDockProbe()
        contentActions.dismiss()
        if (externalLinkPreviewState == null) {
            captureVisiblePreview(selectedTabId, acceptAfterDeparture = true)
        }
        isActivityResumed = false
        mediaCoordinator.clearPresentationIfPrivateOnPause()
        listOfNotNull(selectedTabId, splitView.companionTabId)
            .forEach { tabId -> touchTab(tabId, System.currentTimeMillis()) }
        browserEngineSessions.forEach(::persistBrowserEngineSessionState)
        // Gecko active state represents visibility, while System WebView maps this call to
        // WebView.onPause(). A paused Activity can remain visible behind Android Sharesheet.
        if (!usesGeckoEngine) {
            if (mediaCoordinator.shouldPauseWebViewOnPause()) {
                browserEngineSessions[selectedTabId]?.setActive(false)
                setSplitCompanionActive(false)
            }
            externalLinkPreviewRuntime?.geckoBinding?.session?.setActive(false)
        }
        persist()
    }

    fun prepareForAppDataTransfer(onReady: (Boolean) -> Unit) {
        ReaderLibraryRepository.get(activity.applicationContext).awaitIdle {
            if (destroyed) {
                onReady(false)
                return@awaitIdle
            }
            externalLinkPreviewRuntime?.geckoBinding?.session?.setActive(false)
            browserEngineSessions.forEach(::persistBrowserEngineSessionState)
            persist()
            historyMutationExecutor.executeIfRunning {
                val ready = listOf(
                    previewRepository.flush(), faviconRepository.flush(),
                    favoriteFaviconRepository.flush(), FavoriteFaviconRepository.essentials(activity.applicationContext).flush(),
                    candyTrailRepository.flush(), candyRuleRepository.flush(),
                    userScriptRepository.flush(), protectionReport.flushAndAwait(),
                    store.flush(), downloadsCoordinator.flushPermissionStore(),
                    splitSessionCoordinator.flushWebViewStates(),
                    splitSessionCoordinator.flushGeckoStates(), historyRepository.flush(),
                ).all { it }
                mainHandler.post {
                    if (!ready) resumeEngineSessionsAfterTransferPreparationFailure()
                    onReady(ready)
                }
            }
        }
    }

    private fun resumeEngineSessionsAfterTransferPreparationFailure() {
        if (externalLinkPreviewState == null && isActivityResumed) {
            browserEngineSessions[selectedTabId]?.setActive(true)
        }
        externalLinkPreviewRuntime?.geckoBinding
            ?.takeIf { binding -> isActivityResumed && binding.view.isAttachedToWindow }
            ?.session
            ?.setActive(true)
    }

    fun onResume() {
        if (store.loadPendingTabClearOnTaskRemoval()) {
            store.savePendingTabClearOnTaskRemoval(pending = false)
        }
        val resumedPreviously = hasResumedOnce
        hasResumedOnce = true
        if (resumedPreviously) {
            reloadHistory()
            applyCandyTrailRedactions(store.loadPendingCandyTrailRedactions())
            candyTrailRepository.processPendingRedactions()
        }
        isActivityResumed = true
        if (!mediaCoordinator.hasActivePictureInPictureOrTransition) {
            cancelPictureInPictureTransition()
        }
        isDefaultBrowser = DefaultBrowserRole.isHeld(activity)
        downloadsCoordinator.refreshManagers()
        val nowMillis = System.currentTimeMillis()
        if (startupCoordinator.shouldRunResumeSnoozeMaintenance(deferredStaleTabPrunePending)) {
            restoreDueSnoozedTabs(nowMillis)
            pruneStaleTabs(nowMillis, persistChanges = false)
        }
        touchTab(selectedTabId, nowMillis)
        if (resumedPreviously) persist()
        if (!isSelectedContentLocked) {
            if (externalLinkPreviewState == null) {
                browserEngineSessions[selectedTabId]?.setActive(true)
            }
            externalLinkPreviewRuntime?.geckoBinding
                ?.takeIf { binding -> binding.view.isAttachedToWindow }
                ?.session
                ?.setActive(true)
            retryExternalNavigationRollbackAfterResume()
        }
        if (isActiveProfileLocked) retryActiveProfileAuthentication()
        if (privateTabsLock.hides(selectedTab)) privateTabsLock.promptIfPending(resumed = true)
    }

    fun onStart() {
        isActivityStarted = true
        memoryPressure.cancelDelayedBackgroundTrim()
        if (!isSelectedContentLocked) {
            if (usesGeckoEngine) {
                if (externalLinkPreviewState == null) browserEngineSessions[selectedTabId]?.setActive(true)
                externalLinkPreviewRuntime?.geckoBinding?.takeIf { it.view.isAttachedToWindow }?.session?.setActive(true)
            }
            VolaRemoteSync.attach(activity.applicationContext, this)
        }
        splitSessionCoordinator.onStart()
    }

    fun onStop(
        isInPictureInPictureMode: Boolean = false,
        protectedTabIds: Set<String> = emptySet(),
    ) {
        dismissExternalAppPrompt()
        dismissClosedTabUndo()
        privacyCoordinator.popupPromptOffers.clear()
        val wasActivityStarted = isActivityStarted
        val shouldCloseTabsWhenHidden = wasActivityStarted && !activity.isChangingConfigurations
        if (
            shouldCloseTabsWhenHidden &&
            inactiveTabLifetime == InactiveTabLifetime.WhenAppCloses
        ) {
            store.savePendingTabClearOnTaskRemoval(pending = true)
        }
        isActivityStarted = false
        val keepsPictureInPictureMedia = isInPictureInPictureMode ||
            mediaCoordinator.hasActivePictureInPictureOrTransition
        // Playing media survives Home; only a PiP transition that started has the timeout below.
        val playingTabId = media3Publication(traceSource = "BrowserController.onStop")
            ?.snapshot?.takeIf { snapshot -> snapshot.isPlaying }?.owner?.tabId
        val keepsBackgroundMedia = playingTabId != null
        if (usesGeckoEngine && !keepsPictureInPictureMedia && !keepsBackgroundMedia) {
            browserEngineSessions[selectedTabId]?.setActive(false)
        }
        if (usesGeckoEngine && !keepsPictureInPictureMedia && splitView.companionTabId != playingTabId) setSplitCompanionActive(false)
        externalLinkPreviewRuntime?.geckoBinding?.session?.setActive(false)
        if (!keepsPictureInPictureMedia && !keepsBackgroundMedia) {
            mediaCoordinator.stopPictureInPictureMedia()
        } else if (
            mediaCoordinator.isPictureInPictureTransitionPending &&
            !isInPictureInPictureMode &&
            !mediaCoordinator.isInPictureInPicture
        ) {
            mediaCoordinator.schedulePictureInPictureTransitionTimeout {
                if (shouldCloseTabsWhenHidden) {
                    closeTabsOnBackground(protectedTabIds = protectedTabIds)
                }
            }
        }
        if (shouldCloseTabsWhenHidden && !keepsPictureInPictureMedia) {
            closeTabsOnBackground(protectedTabIds = protectedTabIds + setOfNotNull(playingTabId))
        }
        downloadsCoordinator.onStop()
        browserEngineSessions.forEach(::persistBrowserEngineSessionState)
        splitSessionCoordinator.onStop()
    }

    fun onTaskRemoved(protectedTabIds: Set<String> = emptySet()) {
        closeTabsOnTaskRemoval(protectedTabIds = protectedTabIds)
        store.savePendingTabClearOnTaskRemoval(pending = false)
        store.flush()
    }

    fun reconcilePendingTaskRemoval(isRestoredTask: Boolean) {
        if (!store.loadPendingTabClearOnTaskRemoval()) return
        if (!isRestoredTask && inactiveTabLifetime == InactiveTabLifetime.WhenAppCloses) {
            closeTabsOnTaskRemoval()
        }
        store.savePendingTabClearOnTaskRemoval(pending = false)
        store.flush()
    }

    internal fun restoreRetainedPrivateTabs(
        retainedTabs: List<BrowserTab>,
        selectedPrivateTabId: String?,
    ) {
        if (retainedTabs.isEmpty() || !isProfileIsolationSupported) return
        val profileIds = profiles.mapTo(mutableSetOf(), BrowserProfile::id)
        val existingIds = tabs.mapTo(mutableSetOf(), BrowserTab::id)
        val availableSlots = (MAX_TABS - tabs.size).coerceAtLeast(0)
        val toRestore = retainedTabs.asSequence()
            .filter { tab ->
                tab.isIncognito &&
                    tab.id !in existingIds &&
                    tab.profileId in profileIds &&
                    !isSyncedProfile(tab.profileId)
            }
            .map { tab ->
                tab.copy(
                    isLoading = false,
                    progress = if (tab.url == BLANK_URL) 0 else 100,
                )
            }
            .take(availableSlots)
            .toList()
        if (toRestore.isEmpty()) return
        tabs += toRestore
        val fallbackId = createdFallbackBlankTabId
        if (fallbackId != null && toRestore.any { it.profileId == activeProfileId }) {
            tabs.removeAll { it.id == fallbackId }
            createdFallbackBlankTabId = null
        }
        val targetSelection = selectedPrivateTabId?.takeIf { id -> activeTabs.any { it.id == id } }
        if (targetSelection != null) {
            updateSelectedTabId(targetSelection)
            rememberSelectedTab(activeProfileId, targetSelection)
        } else if (activeTabs.none { it.id == selectedTabId } && activeTabs.isNotEmpty()) {
            val fallbackSelection = activeTabs.first().id
            updateSelectedTabId(fallbackSelection)
            rememberSelectedTab(activeProfileId, fallbackSelection)
        }
        persist()
    }

    fun onAppBackgrounded(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()) {
        profileLock.onAppBackgrounded(nowElapsedRealtime)
        privateTabsLock.onAppBackgrounded()
        siteDataDeletion.commit()
    }

    fun onAppForegrounded(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()) {
        profileLock.onAppForegrounded(nowElapsedRealtime)
        privateTabsLock.onAppForegrounded()
        if (isActivityResumed && isActiveProfileLocked) retryActiveProfileAuthentication()
    }

    fun destroy(
        lockClosedProfiles: Boolean = false,
        isChangingConfigurations: Boolean = false,
    ) {
        destroyed = true
        VolaRemoteSync.detach(this)
        controllerScope.cancel()
        if (lockClosedProfiles) profileLock.onAppClosed()
        siteDataDeletion.commit()
        addressBar.cancelAutoDockProbe()
        dismissClosedTabUndo()
        connectivityMonitor.close()
        extensionCoordinator.destroy()
        memoryPressure.close()
        SnoozeRuntimeRegistry.unregister(snoozeRestoreCallback)
        PrivateTabsRuntimeRegistry.unregister(closeAllPrivateTabsCallback)
        syncOutbox.close()
        if (syncRepositoryDelegate.isInitialized()) syncRepository.close()
        closeFindInPage()
        releaseExternalLinkPreviewRuntime(resumeSelectedTab = false)
        essentials.destroy()
        hiddenDistractions.close()
        protectionReport.flush()
        mediaCoordinator.onDestroy()

        pendingGeckoPreviewCaptures.values.forEach { request ->
            request.timeout?.let(mainHandler::removeCallbacks)
            request.capture?.cancel()
        }
        pendingGeckoPreviewCaptures.clear()
        transientPopupTabIds.toList().forEach(::discardTransientPopup)
        pendingPopupNavigations.clear()
        pendingPopunderNavigations.clear()
        transientPopupTabIds.clear()
        blockedPopupOffer = null
        privacyCoordinator.onDestroy()
        pageTranslation.clear()
        onDeviceTranslation.detachAll()
        crashedTabs.clearAll()
        downloadsCoordinator.onDestroy()
        profileWallpapers.close()
        siteDomainSettings.forEach(ProfileSiteDomains::clearPrivate)
        if (startupCoordinator.canPersistFilterRulesOnDestroy()) savePersistentFilterRules()
        persist()
        federatedLoginPopupTabIds.clear()
        federatedLoginCompatibilityTabIds.clear()
        destroyLinkPeekPreviewSessions()
        if (!isChangingConfigurations && tabs.any(BrowserTab::isIncognito)) {
            prepareIncognitoProfileForRemoval()
        }
        geckoViewBindings.keys.toList().forEach(::detachBrowserEngineView)
        browserEngineSessions.keys.toList().forEach(::closeBrowserEngineSession)
        if (browserEngineSessionFactoryLazy.isInitialized()) {
            browserEngineSessionFactory.shutdown()
        }
        splitSessionCoordinator.onDestroy()
        pendingConsentCssUrls.clear()
        navigationGenerations.clear()
        automaticNativeTopSafeAreaTabIds.clear()
        webContentTopBarStates.clear()
        pageSignals.clearAll()
        externalNavigationGrants.clear()
        pendingInitialExternalNavigationGrants.clear()
        navigationSourceTabs.clear()
        externalAppNavigationRecoveries.clear()
        pendingExternalAppHandoff = null
        pendingExternalAppPrompt = null
        externalAppPrompt = null
        pendingExternalNavigationRollback = null

        pageUrls.clear()
        addressBar.clearCollapsed()
        browserChromeScrollStates.clear()
        previewCache.release()
        tabFavicons.release()
        candyTrailEpoch++
        candyTrailHistoryBindings.clear()
        pendingCandyTrailTargets.clear()
        pendingCandyTrailRestoreIds.clear()
        candyTrailRedactionsDuringRestore.clear()
        isCandyTrailRestoreInProgress = false
        suppressedCandyTrailTabIds.clear()
        candyTrails.clear()
        candyTrailGenerations.clear()
    }

    private fun browserEngineSessionFor(
        tabId: String,
        commandOnCreate: BrowserEngineCommand? = null,
    ): AndroidBrowserEngineSessionPort {
        if (crashedTabs.clear(tabId)) engineViewRevision++
        browserEngineSessions[tabId]?.let { existing ->
            splitSessionCoordinator.markAccessed(tabId)
            scheduleResidentSessionTrim()
            return existing
        }
        val tab = tabs.first { candidate -> candidate.id == tabId }
        BrowserInputDiagnostics.engineCreated(tab.id, browserEngineKind.stableId)
        navigationGenerations.putIfAbsent(tab.id, 0)
        updateProtectionRequestContext(tab.id, tab.url)
        val session = browserEngineSessionFactory.create(
                tabId = tab.id,
                profileId = tab.profileId,
                isolationEnabled = profileForId(tab.profileId)?.isolationEnabled == true,
                isPrivate = tab.isIncognito,
                contentKind = BrowserEngineContentKind.RegularTab,
                privacyPolicy = requireNotNull(geckoPrivacyPolicyFor(tab.id)),
                privacyEventSink = GeckoPrivacyEventSink { event ->
                    mainHandler.post { onGeckoPrivacyEvent(tab.id, event) }
                },
                trailHistoryEventSink = ::onGeckoTrailHistoryEvent,
                eventSink = ::onGeckoEngineEvent,
            ).also { session ->
                onDeviceTranslation.attach(tab.id, session.pageTranslation())
                session.setFaviconListener { pageUrl, bitmap ->
                    mainHandler.post {
                        tabFavicons.onEngineIcon(tab.id, session, pageUrl, bitmap)
                    }
                }
                session.setVideoAutoplayBlocked(isVideoAutoplayBlocked)
                session.setHttpPasswordManagerSelectionEnabled(isHttpPasswordAutofillEnabled)
                session.setAudioMuted(isTabAudioMuted(tab, tab.url))
                session.setNativeVerticalScrollBarEnabled(!isScrollBarEnabled)
                connectBrowserEngineScrollListener(tab.id, session)
                session.setMediaStateListener(
                    GeckoMediaSessionStateListener { state ->
                        mainHandler.post { onGeckoMediaState(tab.id, session, state) }
                    },
                )
                session.setInlineVideoOpenRequestListener(
                    GeckoInlineVideoOpenRequestListener { request ->
                        mainHandler.post {
                            onGeckoInlineVideoOpenRequest(
                                tabId = tab.id,
                                session = session,
                                request = request,
                            )
                        }
                    },
                )
                session.setInlineVideoGestureHapticListener(
                    GeckoInlineVideoGestureHapticListener { haptic ->
                        mainHandler.post {
                            onGeckoInlineVideoGestureHaptic(
                                tabId = tab.id,
                                session = session,
                                haptic = haptic,
                            )
                        }
                    },
                )
                session.setFullscreenStateListener(
                    GeckoFullscreenStateListener { fullscreen ->
                        mainHandler.post {
                            onGeckoFullscreenState(tab.id, session, fullscreen)
                        }
                    },
                )
                session.setContentTargetListener { target ->
                    mainHandler.post {
                        onGeckoContentTarget(
                            tabId = tab.id,
                            session = session,
                            navigationGeneration = navigationGenerations[tab.id],
                            target = target,
                        )
                    }
                }
                session.setNavigationRequestListener { request ->
                    onGeckoNavigationRequest(tab.id, session, request)
                }
                session.setNewSessionListener { request ->
                    onGeckoNewSession(tab.id, session, request)
                }
                session.setDownloadResponseListener { response ->
                    onGeckoDownloadResponse(tab.id, session, response)
                }
                session.setFilePromptListener { request ->
                    onGeckoFilePrompt(tab.id, session, request)
                }
                session.setAndroidPermissionRequestListener { request ->
                    onGeckoAndroidPermissionRequest(tab.id, session, request)
                }
                session.setContentPermissionRequestListener { request ->
                    onGeckoContentPermissionRequest(tab.id, session, request)
                }
                session.setNotificationPermissionDecisionProvider { origin ->
                    downloadsCoordinator.notificationPermissionDecision(
                        profileId = tab.profileId,
                        origin = origin,
                        isIncognito = tab.isIncognito,
                    )
                }
                session.setMediaPermissionRequestListener { request ->
                    onGeckoMediaPermissionRequest(tab.id, session, request)
                }
                session.setAuthPromptListener { request ->
                    onGeckoAuthPrompt(tab.id, session, request)
                }
                session.setWebPromptListener { request ->
                    onGeckoWebPrompt(tab.id, session, request)
                }
                session.setActive(
                    isActivityResumed &&
                        externalLinkPreviewState == null &&
                        tab.id == selectedTabId &&
                        !isSelectedContentLocked,
                )
                val replacesInitialAmpUrl = isAutoDeAmpEnabled &&
                    AutoDeAmpRules.publisherUrlFor(tab.url) != null
                browserEngineSessions[tabId] = session
                val restoreGeneration = navigationGenerations[tab.id]
                val canRestorePersisted = !replacesInitialAmpUrl && tab.url != BLANK_URL &&
                    !tab.isIncognito && !isSessionEphemeralTab(tab.id) && !isSyncedProfile(tab.profileId)
                splitSessionCoordinator.restoreOrLoadSessionState(
                    tab = tab,
                    canRestorePersisted = canRestorePersisted,
                    replacesInitialAmpUrl = replacesInitialAmpUrl,
                    session = session,
                    canApplyAsync = {
                        !destroyed && browserEngineSessions[tab.id] === session &&
                            navigationGenerations[tab.id] == restoreGeneration &&
                            tabs.firstOrNull { it.id == tab.id }?.url == tab.url
                    },
                ) { restored ->
                    val initialCommand = commandOnCreate
                        ?: if (!restored && tab.url != BLANK_URL) BrowserEngineCommands.load(tab.url) else null
                    if (initialCommand != null) {
                        val effectiveCommand = autoDeAmpLoadCommand(tab.id, initialCommand)
                        val waitsForViewport = usesGeckoEngine && tab.id == selectedTabId &&
                            geckoViewBindings.values.none { binding -> binding.session === session }
                        if (waitsForViewport) {
                            setPendingInitialBrowserEngineNavigation(
                                tab.id,
                                PendingInitialBrowserEngineNavigation(session = session, command = effectiveCommand),
                            )
                        } else {
                            session.execute(effectiveCommand)
                        }
                    }
                }
            }
        splitSessionCoordinator.markAccessed(tabId)
        scheduleResidentSessionTrim()
        return session
    }

    private fun connectBrowserEngineScrollListener(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
    ) {
        browserChromeScrollStates.putIfAbsent(
            tabId,
            BrowserChromeScrollState(
                previousScrollYPx = session.scrollMetrics()?.offsetPx?.coerceAtLeast(0) ?: 0,
            ),
        )
        val scrollDispatchers = BrowserEngineScrollDispatchers(
            schedule = { delayMillis, dispatch ->
                mainHandler.postDelayed(dispatch, delayMillis)
            },
            scheduleFrame = { onFrame ->
                Choreographer.getInstance().postFrameCallback { frameTimeNanos ->
                    onFrame(frameTimeNanos)
                }
            },
            nowMillis = SystemClock::uptimeMillis,
            chromeDispatchModeSelection = browserChromeScrollDispatchModeSelection::get,
            dispatchChrome = { event ->
                val eventGeneration = event.navigationGeneration
                onBrowserEngineScroll(
                    tabId = tabId,
                    rendererIsCurrent = browserEngineSessions[tabId] === session &&
                        eventGeneration != null &&
                        eventGeneration == navigationGenerations.getOrDefault(tabId, 0),
                    event = event,
                )
            },
            dispatchScrollBar = { event ->
                val eventGeneration = event.navigationGeneration
                onBrowserEngineScrollBarRefresh(
                    tabId = tabId,
                    rendererIsCurrent = browserEngineSessions[tabId] === session &&
                        eventGeneration != null &&
                        eventGeneration == navigationGenerations.getOrDefault(tabId, 0),
                )
            },
        )
        session.setScrollListener { event ->
            if (
                !destroyed &&
                tabId == selectedTabId &&
                browserEngineSessions[tabId] === session
            ) {
                val currentEvent = event.copy(
                    navigationGeneration = navigationGenerations.getOrDefault(tabId, 0),
                )
                scrollDispatchers.onScrollChanged(
                    event = currentEvent,
                    scrollBarEnabled = isScrollBarEnabled,
                )
            }
        }
    }

    private fun publishBrowserChromeScrollDispatchMode(
        mode: BrowserChromeScrollDispatchMode,
    ) {
        browserChromeScrollDispatchModeSelection.updateAndGet { current ->
            if (current.mode == mode) {
                current
            } else {
                BrowserChromeScrollDispatchModeSelection(
                    mode = mode,
                    revision = current.revision + 1L,
                )
            }
        }
    }

    private fun onGeckoNavigationRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: GeckoMainFrameNavigationRequest,
    ): GeckoNavigationRequestDecision {
        if (destroyed || browserEngineSessions[tabId] !== session) {
            return GeckoNavigationRequestDecision.Allow
        }
        val autoDeAmpRequestGeneration = autoDeAmp.nextRequest(tabId)
        if (request.hasUserGesture) pendingBrowserEngineLoadRequests.remove(tabId)
        val scheme = runCatching { Uri.parse(request.url).scheme }.getOrNull()?.lowercase(java.util.Locale.ROOT)
        val safeHttpUrl = BrowserUriPolicy.normalizeHttpUrl(request.url)
        if (isQuarantinedPopup(tabId)) return GeckoNavigationRequestDecision.Deny
        if (handlePendingPopupNavigation(tabId, session, request.url).isBlocked) {
            return GeckoNavigationRequestDecision.Deny
        }
        if (handlePendingPopunderOpenerNavigation(tabId, session, request.url)) {
            return GeckoNavigationRequestDecision.Deny
        }
        if (
            safeHttpUrl != null &&
            dangerousSites.intercept(tabId, safeHttpUrl, session.historyUrlAtOffset(0))
        ) {
            return GeckoNavigationRequestDecision.Deny
        }
        val publisherUrl = if (
            isAutoDeAmpEnabled && request.target == BrowserEngineNavigationTarget.Current
        ) {
            AutoDeAmpRules.publisherUrlFor(request.url)?.takeIf { url -> deAmpsTo(tabId, url) }
        } else {
            null
        }
        if (publisherUrl != null) {
            if (!request.hasUserGesture && autoDeAmp.isLooping(tabId, publisherUrl)) {
                return GeckoNavigationRequestDecision.Deny
            }
            autoDeAmp.remember(tabId, publisherUrl)
            mainHandler.post {
                if (
                    !destroyed &&
                    isAutoDeAmpEnabled &&
                    autoDeAmp.isLatestRequest(tabId, autoDeAmpRequestGeneration) &&
                    browserEngineSessions[tabId] === session
                ) {
                    session.execute(BrowserEngineCommands.load(publisherUrl))
                }
            }
            return GeckoNavigationRequestDecision.Deny
        }
        val nowElapsedRealtime = SystemClock.elapsedRealtime()
        val currentPageUrl = pageUrls[tabId]
            ?: tabs.firstOrNull { tab -> tab.id == tabId }?.url
        if (safeHttpUrl != null) {
            updateExternalNavigationGrant(
                tabId = tabId,
                url = safeHttpUrl,
                sourceUrl = currentPageUrl,
                isForMainFrame = true,
                hasGesture = request.hasUserGesture,
                isRedirect = request.isRedirect,
                nowElapsedRealtime = nowElapsedRealtime,
            )
        }
        val hasGrant = ExternalNavigationGrantRules.isActive(
            externalNavigationGrants[tabId],
            nowElapsedRealtime,
        )
        val handoffGrant = externalNavigationGrants[tabId]
        val sourceTab = tabs.firstOrNull { tab -> tab.id == tabId }
        val source = sourceTab?.let { tab ->
            ExternalAppHandoffSource.Tab(
                tabId = tab.id,
                profileId = tab.profileId,
                isPrivate = tab.isIncognito,
                session = session,
            )
        }
        if (
            ExternalNavigationPolicy.shouldAttemptExternalLaunch(
                scheme = scheme,
                isForMainFrame = true,
                hasGesture = request.hasUserGesture,
                isRedirect = request.isRedirect,
                hasUserNavigationGrant = hasGrant,
                currentPageUrl = currentPageUrl,
                targetUrl = safeHttpUrl,
            )
        ) {
            val requestUri = Uri.parse(request.url)
            val webTargetUrl = externalApps.webTargetUrl(requestUri)
            val appNavigationHandling = source?.let {
                prepareExternalAppNavigation(
                    requestUrl = request.url,
                    safeHttpUrl = safeHttpUrl,
                    webTargetUrl = webTargetUrl,
                    source = it,
                    grant = handoffGrant,
                    isRedirect = request.isRedirect,
                )
            } ?: ExternalAppNavigationHandling.Unavailable
            if (appNavigationHandling == ExternalAppNavigationHandling.Prompted) {
                if (safeHttpUrl == null) externalNavigationGrants.remove(tabId)
                rememberExternalAppNavigationRecovery(tabId, session, request.url)
                return GeckoNavigationRequestDecision.Deny
            }
            if (appNavigationHandling == ExternalAppNavigationHandling.Automatic) {
                if (safeHttpUrl == null) externalNavigationGrants.remove(tabId)
                rememberExternalAppNavigationRecovery(tabId, session, request.url)
                postAutomaticExternalAppLaunch(
                    requestUrl = request.url, safeHttpUrl = safeHttpUrl, webTargetUrl = webTargetUrl,
                    source = requireNotNull(source), grant = handoffGrant, isRedirect = request.isRedirect,
                )
                return GeckoNavigationRequestDecision.Deny
            }
            if (safeHttpUrl == null) {
                return GeckoNavigationRequestDecision.Deny
            }
        }
        if (request.target == BrowserEngineNavigationTarget.New) {
            if ((safeHttpUrl == null && request.url != BLANK_URL) || !request.hasUserGesture) {
                return GeckoNavigationRequestDecision.Deny
            }
            return GeckoNavigationRequestDecision.Allow
        }
        val capsule = activeCapsuleForTab(tabId) ?: return GeckoNavigationRequestDecision.Allow
        if (
            CapsuleNavigationRules.decide(capsule, request.url) !=
            CapsuleNavigationDecision.OpenInFullCandy
        ) {
            return GeckoNavigationRequestDecision.Allow
        }
        mainHandler.post {
            if (!destroyed && browserEngineSessions[tabId] === session) {
                openCapsuleTargetInFullCandy(tabId, request.url)
            }
        }
        return GeckoNavigationRequestDecision.Deny
    }

    private fun onGeckoNewSession(
        openerTabId: String,
        openerSession: AndroidBrowserEngineSessionPort,
        request: GeckoNewSessionRequest,
    ): Boolean {
        if (destroyed || browserEngineSessions[openerTabId] !== openerSession) return false
        if (request.url != BLANK_URL && BrowserUriPolicy.normalizeHttpUrl(request.url) == null) {
            return false
        }
        return createGeckoPopup(
            openerTabId = openerTabId,
            preparedSession = request.session,
            preopenedBlank = request.url == BLANK_URL,
        )
    }

    private fun createGeckoPopup(
        openerTabId: String,
        preparedSession: BrowserEnginePreparedSession,
        preopenedBlank: Boolean,
    ): Boolean {
        val opener = tabs.firstOrNull { it.id == openerTabId } ?: return false
        val openerUrl = pageUrls[openerTabId] ?: opener.url
        val sitePaused = privacyCoordinator.isSiteProtectionPaused(openerTabId, openerUrl)
        if (isAlwaysBlockPopupsEnabled(opener, openerUrl)) return false
        val popupTabId = createBackgroundTab(BLANK_URL, openerTabId, opener.isIncognito, transientPopup = true) ?: return false
        if (!browserEngineSessionFactory.prepareSession(popupTabId, preparedSession)) {
            closeTab(popupTabId)
            return false
        }
        if (privacyCoordinator.isFederatedLoginCompatibilityEnabled(opener, openerUrl)) {
            federatedLoginCompatibilityTabIds += popupTabId
        }
        val pending = PendingPopupNavigation(openerTabId, openerUrl, opener.profileId, opener.isIncognito, sitePaused, hadUserGesture = true)
        pendingPopupNavigations[popupTabId] = pending
        if (geckoBlocksPopups(openerTabId, openerUrl)) {
            PopunderNavigationRules.registerPending(pendingPopunderNavigations, openerTabId, popupTabId, openerUrl, SystemClock.elapsedRealtime(), sitePaused, { d, a -> mainHandler.postDelayed(a, d) }, ::scheduleResidentSessionTrim)
        }
        browserEngineSessionFor(popupTabId)
        mainHandler.postDelayed({
            if (pendingPopupNavigations[popupTabId] === pending) {
                pendingPopupNavigations.remove(popupTabId)
                if (popupTabId in transientPopupTabIds) discardTransientPopup(popupTabId)
                scheduleResidentSessionTrim()
            }
        }, PopupNavigationRules.pendingTimeoutMillis(preopenedBlank))
        return true
    }

    private fun onGeckoDownloadResponse(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        response: GeckoExternalDownloadResponse,
    ) = downloadsCoordinator.onGeckoDownloadResponse(tabId, session, response)

    private fun onGeckoFilePrompt(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineFilePromptRequest,
    ) = downloadsCoordinator.onGeckoFilePrompt(tabId, session, request)

    private fun onGeckoAndroidPermissionRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineAndroidPermissionRequest,
    ) = downloadsCoordinator.onGeckoAndroidPermissionRequest(tabId, session, request)

    private fun onGeckoContentPermissionRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineContentPermissionRequest,
    ) = downloadsCoordinator.onGeckoContentPermissionRequest(tabId, session, request)

    private fun onGeckoMediaPermissionRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineMediaPermissionRequest,
    ) = downloadsCoordinator.onGeckoMediaPermissionRequest(tabId, session, request)

    private fun onGeckoAuthPrompt(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineAuthPromptRequest,
    ) = downloadsCoordinator.onGeckoAuthPrompt(tabId, session, request)

    private fun onGeckoWebPrompt(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: BrowserEngineWebPromptRequest,
    ) = downloadsCoordinator.onGeckoWebPrompt(tabId, session, request)

    private fun isGeckoRendererCurrent(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        navigationGeneration: Int?,
        requireSelected: Boolean = false,
    ): Boolean =
        !destroyed &&
            isActivityStarted &&
            (!requireSelected || selectedTabId == tabId) &&
            browserEngineSessions[tabId] === session &&
            navigationGeneration != null &&
            navigationGenerations[tabId] == navigationGeneration &&
            tabs.any { tab -> tab.id == tabId }

    private fun onGeckoContentTarget(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        navigationGeneration: Int?,
        target: WebContentTarget,
    ) {
        if (
            destroyed ||
            !isActivityStarted ||
            !isActivityResumed ||
            selectedTabId != tabId ||
            browserEngineSessions[tabId] !== session ||
            navigationGenerations[tabId] != navigationGeneration
        ) {
            return
        }
        handleWebContentLongPress(target, tabId)
    }

    private fun onGeckoMediaState(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        state: GeckoMediaSessionState,
    ) = mediaCoordinator.onGeckoMediaState(tabId, session, state)

    private fun onGeckoInlineVideoOpenRequest(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        request: GeckoInlineVideoOpenRequest,
    ) = mediaCoordinator.onGeckoInlineVideoOpenRequest(tabId, session, request)

    private fun onGeckoInlineVideoGestureHaptic(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        haptic: GeckoInlineVideoGestureHaptic,
    ) = mediaCoordinator.onGeckoInlineVideoGestureHaptic(tabId, session, haptic)

    private fun stopInlineVideoGestureHaptic() = mediaCoordinator.stopInlineVideoGestureHaptic()

    private fun reconcileInlineVideoGestureHapticOwner() =
        mediaCoordinator.reconcileInlineVideoGestureHapticOwner()

    private fun onGeckoFullscreenState(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        fullscreen: Boolean,
    ) = mediaCoordinator.onGeckoFullscreenState(tabId, session, fullscreen)

    internal fun pauseCastMedia(candidate: CastMediaCandidate): Boolean =
        mediaCoordinator.pauseCastMedia(candidate)

    private fun minimizeGeckoMediaForTabDeparture(tabId: String) =
        mediaCoordinator.minimizeGeckoMediaForTabDeparture(tabId)

    private fun autoDeAmpLoadCommand(
        tabId: String,
        command: BrowserEngineCommand,
    ): BrowserEngineCommand {
        if (command.type != BrowserEngineCommandType.Load) return command
        val publisherUrl = autoDeAmpPublisherUrl(tabId, command.address) ?: return command
        return BrowserEngineCommands.load(publisherUrl)
    }

    private fun autoDeAmpPublisherUrl(tabId: String, url: String?): String? {
        if (!isAutoDeAmpEnabled) return null
        val publisherUrl = AutoDeAmpRules.publisherUrlFor(url)?.takeIf { deAmpsTo(tabId, it) } ?: return null
        autoDeAmp.remember(tabId, publisherUrl)
        return publisherUrl
    }

    private fun loadGeckoWithPrivacy(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
        url: String,
    ) {
        val targetUrl = autoDeAmpPublisherUrl(tabId, url) ?: url
        pageUrls[tabId] = targetUrl
        updateProtectionRequestContext(tabId, targetUrl)
        val policy = geckoPrivacyPolicyFor(tabId) ?: return
        val pending = pendingInitialBrowserEngineNavigations[tabId]
            ?.takeIf { candidate -> candidate.session === session }
        val waitingForPolicy = pending?.let {
            PendingInitialBrowserEngineNavigation(
                session = session,
                command = null,
            ).also { waiting ->
                setPendingInitialBrowserEngineNavigation(tabId, waiting)
            }
        }
        val requestId = ++nextBrowserEngineLoadRequestId
        pendingBrowserEngineLoadRequests[tabId] = requestId
        if (!usesGeckoEngine) session.execute(BrowserEngineCommands.stop())
        session.updatePrivacyPolicy(policy) {
            if (
                destroyed ||
                browserEngineSessions[tabId] !== session ||
                pendingBrowserEngineLoadRequests[tabId] != requestId
            ) {
                return@updatePrivacyPolicy
            }
            if (
                waitingForPolicy != null &&
                pendingInitialBrowserEngineNavigations[tabId] !== waitingForPolicy
            ) {
                pendingBrowserEngineLoadRequests.remove(tabId)
                return@updatePrivacyPolicy
            }
            pendingBrowserEngineLoadRequests.remove(tabId)
            if (waitingForPolicy == null) {
                session.execute(BrowserEngineCommands.load(targetUrl))
                return@updatePrivacyPolicy
            }
            val ready = PendingInitialBrowserEngineNavigation(
                session = session,
                command = BrowserEngineCommands.load(targetUrl),
            )
            setPendingInitialBrowserEngineNavigation(tabId, ready)
            geckoViewBindings.values
                .firstOrNull { binding -> binding.session === session }
                ?.let(::runPendingInitialNavigationWhenViewReady)
        }
    }

    private fun geckoPrivacyPolicyFor(
        tabId: String,
        topInsetPx: Int = geckoContentTopInsetPx(tabId),
    ): GeckoPrivacyPolicy? = privacyCoordinator.buildPrivacyPolicy(tabId, topInsetPx)

    private fun geckoPrivacyPolicyFor(
        tab: BrowserTab,
        pageUrl: String,
        context: ProtectionRequestContext,
        topInsetPx: Int = 0,
        navigationGeneration: Int = 0,
    ): GeckoPrivacyPolicy = privacyCoordinator.buildPrivacyPolicy(
        tab = tab,
        pageUrl = pageUrl,
        context = context,
        topInsetPx = topInsetPx,
        navigationGeneration = navigationGeneration,
    )

    private fun geckoBlocksPopups(tabId: String, url: String?) =
        privacyCoordinator.geckoBlocksPopups(tabId, url)

    private fun geckoContentTopInsetPx(tabId: String): Int {
        if (
            usesGeckoEngine ||
            developerSettings.forceSafeAreaFallback ||
            usesNativeSafeArea(tabId) ||
            tabId in automaticNativeTopSafeAreaTabIds ||
            webContentTopBarStates.containsKey(tabId) ||
            mediaCoordinator.isTabContentFullscreen(tabId)
        ) {
            return 0
        }
        return tabSafeAreaTopInsetPx()
    }

    private fun currentSafeAreaTopInsetPx(): Int = lastWindowInsets
        ?.getInsets(SAFE_AREA_INSET_TYPES)
        ?.top
        ?.coerceAtLeast(0)
        ?: 0

    /** The status bar part a tab page still has to clear; a framed card starts below it. */
    private fun tabSafeAreaTopInsetPx(): Int =
        (currentSafeAreaTopInsetPx() - contentFrame.topPx).coerceAtLeast(0)

    private fun externalLinkPreviewContentTopInsetPx(): Int =
        if (usesGeckoEngine || developerSettings.forceSafeAreaFallback) 0 else currentSafeAreaTopInsetPx()

    private fun usesNativeSafeArea(tabId: String): Boolean =
        isSafeAreaForced(tabId) || isActiveFirefoxExtensionOptionsPage(tabId)

    private fun isActiveFirefoxExtensionOptionsPage(tabId: String): Boolean =
        extensionCoordinator.isActiveFirefoxExtensionOptionsPage(tabId)

    private fun refreshGeckoContentTopInsetPolicies() {
        browserEngineSessions.forEach { (tabId, session) ->
            geckoPrivacyPolicyFor(tabId)?.let { policy ->
                session.updatePrivacyPolicy(policy)
            }
        }
        refreshExternalLinkPreviewSafeAreaPolicy(forceNativeChanged = false)
    }

    private fun refreshGeckoScrollMetricsPolicies(
        previousTabId: String,
        newSelectedTabId: String,
    ) {
        if (!usesGeckoEngine || isScrollBarEnabled) return
        listOf(previousTabId, newSelectedTabId).distinct().forEach { tabId ->
            val session = browserEngineSessions[tabId] ?: return@forEach
            geckoPrivacyPolicyFor(tabId)?.let(session::updatePrivacyPolicy)
        }
    }

    private fun refreshDeveloperSafeAreaConfiguration(forceNativeChanged: Boolean) {
        browserEngineSessions.forEach { (tabId, session) ->
            val dispatchUpdatedInsets = {
                if (forceNativeChanged) {
                    lastWindowInsets?.let { insets ->
                        geckoViewBindings.values
                            .filter { binding -> binding.tabId == tabId }
                            .forEach { binding ->
                                applyGeckoWindowInsets(binding.view, binding.tabId, insets)
                            }
                    }
                }
                Unit
            }
            geckoPrivacyPolicyFor(tabId)?.let { policy ->
                session.updatePrivacyPolicy(policy, onReady = dispatchUpdatedInsets)
            } ?: dispatchUpdatedInsets()
        }
        refreshExternalLinkPreviewSafeAreaPolicy(forceNativeChanged)
    }

    private fun refreshExternalLinkPreviewSafeAreaPolicy(forceNativeChanged: Boolean) {
        val runtime = externalLinkPreviewRuntime ?: return
        val state = externalLinkPreviewState ?: return
        val pageUrl = ExternalLinkPreviewRules.safeCurrentUrl(state.currentUrl) ?: return
        val context = privacyCoordinator.protectionContextOrNull(runtime.policyTab.id)
            ?: privacyCoordinator.protectionRequestContextFor(runtime.policyTab, pageUrl)
        val dispatchUpdatedInsets = {
            if (forceNativeChanged && externalLinkPreviewRuntime === runtime) {
                lastWindowInsets?.let { insets ->
                    applyGeckoWindowInsets(runtime.binding.view, tabId = null, insets)
                }
            }
            Unit
        }
        runtime.geckoBinding.session.updatePrivacyPolicy(
            policy = geckoPrivacyPolicyFor(
                tab = runtime.policyTab,
                pageUrl = pageUrl,
                context = context,
                topInsetPx = externalLinkPreviewContentTopInsetPx(),
                navigationGeneration = runtime.generation,
            ),
            onReady = dispatchUpdatedInsets,
        )
    }

    private fun onGeckoPrivacyEvent(tabId: String, event: GeckoPrivacyEvent) {
        privacyCoordinator.onGeckoPrivacyEvent(tabId, event) { pageSignalEvent ->
            pageSignalEvent.statusBarBackdropNavigationGeneration?.let { navigationGeneration ->
                if (navigationGenerations[tabId] != navigationGeneration) return@onGeckoPrivacyEvent
                pageSignals.onStatusBarBackdrop(tabId, pageSignalEvent.statusBarBackdropThemeColor)
                return@onGeckoPrivacyEvent
            }
            pageSignalEvent.siteThemeColorNavigationGeneration?.let { navigationGeneration ->
                if (navigationGenerations[tabId] != navigationGeneration) return@onGeckoPrivacyEvent
                pageSignals.onThemeColor(tabId, pageSignalEvent.siteThemeColor)
                return@onGeckoPrivacyEvent
            }
            pageSignalEvent.readerAvailableNavigationGeneration?.let { navigationGeneration ->
                if (navigationGenerations[tabId] != navigationGeneration) return@onGeckoPrivacyEvent
                pageSignals.onReaderAvailable(tabId, pageSignalEvent.readerAvailable)
                return@onGeckoPrivacyEvent
            }
            pageSignalEvent.safeAreaFallbackNavigationGeneration?.let { navigationGeneration ->
                if (pageSignalEvent.safeAreaFallbackIsTopHeader) {
                    enableNativeTopHeaderSafeArea(
                        tabId = tabId,
                        navigationGeneration = navigationGeneration,
                        reportedThemeColor = pageSignalEvent.safeAreaFallbackThemeColor,
                    )
                } else {
                    enableAutomaticNativeTopSafeArea(tabId, navigationGeneration)
                }
            }
        }
    }

    private fun enableAutomaticNativeTopSafeArea(
        tabId: String,
        navigationGeneration: Int,
    ) {
        if (
            navigationGenerations[tabId] != navigationGeneration ||
            !automaticNativeTopSafeAreaTabIds.add(tabId)
        ) {
            return
        }
        val dispatchUpdatedInsets = {
            lastWindowInsets?.let { insets ->
                geckoViewBindings.values
                    .filter { binding -> binding.tabId == tabId }
                    .forEach { binding ->
                        applyGeckoWindowInsets(binding.view, binding.tabId, insets)
                    }
            }
            Unit
        }
        val session = browserEngineSessions[tabId]
        val policy = geckoPrivacyPolicyFor(tabId)
        dispatchUpdatedInsets()
        if (session != null && policy != null) {
            session.updatePrivacyPolicy(policy)
        }
    }

    private fun enableNativeTopHeaderSafeArea(
        tabId: String,
        navigationGeneration: Int,
        reportedThemeColor: String?,
    ) {
        if (navigationGenerations[tabId] != navigationGeneration) return
        val nextState = WebContentTopBarState(
            statusBarAppearance = WebContentStatusBarAppearanceRules.fromReportedColor(
                reportedThemeColor,
            ),
        )
        if (webContentTopBarStates.put(tabId, nextState) == nextState) return
        lastWindowInsets?.let { insets ->
            geckoViewBindings.values
                .filter { binding -> binding.tabId == tabId }
                .forEach { binding ->
                    applyGeckoWindowInsets(binding.view, binding.tabId, insets)
                }
        }
        browserEngineSessions[tabId]?.let { session ->
            geckoPrivacyPolicyFor(tabId)?.let(session::updatePrivacyPolicy)
        }
    }

    private fun refreshGeckoSafeAreaForSameDocumentNavigation(tabId: String) {
        val session = browserEngineSessions[tabId] ?: return
        val nextNavigationGeneration = navigationGenerations.getOrDefault(tabId, 0) + 1
        val clearedTopHeaderSafeArea = webContentTopBarStates.remove(tabId) != null
        pageSignals.onSameDocumentNavigation(tabId)
        val restoreDocumentTopSafeArea =
            tabId in automaticNativeTopSafeAreaTabIds || clearedTopHeaderSafeArea
        navigationGenerations[tabId] = nextNavigationGeneration
        findInPage.onNavigation(session, nextNavigationGeneration, sameDocument = true)
        updateProtectionRequestContext(tabId, pageUrls[tabId])
        fun isCurrentNavigation(): Boolean = !destroyed &&
            browserEngineSessions[tabId] === session &&
            navigationGenerations[tabId] == nextNavigationGeneration
        val restoredDocumentTopInset = if (restoreDocumentTopSafeArea) {
            if (usesGeckoEngine) 0 else tabSafeAreaTopInsetPx()
        } else {
            geckoContentTopInsetPx(tabId)
        }
        geckoPrivacyPolicyFor(tabId, restoredDocumentTopInset)?.let { policy ->
            session.updatePrivacyPolicy(policy, onReady = {
                val automaticFallbackRemoved =
                    restoreDocumentTopSafeArea &&
                        isCurrentNavigation() &&
                        automaticNativeTopSafeAreaTabIds.remove(tabId)
                if (isCurrentNavigation() &&
                    (automaticFallbackRemoved || clearedTopHeaderSafeArea)) {
                    lastWindowInsets?.let { insets ->
                        geckoViewBindings.values
                            .filter { binding -> binding.tabId == tabId }
                            .forEach { binding ->
                                applyGeckoWindowInsets(binding.view, binding.tabId, insets)
                            }
                    }
                }
                if (automaticFallbackRemoved && isCurrentNavigation()) {
                    geckoPrivacyPolicyFor(tabId)?.let(session::updatePrivacyPolicy)
                }
            })
        }
    }

    private fun onGeckoEngineEvent(event: BrowserEngineEvent) {
        if (destroyed || browserEngineSessions[event.tabId] == null) return
        if (syncOutbox.ignoreSupersededRemoteNavigationEvent(event)) {
            engineViewRevision++
            return
        }
        val recoveredNavigation = externalAppNavigationRecoveries[event.tabId]
            ?.takeIf { recovery -> recovery.restored }
        if (
            recoveredNavigation != null &&
            event.address == recoveredNavigation.targetUrl &&
            (event.type == BrowserEngineEventType.NavigationFailed ||
                event.type == BrowserEngineEventType.StateChanged)
        ) return
        when (event.type) {
            BrowserEngineEventType.NavigationStarted -> {
                historyVisits.remove(event.tabId)
                invalidateExternalAppPromptForNavigation(event.tabId)
                addressBar.cancelAutoDockProbe(event.tabId)
                val navigatingSession = browserEngineSessions[event.tabId] ?: return
                val previousTab = tabs.firstOrNull { it.id == event.tabId }
                if (
                    previousTab != null &&
                    (!previousTab.isLoading || ExternalNavigationRollbackRules.isAtSource(
                        previousTab.url,
                        navigatingSession.historyUrlAtOffset(0),
                    ))
                ) {
                    navigationSourceTabs[event.tabId] = previousTab
                }
                externalAppNavigationRecoveries.remove(event.tabId)
                val previousUrl = previousTab?.url
                val resetsPrivacyXRay =
                    PrivacyRetention.resetsOnNavigation(pageUrls[event.tabId] ?: previousUrl, event.address)
                event.address?.let { address ->
                    if (previousUrl != null && FaviconRules.changedSite(previousUrl, address)) {
                        tabFavicons.invalidate(event.tabId)
                    }
                }
                mediaCoordinator.cancelPendingInlineMediaPlayerOpen(navigatingSession)
                navigatingSession.setInlineVideoPresentation(
                    identity = null,
                    expected = false,
                    onResult = {},
                )
                if (
                    mediaCoordinator.geckoMediaPresentation?.tabId == event.tabId &&
                    mediaCoordinator.geckoMediaPresentation?.inlineVideoIdentity != null
                ) {
                    mediaCoordinator.clearGeckoMediaPresentation()
                }
                val nextNavigationGeneration =
                    navigationGenerations.getOrDefault(event.tabId, 0) + 1
                val replaceActiveMediaOwner = BrowserMediaNavigationRules.mayReplaceActiveMediaOwner(
                    currentDocumentUrl = pageUrls[event.tabId]
                        ?: tabs.firstOrNull { tab -> tab.id == event.tabId }?.url,
                    navigationAddress = event.address,
                    mediaIsActive = mediaCoordinator.hasActiveMediaState(event.tabId),
                )
                fun isCurrentNavigation(): Boolean = !destroyed &&
                    browserEngineSessions[event.tabId] === navigatingSession &&
                    navigationGenerations[event.tabId] == nextNavigationGeneration
                val clearedTopHeaderSafeArea = webContentTopBarStates.remove(event.tabId) != null
                pageSignals.onNavigation(event.tabId, event.address)
                val restoreDocumentTopSafeArea =
                    event.tabId in automaticNativeTopSafeAreaTabIds ||
                        clearedTopHeaderSafeArea
                clearPermissionActivity(event.tabId)
                if (contentActions.sourceTabId == event.tabId) contentActions.dismiss()
                resetBrowserChromeScroll(event.tabId)
                navigationGenerations[event.tabId] = nextNavigationGeneration
                findInPage.onNavigation(navigatingSession, nextNavigationGeneration, sameDocument = false)
                invalidateMedia3OwnerFor(
                    event.tabId,
                    replaceForNavigation = replaceActiveMediaOwner,
                )
                reconcileInlineVideoGestureHapticOwner()
                event.address?.let { address -> pageUrls[event.tabId] = address }
                refreshDomainMuteForTab(event.tabId)
                updateProtectionRequestContext(event.tabId, event.address)
                if (resetsPrivacyXRay) resetPrivacyXRay(event.tabId)
                val restoredDocumentTopInset = if (restoreDocumentTopSafeArea) {
                    if (usesGeckoEngine) 0 else tabSafeAreaTopInsetPx()
                } else {
                    geckoContentTopInsetPx(event.tabId)
                }
                geckoPrivacyPolicyFor(
                    tabId = event.tabId,
                    topInsetPx = restoredDocumentTopInset,
                )?.let { policy ->
                    navigatingSession.updatePrivacyPolicy(
                        policy = policy,
                        reloadOnCookiePermissionChange = true,
                        onReady = {
                            val automaticFallbackRemoved =
                                restoreDocumentTopSafeArea &&
                                    isCurrentNavigation() &&
                                    automaticNativeTopSafeAreaTabIds.remove(event.tabId)
                            if (
                                isCurrentNavigation() &&
                                (automaticFallbackRemoved || clearedTopHeaderSafeArea)
                            ) {
                                lastWindowInsets?.let { insets ->
                                    geckoViewBindings.values
                                        .filter { binding -> binding.tabId == event.tabId }
                                        .forEach { binding ->
                                            applyGeckoWindowInsets(
                                                binding.view,
                                                binding.tabId,
                                                insets,
                                            )
                                        }
                                }
                            }
                            if (automaticFallbackRemoved) {
                                // The first policy still excluded the outgoing navigation's
                                // native fallback. Re-enable CSS protection only after its margin
                                // has been removed for this fresh document.
                                if (isCurrentNavigation()) {
                                    geckoPrivacyPolicyFor(event.tabId)?.let { restoredPolicy ->
                                        navigatingSession.updatePrivacyPolicy(restoredPolicy)
                                    }
                                }
                            }
                        },
                    )
                }
                updateTab(event.tabId) { tab ->
                    tab.copy(
                        url = event.address ?: tab.url,
                        title = "",
                        isLoading = true,
                        progress = 0,
                        error = null,
                        failureKind = null,
                        httpStatusCode = null,
                    )
                }
                syncOutbox.markLocalNavigationPending(event.tabId, event.address)
            }
            BrowserEngineEventType.NavigationCommitted -> {
                navigationSourceTabs.remove(event.tabId)
                externalAppNavigationRecoveries.remove(event.tabId)
                val previousUrl = tabs.firstOrNull { it.id == event.tabId }?.url
                event.address?.let { address ->
                    if (previousUrl != null && FaviconRules.changedSite(previousUrl, address)) {
                        tabFavicons.invalidate(event.tabId)
                    }
                }
                event.address?.let { address -> pageUrls[event.tabId] = address }
                refreshDomainMuteForTab(event.tabId)
                val currentTab = tabs.firstOrNull { tab -> tab.id == event.tabId }
                updateTab(event.tabId) { tab ->
                    tab.copy(
                        url = event.address ?: tab.url,
                        title = event.title ?: tab.title,
                        isLoading = false,
                        progress = 100,
                        canGoBack = event.canGoBack,
                        canGoForward = event.canGoForward,
                        error = null,
                        failureKind = null,
                        httpStatusCode = event.httpStatusCode.takeIf { it == 404 },
                    )
                }
                val committedUrl = event.address ?: currentTab?.url
                if (committedUrl != null) {
                    clearExternalNavigationGrantForCallback(event.tabId, committedUrl, committedUrl)
                    val committedTitle = event.title.orEmpty()
                        .ifBlank { currentTab?.title.orEmpty() }
                    if (recordHistory(event.tabId, committedUrl, committedTitle)) captureRecall(event.tabId)
                    refineGeckoCandyTrailTitle(
                        tabId = event.tabId,
                        url = committedUrl,
                        title = committedTitle,
                    )
                }
                syncOutbox.scheduleNavigation(
                    tabId = event.tabId,
                    remoteNavigationFinished = true,
                )
                persist()
                committedUrl?.let { url ->
                    addressBar.scheduleAutoDockProbe(event.tabId, url)
                    tabFavicons.scheduleFetch(event.tabId, url)
                }
            }
            BrowserEngineEventType.NavigationFailed -> {
                if (restoreExternalAppNavigationSource(event)) {
                    engineViewRevision++
                    return
                }
                navigationSourceTabs.remove(event.tabId)
                externalNavigationGrants.remove(event.tabId)
                syncOutbox.forgetNavigation(event.tabId)
                connectivityMonitor.refresh()
                updateTab(event.tabId) { tab ->
                    tab.copy(
                        isLoading = false,
                        progress = 100,
                        canGoBack = event.canGoBack,
                        canGoForward = event.canGoForward,
                        error = event.failureDescription,
                        failureKind = event.failureKind,
                        httpStatusCode = event.httpStatusCode,
                    )
                }
            }
            BrowserEngineEventType.StateChanged -> {
                if (
                    recoveredNavigation != null &&
                    ExternalNavigationRollbackRules.isAtSource(
                        recoveredNavigation.sourceTab.url,
                        event.address,
                    )
                ) externalAppNavigationRecoveries.remove(event.tabId)
                event.address?.let { address -> pageUrls[event.tabId] = address }
                refreshDomainMuteForTab(event.tabId)
                val currentTab = tabs.firstOrNull { tab -> tab.id == event.tabId }
                event.address?.let { address ->
                    if (currentTab != null && FaviconRules.changedSite(currentTab.url, address)) {
                        tabFavicons.invalidate(event.tabId)
                    }
                }
                val previousUrl = currentTab?.url?.let(BrowserUriPolicy::normalizeHttpUrl)
                val normalizedChangedUrl = event.address?.let(BrowserUriPolicy::normalizeHttpUrl)
                updateTab(event.tabId) { tab ->
                    tab.copy(
                        url = event.address ?: tab.url,
                        title = event.title ?: tab.title,
                        canGoBack = event.canGoBack,
                        canGoForward = event.canGoForward,
                        httpStatusCode = event.httpStatusCode
                            ?.takeIf { statusCode -> statusCode == 404 }
                            ?: tab.httpStatusCode,
                    )
                }
                val effectiveChangedUrl = event.address ?: currentTab?.url
                val changedTitle = event.title?.takeIf(String::isNotBlank)
                if (effectiveChangedUrl != null && changedTitle != null) {
                    refineGeckoCandyTrailTitle(event.tabId, effectiveChangedUrl, changedTitle)
                    retitleHistoryVisit(event.tabId, effectiveChangedUrl, changedTitle)
                }
                if (currentTab?.isLoading == true && event.isLoading == false) {
                    syncOutbox.clearRemoteNavigationTracking(event.tabId)
                }
                if (currentTab?.isLoading == false) {
                    if (event.isLoading != true &&
                        normalizedChangedUrl != null && normalizedChangedUrl != previousUrl) {
                        refreshGeckoSafeAreaForSameDocumentNavigation(event.tabId)
                        syncOutbox.markLocalNavigationPending(event.tabId, normalizedChangedUrl)
                        syncOutbox.scheduleNavigation(event.tabId)
                        addressBar.scheduleAutoDockProbe(event.tabId, normalizedChangedUrl)
                        if (BrowsingLibraryRules.recordsSameDocumentVisit(previousUrl, normalizedChangedUrl)) {
                            recordHistory(event.tabId, normalizedChangedUrl, event.title ?: currentTab.title)
                        }
                    }
                    persist()
                }
            }
            BrowserEngineEventType.Crashed -> {
                crashedTabs.markCrashed(event.tabId)
                externalNavigationGrants.remove(event.tabId)
                removePendingInitialBrowserEngineNavigation(event.tabId)
                browserEngineSessions[event.tabId]?.let(mediaCoordinator::cancelPendingInlineMediaPlayerOpen)
                cancelPendingGeckoPreviewCapture(event.tabId)
                syncOutbox.forgetNavigation(event.tabId)
                mediaCoordinator.clearTabMediaState(event.tabId)
                val crashedBindings = geckoViewBindings.entries
                    .filter { (_, binding) -> binding.tabId == event.tabId }
                crashedBindings.forEach { (host, _) -> geckoViewBindings.remove(host) }
                crashedBindings.forEach { (_, binding) ->
                    releaseGeckoView(binding.session, binding.view)
                    (binding.view.parent as? ViewGroup)?.removeView(binding.view)
                }
                removeBrowserEngineSession(event.tabId)
                mediaCoordinator.reconcileInlineVideoGestureHapticOwner()
                updateTab(event.tabId) { tab ->
                    tab.copy(isLoading = false, canGoBack = event.canGoBack, canGoForward = event.canGoForward, error = event.failureDescription, failureKind = event.failureKind, httpStatusCode = null)
                }
            }
            BrowserEngineEventType.Closed -> {
                navigationSourceTabs.remove(event.tabId)
                externalNavigationGrants.remove(event.tabId)
                externalAppNavigationRecoveries.remove(event.tabId)
                removePendingInitialBrowserEngineNavigation(event.tabId)
                browserEngineSessions[event.tabId]?.let(mediaCoordinator::cancelPendingInlineMediaPlayerOpen)
                syncOutbox.forgetNavigation(event.tabId)
                mediaCoordinator.clearTabMediaState(event.tabId)
                removeBrowserEngineSession(event.tabId)
                mediaCoordinator.reconcileInlineVideoGestureHapticOwner()
            }
        }
        if (
            event.type == BrowserEngineEventType.NavigationCommitted ||
            event.type == BrowserEngineEventType.NavigationFailed
        ) {
            completeExternalNavigationRollback(event.tabId)
        }
        pageTranslation.onEngineEvent(event.tabId, event.type, event.address, event.httpStatusCode)
        engineViewRevision++
    }

    private fun isPageImeVisible(): Boolean = AddressBarAutoDockRules.shouldProbeForImeState(
        isImeVisible = lastWindowInsets?.isVisible(WindowInsetsCompat.Type.ime()) == true,
        browserChromeOwnsIme = browserChromeOwnsIme,
    )

    private fun onGeckoTrailHistoryEvent(
        session: AndroidBrowserEngineSessionPort,
        event: GeckoCandyTrailHistoryEvent,
    ) {
        if (browserEngineSessions[event.tabId] !== session) return
        persistBrowserEngineSessionState(event.tabId, session)
        reconcileCandyTrailHistory(
            tabId = event.tabId,
            snapshot = event.snapshot,
            title = event.title,
        )
    }

    private fun reconcileCandyTrailHistory(
        tabId: String,
        snapshot: CandyTrailHistorySnapshot,
        title: String,
    ) {
        if (isSessionEphemeralTab(tabId)) return
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (snapshot.currentIndex !in snapshot.urls.indices) return
        val currentUrl = snapshot.urls[snapshot.currentIndex]
        if (tabId in suppressedCandyTrailTabIds) {
            if (currentUrl == pageUrls[tabId]) return
            suppressedCandyTrailTabIds.remove(tabId)
        }
        val pendingTargetNodeId = pendingCandyTrailTargets[tabId]?.takeIf { targetNodeId ->
            candyTrails[tabId]?.nodes?.any { node ->
                node.id == targetNodeId && node.url == currentUrl
            } == true
        }
        if (pendingTargetNodeId != null) {
            pendingCandyTrailTargets.remove(tabId)
        }
        val result = CandyTrailHistoryReconciler.reconcile(
            trail = candyTrails[tabId],
            tabId = tabId,
            previous = candyTrailHistoryBindings[tabId] ?: CandyTrailHistoryBinding(),
            snapshot = snapshot,
            title = title.ifBlank { tab.title },
            visitedAt = System.currentTimeMillis(),
            pendingTargetNodeId = pendingTargetNodeId,
        )
        candyTrailHistoryBindings[tabId] = result.binding
        setCandyTrail(tab, result.trail)
    }

    private fun refineGeckoCandyTrailTitle(tabId: String, url: String, title: String) {
        if (title.isBlank() || isSessionEphemeralTab(tabId)) return
        val tab = tabs.firstOrNull { candidate -> candidate.id == tabId } ?: return
        if (isSyncedProfile(tab.profileId)) return
        val trail = candyTrails[tabId] ?: return
        val refined = CandyTrailHistoryReconciler.refineCurrentTitle(
            trail = trail,
            url = url,
            title = title,
            visitedAt = System.currentTimeMillis(),
        )
        if (refined == trail) return
        setCandyTrail(
            tab,
            refined,
        )
    }

    private fun closeBrowserEngineSession(tabId: String) {
        crashedTabs.clear(tabId)
        removePendingInitialBrowserEngineNavigation(tabId)
        autoDeAmp.forget(tabId)
        dangerousSites.forgetTab(tabId)
        pendingBrowserEngineLoadRequests.remove(tabId)
        invalidateMedia3OwnerFor(tabId)
        addressBar.cancelAutoDockProbe(tabId)
        cancelPendingGeckoPreviewCapture(tabId)
        pageTranslation.forgetAttempt(tabId)
        mediaCoordinator.clearTabMediaState(tabId)
        val closingBindings = geckoViewBindings.entries
            .filter { (_, binding) -> binding.tabId == tabId }
        closingBindings.forEach { (host, _) -> geckoViewBindings.remove(host) }
        closingBindings.forEach { (_, binding) ->
            releaseGeckoView(binding.session, binding.view)
            (binding.view.parent as? ViewGroup)?.removeView(binding.view)
        }
        removeBrowserEngineSession(tabId)?.let { session ->
            persistBrowserEngineSessionState(tabId, session)
            session.execute(BrowserEngineCommands.close())
        }
        downloadsCoordinator.releaseStagedUploadsForTab(tabId)
    }

    /** Lets go of [tabId]'s engine session and what follows it; closing it is the caller's. */
    private fun removeBrowserEngineSession(tabId: String): AndroidBrowserEngineSessionPort? =
        browserEngineSessions.remove(tabId)?.also(mediaCoordinator::removeSessionIdentity)
            .also { onDeviceTranslation.detach(tabId) }

    private fun persistBrowserEngineSessionState(
        tabId: String,
        session: AndroidBrowserEngineSessionPort,
    ) = splitSessionCoordinator.persistEngineSessionState(tabId, session)

    private fun onBrowserEngineScroll(
        tabId: String,
        rendererIsCurrent: Boolean,
        event: BrowserEngineScrollEvent,
    ) {
        if (
            !BrowserChromeScrollRules.accepts(
                eventTabId = tabId,
                selectedTabId = selectedTabId,
                tabExists = activeTabs.any { tab -> tab.id == tabId },
                rendererIsCurrent = rendererIsCurrent,
                destroyed = destroyed,
            )
        ) return
        val density = activity.resources.displayMetrics.density
        val update = BrowserChromeScrollRules.update(
            state = browserChromeScrollStates[tabId] ?: BrowserChromeScrollState(),
            event = event,
            collapseThresholdPx = BOTTOM_BAR_COLLAPSE_THRESHOLD_DP * density,
            expandThresholdPx = BOTTOM_BAR_EXPAND_THRESHOLD_DP * density,
        )
        browserChromeScrollStates[tabId] = update.state
        update.compact?.let { compact -> addressBar.setCollapsed(tabId, compact) }
    }

    private fun onBrowserEngineScrollBarRefresh(
        tabId: String,
        rendererIsCurrent: Boolean,
    ) {
        if (!isScrollBarEnabled) return
        if (
            !BrowserChromeScrollRules.accepts(
                eventTabId = tabId,
                selectedTabId = selectedTabId,
                tabExists = activeTabs.any { tab -> tab.id == tabId },
                rendererIsCurrent = rendererIsCurrent,
                destroyed = destroyed,
            )
        ) return
        scrollBarRefreshNonce++
    }

    private fun resetBrowserChromeScroll(tabId: String) {
        browserChromeScrollStates.remove(tabId)
        addressBar.resetCollapsed(tabId)
        if (tabId == selectedTabId) scrollBarRefreshNonce++
    }

    private fun scheduleResidentSessionTrim() = splitSessionCoordinator.scheduleResidentSessionTrim()

    private fun adaptiveDefaultResidentTabLimit(): Int {
        val activityManager = activity.getSystemService(ActivityManager::class.java)
            ?: return BrowserSessionResidencyRules.DEFAULT_LIMIT
        return BrowserSessionResidencyRules.adaptiveLimit(
            memoryClassMb = activityManager.memoryClass,
            isLowRamDevice = activityManager.isLowRamDevice,
        )
    }

    private fun trimVisualCachesOnMemoryPressure() {
        val kept = setOfNotNull(selectedTabId.takeIf(String::isNotBlank), splitView.companionTabId)
        previewCache.trimOnMemoryPressure(kept)
        releaseActiveProfileTabSwitcherWallpaper()
    }

    private fun trimResidentSessions(limit: Int = residentTabLimit) =
        splitSessionCoordinator.trimResidentSessions(limit)

    private fun protectedResidentTabIds(): Set<String> =
        splitSessionCoordinator.protectedResidentTabIds()

    private fun extraProtectedResidentTabIds(): Set<String> = buildSet {
        addAll(mediaCoordinator.activeProtectedTabIds())
        downloadsCoordinator.pendingPermissionTabId?.let(::add)
        downloadsCoordinator.pendingHttpAuthTabId?.let(::add)
        downloadsCoordinator.pendingFileChooserTabId?.let(::add)
        addAll(pendingGeckoPreviewCaptures.keys)
        addAll(transientPopupTabIds)
        addAll(activeFederatedLoginFlowTabIds())
        blockedPopupOffer?.popupTabId?.let(::add)
        pendingPopupNavigations.forEach { (popupTabId, pending) -> add(popupTabId); add(pending.openerTabId) }
        pendingPopunderNavigations.values.forEach { pending -> add(pending.openerTabId); add(pending.popupTabId) }
        browserEngineSessions.keys.filterTo(this) { id -> hasPermissionActivity(id) }
    }

    private fun evictResidentSession(tabId: String) =
        splitSessionCoordinator.evictResidentSession(tabId)

    private fun activeCapsuleForTab(tabId: String): SiteCapsule? = activeSiteCapsule
        ?.takeIf { activeCapsuleTabId == tabId && selectedTabId == tabId }

    private fun openCapsuleTargetInFullCandy(tabId: String, targetUrl: String) {
        val capsule = activeCapsuleForTab(tabId) ?: return
        val tab = tabs.firstOrNull { candidate -> candidate.id == tabId } ?: return
        val transition = CapsuleFullCandyTransitionRules.resolve(
            capsule = capsule,
            activeCapsuleTabId = activeCapsuleTabId,
            selectedTabId = selectedTabId,
            selectedProfileId = tab.profileId,
            selectedTabIsPrivate = tab.isIncognito,
            targetUrl = targetUrl,
        ) as? CapsuleFullCandyTransition.OpenTargetInNewTab ?: return
        leaveSiteCapsule()
        val previousTabId = selectedTabId
        if (createTab(transition.targetUrl, isIncognito = false) == previousTabId) {
            submitAddress(transition.targetUrl)
        }
    }

    fun playActiveMedia() = mediaCoordinator.playActiveMedia()

    fun pauseActiveMedia() = mediaCoordinator.pauseActiveMedia()

    fun stopActiveMedia() = mediaCoordinator.stopActiveMedia()

    fun seekActiveMedia(positionMillis: Long) = mediaCoordinator.seekActiveMedia(positionMillis)

    private fun invalidateMedia3OwnerFor(
        tabId: String,
        replaceForNavigation: Boolean = false,
    ) = mediaCoordinator.invalidateMedia3OwnerFor(tabId, replaceForNavigation)

    private fun clearPermissionActivity(tabId: String) =
        downloadsCoordinator.clearPermissionActivity(tabId)

    private fun hasRuntimePermission(permission: String): Boolean =
        permission == Manifest.permission.POST_NOTIFICATIONS &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED

    private fun isSafeFileChooserResult(uri: Uri, acceptTypes: Array<String>, allowedCaptureUri: Uri? = null): Boolean {
        if (uri != allowedCaptureUri) {
            val authority = uri.authority?.lowercase(java.util.Locale.ROOT) ?: return false
            val ownPackage = activity.packageName.lowercase(java.util.Locale.ROOT)
            if (authority == ownPackage || authority.startsWith("$ownPackage.")) return false
        }
        val resolver = activity.contentResolver
        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
        if (!FileChooserRules.acceptsMimeType(mimeType, acceptTypes)) return false
        return runCatching {
            resolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    private fun publishFullscreenVideoState() = mediaCoordinator.publishFullscreenVideoState()

    private fun isQuarantinedPopup(tabId: String): Boolean =
        blockedPopupOffer?.popupTabId == tabId

    private fun discardTransientPopup(tabId: String) {
        val index = tabs.indexOfFirst { tab -> tab.id == tabId }
        if (index < 0) {
            transientPopupTabIds.remove(tabId)
            federatedLoginPopupTabIds.remove(tabId)
            federatedLoginCompatibilityTabIds.remove(tabId)
            return
        }
        removeTabResources(tabId)
        tabs.removeAt(index)
    }

    private fun handlePendingPopupNavigation(
        tabId: String,
        view: AndroidBrowserEngineSessionPort,
        targetUrl: String,
    ): PopupNavigationDecision {
        val pending = pendingPopupNavigations[tabId]
            ?: return PopupNavigationDecision.Allow
        if (
            privacyCoordinator.isFederatedLoginCompatibilityEnabled(pending.openerTabId, pending.openerUrl) &&
            FederatedLoginRules.isProviderNavigation(targetUrl)
        ) {
            federatedLoginPopupTabIds += tabId
        }
        val decision = PopupNavigationRules.decide(
            pending = pending,
            targetUrl = targetUrl,
            blockerEnabled = geckoBlocksPopups(pending.openerTabId, pending.openerUrl),
            filterDecision = { target, opener -> geckoPopupFilter.decidePopup(target, opener, strictBlocking = tabs.firstOrNull { it.id == pending.openerTabId }?.let { sitePolicyFor(it, pending.openerUrl, paused = false).ignoreCompatibilityAllowLists } == true) },
        )
        if (decision == PopupNavigationDecision.KeepPending) return decision
        if (decision != PopupNavigationDecision.AllowSameSite) {
            pendingPopupNavigations.remove(tabId)
            scheduleResidentSessionTrim()
        }
        if (decision == PopupNavigationDecision.AllowSameSite) {
            recordPopunderChildNavigation(pending, tabId, targetUrl)
            promoteTransientPopup(pending, tabId)
        } else if (decision == PopupNavigationDecision.Allow ||
            decision == PopupNavigationDecision.AllowListed
        ) {
            if (decision == PopupNavigationDecision.AllowListed) {
                pendingPopunderNavigations[pending.openerTabId]
                    ?.takeIf { candidate -> candidate.popupTabId == tabId }
                    ?.let { candidate ->
                        pendingPopunderNavigations.remove(candidate.openerTabId)
                        scheduleResidentSessionTrim()
                    }
            } else {
                recordPopunderChildNavigation(pending, tabId, targetUrl)
            }
            promoteTransientPopup(pending, tabId)
        } else if (decision == PopupNavigationDecision.BlockListed) {
            view.execute(BrowserEngineCommands.stop())
            mainHandler.post {
                if (!destroyed && browserEngineSessions[tabId] === view) closeTab(tabId)
            }
        } else if (decision == PopupNavigationDecision.BlockCrossSite) {
            view.execute(BrowserEngineCommands.stop())
            transientPopupTabIds += tabId
            offerBlockedPopup(tabId, targetUrl)
            if (selectedTabId == tabId && tabs.any { tab -> tab.id == pending.openerTabId }) {
                selectTab(pending.openerTabId)
            }
            persist()
        }
        return decision
    }

    private fun promoteTransientPopup(pending: PendingPopupNavigation, tabId: String) {
        if (!transientPopupTabIds.remove(tabId)) return
        scheduleResidentSessionTrim()
        captureVisiblePreview(
            tabId = pending.openerTabId,
            onComplete = {
                if (!destroyed &&
                    tabId !in transientPopupTabIds &&
                    !isQuarantinedPopup(tabId) &&
                    tabs.any { tab -> tab.id == tabId }
                ) {
                    leaveSiteCapsule()
                    selectTab(tabId)
                }
            },
            acceptAfterDeparture = true,
        )
        persist()
    }

    private fun offerBlockedPopup(tabId: String, targetUrl: String) {
        blockedPopupOffer?.let { previous ->
            blockedPopupOffer = null
            if (previous.popupTabId != tabId) closeTab(previous.popupTabId)
        }
        blockedPopupSequence++
        blockedPopupOffer = BlockedPopupOffer(
            token = blockedPopupSequence,
            popupTabId = tabId,
            targetUrl = targetUrl,
        )
    }

    private fun recordPopunderChildNavigation(
        popup: PendingPopupNavigation,
        popupTabId: String,
        targetUrl: String,
    ) {
        val candidate = pendingPopunderNavigations[popup.openerTabId]
            ?.takeIf { it.popupTabId == popupTabId }
            ?: return
        evaluatePopunder(
            PopunderNavigationRules.withChildUrl(candidate, targetUrl),
            openerView = browserEngineSessions[popup.openerTabId],
        )
    }

    private fun handlePendingPopunderOpenerNavigation(
        openerTabId: String,
        openerView: AndroidBrowserEngineSessionPort,
        targetUrl: String,
    ): Boolean {
        val candidate = pendingPopunderNavigations[openerTabId] ?: return false
        return evaluatePopunder(
            PopunderNavigationRules.withOpenerTarget(candidate, targetUrl),
            openerView = openerView,
        )
    }

    private fun evaluatePopunder(
        candidate: PendingPopunderNavigation,
        openerView: AndroidBrowserEngineSessionPort?,
    ): Boolean {
        val decision = PopunderNavigationRules.decide(
            pending = candidate,
            nowMillis = SystemClock.elapsedRealtime(),
            blockerEnabled = geckoBlocksPopups(candidate.openerTabId, candidate.originalOpenerUrl),
            filterDecision = { target, child -> geckoPopupFilter.decidePopunder(target, child, strictBlocking = tabs.firstOrNull { it.id == candidate.openerTabId }?.let { sitePolicyFor(it, candidate.originalOpenerUrl, paused = false).ignoreCompatibilityAllowLists } == true) },
        )
        if (decision == PopunderNavigationDecision.KeepPending) {
            pendingPopunderNavigations[candidate.openerTabId] = candidate
            return false
        }
        if (pendingPopunderNavigations[candidate.openerTabId]?.popupTabId == candidate.popupTabId) {
            pendingPopunderNavigations.remove(candidate.openerTabId)
            scheduleResidentSessionTrim()
        }
        if (decision != PopunderNavigationDecision.Block) return false
        openerView?.execute(BrowserEngineCommands.stop())
        mainHandler.post {
            if (destroyed || tabs.none { tab -> tab.id == candidate.popupTabId }) return@post
            transientPopupTabIds.remove(candidate.popupTabId)
            val child = tabs.first { tab -> tab.id == candidate.popupTabId }
            if (child.profileId != activeProfileId && profilesEnabled &&
                !selectProfile(child.profileId)
            ) {
                return@post
            }
            selectTab(candidate.popupTabId)
            val opener = tabs.firstOrNull { tab -> tab.id == candidate.openerTabId }
            if (opener?.isPinned == true) {
                openerView?.let { view ->
                    updateTab(opener.id) { tab ->
                        tab.startingLoad(url = candidate.originalOpenerUrl)
                    }
                    loadGeckoWithPrivacy(opener.id, view, candidate.originalOpenerUrl)
                }
            } else {
                closeTab(candidate.openerTabId)
            }
        }
        return true
    }

    private fun showDownloadResult(result: DownloadActionResult) {
        contentActions.reportDownload(result)
        Toast.makeText(
            activity,
            when (result) {
                is DownloadActionResult.Enqueued ->
                    activity.getString(R.string.toast_download_started, result.fileName)
                is DownloadActionResult.HandedOff ->
                    activity.getString(R.string.toast_download_handed_off, result.appName)
                is DownloadActionResult.Failed -> activity.getString(R.string.error_download_start_failed)
            },
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun updateCandyTrailPage(tabId: String, url: String, title: String) {
        if (isSessionEphemeralTab(tabId)) return
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        if (isSyncedProfile(tab.profileId)) return
        if (tabId in suppressedCandyTrailTabIds || pageUrls[tabId] != url) return
        val nowMillis = System.currentTimeMillis()
        val trail = candyTrails[tabId]
        if (trail == null) {
            setCandyTrail(
                tab,
                CandyTrailRules.recordNavigation(
                    current = null,
                    tabId = tabId,
                    url = url,
                    title = title,
                    visitedAt = nowMillis,
                ),
            )
            return
        }
        setCandyTrail(
            tab,
            CandyTrailRules.updateCurrentPage(
                trail = trail,
                url = url,
                title = title,
                visitedAt = nowMillis,
            ),
        )
    }

    private fun setCandyTrail(tab: BrowserTab, trail: CandyTrail) {
        if (isSyncedProfile(tab.profileId)) return
        if (isSessionEphemeralTab(tab.id)) return
        if (candyTrails[tab.id] == trail) return
        candyTrailGenerations[tab.id] = candyTrailGenerations.getOrDefault(tab.id, 0) + 1
        candyTrails[tab.id] = trail
        if (tab.id !in pendingCandyTrailRestoreIds) candyTrailRepository.save(tab, trail)
    }

    /** Remembers the loaded page in Recall (PRO28-03), unless it is private or Recall is off or clearing. */
    private fun captureRecall(tabId: String): Unit = RecallPageCapture.capture(
        repository = recallRepository,
        extract = browserEngineSessions[tabId]?.let { session -> session::extractPageForReader } ?: return,
        current = {
            val allowed = !destroyed && isActivityStarted && recall.isActive && !isSessionEphemeralTab(tabId)
            val tab = tabs.firstOrNull { it.id == tabId }?.takeUnless { it.profileId in pendingRecallProfileDeletions }
            RecallPageCapture.identity(tab, pageUrls[tabId], navigationGenerations[tabId], allowed)
        },
    )

    private fun recordHistory(tabId: String, url: String, title: String): Boolean {
        if (isSessionEphemeralTab(tabId)) return false
        val tab = tabs.firstOrNull { it.id == tabId }?.takeUnless(BrowserTab::isIncognito)
            ?: return false
        if (isSyncedProfile(tab.profileId)) return false
        val entry = HistoryEntry(
            url = url,
            title = title,
            lastVisitedAt = System.currentTimeMillis(),
            profileId = tab.profileId,
            visitId = UUID.randomUUID().toString(),
        )
        val result = historyRepository.record(entry)
        if (result.recorded) historyVisits[tabId] = entry
        showHistory(result.history)
        return result.recorded
    }

    /** A page title that arrives after the visit was saved renames that visit (audit H03). */
    private fun retitleHistoryVisit(tabId: String, url: String, title: String) {
        val visit = historyVisits[tabId] ?: return
        val lateTitle = BrowsingLibraryRules.lateHistoryTitle(visit, url, title) ?: return
        historyVisits[tabId] = visit.copy(title = lateTitle)
        showHistory(historyRepository.updateTitle(visit.visitId, lateTitle).history)
    }

    internal fun reloadHistory() = showHistory(historyRepository.snapshot())

    private fun showHistory(updated: List<HistoryEntry>) {
        startupCoordinator.markHistoryMutated()
        if (updated == history) return
        history.clear()
        history += updated
    }

    internal fun reloadFavorites() {
        if (destroyed) return
        profileFavorites.reload()
    }

    private fun updateTab(tabId: String, transform: (BrowserTab) -> BrowserTab) {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index >= 0) tabs[index] = transform(tabs[index])
    }

    private fun captureVisiblePreview(
        tabId: String,
        onComplete: () -> Unit = {},
        acceptAfterDeparture: Boolean = false,
    ) {
        if (isSessionEphemeralTab(tabId)) {
            onComplete()
            return
        }
        captureVisibleGeckoPreview(
            tabId = tabId,
            onComplete = onComplete,
            acceptAfterDeparture = acceptAfterDeparture,
        )
    }

    private fun captureVisibleGeckoPreview(
        tabId: String,
        onComplete: () -> Unit,
        acceptAfterDeparture: Boolean,
    ) {
        pendingGeckoPreviewCaptures[tabId]?.let { pending ->
            if (!pending.uiCompleted) {
                pending.completionCallbacks += onComplete
                if (acceptAfterDeparture) pending.acceptAfterDeparture = true
            } else {
                onComplete()
            }
            return
        }
        val tab = tabs.firstOrNull { it.id == tabId }
        val binding = geckoViewBindings.values.firstOrNull { current ->
            current.tabId == tabId && current.view.parent != null
        }
        val view = binding?.view
        if (
            tab == null ||
            !TabPreviewCaptureRules.mayCapture(tab.isIncognito, isBlank = tab.url == BLANK_URL) ||
            tabId != selectedTabId ||
            !isActivityResumed ||
            binding == null ||
            view == null ||
            !view.isAttachedToWindow ||
            !view.isShown ||
            view.width <= 0 ||
            view.height <= 0
        ) {
            onComplete()
            return
        }
        val sourceRect = previewSourceRect(view) ?: run {
            onComplete()
            return
        }
        val decorView = activity.window.decorView
        val targetWidthPx = TabPreviewCaptureRules.targetWidthPx(
            sourceWidthPx = sourceRect.width(),
            viewportWidthPx = decorView.width,
            viewportHeightPx = decorView.height,
            density = activity.resources.displayMetrics.density,
        )
        if (targetWidthPx <= 0) {
            onComplete()
            return
        }
        val request = PendingGeckoPreviewCapture(
            tabId = tabId,
            session = binding.session,
            view = view,
            pageUrl = tab.url,
            navigationGeneration = navigationGenerations.getOrDefault(tabId, 0),
            previewEpoch = previewCache.epoch,
            sourceRect = sourceRect,
            onComplete = onComplete,
            acceptAfterDeparture = acceptAfterDeparture,
        )
        pendingGeckoPreviewCaptures[tabId] = request
        previewCaptureRequestCountForTesting++
        request.timeout = Runnable {
            if (pendingGeckoPreviewCaptures[tabId] !== request) return@Runnable
            pendingGeckoPreviewCaptures.remove(tabId)
            request.expired = true
            request.capture?.cancel()
            completeGeckoPreviewOpening(request)
        }.also { timeout ->
            mainHandler.postDelayed(timeout, GECKO_PREVIEW_CAPTURE_TIMEOUT_MS)
        }
        request.capture = binding.session.capturePreview(
            targetWidthPx = targetWidthPx,
            visibleViewHeightPx = sourceRect.height(),
            maximumTargetHeightPx = TabPreviewCaptureRules.maximumTargetHeightPx(targetWidthPx),
            onComplete = captureComplete@{ bitmap ->
                if (pendingGeckoPreviewCaptures[tabId] !== request) {
                    bitmap?.takeUnless(Bitmap::isRecycled)?.recycle()
                    return@captureComplete
                }
                pendingGeckoPreviewCaptures.remove(tabId)
                request.timeout?.let(mainHandler::removeCallbacks)
                if (
                    bitmap == null ||
                    request.expired ||
                    !isCurrentGeckoPreviewCapture(request)
                ) {
                    bitmap?.takeUnless(Bitmap::isRecycled)?.recycle()
                    completeGeckoPreviewOpening(request)
                    return@captureComplete
                }
                val captureEpoch = request.previewEpoch
                val captureTabId = request.tabId
                val capturePageUrl = request.pageUrl
                val captureNavigationGeneration = request.navigationGeneration
                val captureSession = request.session
                previewCache.evaluateAndStoreCapture(
                    tabId = captureTabId,
                    bitmap = bitmap,
                    isStillValid = {
                        !destroyed &&
                            previewCache.epoch == captureEpoch &&
                            !isSessionEphemeralTab(captureTabId) &&
                            browserEngineSessions[captureTabId] === captureSession &&
                            navigationGenerations.getOrDefault(captureTabId, 0) == captureNavigationGeneration &&
                            tabs.any { tab -> tab.id == captureTabId && tab.url == capturePageUrl && !tab.isIncognito }
                    },
                    onFinished = { completeGeckoPreviewOpening(request) },
                )
            },
        )
        if (request.capture == null && pendingGeckoPreviewCaptures[tabId] === request) {
            pendingGeckoPreviewCaptures.remove(tabId)
            request.timeout?.let(mainHandler::removeCallbacks)
            completeGeckoPreviewOpening(request)
        }
    }

    private fun completeGeckoPreviewOpening(request: PendingGeckoPreviewCapture) {
        if (request.uiCompleted) return
        request.uiCompleted = true
        val callbacks = request.completionCallbacks.toList()
        request.completionCallbacks.clear()
        callbacks.forEach { callback -> callback() }
        scheduleResidentSessionTrim()
    }

    private fun cancelPendingGeckoPreviewCapture(tabId: String) {
        val request = pendingGeckoPreviewCaptures.remove(tabId) ?: return
        request.expired = true
        request.timeout?.let(mainHandler::removeCallbacks)
        request.capture?.cancel()
        completeGeckoPreviewOpening(request)
    }

    private fun isCurrentGeckoPreviewCapture(request: PendingGeckoPreviewCapture): Boolean =
        !destroyed &&
            !isSessionEphemeralTab(request.tabId) &&
            previewCache.epoch == request.previewEpoch &&
            browserEngineSessions[request.tabId] === request.session &&
            navigationGenerations.getOrDefault(request.tabId, 0) == request.navigationGeneration &&
            tabs.firstOrNull { tab -> tab.id == request.tabId }?.url == request.pageUrl &&
            (
                request.acceptAfterDeparture ||
                    (
                        isActivityResumed &&
                            selectedTabId == request.tabId &&
                            request.view.isAttachedToWindow &&
                            request.sourceRect == previewSourceRect(request.view)
                        )
                )

    private fun previewSourceRect(view: View): Rect? {
        val location = IntArray(2)
        view.getLocationInWindow(location)
        val decorView = activity.window.decorView
        val sourceBottomPx = TabPreviewCaptureRules.sourceBottomPx(
            viewTopPx = location[1],
            viewHeightPx = view.height,
            decorHeightPx = decorView.height,
            contentBottomPx = previewContentBottomInWindowPx ?: decorView.height,
        )
        return Rect(
            location[0].coerceIn(0, decorView.width),
            location[1].coerceIn(0, decorView.height),
            (location[0] + view.width).coerceIn(0, decorView.width),
            sourceBottomPx.coerceIn(0, decorView.height),
        ).takeIf { rect -> rect.width() > 0 && rect.height() > 0 }
    }

    private fun View.hasTransparentViewInHierarchy(): Boolean {
        var current: View? = this
        while (current != null) {
            if (current.alpha <= 0f) return true
            current = current.parent as? View
        }
        return false
    }

    private fun restorePersistedPreviews() {
        val validPersistedTabIds = tabs.asSequence()
            .filterNot(BrowserTab::isIncognito)
            .mapTo(linkedSetOf(), BrowserTab::id)
        val orderedActiveTabIds = activeTabs.asSequence()
            .filterNot(BrowserTab::isIncognito)
            .map(BrowserTab::id)
            .toList()
        previewCache.restoreInitial(
            orderedTabIds = orderedActiveTabIds,
            selectedTabId = selectedTabId,
            validPersistedTabIds = validPersistedTabIds,
        )
    }

    private fun restorePersistedCandyTrails() {
        isCandyTrailRestoreInProgress = true
        pendingCandyTrailRestoreIds += tabs.asSequence()
            .filterNot(BrowserTab::isIncognito)
            .map(BrowserTab::id)
        val restoreEpoch = candyTrailEpoch
        val restoreGenerations = tabs.associate { tab ->
            tab.id to candyTrailGenerations.getOrDefault(tab.id, 0)
        }
        candyTrailRepository.restore(
            tabs = tabs.toList(),
            retainedTabIds = snoozedTabs.mapTo(linkedSetOf()) { it.tab.id },
            onLoaded = { tabId, restoredTrail -> mainHandler.post {
                val tab = tabs.firstOrNull { it.id == tabId && !it.isIncognito }
                val runtimeTrail = candyTrails[tabId]
                val generationUnchanged = candyTrailGenerations.getOrDefault(tabId, 0) ==
                    restoreGenerations[tabId]
                if (
                    !destroyed &&
                    candyTrailEpoch == restoreEpoch &&
                    tab != null
                ) {
                    val safeRestoredTrail = candyTrailRedactionsDuringRestore
                        .asSequence()
                        .filter { redaction -> tabId in redaction.tabIds }
                        .fold(restoredTrail) { current, redaction ->
                            CandyTrailRules.removeVisitedRange(
                                trail = current,
                                sinceInclusiveMillis = redaction.sinceInclusiveMillis,
                                untilExclusiveMillis = redaction.untilExclusiveMillis,
                            )
                        }
                    val runtimeBinding = candyTrailHistoryBindings[tabId]
                    val mergeResult = if (!generationUnchanged && runtimeTrail != null) {
                        CandyTrailRules.mergeRestoredWithRuntime(safeRestoredTrail, runtimeTrail)
                    } else {
                        null
                    }
                    val mergedTrail = mergeResult?.trail ?: safeRestoredTrail
                    val reconciledTrail = CandyTrailForkRules.reconcile(
                        trail = mergedTrail,
                        originTab = tab.toCandyTrailForkTab(),
                        openTabs = tabs.map(BrowserTab::toCandyTrailForkTab),
                        reconciledAt = System.currentTimeMillis(),
                    )
                    candyTrails[tabId] = reconciledTrail
                    if (mergeResult != null && runtimeBinding != null) {
                        candyTrailHistoryBindings[tabId] = CandyTrailHistoryReconciler.remapNodeIds(
                            runtimeBinding,
                            mergeResult.runtimeNodeIds,
                        )
                    } else {
                        candyTrailHistoryBindings.remove(tabId)
                    }
                    candyTrailGenerations[tabId] =
                        candyTrailGenerations.getOrDefault(tabId, 0) + 1
                    pendingCandyTrailRestoreIds.remove(tabId)
                    candyTrailRepository.save(tab, reconciledTrail)
                }
            } },
            onComplete = { mainHandler.post {
                isCandyTrailRestoreInProgress = false
                candyTrailRedactionsDuringRestore.clear()
                val unresolvedIds = pendingCandyTrailRestoreIds.toList()
                pendingCandyTrailRestoreIds.clear()
                unresolvedIds.forEach { tabId ->
                    val tab = tabs.firstOrNull { it.id == tabId && !it.isIncognito }
                    val trail = candyTrails[tabId]
                    if (tab != null && trail != null) candyTrailRepository.save(tab, trail)
                }
            } },
        )
    }

    private fun persist() {
        startupCoordinator.markPersisted()
        val reconciledStacks = TabStackRules.sanitized(tabStacks, tabs)
        if (reconciledStacks != tabStacks) tabStacks.replaceWith(reconciledStacks)
        val persistentTabs = persistableTabs(tabs)
        store.saveTabs(persistentTabs, selectedTabId)
        store.saveTabStacks(tabStacks, persistentTabs)
        val persistentProfiles = localProfiles
        val persistentActiveProfileId = activeProfileId
            .takeIf { id -> persistentProfiles.any { it.id == id } }
            ?: persistentProfiles.first().id
        store.saveProfiles(persistentProfiles, persistentActiveProfileId)
    }

    /**
     * What a lock does to the tabs it hides, for workspaces and private tabs alike: their media
     * pauses and leaves the system controls, and the selected page loses its view and goes
     * inactive, so neither the screen nor TalkBack can reach it.
     */
    private fun suspendLockedTabs(tabIds: Set<String>, hidesSelectedTab: Boolean) {
        ListenSession.get(activity.applicationContext).closeForLockedAccess(lockedProfileIds, privateTabsLock.isLocked, tabs.any(BrowserTab::isIncognito))
        tabIds.forEach { tabId -> invalidateMedia3OwnerFor(tabId) }
        tabIds.mapNotNull(browserEngineSessions::get)
            .forEach { session -> session.executeMediaCommand(GeckoMediaCommand.Pause) }
        mediaCoordinator.geckoMediaPresentation
            ?.takeIf { presentation -> presentation.tabId in tabIds }
            ?.let { mediaCoordinator.clearGeckoMediaPresentation() }
        if (hidesSelectedTab) {
            geckoViewBindings
                .filterValues { binding -> binding.tabId == selectedTabId }
                .keys
                .toList()
                .forEach(::detachBrowserEngineView)
            browserEngineSessions[selectedTabId]?.setActive(false)
            externalLinkPreviewRuntime?.geckoBinding?.session?.setActive(false)
            engineViewRevision++
        }
        mediaCoordinator.notifyMediaStateChanged()
    }

    private fun <T> MutableList<T>.replaceWith(values: List<T>) {
        clear()
        addAll(values)
    }

    private fun persistableTabs(source: Collection<BrowserTab>): List<BrowserTab> =
        source.filterNot { tab ->
            isSessionEphemeralTab(tab.id) || isSyncedProfile(tab.profileId)
        } + unreadableWorkspaceTabs

    private fun isSessionEphemeralTab(tabId: String): Boolean =
        tabId in transientPopupTabIds ||
            tabId in federatedLoginPopupTabIds ||
            extensionCoordinator.isOptionsTab(tabId)

    private fun activeFederatedLoginFlowTabIds(): Set<String> = buildSet {
        federatedLoginPopupTabIds.forEach { popupTabId ->
            add(popupTabId)
            tabs.firstOrNull { tab -> tab.id == popupTabId }
                ?.openerTabId
                ?.let(::add)
        }
    }

    private fun syncProtectedRuntimeTabIds(): Set<String> = buildSet {
        addAll(activeFederatedLoginFlowTabIds())
        addAll(transientPopupTabIds)
        addAll(syncOutbox.pendingLocalNavigationUrls.keys)
        pendingPopupNavigations.forEach { (popupTabId, pending) ->
            add(popupTabId)
            add(pending.openerTabId)
        }
    }

    private fun savePersistentFilterRules() {
        candyRuleRepository.save(filterBook.persistentRules())
    }

    private fun applySyncRepositoryState(state: SyncRepositoryState) {
        syncState = state
        val currentDeviceId = state.currentDeviceId
        val settings = state.settings
        val boundProfileId = settings?.localProfileId
            ?.takeIf { candidate -> localProfiles.any { it.id == candidate } }
            ?: activeProfileId.takeIf { candidate -> localProfiles.any { it.id == candidate } }
            ?: localProfiles.firstOrNull()?.id
        if (
            currentDeviceId != null &&
            settings != null &&
            settings.localProfileId == null &&
            boundProfileId != null
        ) {
            syncRepository.configure(settings.copy(localProfileId = boundProfileId))
        }
        profiles.indices.forEach { index ->
            val profile = profiles[index]
            if (!profile.isSynced) {
                val linkedDeviceId = currentDeviceId.takeIf { profile.id == boundProfileId }
                if (profile.linkedSyncDeviceId != linkedDeviceId) {
                    profiles[index] = profile.copy(linkedSyncDeviceId = linkedDeviceId)
                }
            }
        }
        val remoteById = state.profiles
            .filterNot { it.deviceId == currentDeviceId }
            .associateBy(SyncProfile::deviceId)
        syncOutbox.pendingLocalNavigationUrls.entries.removeAll { (tabId, expectedUrl) ->
            val tab = tabs.firstOrNull { candidate -> candidate.id == tabId }
                ?: return@removeAll true
            val candyId = tab.syncCandyId ?: return@removeAll true
            val targetDeviceId = profileForId(tab.profileId)?.syncedDeviceId
                ?: currentDeviceId.takeIf { tab.profileId == boundProfileId }
                ?: return@removeAll true
            state.profiles.firstOrNull { profile -> profile.deviceId == targetDeviceId }
                ?.tabs
                ?.firstOrNull { remoteTab -> remoteTab.candyId == candyId }
                ?.url
                ?.let(BrowserUriPolicy::normalizeHttpUrl) == expectedUrl
        }
        syncOutbox.locallyPendingCandyIds.removeAll { candyId ->
            candyId !in syncOutbox.pendingReopenMutationIds &&
                state.profiles.any { profile -> profile.tabs.any { it.candyId == candyId } }
        }

        val removedProfiles = profiles.filter { profile ->
            profile.isSynced && profile.syncedDeviceId !in remoteById
        }
        if (removedProfiles.any { it.id == activeProfileId }) {
            selectProfileNow(localProfiles.first().id)
        }
        val removedProfileIds = removedProfiles.mapTo(hashSetOf(), BrowserProfile::id)
        tabs.filter { it.profileId in removedProfileIds }
            .map(BrowserTab::id)
            .forEach(::removeTabResources)
        tabs.removeAll { it.profileId in removedProfileIds }
        profiles.removeAll { it.id in removedProfileIds }

        val ownProfile = state.profiles.firstOrNull { it.deviceId == currentDeviceId }
        if (ownProfile != null && boundProfileId != null) {
            publishUntrackedLinkedTabs(boundProfileId, ownProfile)
            val linkedCapacity = (
                MAX_TABS - tabs.count { it.profileId != boundProfileId }
                ).coerceAtLeast(0)
            val reconciliation = SyncedProfileRuntimeRules.reconcileLinkedProfile(
                profile = ownProfile,
                localProfileId = boundProfileId,
                existingTabs = tabs,
                nowMillis = System.currentTimeMillis(),
                maxTabs = linkedCapacity,
                locallyPendingCandyIds = syncOutbox.locallyPendingCandyIds,
                protectedRuntimeTabIds = syncProtectedRuntimeTabIds(),
            )
            reconciliation.removedRuntimeTabIds.forEach(::removeTabResources)
            tabOrder.replaceProfileTabs(boundProfileId, reconciliation.tabs)
            reconciliation.hydrations.forEach(syncOutbox::prepareHydration)
            reconciliation.navigations.forEach(syncOutbox::applyNavigation)
        }

        var remainingCapacity = (MAX_TABS - tabs.count { !isSyncedProfile(it.profileId) })
            .coerceAtLeast(0)
        state.profiles.filterNot { it.deviceId == currentDeviceId }.forEach { remote ->
            val profileId = SyncedProfileRuntimeRules.profileId(remote.deviceId)
            val existingProfile = profiles.firstOrNull { it.id == profileId }
            val reconciliation = SyncedProfileRuntimeRules.reconcile(
                profile = remote,
                existingTabs = tabs,
                nowMillis = System.currentTimeMillis(),
                maxTabs = remainingCapacity,
                locallyPendingCandyIds = syncOutbox.locallyPendingCandyIds,
                protectedRuntimeTabIds = syncProtectedRuntimeTabIds(),
            )
            remainingCapacity = (remainingCapacity - reconciliation.tabs.size).coerceAtLeast(0)
            val selectedRuntimeTabId = existingProfile?.selectedTabId
                ?.takeIf { id -> reconciliation.tabs.any { it.id == id } }
                ?: remote.tabs.firstOrNull(SyncTab::active)?.candyId?.let { candyId ->
                    reconciliation.tabs.firstOrNull { it.syncCandyId == candyId }?.id
                }
                ?: reconciliation.tabs.firstOrNull()?.id
            val iconEmoji = syncIconCatalog.icons
                .firstOrNull { it.id == remote.icon.catalogId }
                ?.emoji
                ?: DEFAULT_PROFILE_EMOJI
            val runtimeProfile = SyncedProfileRuntimeRules.runtimeProfile(
                profile = remote,
                iconEmoji = iconEmoji,
                selectedTabId = selectedRuntimeTabId,
            )
            val profileIndex = profiles.indexOfFirst { it.id == profileId }
            if (profileIndex >= 0) profiles[profileIndex] = runtimeProfile else profiles += runtimeProfile

            reconciliation.removedRuntimeTabIds.forEach(::removeTabResources)
            tabOrder.replaceProfileTabs(profileId, reconciliation.tabs)
            reconciliation.hydrations.forEach(syncOutbox::prepareHydration)
            reconciliation.navigations.forEach(syncOutbox::applyNavigation)
        }

        if (activeTabs.none { it.id == selectedTabId }) {
            val replacement = profiles.first { it.id == activeProfileId }.selectedTabId
                ?.let { id -> activeTabs.firstOrNull { it.id == id } }
                ?: activeTabs.firstOrNull()
                ?: if (tabs.size < MAX_TABS) newTabState().also(tabs::add) else null
            if (replacement != null) {
                updateSelectedTabId(replacement.id)
                rememberSelectedTab(activeProfileId, replacement.id)
            } else {
                selectProfileNow(localProfiles.first().id)
            }
        }
        persist()
    }

    private fun publishUntrackedLinkedTabs(
        profileId: String,
        remote: SyncProfile,
    ) {
        val assignedCandyIds = mutableSetOf<String>()
        tabs.indices.forEach { index ->
            val tab = tabs[index]
            if (
                tab.profileId == profileId &&
                !tab.isIncognito &&
                !isSessionEphemeralTab(tab.id) &&
                tab.syncCandyId == null &&
                (tab.url == BLANK_URL || BrowserUriPolicy.normalizeHttpUrl(tab.url) != null)
            ) {
                val candyId = UUID.randomUUID().toString()
                tabs[index] = tab.copy(syncCandyId = candyId)
                assignedCandyIds += candyId
            }
        }
        tabs.filter { tab ->
            tab.profileId == profileId && !tab.isIncognito && !isSessionEphemeralTab(tab.id)
        }
            .forEach { tab ->
                val candyId = tab.syncCandyId ?: return@forEach
                if (candyId !in assignedCandyIds) return@forEach
                val tabIndex = tabs.filter { candidate ->
                    candidate.profileId == profileId &&
                        !candidate.isIncognito &&
                        !isSessionEphemeralTab(candidate.id)
                }
                    .indexOfFirst { it.id == tab.id }
                val outbound = SyncedProfileRuntimeRules.outboundTab(
                    tab = tab,
                    index = tabIndex,
                    selectedTabId = selectedTabId,
                ) ?: return@forEach
                syncOutbox.locallyPendingCandyIds += candyId
                syncOutbox.mutate(
                    SyncPendingMutation.Open(
                        mutationId = UUID.randomUUID().toString(),
                        targetDeviceId = remote.deviceId,
                        tab = outbound,
                    ),
                )
            }
        if (assignedCandyIds.isNotEmpty()) persist()
    }

    private fun rebuildCandyMatcher() {
        val snapshots = CandyMatcherSnapshots.compile(filterRules.toList(), filterBook.temporaryIds)
        matcherSnapshot.set(snapshots.persistent)
        incognitoMatcherSnapshot.set(snapshots.incognito)
    }

    private fun matcherFor(isIncognito: Boolean): CandyMatcherSnapshot =
        if (isIncognito) incognitoMatcherSnapshot.get() else matcherSnapshot.get()

    private fun onFilterRulesChanged(persist: Boolean) {
        startupCoordinator.markFilterRulesMutated()
        rebuildCandyMatcher()
        if (persist) savePersistentFilterRules()
        if (usesGeckoEngine) {
            browserEngineSessions.forEach { (tabId, session) -> geckoPrivacyPolicyFor(tabId)?.let(session::updatePrivacyPolicy) }
        }
    }

    private fun newTabState(
        url: String = BLANK_URL,
        nowMillis: Long = System.currentTimeMillis(),
        isIncognito: Boolean = false,
        openerTabId: String? = null,
        profileId: String = activeProfileId,
    ) = BrowserTab(
        id = UUID.randomUUID().toString(),
        lastAccessedAt = nowMillis,
        openerTabId = openerTabId,
        profileId = profileId,
        isIncognito = isIncognito && isProfileIsolationSupported && !isSyncedProfile(profileId),
        url = url,
        title = if (url == BLANK_URL) "" else AddressResolver.displayText(url),
        isLoading = url != BLANK_URL,
        syncCandyId = UUID.randomUUID().toString().takeIf {
            !isIncognito && isSyncTargetProfile(profileId)
        },
    )

    private fun touchTab(tabId: String, nowMillis: Long) {
        val index = tabs.indexOfFirst { it.id == tabId }
        if (index >= 0) tabs[index] = tabs[index].copy(lastAccessedAt = nowMillis)
    }

    private fun rememberSelectedTab(profileId: String, tabId: String) {
        if (isSessionEphemeralTab(tabId)) return
        val index = profiles.indexOfFirst { it.id == profileId }
        if (index >= 0 && profiles[index].selectedTabId != tabId) {
            profiles[index] = profiles[index].copy(selectedTabId = tabId)
        }
    }

    private fun pruneStaleTabs(
        nowMillis: Long = System.currentTimeMillis(),
        persistChanges: Boolean = true,
    ): Boolean = removeTabs(
        tabIds = inactiveTabArchive.closeOrArchive(
            tabs, staleTabIds(nowMillis), inactiveTabLifetime, nowMillis,
        ),
        nowMillis = nowMillis,
        persistChanges = persistChanges,
    )

    private fun staleTabIds(nowMillis: Long): Set<String> =
        TabRetentionRules.expiredTabIds(
            tabs = tabs,
            selectedTabId = selectedTabId,
            lifetime = inactiveTabLifetime,
            nowMillis = nowMillis,
            companionTabId = splitView.companionTabId,
        ) - activeFederatedLoginFlowTabIds()

    private fun closeTabsOnBackground(
        nowMillis: Long = System.currentTimeMillis(),
        protectedTabIds: Set<String> = emptySet(),
    ): Boolean = removeTabs(
        tabIds = TabRetentionRules.tabIdsToCloseOnBackground(tabs, inactiveTabLifetime) -
            activeFederatedLoginFlowTabIds() - protectedTabIds,
        nowMillis = nowMillis,
        persistChanges = true,
    )

    private fun closeTabsOnTaskRemoval(
        nowMillis: Long = System.currentTimeMillis(),
        protectedTabIds: Set<String> = emptySet(),
    ): Boolean = removeTabs(
        tabIds = TabRetentionRules.tabIdsToCloseOnTaskRemoval(tabs, inactiveTabLifetime) -
            activeFederatedLoginFlowTabIds() - protectedTabIds,
        nowMillis = nowMillis,
        persistChanges = true,
    )

    private fun removeTabs(
        tabIds: Set<String>,
        nowMillis: Long,
        persistChanges: Boolean,
    ): Boolean {
        if (tabIds.isEmpty()) return false
        if (activeCapsuleTabId in tabIds) leaveSiteCapsule()
        val removedIncognitoTab = tabs.any { it.id in tabIds && it.isIncognito }
        if (
            removedIncognitoTab &&
            tabs.none { it.isIncognito && it.id !in tabIds }
        ) {
            prepareIncognitoProfileForRemoval()
        }
        tabs.filter { it.id in tabIds }.forEach(syncOutbox::enqueueClose)
        tabIds.forEach(::removeTabResources)
        tabs.removeAll { it.id in tabIds }
        reconcileCandyTrailForks(nowMillis)
        if (removedIncognitoTab && tabs.none(BrowserTab::isIncognito)) {
            clearIncognitoProfile()
        }
        if (activeTabs.isEmpty()) {
            val replacement = newTabState(nowMillis = nowMillis)
            tabs += replacement
            syncOutbox.markTabPending(replacement)
            updateSelectedTabId(activeTabs.first().id)
        } else if (tabs.none { it.id == selectedTabId }) {
            updateSelectedTabId(activeTabs.maxByOrNull(BrowserTab::lastAccessedAt)!!.id)
        }
        profiles.indices.forEach { index ->
            val profile = profiles[index]
            val selection = profile.selectedTabId
                ?.takeIf { selectedId ->
                    tabs.any { tab -> tab.id == selectedId && tab.profileId == profile.id }
                }
                ?: tabs.asSequence()
                    .filter { tab -> tab.profileId == profile.id }
                    .maxByOrNull(BrowserTab::lastAccessedAt)
                    ?.id
            if (selection != profile.selectedTabId) {
                profiles[index] = profile.copy(selectedTabId = selection)
            }
        }
        rememberSelectedTab(activeProfileId, selectedTabId)
        if (persistChanges) persist()
        return true
    }

    private fun removeTabResources(
        tabId: String,
        preserveFaviconGeneration: Boolean = false,
        preserveRestorableState: Boolean = false,
    ) {
        closeBrowserEngineSession(tabId)
        if (!preserveRestorableState) {
            splitSessionCoordinator.deletePersistedStates(tabId)
        }
        syncOutbox.forgetTab(tabId, tabs.firstOrNull { it.id == tabId }?.syncCandyId)
        clearPermissionActivity(tabId)
        clearPrivacyDataForTab(tabId)
        splitSessionCoordinator.forgetTab(tabId)
        navigationGenerations.remove(tabId)
        automaticNativeTopSafeAreaTabIds.remove(tabId)
        webContentTopBarStates.remove(tabId)
        pageSignals.clear(tabId)
        extensionCoordinator.removeTab(tabId)
        clearExternalNavigationAuthorization(tabId)
        pageUrls.remove(tabId)
        historyVisits.remove(tabId)
        extensionTabMuteOverrides.remove(tabId)
        addressBar.forgetTab(tabId); findInPage.forgetTab(tabId)
        browserChromeScrollStates.remove(tabId)
        candyTrailHistoryBindings.remove(tabId)
        pendingCandyTrailTargets.remove(tabId)
        pendingPopupNavigations.remove(tabId)
        pendingPopunderNavigations.entries.removeAll { (_, pending) ->
            pending.openerTabId == tabId || pending.popupTabId == tabId
        }
        transientPopupTabIds.remove(tabId)
        federatedLoginPopupTabIds.remove(tabId)
        federatedLoginCompatibilityTabIds.remove(tabId)
        if (blockedPopupOffer?.popupTabId == tabId) blockedPopupOffer = null
        pageTranslation.dismissOfferFor(tabId)
        pendingCandyTrailRestoreIds.remove(tabId)
        suppressedCandyTrailTabIds.remove(tabId)
        candyTrails.remove(tabId)
        candyTrailGenerations.remove(tabId)
        if (!preserveRestorableState) candyTrailRepository.delete(tabId)
        previewCache.remove(tabId)
        if (!preserveRestorableState) previewRepository.delete(tabId)
        tabFavicons.invalidate(tabId)
        if (!preserveFaviconGeneration) tabFavicons.forgetTab(tabId)
    }

    private fun removeTabRuntimeForSnooze(tab: BrowserTab) {
        candyTrails[tab.id]?.let { trail -> candyTrailRepository.save(tab, trail) }
        closeBrowserEngineSession(tab.id)

        clearPrivacyDataForTab(tab.id)
        splitSessionCoordinator.forgetTab(tab.id)
        navigationGenerations.remove(tab.id)
        pageUrls.remove(tab.id)
        addressBar.forgetTab(tab.id)
        browserChromeScrollStates.remove(tab.id)
        candyTrailHistoryBindings.remove(tab.id)
        pendingCandyTrailTargets.remove(tab.id)
        pendingPopupNavigations.remove(tab.id)
        pendingPopunderNavigations.entries.removeAll { (_, pending) ->
            pending.openerTabId == tab.id || pending.popupTabId == tab.id
        }
        transientPopupTabIds.remove(tab.id)
        federatedLoginPopupTabIds.remove(tab.id)
        federatedLoginCompatibilityTabIds.remove(tab.id)
        if (blockedPopupOffer?.popupTabId == tab.id) blockedPopupOffer = null
        privacyCoordinator.popupPromptOffers.dismissFor(tab.id)
        pageTranslation.dismissOfferFor(tab.id)
        pendingCandyTrailRestoreIds.remove(tab.id)
        suppressedCandyTrailTabIds.remove(tab.id)
        previewCache.remove(tab.id)
        previewRepository.delete(tab.id)
        tabFavicons.invalidate(tab.id)
        tabFavicons.forgetTab(tab.id)
    }

    private fun restoreDueSnoozedTabs(nowMillis: Long): Int {
        val result = SnoozeRestoreRules.restoreDue(
            tabs = tabs,
            snoozedTabs = snoozedTabs,
            profiles = profiles,
            activeProfileId = activeProfileId,
            nowMillis = nowMillis,
            maxTabs = MAX_TABS,
        )
        if (result.completedTabIds.isEmpty()) {
            snoozeScheduler.schedule(snoozedTabs, nowMillis)
            return 0
        }
        val oldIds = tabs.mapTo(hashSetOf(), BrowserTab::id)
        val validSelection = selectedTabId.takeIf { selected ->
            result.tabs.any { it.id == selected }
        } ?: result.tabs.firstOrNull { it.profileId == activeProfileId }?.id
            ?: result.tabs.first().id
        val remaining = snoozedTabs.filterNot { it.tab.id in result.completedTabIds }
        if (!store.saveTabsAndSnoozedImmediately(
                tabs = persistableTabs(result.tabs),
                selectedTabId = validSelection,
                snoozedTabs = remaining,
            )
        ) return 0
        tabs.clear()
        tabs += result.tabs
        updateSelectedTabId(validSelection)
        snoozedTabs.clear()
        snoozedTabs += remaining
        startupCoordinator.markSnoozedTabsMutated()
        reconcileCandyTrailForks(nowMillis)
        result.tabs.asSequence()
            .filter { it.id !in oldIds }
            .forEach { restoredTab ->
                restoreSnoozedCandyTrail(restoredTab)
                syncOutbox.markTabPending(restoredTab)
                syncOutbox.enqueueTab(restoredTab.id)
            }
        persist()
        snoozeScheduler.schedule(remaining, nowMillis)
        val notificationTabs = SnoozeRestoreCoordinator.restoredNotificationTabs(
            result.tabs, result.restoredTabIds, profiles, profilesEnabled,
        )
        SnoozeWakeNotifier(activity.applicationContext).notifyRestored(notificationTabs)
        return result.restoredTabIds.size
    }

    private fun restoreSnoozedCandyTrail(tab: BrowserTab) {
        if (tab.isIncognito || candyTrails.containsKey(tab.id)) return
        val restoreEpoch = candyTrailEpoch
        candyTrailRepository.restoreTab(tab.id) { trail ->
            mainHandler.post {
                val activeTab = tabs.firstOrNull { it.id == tab.id && !it.isIncognito }
                if (!destroyed && candyTrailEpoch == restoreEpoch && activeTab != null &&
                    !candyTrails.containsKey(tab.id)
                ) {
                    candyTrails[tab.id] = CandyTrailForkRules.reconcile(
                        trail = trail,
                        originTab = activeTab.toCandyTrailForkTab(),
                        openTabs = (tabs + snoozedTabs.map(SnoozedTab::tab))
                            .map(BrowserTab::toCandyTrailForkTab),
                        reconciledAt = System.currentTimeMillis(),
                    )
                }
            }
        }
    }

    private fun reconcileCandyTrailForks(reconciledAt: Long) {
        val openTabs = (tabs + snoozedTabs.map(SnoozedTab::tab))
            .map(BrowserTab::toCandyTrailForkTab)
        candyTrails.toMap().forEach { (originTabId, trail) ->
            val originTab = tabs.firstOrNull { it.id == originTabId }
            if (originTab == null) return@forEach
            val reconciled = CandyTrailForkRules.reconcile(
                trail = trail,
                originTab = originTab.toCandyTrailForkTab(),
                openTabs = openTabs,
                reconciledAt = reconciledAt,
            )
            setCandyTrail(originTab, reconciled)
        }
    }

    private fun showTabLimitReached() {
        Toast.makeText(
            activity,
            activity.getString(R.string.toast_tab_limit_reached, MAX_TABS),
            Toast.LENGTH_SHORT,
        ).show()
    }


    private fun referrerFor(tabId: String): String? = pageUrls[tabId]
        ?: tabs.firstOrNull { it.id == tabId }?.url

    private fun clearPrivacyDataForTab(
        tabId: String,
        clearTemporarySiteOverrides: Boolean = true,
    ) {
        privacyCoordinator.clearPrivacyDataForTab(tabId, clearTemporarySiteOverrides)
        pendingConsentCssUrls.remove(tabId)
    }

    /** The tab's X-Ray record and blocked count start over: the tab closed or left the site. */
    private fun resetPrivacyXRay(tabId: String) = privacyCoordinator.resetPrivacyXRay(tabId)

    private fun updateProtectionRequestContext(tabId: String, pageUrl: String?) =
        privacyCoordinator.updateProtectionRequestContext(tabId, pageUrl)

    private fun protectionRequestContextFor(
        tab: BrowserTab,
        pageUrl: String,
    ): ProtectionRequestContext = privacyCoordinator.protectionRequestContextFor(tab, pageUrl)

    /** The site's resolved protection (v5 site protection levels), from its level and switches. */
    internal fun sitePolicyFor(tab: BrowserTab, pageUrl: String?, paused: Boolean): SiteProtectionPolicy =
        privacyCoordinator.sitePolicyFor(tab, pageUrl, paused)

    /** Whether an AMP link may be rewritten to [publisherUrl]: not when the user kept AMP on that site. */
    private fun deAmpsTo(tabId: String, publisherUrl: String): Boolean =
        privacyCoordinator.deAmpsTo(tabId, publisherUrl)

    internal fun sitePrivacyOverrides(tabId: String): SitePrivacyOverrides? =
        privacyCoordinator.sitePrivacyOverrides(tabId)

    internal fun supportsFingerprintingException(host: String): Boolean =
        browserEngineSessionFactory.supportsFingerprintingException(host)

    internal fun protectionCounts(tabId: String, onResult: (SiteProtectionCounts?) -> Unit) =
        browserEngineSessions[tabId]?.protectionCounts(onResult) ?: onResult(null)

    private fun forcedVerticalScrollHostsForTab(
        tabId: String,
        pageUrl: String? = null,
    ): Set<String> = privacyCoordinator.forcedVerticalScrollHostsForTab(tabId, pageUrl)

    private fun forcedPageZoomHostsForTab(
        tabId: String,
        pageUrl: String? = null,
    ): Set<String> = privacyCoordinator.forcedPageZoomHostsForTab(tabId, pageUrl)

    private fun isSafeAreaForced(tabId: String): Boolean =
        privacyCoordinator.isSafeAreaForced(tabId)

    private fun isExternalLinkPreviewSafeAreaForced(view: View): Boolean {
        val runtime = externalLinkPreviewRuntime
            ?.takeIf { it.binding.view === view }
            ?: return false
        val pageUrl = externalLinkPreviewState
            ?.takeIf { it.sessionId == runtime.sessionId }
            ?.currentUrl
            ?: runtime.policyTab.url
        val host = PrivacyRequestSanitizer.webHost(pageUrl) ?: return false
        return privacyCoordinator.isSafeAreaForced(runtime.policyTab, host)
    }

    private fun isCookieBannerRemovalEnabled(tabId: String, pageUrl: String?): Boolean =
        privacyCoordinator.isCookieBannerRemovalEnabled(tabId, pageUrl)

    internal fun reloadTabWithProtection(tabId: String) =
        privacyCoordinator.reloadTabWithProtection(tabId)

    internal fun refreshProtectionForProfile(profileId: String) =
        privacyCoordinator.refreshProtectionForProfile(profileId)

    private fun recreateEngineSessions(
        tabIds: Set<String>,
        reloadImmediately: Boolean = false,
    ) = splitSessionCoordinator.recreateEngineSessions(tabIds, reloadImmediately)

    private fun recreateSystemWebViewSessionsForAppearance() =
        splitSessionCoordinator.recreateSystemWebViewSessionsForAppearance()

    private fun prepareIncognitoProfileForRemoval() {
        if (geckoLinkPeekBindings.isNotEmpty()) contentActions.dismiss()
    }

    private fun clearIncognitoProfile() {
        ListenSession.get(activity.applicationContext).closeIfPrivate()
        browserEngineSessionFactory.clearPrivateData()
        hiddenDistractions.endPrivateSession()
        siteDomainSettings.forEach(ProfileSiteDomains::clearPrivate)
        downloadsCoordinator.onIncognitoCleared()
        filterBook.clearPrivate()
    }

    private fun updateSelectedTabId(tabId: String) {
        if (selectedTabId != tabId) downloadsCoordinator.cancelPendingHttpAuthChallenge()
        if (contentActions.sourceTabId != null && contentActions.sourceTabId != tabId) {
            contentActions.dismiss()
        }
        val previousTabId = selectedTabId
        if (
            previousTabId != tabId &&
            mediaCoordinator.geckoMediaPresentation?.tabId != previousTabId &&
            previousTabId != splitView.companionTabId
        ) {
            browserEngineSessions[previousTabId]?.setActive(false)
        }
        selectedTabId = tabId
        if (previousTabId != tabId) {
            privacyCoordinator.popupPromptOffers.dismissFor(previousTabId)
            refreshGeckoScrollMetricsPolicies(previousTabId, tabId)
            mediaCoordinator.publishFullscreenVideoState()
            browserEngineSessions[tabId]?.setActive(
                isActivityResumed && externalLinkPreviewState == null && !isSelectedContentLocked,
            )
            if (!BuildConfig.SYSTEM_WEBVIEW_ONLY && usesGeckoEngine) {
                browserEngineSessionFactory.notifySelectedExtensionTabChanged()
                mediaCoordinator.onSelectedTabChanged(tabId)
            }
        }
    }

    private fun destroyLinkPeekPreviewSessions() {
        geckoLinkPeekBindings.keys.toList().forEach(::releaseLinkPeekPreviewView)
    }

    private fun isDomainMuted(tab: BrowserTab, pageUrl: String?): Boolean =
        mutedDomains.contains(tab.profileId, tab.isIncognito, pageUrl)

    private fun isTabAudioMuted(tab: BrowserTab, pageUrl: String?): Boolean =
        GeckoExtensionChromeRules.effectiveAudioMuted(
            domainMuted = isDomainMuted(tab, pageUrl),
            extensionOverride = extensionTabMuteOverrides[tab.id],
        )

    private fun setExtensionTabMuted(tabId: String, muted: Boolean): Boolean {
        val tab = tabs.firstOrNull { candidate -> candidate.id == tabId } ?: return false
        extensionTabMuteOverrides[tabId] = muted
        browserEngineSessions[tabId]?.setAudioMuted(
            isTabAudioMuted(tab, pageUrls[tabId] ?: tab.url),
        )
        return true
    }

    private fun isDesktopView(tab: BrowserTab, pageUrl: String?): Boolean =
        desktopViewDomains.contains(tab.profileId, tab.isIncognito, pageUrl)

    private fun isAlwaysBlockPopupsEnabled(tab: BrowserTab, pageUrl: String?): Boolean =
        alwaysBlockPopupDomains.contains(tab.profileId, tab.isIncognito, pageUrl)

    private fun reloadDesktopViewDomain(
        profileId: String,
        isIncognito: Boolean,
        domain: String,
    ) {
        tabs.asSequence()
            .filter { tab -> tab.profileId == profileId && tab.isIncognito == isIncognito }
            .filter { tab ->
                DesktopSiteRules.domainForUrl(pageUrls[tab.id] ?: tab.url) == domain
            }
            .forEach { tab ->
                val session = browserEngineSessionFor(tab.id)
                session.setDesktopMode(isDesktopView(tab, pageUrls[tab.id] ?: tab.url))
                session.execute(BrowserEngineCommands.reload())
            }
    }

    private fun refreshDomainMuteForProfile(profileId: String, isIncognito: Boolean) {
        tabs.filter { it.profileId == profileId && it.isIncognito == isIncognito }
            .forEach { tab -> refreshDomainMuteForTab(tab.id) }
    }

    private fun refreshDomainMuteForTab(tabId: String) {
        val tab = tabs.firstOrNull { it.id == tabId } ?: return
        val session = browserEngineSessions[tabId] ?: return
        session.setAudioMuted(isTabAudioMuted(tab, pageUrls[tabId] ?: tab.url))
    }

    private companion object {
        val ALL_WEB_ORIGINS = setOf("*")
        val WEB_SCHEMES = setOf("http", "https")
        val SAFE_AREA_INSET_TYPES =
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        val NON_IME_INSET_TYPES = intArrayOf(
            WindowInsetsCompat.Type.statusBars(),
            WindowInsetsCompat.Type.navigationBars(),
            WindowInsetsCompat.Type.captionBar(),
            WindowInsetsCompat.Type.systemGestures(),
            WindowInsetsCompat.Type.mandatorySystemGestures(),
            WindowInsetsCompat.Type.tappableElement(),
            WindowInsetsCompat.Type.displayCutout(),
        )
        const val PREVIEW_CAPTURE_TIMEOUT_MS = 64L
        const val GECKO_PREVIEW_CAPTURE_TIMEOUT_MS = 1_000L
        const val BOTTOM_BAR_COLLAPSE_THRESHOLD_DP = 24f
        const val BOTTOM_BAR_EXPAND_THRESHOLD_DP = 16f
        const val SYNC_REFRESH_INTERVAL_MILLIS = 15_000L
        const val FAVORITE_FAVICON_RECYCLE_DELAY_MILLIS = 64L
        const val MAX_COSMETIC_DOCUMENT_START_RULES = 64
        const val MAX_GENERIC_POLICY_HOST_LENGTH = 253
        const val MAX_GENERIC_POLICY_CACHE_ENTRIES = 64
        const val MAX_TLS_MAIN_FRAME_TARGETS = 16
        const val MAX_CONTEXT_LINK_TITLE_CHARS = 500
        const val MAX_WEB_MEDIA_ORIGIN_LENGTH = 255
        const val MAX_WEB_MEDIA_CHANNELS_PER_WEBVIEW = 32
        const val MAX_RETIRED_WEB_MEDIA_DOCUMENTS = 64
        const val MAX_WEB_MEDIA_MESSAGES_PER_WINDOW = 128
        const val WEB_MEDIA_RATE_WINDOW_MILLIS = 1_000L
        const val PICTURE_IN_PICTURE_FALLBACK_GRACE_MILLIS = 900L
        const val PICTURE_IN_PICTURE_EXIT_GUARD_DELAY_MILLIS = 350L
        val EXTERNAL_NAVIGATION_ROLLBACK_RESUME_RETRY_DELAYS_MILLIS =
            longArrayOf(250L, 1_000L)
        const val WEB_PICTURE_IN_PICTURE_FULLSCREEN_CLEANUP_DELAY_MILLIS = 250L
        const val WEB_PICTURE_IN_PICTURE_REQUEST_TIMEOUT_MILLIS = 5_000L
        const val WEB_PERMISSION_REQUEST_CODE = 7_041
        const val FILE_CHOOSER_REQUEST_CODE = 7_042
    }
}

// Private by default: typed text is only sent to a suggestion provider after the user opts in.
private fun defaultSearchSuggestionProvider(): SearchSuggestionProvider =
    SearchSuggestionProvider.None

private fun BrowserTab.toCandyTrailForkTab() = CandyTrailForkTab(
    id = id,
    profileId = profileId,
    isIncognito = isIncognito,
)
