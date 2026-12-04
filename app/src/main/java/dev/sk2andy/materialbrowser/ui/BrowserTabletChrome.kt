/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.ui

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.BLANK_URL
import dev.sk2andy.materialbrowser.browser.BrowserController
import dev.sk2andy.materialbrowser.browser.BrowserTab
import dev.sk2andy.materialbrowser.browser.DistractionAction
import dev.sk2andy.materialbrowser.browser.DistractionPickingStep
import dev.sk2andy.materialbrowser.browser.SiteConnectionRules
import dev.sk2andy.materialbrowser.browser.permissions.PermissionOrigin
import dev.sk2andy.materialbrowser.data.V5BarPosition
import dev.sk2andy.materialbrowser.reader.ReaderStudioSessionRules
import dev.sk2andy.materialbrowser.ui.theme.rememberSystemHighContrast
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTint
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTintSetting
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTints
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type
import dev.sk2andy.materialbrowser.ui.theme.v5.V5WindowSizeClass
import dev.sk2andy.materialbrowser.ui.theme.v5.VolaV5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.performV5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.rememberV5Preference
import dev.sk2andy.materialbrowser.ui.theme.v5.rememberV5WindowSizeClass
import dev.sk2andy.materialbrowser.ui.v5.V5BarState
import dev.sk2andy.materialbrowser.ui.v5.V5CommandNotice
import dev.sk2andy.materialbrowser.ui.v5.V5CommandNoticeAccessory
import dev.sk2andy.materialbrowser.ui.v5.V5DistractionChoice
import dev.sk2andy.materialbrowser.ui.v5.V5DistractionsPanel
import dev.sk2andy.materialbrowser.ui.v5.V5TabletBarState
import dev.sk2andy.materialbrowser.ui.v5.V5TabletLayoutRules
import dev.sk2andy.materialbrowser.ui.v5.V5TabletSidebar
import dev.sk2andy.materialbrowser.ui.v5.V5TabletSidebarGroup
import dev.sk2andy.materialbrowser.ui.v5.V5TabletSidebarProfile
import dev.sk2andy.materialbrowser.ui.v5.V5TabletTabItem
import dev.sk2andy.materialbrowser.ui.v5.V5TabletTopChrome

@Immutable
internal data class BrowserChromeLayoutState(
    val windowSizeClass: V5WindowSizeClass,
    val tabletChromeVisible: Boolean,
    val compactBarAtTop: Boolean,
    val dockSidebarBesideContent: Boolean,
) {
    val topChromeCoversStatusBar: Boolean
        get() = tabletChromeVisible || compactBarAtTop
}

@Stable
internal class BrowserTabletChromeState(
    private val sidebarOpenState: MutableState<Boolean>,
) {
    var sidebarOpen: Boolean
        get() = sidebarOpenState.value
        set(value) {
            sidebarOpenState.value = value
        }
    var menuExpanded by mutableStateOf(false)
    var profileSheetVisible by mutableStateOf(false)
    var groupSheetTarget by mutableStateOf<TabGroupSheetTarget?>(null)
    var contentHeightPx by mutableFloatStateOf(0f)
    var topChromeBottomPx by mutableFloatStateOf(0f)
    val compactTopBarBottomPx = mutableFloatStateOf(Float.NaN)

    fun viewportHeightPx(chromeLayout: BrowserChromeLayoutState, fallbackPx: Float): Float =
        if (chromeLayout.tabletChromeVisible && contentHeightPx > 0f) contentHeightPx else fallbackPx

    fun dismissOverlays(dockSidebarBesideContent: Boolean = false) {
        menuExpanded = false
        profileSheetVisible = false
        groupSheetTarget = null
        if (!dockSidebarBesideContent) {
            sidebarOpen = false
        }
    }
}

@Composable
internal fun rememberBrowserChromeLayoutState(
    controller: BrowserController,
    hideBrowserChrome: Boolean,
): BrowserChromeLayoutState {
    val windowSizeClass = rememberV5WindowSizeClass()
    val tabletChromeVisible = V5TabletLayoutRules.showsTabletChrome(
        windowSizeClass = windowSizeClass,
        hideBrowserChrome = hideBrowserChrome,
    )
    val compactBarAtTop = !tabletChromeVisible &&
        !hideBrowserChrome &&
        controller.appearanceSettings.v5BarPosition == V5BarPosition.Top
    return BrowserChromeLayoutState(
        windowSizeClass = windowSizeClass,
        tabletChromeVisible = tabletChromeVisible,
        compactBarAtTop = compactBarAtTop,
        dockSidebarBesideContent = V5TabletLayoutRules.docksSidebarBesideContent(windowSizeClass),
    )
}

