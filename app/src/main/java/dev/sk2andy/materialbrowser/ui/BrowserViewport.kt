@file:OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)

package dev.sk2andy.materialbrowser.ui

import dev.sk2andy.materialbrowser.browser.EssentialsController
import dev.sk2andy.materialbrowser.browser.safety.BlockedSite
import dev.sk2andy.materialbrowser.shared.browser.BrowserEngineFailureKind
import dev.sk2andy.materialbrowser.shared.ui.TabOverviewHeroRules
import dev.sk2andy.materialbrowser.shared.ui.TabSwitchPreviewLayoutRules

import android.graphics.Bitmap
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import android.view.WindowManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.applyStatusBarIconAppearance
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserBackdropBlurMode
import dev.sk2andy.materialbrowser.browser.BrowserBackdropBlurRules
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.BrowserProfile
import dev.sk2andy.materialbrowser.browser.BrowserPullToRefreshRules
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.ExternalLinkPreviewCommitResult
import dev.sk2andy.materialbrowser.browser.ExternalLinkPreviewState
import dev.sk2andy.materialbrowser.ui.theme.rememberSystemHighContrast
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Colors
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Shapes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTintSetting
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTints
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.rememberV5Preference
import eightbitlab.com.blurview.BlurTarget
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

@Composable
internal fun ExternalLinkPreviewScreen(
    controller: BrowserController,
    state: ExternalLinkPreviewState,
    onReturnToExternalApp: () -> Unit,
    onCommitted: (String) -> Unit,
    onTabOverviewPortraitLockChanged: (Boolean) -> Unit,
) {
    var rootBottomInWindowPx by remember { mutableIntStateOf(0) }
    var blurTarget by remember { mutableStateOf<BlurTarget?>(null) }
    val context = LocalContext.current
    val fullWindowHeightPx = remember(context) {
        context.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds.height()
    }
    val profiles = if (controller.profilesEnabled) {
        controller.localBrowserProfiles
    } else {
        controller.localBrowserProfiles.take(1)
    }
    val engineViewRevision = controller.engineViewRevision
    LaunchedEffect(state.sessionId, engineViewRevision) {
        onTabOverviewPortraitLockChanged(false)
        controller.prepareExternalLinkPreview(state.sessionId)
    }
    BackHandler {
        when {
            controller.findInPageState != null -> controller.closeFindInPage()
            state.canGoBack -> controller.goBackInExternalLinkPreview(state.sessionId)
            controller.dismissExternalLinkPreview(state.sessionId) -> onReturnToExternalApp()
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                rootBottomInWindowPx = coordinates.boundsInWindow().bottom.roundToInt()
            }
            .background(V5Theme.colors.background),
    ) {
        ExternalLinkPreviewViewport(
            controller = controller,
            onBlurTargetAttached = { target -> blurTarget = target },
            onBlurTargetReleased = { target ->
                if (blurTarget === target) blurTarget = null
            },
        )
        // Find takes the bar's place as in the browser (canvas «с1»).
        val findV5 = controller.findInPageState != null
        controller.findInPageState?.let { findState ->
            BrowserFindInPage(
                controller = controller,
                findState = findState,
                isPrivate = false,
                fullWindowHeightPx = fullWindowHeightPx,
                rootBottomInWindowPx = rootBottomInWindowPx,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        if (!findV5) ExternalLinkPreviewChrome(
            controller = controller,
            state = state,
            profiles = profiles,
            backdropSource = blurTarget.asCandyChromeBackdropSource(),
            rootBottomInWindowPx = rootBottomInWindowPx,
            onReturnToExternalApp = onReturnToExternalApp,
            onCommitted = onCommitted,
        )
    }
}

@Composable
private fun ExternalLinkPreviewChrome(
    controller: BrowserController,
    state: ExternalLinkPreviewState,
    profiles: List<BrowserProfile>,
    backdropSource: CandyChromeBackdropSource?,
    rootBottomInWindowPx: Int,
    onReturnToExternalApp: () -> Unit,
    onCommitted: (String) -> Unit,
) {
    val context = LocalContext.current
    val copyLinkLabel = stringResource(R.string.external_link_preview_copy_label)
    ExternalLinkPreviewBar(
        state = state,
        profiles = profiles,
        isDesktopView = controller.isExternalLinkPreviewDesktopView,
        backdropSource = backdropSource,
        rootBottomInWindowPx = rootBottomInWindowPx,
        onDismissPreview = {
            if (controller.dismissExternalLinkPreview(state.sessionId)) {
                onReturnToExternalApp()
            }
        },
        onOpenInCandy = {
            controller.commitExternalLinkPreview(state.sessionId) { result ->
                when (result) {
                    is ExternalLinkPreviewCommitResult.Opened -> onCommitted(result.tabId)
                    ExternalLinkPreviewCommitResult.MissingPreview,
                    ExternalLinkPreviewCommitResult.TabLimitReached,
                    -> Unit
                }
            }
        },
        onSelectProfile = { profileId ->
            controller.selectExternalLinkPreviewProfile(state.sessionId, profileId)
        },
        onShare = { controller.shareExternalLinkPreview(state.sessionId) },
        onCopyLink = {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(
                ClipData.newPlainText(
                    copyLinkLabel,
                    state.currentUrl,
                ),
            )
            Toast.makeText(context, R.string.toast_link_copied, Toast.LENGTH_SHORT).show()
        },
        onFindInPage = { controller.openExternalLinkPreviewFindInPage(state.sessionId) },
        onDesktopViewChange = { enabled ->
            controller.setExternalLinkPreviewDesktopView(state.sessionId, enabled)
        },
        onBackdropBlurRegionChanged = { region ->
            controller.setExternalLinkPreviewBackdropBlurRegion(state.sessionId, region)
        },
        modifier = Modifier.zIndex(10f),
    )
}

@Composable
private fun ExternalLinkPreviewViewport(
    controller: BrowserController,
    onBlurTargetAttached: (BlurTarget) -> Unit,
    onBlurTargetReleased: (BlurTarget) -> Unit,
) {
    val isContentReady = controller.externalLinkPreviewState?.isContentReady == true
    val browserContentBlurEnabled = browserContentBackdropCaptureEnabled() &&
        BrowserBackdropBlurRules.mode(
            engineKind = controller.browserEngineKind,
            sdkInt = Build.VERSION.SDK_INT,
        ) == BrowserBackdropBlurMode.ViewHierarchyCapture
    val density = LocalDensity.current
    val geometry = StatusBarStaticOverlayRules.geometry(
        statusBarHeightPx = WindowInsets.statusBars.getTop(density),
        density = density.density,
    )
    val statusBarTint = V5Theme.colors.background.toArgb()
    val currentOnBlurTargetAttached by rememberUpdatedState(onBlurTargetAttached)
    val currentOnBlurTargetReleased by rememberUpdatedState(onBlurTargetReleased)
    key(browserContentBlurEnabled) {
        AndroidView(
            factory = { context ->
                StatusBarStaticOverlayHost(context, browserContentBlurEnabled)
            },
            update = { host ->
                host.blurTarget?.let(currentOnBlurTargetAttached)
                host.updateOverlay(
                    geometry = geometry,
                    tint = statusBarTint,
                    visible = true,
                )
                if (isContentReady) {
                    controller.attachExternalLinkPreview(
                        container = host.contentContainer,
                        backdropCaptureEnabled = browserContentBlurEnabled,
                    )
                } else {
                    controller.detachExternalLinkPreview(host.contentContainer)
                }
            },
            onRelease = { host ->
                controller.detachExternalLinkPreview(host.contentContainer)
                host.blurTarget?.let(currentOnBlurTargetReleased)
            },
            modifier = Modifier
                .fillMaxSize()
                .background(V5Theme.colors.background),
        )
    }
}

@Composable
internal fun BrowserViewport(
    controller: BrowserController,
    fullscreenVideoGestureState: FullscreenVideoGestureState? = null,
    webViewVideoOnlyPresentation: Boolean,
    videoOnlyPresentation: Boolean = webViewVideoOnlyPresentation,
    selectedTab: BrowserTab,
    dragOffset: MutableFloatState,
    travelDistance: Float,
    rootHeightPx: Float,
    bottomBarTopPx: FloatState,
    contentFramed: Boolean = false,
    handoff: TabHandoff?,
    handoffAlpha: () -> Float,
    liveFrameTabId: String?,
    tabOverviewVisible: Boolean,
    onLiveFrame: (String) -> Unit,
    onFavorite: (String) -> Unit,
    onRetry: () -> Boolean,
    onBlurTargetAttached: (BlurTarget) -> Unit,
    onBlurTargetReleased: (BlurTarget) -> Unit,
    topChromeCoversStatusBar: Boolean = false,
    dockAtTop: Boolean = false,
    newTabTopInsetOverride: androidx.compose.ui.unit.Dp? = null,
    overviewGestureProgress: FloatState? = null,
) {
    val density = LocalDensity.current
    val hapticView = LocalView.current
    val viewportCornerSteps = remember { V5Shapes.smoothCornerSteps(V5Shapes.radiusXl) }
    val pictureInPictureAspectRatio = controller.pictureInPictureAspectRatio
    val dragDirection by remember(dragOffset) {
        derivedStateOf { dragOffset.floatValue.compareTo(0f) }
    }
    val tabs = controller.activeTabs
    val selectedTabIndex = tabs.indexOfFirst { it.id == controller.selectedTabId }
    val adjacentTab = when {
        dragDirection < 0 -> tabs.getOrNull(selectedTabIndex + 1)
        dragDirection > 0 -> tabs.getOrNull(selectedTabIndex - 1)
        else -> null
    }
    val pageErrorFeedbackByTab = remember {
        mutableMapOf<String, MutableState<PageErrorFeedbackState>>()
    }
    val initialPageErrorFeedback = PageErrorFeedbackRules.observe(
        current = PageErrorFeedbackState.Hidden,
        error = selectedTab.error,
        httpStatusCode = selectedTab.httpStatusCode,
        isLoading = selectedTab.isLoading,
        isOnline = controller.isOnline,
        failureKind = selectedTab.failureKind,
        isWebPage = selectedTab.url.startsWith("http://") ||
            selectedTab.url.startsWith("https://"),
    ).state
    val webContentTopBarState = controller.selectedWebContentTopBarState
    val webContentStatusBarAppearance = webContentTopBarState?.statusBarAppearance
        ?: controller.selectedWebContentStatusBarBackdrop
    val darkAppearance = selectedTab.isIncognito ||
        controller.appearanceSettings.usesDarkColors(isSystemInDarkTheme())
    val defaultStatusBarUsesDarkIcons = !darkAppearance
    val highContrast = rememberSystemHighContrast()
    val v5Colors = if (
        V5Theme.colors.isDark == darkAppearance &&
        V5Theme.colors.isPrivate == selectedTab.isIncognito
    ) {
        V5Theme.colors
    } else {
        val base = when {
            selectedTab.isIncognito -> V5Colors.privateBrowsing()
            darkAppearance -> V5Colors.dark(controller.v5Accent)
            else -> V5Colors.light(controller.v5Accent)
        }
        if (highContrast) with(V5Colors) { base.highContrast() } else base
    }
    val siteTintEnabled by rememberV5Preference(V5SiteTintSetting)
    val siteColor = controller.selectedSiteThemeColor
        ?.takeIf { siteTintEnabled }
        ?.takeUnless {
            selectedTab.isIncognito ||
                selectedTab.url == BLANK_URL ||
                selectedTab.error != null ||
                selectedTab.failureKind != null
        }
    val siteTint = remember(siteColor, v5Colors.chrome, v5Colors.label) {
        V5SiteTints.of(siteColor, v5Colors.chrome, v5Colors.label)
    }
    val statusBarResolution = remember(
        siteTintEnabled,
        siteTint,
        webContentStatusBarAppearance,
        webContentTopBarState,
        controller.selectedWebContentStatusBarBackdrop,
        v5Colors.background,
    ) {
        V5SiteTints.resolveStatusBarTint(
            siteTintEnabled = siteTintEnabled,
            siteTint = siteTint,
            webContentColorArgb = webContentStatusBarAppearance?.colorArgb,
            webContentUseDarkIcons = webContentStatusBarAppearance?.useDarkIcons,
            hasSolidWebContentBackdrop = webContentTopBarState != null ||
                controller.selectedWebContentStatusBarBackdrop != null,
            fallbackBackgroundArgb = v5Colors.background.toArgb(),
        )
    }
    val pageErrorFeedbackHolder = remember(selectedTab.id) {
        pageErrorFeedbackByTab.getOrPut(selectedTab.id) {
            mutableStateOf(initialPageErrorFeedback)
        }
    }
    var pageErrorFeedback by pageErrorFeedbackHolder
    LaunchedEffect(tabs.map(BrowserTab::id)) {
        pageErrorFeedbackByTab.keys.retainAll(tabs.map(BrowserTab::id).toSet())
    }
    LaunchedEffect(
        selectedTab.id,
        selectedTab.url,
        selectedTab.error,
        selectedTab.httpStatusCode,
        selectedTab.isLoading,
        selectedTab.failureKind,
        controller.isOnline,
    ) {
        val observation = PageErrorFeedbackRules.observe(
            current = pageErrorFeedback,
            error = selectedTab.error,
            httpStatusCode = selectedTab.httpStatusCode,
            isLoading = selectedTab.isLoading,
            isOnline = controller.isOnline,
            failureKind = selectedTab.failureKind,
            isWebPage = selectedTab.url.startsWith("http://") ||
                selectedTab.url.startsWith("https://"),
        )
        pageErrorFeedback = observation.state
        // The connection came back: the page reloads by itself. Without a session to reload,
        // the Retry button waits instead of a spinner that never ends.
        if (observation.shouldReload && !onRetry()) {
            pageErrorFeedback = PageErrorFeedbackState.Offline(isOnlineReady = true)
        }
    }
    adjacentTab?.let { tab ->
        TabSwitchPreview(
            tab = tab,
            preview = controller.previews[tab.id],
            favicon = controller.favicons[tab.id],
            essentials = controller.essentials,
            dragOffset = dragOffset,
            dragDirection = dragDirection,
            travelDistance = travelDistance,
            rootHeightPx = rootHeightPx,
            previewTopInsetPx = controller.previewTopInsetPx(tab.id),
            bottomBarTopPx = bottomBarTopPx,
        )
    }

    Box(
        modifier = Modifier
            .then(
                if (webViewVideoOnlyPresentation) {
                    Modifier
                        .fillMaxSize()
                        .wrapContentSize(Alignment.Center)
                        .aspectRatio(
                            pictureInPictureAspectRatio.width.toFloat() /
                                pictureInPictureAspectRatio.height,
                        )
                } else {
                    Modifier.fillMaxSize()
                },
            )
            .zIndex(if (webViewVideoOnlyPresentation) VIDEO_ONLY_WEB_VIEW_Z_INDEX else 0f)
            .graphicsLayer {
                if (webViewVideoOnlyPresentation) {
                    translationX = 0f
                    translationY = 0f
                    scaleX = 1f
                    scaleY = 1f
                    clip = false
                    shadowElevation = 0f
                    return@graphicsLayer
                }
                val gesture = composeViewportGestureTransform(
                    dragOffsetPx = dragOffset.floatValue,
                    travelDistancePx = travelDistance,
                    hasAdjacentTab = adjacentTab != null,
                    overviewProgress = overviewGestureProgress?.floatValue ?: 0f,
                    viewportHeightPx = size.height,
                    dockAtTop = dockAtTop,
                )
                translationX = gesture.translationX
                translationY = gesture.translationY
                scaleX = gesture.scale
                scaleY = gesture.scale
                shape = V5Shapes.stepShape(viewportCornerSteps, gesture.cornerFraction)
                clip = gesture.cornerFraction > 0f
                shadowElevation = with(density) { (V5Spacing.space2 * gesture.cornerFraction).toPx() }
            }
            .fullscreenVideoGestureTransform(fullscreenVideoGestureState)
            .fullscreenVideoGestures(fullscreenVideoGestureState)
            .background(
                when {
                    fullscreenVideoGestureState != null -> Color.Black
                    contentFramed -> V5Theme.colors.surface
                    else -> V5Theme.colors.background
                },
            ),
    ) {
        val safeBrowsingUrl = selectedTab.error
            .takeIf { selectedTab.failureKind == BrowserEngineFailureKind.DangerousSite }
        val dangerousSiteVisible = controller.dangerousSites.blocked[selectedTab.id] != null ||
            safeBrowsingUrl != null
        val topChromeStatusBarDarkIcons = if (
            topChromeCoversStatusBar &&
            siteTintEnabled &&
            !siteTint.neutral &&
            !contentFramed &&
            !videoOnlyPresentation &&
            !tabOverviewVisible &&
            controller.selectedFirefoxExtensionOptionsTitle == null
        ) {
            siteTint.onTint.luminance() < 0.5f
        } else {
            null
        }
        if (selectedTab.url != BLANK_URL) {
            ActiveBrowserEngineView(
                controller = controller,
                visible = webViewVideoOnlyPresentation ||
                    !tabOverviewVisible ||
                    selectedTab.isIncognito,
                isLoading = selectedTab.isLoading,
                pullToRefreshEnabled = !videoOnlyPresentation &&
                    !tabOverviewVisible &&
                    controller.selectedFirefoxExtensionOptionsTitle == null &&
                    controller.findInPageState == null &&
                    pageErrorFeedback is PageErrorFeedbackState.Hidden &&
                    !dangerousSiteVisible,
                // A framed card or top chrome covers the status bar with its own background.
                showStatusBarOverlay = !contentFramed &&
                    !topChromeCoversStatusBar &&
                    !videoOnlyPresentation &&
                    !tabOverviewVisible &&
                    controller.selectedFirefoxExtensionOptionsTitle == null,
                statusBarTint = statusBarResolution.colorArgb,
                solidStatusBarOverlay = statusBarResolution.solid,
                statusBarUsesDarkIcons = statusBarResolution.useDarkIcons,
                topChromeStatusBarDarkIcons = topChromeStatusBarDarkIcons,
                defaultStatusBarUsesDarkIcons = defaultStatusBarUsesDarkIcons,
                siteTintEnabled = siteTintEnabled,
                refreshIndicatorBelowStatusBar = !contentFramed && !topChromeCoversStatusBar,
                onRefresh = controller::reload,
                onLiveFrame = onLiveFrame,
                onBlurTargetAttached = onBlurTargetAttached,
                onBlurTargetReleased = onBlurTargetReleased,
                contentObscured = pageErrorFeedback !is PageErrorFeedbackState.Hidden || dangerousSiteVisible,
            )
        }

        if (
            controller.isScrollBarEnabled &&
            !videoOnlyPresentation &&
            !tabOverviewVisible &&
            selectedTab.url != BLANK_URL
        ) {
            BrowserScrollBarOverlay(
                controller = controller,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        // Read here, outside the blur target: its nested ComposeView gets no window insets, so a
        // new tab measured inside it ran under the status bar while the chrome was frosted.
        val newTabSafeDrawingPadding = WindowInsets.safeDrawing.asPaddingValues()
        val newTabTopPadding = newTabTopInsetOverride ?: newTabSafeDrawingPadding.calculateTopPadding()
        val newTabBottomPadding = NewTabLayoutRules.bottomContentPadding(
            addressBarDocked = controller.addressBar.isDocked && controller.addressBar.isDockingEnabled,
            addressBarHeight = addressBarExpandedHeight(controller.appearanceSettings.addressBarStyle),
            bottomBarPresent = !topChromeCoversStatusBar,
        )
        val newTabFade = if (V5Motion.rememberAnimationsEnabled()) {
            V5Motion.effects.spec<Float>()
        } else {
            V5Motion.reducedFade<Float>()
        }
        AnimatedVisibility(
            visible = selectedTab.url == BLANK_URL,
            enter = fadeIn(newTabFade),
            exit = fadeOut(newTabFade),
        ) {
            BrowserContentBlurTarget(
                enabled = selectedTab.url == BLANK_URL && !tabOverviewVisible,
                onTargetAttached = onBlurTargetAttached,
                onTargetReleased = onBlurTargetReleased,
                modifier = Modifier.fillMaxSize(),
            ) {
                key(selectedTab.id) {
                    val essentials = controller.essentials
                    val profileId = selectedTab.profileId
                    if (!selectedTab.isIncognito) {
                        // A new tab left open past midnight moves the report's week on as well.
                        val today = rememberLocalToday()
                        LaunchedEffect(profileId, today) {
                            essentials.materialize(profileId)
                            controller.protectionReport.refresh()
                        }
                    }
                    val newTabPadding = PaddingValues(
                        top = newTabTopPadding,
                        bottom = newTabSafeDrawingPadding.calculateBottomPadding() + newTabBottomPadding,
                    )
                    // The regular new tab (V13a) or the private one (V14a).
                    if (selectedTab.isIncognito) {
                        BrowserPrivateNewTabV5(
                            privateTab = NewTabPrivate(
                                storage = PrivateTabRules.storage(
                                    engine = controller.browserEngineKind,
                                    profilesSupported = controller.isProfileIsolationSupported,
                                ),
                                count = controller.tabs.count(BrowserTab::isIncognito),
                                onCloseAll = { controller.closeAllPrivateTabs() },
                                lock = controller.privateTabLockRow(),
                            ),
                            contentPadding = newTabPadding,
                        )
                    } else {
                        val profile = controller.profiles.firstOrNull { it.id == profileId }
                        var newTabProfileSheet by remember { mutableStateOf(false) }
                        BrowserNewTabV5(
                            essentials = essentials.entriesFor(profileId),
                            essentialIcons = essentials.iconsByUrl,
                            onOpenEssential = onFavorite,
                            editor = rememberNewTabEssentialsEditor(controller, profileId),
                            // The tab's own workspace, synced ones included; a workspace without a
                            // name of its own shows its localized default.
                            profileLabel = profile?.workspaceDisplayName(),
                            profileIconKey = profile?.emoji,
                            recentTabs = controller.activeTabs
                                .filter { tab ->
                                    tab.id != selectedTab.id &&
                                        !tab.isIncognito &&
                                        tab.url != BLANK_URL
                                }
                                .sortedByDescending(BrowserTab::lastAccessedAt)
                                .take(NEW_TAB_RECENT_TAB_COUNT),
                            recentTabFavicons = controller.favicons,
                            onRecentTab = controller::selectTab,
                            protection = controller.protectionReport.takeIf { it.isCardVisible }?.let { report ->
                                NewTabProtection(
                                    week = report.week,
                                    onClear = report::clear,
                                    onHideCard = { report.updateCardVisible(false) },
                                    summary = report::summary,
                                )
                            },
                            contentPadding = newTabPadding,
                            fresh = rememberNewTabFreshStart(controller, profileId, selectedTab.id),
                            onProfiles = { newTabProfileSheet = true }.takeIf { controller.profilesEnabled },
                        )
                        BrowserProfileSheetV5(
                            controller = controller,
                            visible = newTabProfileSheet,
                            onDismiss = { newTabProfileSheet = false },
                        )
                    }
                }
            }
        }

        val pageOverlayModifier = Modifier
            .fillMaxSize()
            .then(if (contentFramed || topChromeCoversStatusBar) Modifier else Modifier.statusBarsPadding())
            .bottomBarInsetLayout(
                rootHeightPx = rootHeightPx,
                bottomBarTopPx = bottomBarTopPx,
            )
        key(selectedTab.id, selectedTab.url) {
            PageErrorFeedback(
                state = pageErrorFeedback,
                url = selectedTab.url,
                onBack = if (selectedTab.canGoBack) controller::goBack else null,
                onSearch = { words -> controller.submitAddress(words, forceSearch = true) },
                onRetry = retry@{
                    val transition = PageErrorFeedbackRules.requestRetry(pageErrorFeedback)
                    if (!transition.shouldReload) return@retry
                    pageErrorFeedback = transition.state
                    if (onRetry()) {
                        if (transition.emitConfirmHaptic) hapticView.performConfirmHaptic()
                    } else {
                        pageErrorFeedback = PageErrorFeedbackRules.observe(
                            current = pageErrorFeedback,
                            error = selectedTab.error,
                            httpStatusCode = selectedTab.httpStatusCode,
                            isLoading = selectedTab.isLoading,
                            isOnline = controller.isOnline,
                            failureKind = selectedTab.failureKind,
                            isWebPage = selectedTab.url.startsWith("http://") ||
                                selectedTab.url.startsWith("https://"),
                        ).state
                    }
                },
                modifier = pageOverlayModifier,
            )
        }
        controller.dangerousSites.blocked[selectedTab.id]?.let { site ->
            DangerousSitePage(
                site = site,
                onBackToSafety = { controller.backToSafety(selectedTab.id) },
                onOpenAnyway = {
                    controller.dangerousSites.allow(selectedTab.id)?.let(controller::submitAddress)
                },
                onOpenRealSite = {
                    controller.dangerousSites.dismiss(selectedTab.id)
                    site.imitatedHost?.let { host -> controller.submitAddress("https://$host/") }
                },
                modifier = pageOverlayModifier,
            )
        }
        // Safe Browsing halts the load before the tab moves: the page it came from is still there.
        if (
            safeBrowsingUrl != null &&
            controller.dangerousSites.blocked[selectedTab.id] == null
        ) {
            DangerousSitePage(
                site = BlockedSite(
                    url = safeBrowsingUrl,
                    host = PageErrorFeedbackRules.displayHost(safeBrowsingUrl),
                    reportedBySafeBrowsing = true,
                ),
                onBackToSafety = { controller.backToSafety(selectedTab.id) },
                onOpenAnyway = {},
                onOpenRealSite = {},
                modifier = pageOverlayModifier,
            )
        }

    }

    handoff?.let { currentHandoff ->
        val revealLive = TabHandoffRules.shouldRevealLiveContent(
            handoff = currentHandoff,
            tabOverviewVisible = tabOverviewVisible,
            liveFrameTabId = liveFrameTabId,
        )
        TabHandoffOverlay(
            handoff = currentHandoff,
            essentials = controller.essentials,
            alpha = { if (revealLive) handoffAlpha() else 1f },
            rootHeightPx = rootHeightPx,
            bottomBarTopPx = bottomBarTopPx,
        )
    }
}

@Composable
private fun BrowserScrollBarOverlay(
    controller: BrowserController,
    modifier: Modifier = Modifier,
) {
    val scrollBarRefreshNonce = controller.scrollBarRefreshNonce
    BrowserScrollBar(
        metrics = controller.selectedBrowserEngineScrollMetrics(),
        revealNonce = scrollBarRefreshNonce,
        onScrollToVerticalOffset = controller::scrollSelectedBrowserEngineToVerticalOffset,
        modifier = modifier,
    )
}

@Composable
private fun ActiveBrowserEngineView(
    controller: BrowserController,
    visible: Boolean,
    isLoading: Boolean,
    pullToRefreshEnabled: Boolean,
    showStatusBarOverlay: Boolean,
    statusBarTint: Int,
    solidStatusBarOverlay: Boolean,
    statusBarUsesDarkIcons: Boolean?,
    topChromeStatusBarDarkIcons: Boolean? = null,
    defaultStatusBarUsesDarkIcons: Boolean,
    siteTintEnabled: Boolean,
    refreshIndicatorBelowStatusBar: Boolean,
    onRefresh: () -> Unit,
    onLiveFrame: (String) -> Unit,
    onBlurTargetAttached: (BlurTarget) -> Unit,
    onBlurTargetReleased: (BlurTarget) -> Unit,
    contentObscured: Boolean,
) {
    val rootView = LocalView.current
    val useWebsiteStatusBarAppearance = showStatusBarOverlay &&
        visible &&
        !contentObscured &&
        (solidStatusBarOverlay || statusBarUsesDarkIcons != null)
    val targetStatusBarDarkIcons = when {
        topChromeStatusBarDarkIcons != null && visible -> topChromeStatusBarDarkIcons
        useWebsiteStatusBarAppearance -> statusBarUsesDarkIcons ?: defaultStatusBarUsesDarkIcons
        else -> defaultStatusBarUsesDarkIcons
    }
    LaunchedEffect(rootView, targetStatusBarDarkIcons) {
        rootView.applyStatusBarIconAppearance(targetStatusBarDarkIcons)
    }
    DisposableEffect(rootView, defaultStatusBarUsesDarkIcons) {
        onDispose {
            rootView.applyStatusBarIconAppearance(defaultStatusBarUsesDarkIcons)
        }
    }
    val browserContentBlurEnabled = browserContentBackdropCaptureEnabled() &&
        BrowserBackdropBlurRules.mode(
            engineKind = controller.browserEngineKind,
            sdkInt = Build.VERSION.SDK_INT,
        ) == BrowserBackdropBlurMode.ViewHierarchyCapture
    val density = LocalDensity.current
    val statusBarGeometry = StatusBarStaticOverlayRules.geometry(
        statusBarHeightPx = WindowInsets.statusBars.getTop(density),
        density = density.density,
    )
    val refreshIndicatorTopInsetPx = if (refreshIndicatorBelowStatusBar) {
        WindowInsets.safeDrawing.getTop(density)
    } else {
        0
    }
    val selectedTabId = controller.selectedTabId
    val engineViewRevision = controller.engineViewRevision
    var pullRefreshRequested by remember(selectedTabId) { mutableStateOf(false) }
    LaunchedEffect(selectedTabId, isLoading) {
        if (!isLoading) pullRefreshRequested = false
    }
    // V16: the page itself is pulled (BrowserPullRefreshV5.kt).
    val pullV5State = rememberV5PullRefresh(selectedTabId, isLoading, refreshIndicatorTopInsetPx)
    val currentOnRefresh by rememberUpdatedState(onRefresh)
    val currentOnLiveFrame by rememberUpdatedState(onLiveFrame)
    val currentOnBlurTargetAttached by rememberUpdatedState(onBlurTargetAttached)
    val currentOnBlurTargetReleased by rememberUpdatedState(onBlurTargetReleased)
    key(browserContentBlurEnabled) {
        AndroidView(
            factory = { context ->
                StatusBarStaticOverlayHost(
                    context = context,
                    browserContentBlurEnabled = browserContentBlurEnabled,
                    v5Pull = true,
                ).apply {
                    tag = BrowserEngineViewHostState(contentContainer)
                }
            },
            update = { hostView ->
                hostView.blurTarget?.let(currentOnBlurTargetAttached)
                hostView.alpha = if (visible) 1f else 0f
                hostView.visibility = if (contentObscured) View.INVISIBLE else View.VISIBLE
                hostView.importantForAccessibility = if (contentObscured) {
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                } else {
                    View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                }
                hostView.updateOverlay(
                    geometry = statusBarGeometry,
                    tint = statusBarTint,
                    visible = showStatusBarOverlay,
                    solid = solidStatusBarOverlay,
                )
                val canChildScrollUp = {
                    BrowserPullToRefreshRules.canChildScrollUp(controller.selectedBrowserEngineScrollMetrics())
                }
                val refresh: () -> Boolean = refresh@{
                    if (controller.selectedTabId != selectedTabId) return@refresh false
                    val canStart = BrowserPullToRefreshRules.canStart(
                        isLoading = controller.selectedTab.isLoading,
                        scrollMetrics = controller.selectedBrowserEngineScrollMetrics(),
                    )
                    if (!canStart || pullRefreshRequested) return@refresh false
                    pullRefreshRequested = true
                    currentOnRefresh()
                    true
                }
                hostView.v5PullLayout?.let { layout ->
                    pullV5State.bind(
                        layout = layout,
                        enabled = visible && !contentObscured && pullToRefreshEnabled && !isLoading,
                        topInsetPx = refreshIndicatorTopInsetPx,
                        canScrollUp = canChildScrollUp,
                        onRefresh = refresh,
                    )
                }
                if (visible) {
                    val hostState = hostView.tag as BrowserEngineViewHostState
                    val attachedView = controller.attachSelectedBrowserEngineView(
                        container = hostState.container,
                        onContentPresented = currentOnLiveFrame,
                        backdropCaptureEnabled = browserContentBlurEnabled,
                    )
                    if (attachedView != null) {
                        hostState.bind(
                            tabId = selectedTabId,
                            revision = engineViewRevision,
                            view = attachedView,
                        ) {
                            currentOnLiveFrame(it)
                        }
                    }
                }
            },
            onRelease = { hostView ->
                val hostState = hostView.tag as? BrowserEngineViewHostState
                hostState?.release()
                hostView.tag = null
                hostState?.let { controller.detachBrowserEngineView(it.container) }
                hostView.blurTarget?.let(currentOnBlurTargetReleased)
                pullV5State.unbind()
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
    V5PullRefreshOverlay(
        state = pullV5State,
        siteColorRgb = controller.selectedSiteThemeColor.takeIf { siteTintEnabled },
        privateBrowsing = controller.selectedTab.isIncognito,
        topInsetPx = refreshIndicatorTopInsetPx,
    )
}

private class BrowserEngineViewHostState(val container: FrameLayout) {
    private var boundTabId: String? = null
    private var boundRevision = -1
    private var boundView: View? = null
    private var generation = 0
    private var drawObserver: android.view.ViewTreeObserver? = null
    private var drawListener: android.view.ViewTreeObserver.OnDrawListener? = null
    private var drawCompletion: Runnable? = null
    private var drawFallback: Runnable? = null

    fun bind(
        tabId: String,
        revision: Int,
        view: View,
        reportLiveFrame: (String) -> Unit,
    ) {
        if (
            boundTabId == tabId &&
            boundRevision == revision &&
            boundView === view
        ) return
        clearCallbacks()
        boundTabId = tabId
        boundRevision = revision
        boundView = view
        val currentGeneration = ++generation
        var frameReported = false

        fun isCurrent(): Boolean =
            generation == currentGeneration &&
                boundTabId == tabId &&
                boundRevision == revision &&
                boundView === view &&
                view.parent === container

        lateinit var report: () -> Unit
        fun awaitNextDraw() {
            if (!isCurrent() || frameReported || drawListener != null) return
            val observer = view.viewTreeObserver
            var drawObserved = false
            val listener = object : android.view.ViewTreeObserver.OnDrawListener {
                override fun onDraw() {
                    if (drawObserved) return
                    drawObserved = true
                    view.post {
                        if (observer.isAlive) observer.removeOnDrawListener(this)
                        if (drawListener === this) drawListener = null
                    }
                    drawCompletion = Runnable(report)
                    view.postOnAnimation(drawCompletion)
                }
            }
            drawObserver = observer
            drawListener = listener
            observer.addOnDrawListener(listener)
            view.invalidate()
        }

        report = report@{
            if (!isCurrent() || frameReported) return@report
            frameReported = true
            clearCallbacks()
            reportLiveFrame(tabId)
        }

        awaitNextDraw()
        drawFallback = Runnable(report).also { view.postDelayed(it, 200L) }
    }

    fun release() {
        generation++
        clearCallbacks()
        boundTabId = null
        boundRevision = -1
        boundView = null
    }

    private fun clearCallbacks() {
        drawListener?.let { listener ->
            drawObserver?.takeIf { it.isAlive }?.removeOnDrawListener(listener)
        }
        drawListener = null
        drawObserver = null
        drawCompletion?.let { boundView?.removeCallbacks(it) }
        drawCompletion = null
        drawFallback?.let(container::removeCallbacks)
        drawFallback = null
    }
}

@Composable
private fun TabHandoffOverlay(
    handoff: TabHandoff,
    essentials: EssentialsController? = null,
    alpha: () -> Float,
    rootHeightPx: Float,
    bottomBarTopPx: FloatState,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { this.alpha = alpha() }
            .background(V5Theme.colors.background),
    ) {
        FullscreenTabPreviewContent(
            tab = handoff.tab,
            preview = handoff.preview,
            favicon = handoff.favicon,
            essentials = essentials,
            rootHeightPx = rootHeightPx,
            previewTopInsetPx = handoff.previewTopInsetPx,
            bottomBarTopPx = bottomBarTopPx,
        )
    }
}

@Composable
private fun TabSwitchPreview(
    tab: BrowserTab,
    preview: Bitmap?,
    favicon: Bitmap?,
    essentials: EssentialsController? = null,
    dragOffset: MutableFloatState,
    dragDirection: Int,
    travelDistance: Float,
    rootHeightPx: Float,
    previewTopInsetPx: Int,
    bottomBarTopPx: FloatState,
) {
    val density = LocalDensity.current
    val cornerSteps = remember { V5Shapes.smoothCornerSteps(V5Shapes.radiusXl) }
    val startOffset = if (dragDirection < 0) travelDistance else -travelDistance
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                val offset = dragOffset.floatValue
                val travelProgress = if (travelDistance > 0f) {
                    (offset.absoluteValue / travelDistance).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val cardProgress = (4f * travelProgress * (1f - travelProgress)).coerceIn(0f, 1f)
                translationX = startOffset + offset
                val scale = 1f - 0.03f * cardProgress
                scaleX = scale
                scaleY = scale
                shape = V5Shapes.stepShape(cornerSteps, cardProgress)
                clip = cardProgress > 0f
                shadowElevation = with(density) { (V5Spacing.space2 * cardProgress).toPx() }
            }
            .background(V5Theme.colors.background),
    ) {
        FullscreenTabPreviewContent(
            tab = tab,
            preview = preview,
            favicon = favicon,
            essentials = essentials,
            rootHeightPx = rootHeightPx,
            previewTopInsetPx = previewTopInsetPx,
            bottomBarTopPx = bottomBarTopPx,
        )
    }
}

@Composable
internal fun FullscreenTabPreviewContent(
    tab: BrowserTab,
    preview: Bitmap?,
    favicon: Bitmap?,
    rootHeightPx: Float,
    previewTopInsetPx: Int,
    bottomBarTopPx: FloatState,
    essentials: EssentialsController? = null,
    blankFavoritesAlpha: () -> Float = { 1f },
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(V5Theme.colors.background),
    ) {
        when {
            tab.isIncognito -> IncognitoTabPlaceholder()
            tab.url == BLANK_URL -> BlankTabPreview(
                profileId = tab.profileId,
                essentials = essentials,
                essentialsAlpha = blankFavoritesAlpha,
            )
            else -> {
                Box(
                    modifier = Modifier
                        .layout { measurable, constraints ->
                            val capturedHeightPx = preview
                                ?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
                                ?.let { bitmap ->
                                    constraints.maxWidth.toFloat() * bitmap.height / bitmap.width
                                }
                            val previewLayout = TabSwitchPreviewLayoutRules.resolve(
                                rootHeightPx = rootHeightPx,
                                previewTopInsetPx = previewTopInsetPx,
                                bottomBarTopPx = bottomBarTopPx.floatValue,
                                capturedHeightPx = capturedHeightPx,
                            )
                            val topInsetPx = previewLayout.topInsetPx.roundToInt()
                            val visibleHeightPx = previewLayout.visibleHeightPx.roundToInt().coerceAtLeast(0)
                            val boundedHeight = if (constraints.hasBoundedHeight) {
                                visibleHeightPx.coerceAtMost(constraints.maxHeight)
                            } else {
                                visibleHeightPx
                            }
                            val childConstraints = Constraints.fixed(
                                width = constraints.maxWidth,
                                height = boundedHeight,
                            )
                            val placeable = measurable.measure(childConstraints)
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                placeable.placeRelative(0, topInsetPx)
                            }
                        }
                        .clipToBounds(),
                ) {
                    if (preview != null && !preview.isRecycled) {
                        val previewBitmap = remember(preview) { preview.asImageBitmap() }
                        Image(
                            bitmap = previewBitmap,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                        )
                    } else {
                        TabPreviewPlaceholder(title = displayTabTitle(tab), favicon = favicon)
                    }
                }
            }
        }
    }
}

private fun Modifier.bottomBarInsetLayout(
    rootHeightPx: Float,
    bottomBarTopPx: FloatState,
): Modifier = layout { measurable, constraints ->
    val bottomBarTop = bottomBarTopPx.floatValue
    val bottomPx = if (bottomBarTop > 0f && bottomBarTop < rootHeightPx) {
        (rootHeightPx - bottomBarTop).roundToInt().coerceAtLeast(0)
    } else {
        0
    }
    val childConstraints = constraints.copy(
        minHeight = (constraints.minHeight - bottomPx).coerceAtLeast(0),
        maxHeight = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - bottomPx).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        },
    )
    val placeable = measurable.measure(childConstraints)
    layout(
        width = constraints.constrainWidth(placeable.width),
        height = constraints.constrainHeight(placeable.height + bottomPx),
    ) {
        placeable.placeRelative(0, 0)
    }
}

@Composable
private fun rootSafeDrawingPadding(
    rootView: View,
    types: Int = WindowInsetsCompat.Type.systemBars() or
        WindowInsetsCompat.Type.ime() or
        WindowInsetsCompat.Type.displayCutout(),
): PaddingValues {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val insets = ViewCompat.getRootWindowInsets(rootView)?.getInsets(types)
        ?: return PaddingValues(0.dp)
    val startPx = if (layoutDirection == LayoutDirection.Ltr) insets.left else insets.right
    val endPx = if (layoutDirection == LayoutDirection.Ltr) insets.right else insets.left
    return PaddingValues(
        start = with(density) { startPx.toDp() },
        top = with(density) { insets.top.toDp() },
        end = with(density) { endPx.toDp() },
        bottom = with(density) { insets.bottom.toDp() },
    )
}

@Composable
internal fun BlankTabPreview(
    profileId: String,
    essentials: EssentialsController? = null,
    essentialsAlpha: () -> Float,
) {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val rootView = LocalView.current
    val rootSafeDrawingPadding = rootSafeDrawingPadding(rootView)
    val rootSystemBarsPadding = rootSafeDrawingPadding(
        rootView = rootView,
        types = WindowInsetsCompat.Type.systemBars(),
    )
    val sourceWidthPx = TabOverviewHeroRules.blankPreviewSourceExtentPx(
        rootViewExtentPx = rootView.width,
        configurationExtentPx = with(density) { configuration.screenWidthDp.dp.toPx() },
    )
    val sourceHeightPx = TabOverviewHeroRules.blankPreviewSourceExtentPx(
        rootViewExtentPx = rootView.height,
        configurationExtentPx = with(density) { configuration.screenHeightDp.dp.toPx() },
    )
    val sourceWidth = with(density) { sourceWidthPx.toDp() }
    val sourceHeight = with(density) { sourceHeightPx.toDp() }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clearAndSetSemantics { },
    ) {
        val targetWidthPx = with(density) { maxWidth.toPx() }
        val targetHeightPx = with(density) { maxHeight.toPx() }
        val scale = (targetWidthPx / sourceWidthPx).coerceIn(0.01f, 1f)
        val previewLayout = TabOverviewHeroRules.cardPreviewLayout(
            rootWidthPx = sourceWidthPx,
            rootHeightPx = sourceHeightPx,
            targetWidthPx = targetWidthPx,
            targetHeightPx = targetHeightPx,
            cropTopFraction = PREVIEW_CROP_TOP_FRACTION,
        )
        Box(
            modifier = Modifier
                .wrapContentSize(align = Alignment.TopStart, unbounded = true)
                .size(sourceWidth, sourceHeight)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationY = -previewLayout.sourceTopPx * scale
                    transformOrigin = TransformOrigin(0f, 0f)
                },
        ) {
            // While tabs are swiped, a new tab next door previews as the v5 page it opens to.
            BrowserNewTabV5(
                essentials = essentials?.entriesFor(profileId).orEmpty(),
                essentialIcons = essentials?.iconsByUrl.orEmpty(),
                onOpenEssential = {},
                editor = null,
                profileLabel = null,
                profileIconKey = null,
                recentTabs = emptyList(),
                recentTabFavicons = emptyMap(),
                onRecentTab = {},
                protection = null,
                contentPadding = PaddingValues(
                    top = rootSafeDrawingPadding.calculateTopPadding(),
                    bottom = rootSafeDrawingPadding.calculateBottomPadding(),
                ),
            )
        }
    }
}