@Composable
internal fun rememberBrowserNewTabTopInsetOverride(
    layout: BrowserChromeLayoutState,
): Dp? {
    if (layout.tabletChromeVisible) return 0.dp
    if (!layout.compactBarAtTop) return null
    val density = LocalDensity.current
    val safeTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val barDp = if (density.fontScale >= V5Type.LARGE_FONT_SCALE) V5Sizes.barLargeFont else V5Sizes.bar
    return safeTop + barDp + V5Spacing.hairline + V5Sizes.barProgress
}

@Composable
internal fun rememberBrowserTabletChromeState(
    windowSizeClass: V5WindowSizeClass,
): BrowserTabletChromeState {
    val defaultOpen = V5TabletLayoutRules.defaultSidebarOpen(windowSizeClass)
    val sidebarOpenState = rememberSaveable(windowSizeClass.widthSizeClass) {
        mutableStateOf(defaultOpen)
    }
    return remember(sidebarOpenState) {
        BrowserTabletChromeState(sidebarOpenState = sidebarOpenState)
    }
}

@Composable
private fun rememberTabletTintAndBarState(
    controller: BrowserController,
    selectedTab: BrowserTab,
    tabletState: BrowserTabletChromeState,
    showsTabStrip: Boolean,
): Pair<V5TabletBarState, V5SiteTint> {
    val darkShell = MaterialTheme.colorScheme.background.luminance() < DARK_LUMINANCE
    val permissionActivityVisible = controller.hasPermissionActivity(selectedTab.id)
    val stackController = controller.tabStackController
    val untitledProfile = stringResource(R.string.v5_profile_untitled)
    val faviconCache = remember { HashMap<Bitmap, ImageBitmap>() }
    val activeBitmaps = controller.favicons.values.toSet()
    faviconCache.keys.retainAll(activeBitmaps)
    fun bitmapFor(tabId: String): ImageBitmap? =
        controller.favicons[tabId]?.takeUnless(Bitmap::isRecycled)?.let { bitmap ->
            faviconCache.getOrPut(bitmap) { bitmap.asImageBitmap() }
        }

    val barState = V5BarState(
        tabId = selectedTab.id,
        domain = if (selectedTab.url == BLANK_URL) {
            null
        } else {
            dev.sk2andy.materialbrowser.ui.v5.v5BarDomain(selectedTab.url)
                ?: dev.sk2andy.materialbrowser.browser.AddressResolver.displayText(selectedTab.url)
        },
        isLoading = selectedTab.isLoading,
        progress = selectedTab.progress / PROGRESS_MAX,
        tabCount = controller.activeTabs.size,
        siteAvailable = PermissionOrigin.normalize(selectedTab.url) != null,
        permissionActivity = permissionActivityVisible,
        connectionKind = SiteConnectionRules.kind(
            pageUrl = selectedTab.url,
            isLoading = selectedTab.isLoading,
            hasError = selectedTab.error != null || selectedTab.failureKind != null,
        ),
        blockedCount = selectedTab.blockedCount,
        readerAvailable = controller.selectedReaderAvailable &&
            ReaderStudioSessionRules.isSupportedSource(selectedTab.url),
        hidesItems = controller.hiddenDistractions.hiddenCount(selectedTab) > 0,
        isPrivate = selectedTab.isIncognito,
    )
    val tabItems = controller.activeTabs.map { tab ->
        val stack = stackController.stackFor(tab.id)
        V5TabletTabItem(
            id = tab.id,
            title = displayTabTitle(tab),
            favicon = bitmapFor(tab.id),
            selected = tab.id == controller.selectedTabId,
            isPinned = tab.isPinned,
            isPrivate = tab.isIncognito,
            groupName = stack?.name,
            groupTile = stack?.color?.v5Tile(),
        )
    }
    val groups = stackController.activeStacks.map { stack ->
        V5TabletSidebarGroup(
            id = stack.id,
            name = stack.name,
            tile = stack.color.v5Tile(),
            collapsed = stack.isCollapsed,
            tabIds = stack.tabIds,
        )
    }
    val profiles = if (controller.profilesEnabled) {
        V5ProfileRules.items(
            profiles = controller.profiles,
            tabs = controller.tabs.filterNot(BrowserTab::isIncognito),
            activeProfileId = controller.activeProfileId,
            lockedProfileIds = controller.lockedProfileIds,
            untitled = untitledProfile,
        ).map { item ->
            V5TabletSidebarProfile(
                id = item.id,
                name = item.name,
                icon = item.icon,
                accent = item.accent,
                tabCount = item.tabCount,
                active = item.active,
                locked = item.locked,
            )
        }
    } else {
        emptyList()
    }
    val uiState = V5TabletBarState(
        barState = barState,
        canGoBack = selectedTab.canGoBack,
        canGoForward = selectedTab.canGoForward,
        tabs = tabItems,
        groups = groups,
        profiles = profiles,
        sidebarOpen = tabletState.sidebarOpen,
        showsTabStrip = showsTabStrip,
    )
    val siteTint by rememberV5Preference(V5SiteTintSetting)
    val siteColor = controller.selectedSiteThemeColor
        ?.takeIf { siteTint }
        ?.takeUnless {
            selectedTab.isIncognito ||
                selectedTab.url == BLANK_URL ||
                selectedTab.error != null ||
                selectedTab.failureKind != null
        }
    val highContrast = rememberSystemHighContrast()
    val tint = remember(siteColor, darkShell, selectedTab.isIncognito, controller.v5Accent, highContrast) {
        val base = when {
            selectedTab.isIncognito -> dev.sk2andy.materialbrowser.ui.theme.v5.V5Colors.privateBrowsing()
            darkShell -> dev.sk2andy.materialbrowser.ui.theme.v5.V5Colors.dark(controller.v5Accent)
            else -> dev.sk2andy.materialbrowser.ui.theme.v5.V5Colors.light(controller.v5Accent)
        }
        val baseColors = if (highContrast) {
            with(dev.sk2andy.materialbrowser.ui.theme.v5.V5Colors) { base.highContrast() }
        } else {
            base
        }
        V5SiteTints.of(siteColor, baseColors.chrome, baseColors.label)
    }
    return uiState to tint
}

@Composable
private fun BrowserTabletTopBarHost(
    controller: BrowserController,
    selectedTab: BrowserTab,
    tabletState: BrowserTabletChromeState,
    uiState: V5TabletBarState,
    tint: V5SiteTint,
    commandFeedback: AddressCommandFeedback?,
    onAddress: () -> Unit,
    onTabs: () -> Unit,
    onNewTab: () -> Unit,
    onDownloads: () -> Unit,
    onPrivacyXRay: () -> Unit,
    onReaderStudio: () -> Unit,
) {
    val darkShell = MaterialTheme.colorScheme.background.luminance() < DARK_LUMINANCE
    val downloadRing = rememberDownloadRing(controller)
    val view = LocalView.current
    VolaV5Theme(dark = darkShell, accent = controller.v5Accent, privateBrowsing = selectedTab.isIncognito) {
        val accentArgb = V5Theme.colors.accent.toArgb()
        V5TabletTopChrome(
            state = uiState,
            tint = tint,
            onToggleSidebar = { tabletState.sidebarOpen = !tabletState.sidebarOpen },
            onBack = controller::goBack,
            onForward = controller::goForward,
            onAddress = onAddress,
            onShield = onPrivacyXRay,
            onReloadOrStop = { if (selectedTab.isLoading) controller.stopLoading() else controller.reload() },
            onRead = onReaderStudio,
            onHidden = {
                controller.closeFindInPage()
                if (!controller.hiddenDistractions.startPicking(selectedTab, accentArgb)) {
                    view.performV5Haptic(V5Haptic.Reject)
                }
            },
            onNewTab = onNewTab,
            onTabs = onTabs,
            onSelectTab = controller::selectTab,
            onCloseTab = controller::closeTabFromUser,
            onTabLongPress = { tabId ->
                controller.closeFindInPage()
                tabletState.groupSheetTarget = TabGroupSheetTarget.Move(tabId)
            },
            onTopChromeBounds = { bounds ->
                tabletState.topChromeBottomPx = bounds.bottom
                controller.setPreviewContentBottomInWindowPx(0)
            },
            menuButton = {
                DownloadsMenuButton(
                    downloads = downloadRing,
                    ink = if (!tint.neutral) tint.onTint else V5Theme.colors.accent,
                    onClick = {
                        controller.closeFindInPage()
                        tabletState.menuExpanded = true
                    },
                )
            },
            accessory = {
                Column {
                    V5CommandNoticeAccessory(
                        commandFeedback?.let { feedback ->
                            V5CommandNotice(
                                text = feedback.localizedText(),
                                rejected = feedback.tone == AddressCommandFeedbackTone.Reject,
                            )
                        },
                    )
                    BrowserTranslatedAccessory(controller = controller, tab = selectedTab)
                    BrowserListenAccessory(selectedTabPrivate = selectedTab.isIncognito)
                    BrowserDownloadNoticeAccessory(
                        downloads = downloadRing,
                        selectedTabPrivate = selectedTab.isIncognito,
                        onDownloads = onDownloads,
                    )
                }
            },
        )
    }
}