internal data class ViewportGestureTransform(
    val scale: Float,
    val translationX: Float,
    val translationY: Float,
    val cornerFraction: Float,
)

internal fun composeViewportGestureTransform(
    dragOffsetPx: Float,
    travelDistancePx: Float,
    hasAdjacentTab: Boolean,
    overviewProgress: Float,
    viewportHeightPx: Float,
    dockAtTop: Boolean = false,
): ViewportGestureTransform {
    val travelProgress = if (travelDistancePx > 0f) {
        (dragOffsetPx.absoluteValue / travelDistancePx).coerceIn(0f, 1f)
    } else {
        0f
    }
    val cardProgress = if (hasAdjacentTab) {
        (4f * travelProgress * (1f - travelProgress)).coerceIn(0f, 1f)
    } else {
        0f
    }
    val overview = overviewProgress.coerceIn(0f, 1f)
    val swipeScale = 1f - SWIPE_CARD_SCALE_DROP * cardProgress
    val overviewScale = 1f - (1f - V5Motion.OVERVIEW_CARD_START_SCALE) * overview
    val liftDirection = if (dockAtTop) 1f else -1f
    return ViewportGestureTransform(
        scale = swipeScale * overviewScale,
        translationX = dragOffsetPx,
        translationY = liftDirection * viewportHeightPx * OVERVIEW_GESTURE_LIFT_FRACTION * overview,
        cornerFraction = maxOf(cardProgress, overview),
    )
}

private const val SWIPE_CARD_SCALE_DROP = 0.03f
private const val OVERVIEW_GESTURE_LIFT_FRACTION = 0.04f