@Composable
private fun BrowserTabletSidebarHost(
    controller: BrowserController,
    selectedTab: BrowserTab,
    tabletState: BrowserTabletChromeState,
    uiState: V5TabletBarState,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val darkShell = MaterialTheme.colorScheme.background.luminance() < DARK_LUMINANCE
    VolaV5Theme(dark = darkShell, accent = controller.v5Accent, privateBrowsing = selectedTab.isIncognito) {
        V5TabletSidebar(
            state = uiState,
            onCloseSidebar = { tabletState.sidebarOpen = false },
            onSelectProfile = { profileId ->
                if (profileId != controller.activeProfileId || controller.isActiveProfileLocked) {
                    controller.requestProfileSelection(profileId) {}
                }
            },
            onManageProfiles = {
                controller.closeFindInPage()
                tabletState.profileSheetVisible = true
            },
            onToggleGroup = controller.tabStackController::toggleCollapsed,
            onGroupLongPress = { groupId ->
                controller.closeFindInPage()
                tabletState.groupSheetTarget = TabGroupSheetTarget.Edit(groupId)
            },
            onSelectTab = controller::selectTab,
            onCloseTab = controller::closeTabFromUser,
            onTabLongPress = { tabId ->
                controller.closeFindInPage()
                tabletState.groupSheetTarget = TabGroupSheetTarget.Move(tabId)
            },
            onNewTab = onNewTab,
            onNewPrivateTab = onNewPrivateTab.takeIf { controller.canOpenLinkInPrivate },
            modifier = modifier,
        )
    }
}

@Composable
internal fun BrowserTabletWorkspace(
    controller: BrowserController,
    selectedTab: BrowserTab,
    chromeLayout: BrowserChromeLayoutState,
    tabletState: BrowserTabletChromeState,
    commandFeedback: AddressCommandFeedback?,
    onAddress: () -> Unit,
    onTabs: () -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onDownloads: () -> Unit,
    onPrivacyXRay: () -> Unit,
    onReaderStudio: () -> Unit,
    modalCovered: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val showsTabStrip = chromeLayout.windowSizeClass.showsTabletTabStrip
    LaunchedEffect(
        tabletState,
        chromeLayout.tabletChromeVisible,
        chromeLayout.dockSidebarBesideContent,
        controller.findInPageState != null,
        modalCovered,
    ) {
        if (!chromeLayout.tabletChromeVisible || controller.findInPageState != null || modalCovered) {
            tabletState.dismissOverlays(dockSidebarBesideContent = chromeLayout.dockSidebarBesideContent)
        }
    }
    val tabletChromeModel = if (chromeLayout.tabletChromeVisible) {
        rememberTabletTintAndBarState(
            controller = controller,
            selectedTab = selectedTab,
            tabletState = tabletState,
            showsTabStrip = showsTabStrip,
        )
    } else {
        null
    }
    Column(modifier) {
        if (tabletChromeModel != null) {
            val (uiState, tint) = tabletChromeModel
            BrowserTabletTopBarHost(
                controller = controller,
                selectedTab = selectedTab,
                tabletState = tabletState,
                uiState = uiState,
                tint = tint,
                commandFeedback = commandFeedback,
                onAddress = onAddress,
                onTabs = onTabs,
                onNewTab = onNewTab,
                onDownloads = onDownloads,
                onPrivacyXRay = onPrivacyXRay,
                onReaderStudio = onReaderStudio,
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Row(Modifier.fillMaxSize()) {
                if (tabletChromeModel != null && chromeLayout.dockSidebarBesideContent) {
                    BrowserTabletSidebarHost(
                        controller = controller,
                        selectedTab = selectedTab,
                        tabletState = tabletState,
                        uiState = tabletChromeModel.first,
                        onNewTab = onNewTab,
                        onNewPrivateTab = onNewPrivateTab,
                    )
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onSizeChanged { tabletState.contentHeightPx = it.height.toFloat() },
                ) {
                    content()
                }
            }
            val scrimMoves = V5Motion.rememberAnimationsEnabled()
            val darkShell = MaterialTheme.colorScheme.background.luminance() < DARK_LUMINANCE
            androidx.compose.animation.AnimatedVisibility(
                visible = chromeLayout.tabletChromeVisible &&
                    !chromeLayout.dockSidebarBesideContent &&
                    tabletState.sidebarOpen,
                enter = fadeIn(if (scrimMoves) V5Motion.effects.spec<Float>() else V5Motion.reducedFade<Float>()),
                exit = fadeOut(if (scrimMoves) V5Motion.effects.spec<Float>() else V5Motion.reducedFade<Float>()),
            ) {
                VolaV5Theme(dark = darkShell, accent = controller.v5Accent, privateBrowsing = selectedTab.isIncognito) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(V5Theme.colors.scrim)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = { tabletState.sidebarOpen = false },
                            ),
                    )
                }
            }
            if (tabletChromeModel != null && !chromeLayout.dockSidebarBesideContent) {
                BackHandler(enabled = tabletState.sidebarOpen && !modalCovered) { tabletState.sidebarOpen = false }
                BrowserTabletSidebarHost(
                    controller = controller,
                    selectedTab = selectedTab,
                    tabletState = tabletState,
                    uiState = tabletChromeModel.first,
                    onNewTab = onNewTab,
                    onNewPrivateTab = onNewPrivateTab,
                    modifier = Modifier.align(Alignment.TopStart),
                )
            }
        }
    }
}

@Composable
internal fun BoxScope.BrowserTabletOverlayHost(
    controller: BrowserController,
    selectedTab: BrowserTab,
    tabletState: BrowserTabletChromeState,
    showsTabStrip: Boolean,
    actions: V5MenuActions,
    modalCovered: Boolean = false,
) {
    val darkShell = MaterialTheme.colorScheme.background.luminance() < DARK_LUMINANCE
    val downloadRing = rememberDownloadRing(controller)
    val topBarClearance = if (showsTabStrip) {
        V5Sizes.tabletBar + maxOf(V5Sizes.tabletTabStrip, V5Sizes.touchTarget) + V5Sizes.barProgress + V5Spacing.hairline
    } else {
        V5Sizes.tabletBar + V5Sizes.barProgress + V5Spacing.hairline
    }
    VolaV5Theme(dark = darkShell, accent = controller.v5Accent, privateBrowsing = selectedTab.isIncognito) {
        BrowserPageMenuV5(
            controller = controller,
            tab = selectedTab,
            visible = tabletState.menuExpanded,
            actions = actions,
            onDismiss = { tabletState.menuExpanded = false },
            downloads = downloadRing.progress,
        )
        BrowserTabGroupSheetsV5(
            controller = controller,
            target = tabletState.groupSheetTarget,
            onTargetChange = { tabletState.groupSheetTarget = it },
        )
        BrowserProfileSheetV5(
            controller = controller,
            visible = tabletState.profileSheetVisible,
            onDismiss = { tabletState.profileSheetVisible = false },
        )
        val distractions = controller.hiddenDistractions
        val picking = distractions.pickingTabId == selectedTab.id
        BackHandler(enabled = picking && !modalCovered) { distractions.stopPicking() }
        val hasMeasuredTopChrome = tabletState.topChromeBottomPx > 0f
        val measuredTopClearance = with(LocalDensity.current) { tabletState.topChromeBottomPx.toDp() }
        V5DistractionsPanel(
            visible = picking,
            site = dev.sk2andy.materialbrowser.ui.v5.v5BarDomain(selectedTab.url) ?: selectedTab.url,
            privateTab = selectedTab.isIncognito,
            hasHidden = picking && distractions.hiddenCount(selectedTab) > 0,
            canUndo = distractions.canUndo,
            step = distractions.pickingStep,
            onUndo = distractions::undoLastHide,
            onShowHidden = { distractions.showAll(selectedTab) },
            onDone = distractions::stopPicking,
            includeStatusBarPadding = !hasMeasuredTopChrome,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = if (hasMeasuredTopChrome) measuredTopClearance else topBarClearance),
        )
        V5DistractionChoice(
            visible = picking && distractions.pickingStep == DistractionPickingStep.Selected,
            canPickLarger = distractions.canPickLarger,
            onHide = { distractions.act(DistractionAction.Hide) },
            onLarger = { distractions.act(DistractionAction.Larger) },
            onCancel = { distractions.act(DistractionAction.Cancel) },
            bottomBarPresent = false,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        BrowserTranslateOfferV5(
            controller = controller,
            tab = selectedTab,
            bottomBarPresent = false,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

private const val DARK_LUMINANCE = 0.5f
private const val PROGRESS_MAX = 100f
