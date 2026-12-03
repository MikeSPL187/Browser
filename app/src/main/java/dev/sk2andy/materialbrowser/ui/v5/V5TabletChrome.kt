/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.AddressBarControlRules
import dev.sk2andy.materialbrowser.ui.AddressBarTestTags
import dev.sk2andy.materialbrowser.ui.theme.v5.SmoothCornerShape
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Accent
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTint
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Tile
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type.tabular
import dev.sk2andy.materialbrowser.ui.theme.v5.V5WidthSizeClass
import dev.sk2andy.materialbrowser.ui.theme.v5.V5WindowSizeClass
import dev.sk2andy.materialbrowser.ui.theme.v5.performV5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.v5IconSize
import kotlinx.coroutines.launch

object V5TabletTestTags {
    const val TopChrome = "v5_tablet_top_chrome"
    const val SidebarToggle = "v5_tablet_sidebar_toggle"
    const val Back = "v5_tablet_back"
    const val Forward = "v5_tablet_forward"
    const val NewTab = "v5_tablet_new_tab"
    const val TabStrip = "v5_tablet_tab_strip"
    const val Sidebar = "v5_tablet_sidebar"
    fun stripTab(id: String) = "v5_tablet_strip_tab:$id"
    fun stripTabClose(id: String) = "v5_tablet_strip_close:$id"
    fun sidebarTab(id: String) = "v5_tablet_sidebar_tab:$id"
    fun sidebarGroup(id: String) = "v5_tablet_sidebar_group:$id"
    fun sidebarProfile(id: String) = "v5_tablet_sidebar_profile:$id"
}

/** Pure layout rules for Medium/Expanded tablet and unfolded foldable chrome. */
object V5TabletLayoutRules {
    private const val MIN_MEDIUM_TAB_COLUMNS = 3
    private const val MIN_EXPANDED_TAB_COLUMNS = 4
    private const val MEDIUM_NEW_TAB_COLUMNS = 5
    private const val EXPANDED_NEW_TAB_COLUMNS = 6

    fun showsTabletChrome(windowSizeClass: V5WindowSizeClass, hideBrowserChrome: Boolean): Boolean =
        windowSizeClass.isTabletLayout && !hideBrowserChrome

    fun defaultSidebarOpen(windowSizeClass: V5WindowSizeClass): Boolean =
        windowSizeClass.showsTabletSidebarByDefault

    fun docksSidebarBesideContent(windowSizeClass: V5WindowSizeClass): Boolean =
        windowSizeClass.isTabletLayout && windowSizeClass.widthSizeClass == V5WidthSizeClass.Expanded

    fun pageMarginDp(widthDp: Float): Float =
        if (V5WindowSizeClass.widthClassFor(widthDp) == V5WidthSizeClass.Compact) {
            V5Spacing.marginPhone.value
        } else {
            V5Spacing.marginTablet.value
        }

    fun newTabPinnedColumns(widthDp: Float): Int = when (V5WindowSizeClass.widthClassFor(widthDp)) {
        V5WidthSizeClass.Compact -> V5Sizes.PINNED_COLUMNS
        V5WidthSizeClass.Medium -> MEDIUM_NEW_TAB_COLUMNS
        V5WidthSizeClass.Expanded -> EXPANDED_NEW_TAB_COLUMNS
    }

    fun overviewColumns(
        availableWidthDp: Float,
        windowWidthDp: Float,
        minCardWidthDp: Float,
        gapDp: Float,
    ): Int {
        val safeMinCard = minCardWidthDp.coerceAtLeast(1f)
        val safeGap = gapDp.coerceAtLeast(0f)
        val safeAvailable = availableWidthDp.coerceAtLeast(0f)
        val fitted = ((safeAvailable + safeGap) / (safeMinCard + safeGap)).toInt()
        return when (V5WindowSizeClass.widthClassFor(windowWidthDp)) {
            V5WidthSizeClass.Compact -> maxOf(V5Sizes.TAB_COLUMNS_PHONE, fitted)
            V5WidthSizeClass.Medium -> maxOf(MIN_MEDIUM_TAB_COLUMNS, fitted)
            V5WidthSizeClass.Expanded -> maxOf(MIN_EXPANDED_TAB_COLUMNS, fitted)
        }
    }

    fun topChromeHeightDp(showsTabStrip: Boolean): Float =
        V5Sizes.tabletBar.value + (if (showsTabStrip) V5Sizes.tabletTabStrip.value else 0f) +
            V5Sizes.barProgress.value + V5Spacing.hairline.value
}

@Immutable
internal data class V5TabletTabItem(
    val id: String,
    val title: String,
    val favicon: ImageBitmap?,
    val selected: Boolean,
    val isPinned: Boolean,
    val isPrivate: Boolean,
    val groupName: String? = null,
    val groupTile: V5Tile? = null,
)

@Immutable
internal data class V5TabletSidebarGroup(
    val id: String,
    val name: String,
    val tile: V5Tile,
    val collapsed: Boolean,
    val tabIds: List<String>,
)

@Immutable
internal data class V5TabletSidebarProfile(
    val id: String,
    val name: String,
    val icon: ImageVector,
    val accent: V5Accent,
    val tabCount: Int?,
    val active: Boolean,
    val locked: Boolean = false,
)

@Immutable
internal data class V5TabletBarState(
    val barState: V5BarState,
    val canGoBack: Boolean,
    val canGoForward: Boolean,
    val tabs: List<V5TabletTabItem>,
    val groups: List<V5TabletSidebarGroup>,
    val profiles: List<V5TabletSidebarProfile>,
    val sidebarOpen: Boolean,
    val showsTabStrip: Boolean,
)

/**
 * Safari iPadOS / Zen-inspired tablet top chrome: [V5Sizes.tabletBar] (52 dp) unified navigation
 * bar with sidebar toggle, Back/Forward, centered address capsule, New Tab, Tabs Overview and
 * Page Menu, followed by a [V5Sizes.tabletTabStrip] (40 dp) scrollable horizontal tab strip.
 */
@Composable
internal fun V5TabletTopChrome(
    state: V5TabletBarState,
    tint: V5SiteTint,
    onToggleSidebar: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onAddress: () -> Unit,
    onShield: () -> Unit,
    onReloadOrStop: () -> Unit,
    onRead: () -> Unit,
    onHidden: () -> Unit,
    onNewTab: () -> Unit,
    onTabs: () -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onTabLongPress: (String) -> Unit,
    onTopChromeBounds: (Rect) -> Unit,
    menuButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    accessory: (@Composable () -> Unit)? = null,
) {
    val colors = V5Theme.colors
    val animatedContainer = animateColorAsState(
        targetValue = tint.container,
        animationSpec = if (V5Motion.rememberAnimationsEnabled()) V5Motion.effects.spec() else V5Motion.reducedFade(),
        label = "v5 tablet bar tint",
    )
    val tintState = rememberUpdatedState(tint)
    val adjacentTintState = rememberUpdatedState<V5SiteTint?>(null)
    val swipeFractionState = rememberUpdatedState<() -> Float>({ 0f })
    val themeColorsState = rememberUpdatedState(colors)
    val barColors = remember(animatedContainer) {
        V5BarColorState(
            animatedContainer = animatedContainer,
            tintState = tintState,
            adjacentTintState = adjacentTintState,
            swipeFractionState = swipeFractionState,
            themeColorsState = themeColorsState,
        )
    }
    Column(
        modifier
            .fillMaxWidth()
            .onGloballyPositioned { coordinates -> onTopChromeBounds(coordinates.boundsInRoot()) }
            .drawBehind { drawRect(barColors.container) }
            .testTag(V5TabletTestTags.TopChrome),
    ) {
        CompositionLocalProvider(
            LocalV5BarColors provides barColors,
            LocalContentColor provides barColors.onTint,
        ) {
            Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars))
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(V5SafeSides),
            ) {
                TabletAddressRow(
                    state = state,
                    tint = tint,
                    barColors = barColors,
                    onToggleSidebar = onToggleSidebar,
                    onBack = onBack,
                    onForward = onForward,
                    onAddress = onAddress,
                    onShield = onShield,
                    onReloadOrStop = onReloadOrStop,
                    onRead = onRead,
                    onHidden = onHidden,
                    onNewTab = onNewTab,
                    onTabs = onTabs,
                    menuButton = menuButton,
                )
                if (state.showsTabStrip) {
                    TabletTabStrip(
                        tabs = state.tabs,
                        barColors = barColors,
                        onSelectTab = onSelectTab,
                        onCloseTab = onCloseTab,
                        onTabLongPress = onTabLongPress,
                        onNewTab = onNewTab,
                    )
                }
                accessory?.invoke()
            }
            TabletLoadingLine(visible = state.barState.isLoading, progress = state.barState.progress)
            Box(Modifier.fillMaxWidth().height(V5Spacing.hairline).background(colors.edge))
        }
    }
}

@Composable
private fun TabletAddressRow(
    state: V5TabletBarState,
    tint: V5SiteTint,
    barColors: V5BarColorState,
    onToggleSidebar: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onAddress: () -> Unit,
    onShield: () -> Unit,
    onReloadOrStop: () -> Unit,
    onRead: () -> Unit,
    onHidden: () -> Unit,
    onNewTab: () -> Unit,
    onTabs: () -> Unit,
    menuButton: @Composable () -> Unit,
) {
    val view = LocalView.current
    val barState = state.barState
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = V5Sizes.tabletBar)
            .padding(horizontal = V5Spacing.marginTablet, vertical = V5Spacing.space1),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space1),
    ) {
        IconButton(
            onClick = {
                view.performV5Haptic(if (state.sidebarOpen) V5Haptic.ToggleOff else V5Haptic.ToggleOn)
                onToggleSidebar()
            },
            modifier = Modifier
                .clip(V5Theme.shapes.full)
                .then(if (state.sidebarOpen) Modifier.drawBehind { drawRect(barColors.field) } else Modifier)
                .testTag(V5TabletTestTags.SidebarToggle),
        ) {
            Icon(
                imageVector = VolaIcons.TableChart,
                contentDescription = stringResource(
                    if (state.sidebarOpen) R.string.v5_tablet_sidebar_hide else R.string.v5_tablet_sidebar_show,
                ),
                tint = if (state.sidebarOpen && tint.neutral) V5Theme.colors.accent else barColors.onTint,
            )
        }
        IconButton(
            onClick = onBack,
            enabled = state.canGoBack,
            modifier = Modifier.testTag(V5TabletTestTags.Back),
        ) {
            Icon(
                imageVector = VolaIcons.ArrowBack,
                contentDescription = stringResource(R.string.action_back),
                tint = if (state.canGoBack) barColors.onTint else barColors.onTintSecondary,
            )
        }
        IconButton(
            onClick = onForward,
            enabled = state.canGoForward,
            modifier = Modifier.testTag(V5TabletTestTags.Forward),
        ) {
            Icon(
                imageVector = VolaIcons.ArrowForward,
                contentDescription = stringResource(R.string.action_forward),
                tint = if (state.canGoForward) barColors.onTint else barColors.onTintSecondary,
            )
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            TabletAddressCapsule(
                state = barState,
                barColors = barColors,
                onAddress = onAddress,
                onShield = onShield,
                onReloadOrStop = onReloadOrStop,
                onRead = onRead,
                onHidden = onHidden,
                modifier = Modifier
                    .widthIn(max = V5Sizes.wideColumnMax)
                    .fillMaxWidth(),
            )
        }
        IconButton(
            onClick = onNewTab,
            modifier = Modifier.testTag(V5TabletTestTags.NewTab),
        ) {
            Icon(
                imageVector = VolaIcons.Add,
                contentDescription = stringResource(R.string.cd_new_tab),
                tint = barColors.onTint,
            )
        }
        TabletTabsButton(tabCount = barState.tabCount, barColors = barColors, onClick = onTabs)
        Box(
            Modifier
                .size(V5Sizes.touchTarget)
                .clip(V5Theme.shapes.full),
            contentAlignment = Alignment.Center,
        ) {
            menuButton()
        }
    }
}

@Composable
private fun TabletAddressCapsule(
    state: V5BarState,
    barColors: V5BarColorState,
    onAddress: () -> Unit,
    onShield: () -> Unit,
    onReloadOrStop: () -> Unit,
    onRead: () -> Unit,
    onHidden: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val openLabel = stringResource(R.string.address_empty_hint)
    val moves = V5Motion.rememberAnimationsEnabled()
    val accessoryEnter = if (moves) {
        expandHorizontally(V5Motion.effects.spec()) + fadeIn(V5Motion.effects.spec())
    } else {
        fadeIn(V5Motion.reducedFade())
    }
    val accessoryExit = if (moves) {
        shrinkHorizontally(V5Motion.effects.spec()) + fadeOut(V5Motion.effects.spec())
    } else {
        fadeOut(V5Motion.reducedFade())
    }
    BoxWithConstraints(
        modifier
            .heightIn(min = V5Sizes.barCapsule)
            .clip(V5Theme.shapes.full)
            .drawBehind { drawRect(barColors.field) }
            .testTag(AddressBarTestTags.PrimaryField)
            .clickable(role = Role.Button, onClickLabel = openLabel, onClick = onAddress),
        contentAlignment = Alignment.Center,
    ) {
        val roomy = LocalDensity.current.fontScale < TABLET_CAPSULE_ICONS_MAX_FONT_SCALE
        val capsuleLayout = V5CapsuleLayoutRules.resolve(
            capsuleWidthDp = maxWidth.value,
            readerAvailable = state.readerAvailable,
            hidesItems = state.hidesItems,
            roomy = roomy,
        )
        val actionIconSize = v5IconSize(V5Sizes.icon)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.widthIn(min = V5Sizes.barCapsule), contentAlignment = Alignment.Center) {
                if (state.siteAvailable) {
                    V5BarShield(
                        tabId = state.tabId,
                        connectionKind = state.connectionKind,
                        blockedCount = state.blockedCount,
                        activityVisible = state.permissionActivity,
                        ink = barColors.onTintSecondary,
                        onClick = onShield,
                        privateTab = state.isPrivate,
                    )
                }
            }
            if (state.domain != null) {
                AnimatedVisibility(visible = capsuleLayout.mirrorRead, enter = accessoryEnter, exit = accessoryExit) {
                    Spacer(Modifier.width(V5Sizes.barCapsule))
                }
                AnimatedVisibility(visible = capsuleLayout.mirrorHidden, enter = accessoryEnter, exit = accessoryExit) {
                    Spacer(Modifier.width(V5Sizes.barCapsule))
                }
            }
            Text(
                text = state.domain ?: openLabel,
                style = if (state.domain != null) V5Theme.type.headline else V5Theme.type.body,
                color = if (state.domain != null) barColors.onTint else barColors.onTintSecondary,
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            if (state.domain != null) {
                AnimatedVisibility(visible = capsuleLayout.showHidden, enter = accessoryEnter, exit = accessoryExit) {
                    IconButton(onClick = onHidden, modifier = Modifier.testTag(V5BarTestTags.Hidden)) {
                        Icon(
                            imageVector = VolaIcons.VisibilityOff,
                            contentDescription = stringResource(R.string.v5_bar_hidden),
                            tint = barColors.onTint,
                            modifier = Modifier.size(actionIconSize),
                        )
                    }
                }
                AnimatedVisibility(visible = capsuleLayout.showRead, enter = accessoryEnter, exit = accessoryExit) {
                    IconButton(onClick = onRead, modifier = Modifier.testTag(V5BarTestTags.Read)) {
                        Icon(
                            imageVector = VolaIcons.FormatAlignLeft,
                            contentDescription = stringResource(R.string.v5_menu_read),
                            tint = barColors.onTint,
                            modifier = Modifier.size(actionIconSize),
                        )
                    }
                }
                IconButton(onClick = onReloadOrStop) {
                    Icon(
                        imageVector = if (state.isLoading) VolaIcons.Close else VolaIcons.Refresh,
                        contentDescription = stringResource(
                            if (state.isLoading) R.string.action_stop_loading else R.string.action_reload,
                        ),
                        tint = barColors.onTint,
                        modifier = Modifier.size(actionIconSize),
                    )
                }
            } else {
                Spacer(Modifier.width(V5Sizes.barCapsule))
            }
        }
    }
}

@Composable
private fun TabletTabsButton(tabCount: Int, barColors: V5BarColorState, onClick: () -> Unit) {
    val density = LocalDensity.current
    val large = density.fontScale >= V5Type.LARGE_FONT_SCALE
    val description = pluralStringResource(R.plurals.cd_open_tab_overview_count, tabCount, tabCount)
    val square = remember { SmoothCornerShape(V5Sizes.barTabGlyphRadius) }
    Box(
        Modifier
            .size(V5Sizes.touchTarget)
            .clip(V5Theme.shapes.full)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(AddressBarTestTags.TabButton)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(if (large) V5Sizes.barTabGlyphLarge else V5Sizes.barTabGlyph)
                .border(V5Sizes.barTabGlyphBorder, barColors.onTint, square)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Text(
                AddressBarControlRules.tabCountLabel(tabCount),
                style = V5Theme.type.caption.tabular().copy(
                    fontSize = with(density) { (if (large) V5Sizes.barTabGlyphTextLarge else V5Sizes.barTabGlyphText).toSp() },
                    fontWeight = FontWeight.Bold,
                ),
                color = barColors.onTint,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabletTabStrip(
    tabs: List<V5TabletTabItem>,
    barColors: V5BarColorState,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onTabLongPress: (String) -> Unit,
    onNewTab: () -> Unit,
) {
    val colors = V5Theme.colors
    val view = LocalView.current
    val moves = V5Motion.rememberAnimationsEnabled()
    val listState = rememberLazyListState()
    val selectedIndex = tabs.indexOfFirst { it.selected }
    LaunchedEffect(selectedIndex, moves) {
        if (selectedIndex >= 0) {
            if (moves) {
                listState.animateScrollToItem(selectedIndex)
            } else {
                listState.scrollToItem(selectedIndex)
            }
        }
    }
    val stripDescription = stringResource(R.string.v5_tablet_tab_strip_cd)
    LazyRow(
        state = listState,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = V5Sizes.touchTarget)
            .testTag(V5TabletTestTags.TabStrip)
            .semantics { contentDescription = stripDescription },
        contentPadding = PaddingValues(horizontal = V5Spacing.marginTablet),
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(tabs, key = { it.id }) { tab ->
            val pillShape = V5Theme.shapes.s
            val pillTextColor = if (tab.selected) colors.label else barColors.onTint
            val borderColor = when {
                tab.groupTile != null && tab.selected -> tab.groupTile.color
                tab.selected -> colors.accent
                tab.groupTile != null -> tab.groupTile.color.copy(alpha = GROUP_BORDER_ALPHA)
                else -> null
            }
            val spoken = when {
                tab.isPinned -> stringResource(R.string.v5_tablet_tab_pinned_cd, tab.title)
                tab.groupName != null -> stringResource(R.string.v5_tablet_tab_group_cd, tab.title, tab.groupName)
                else -> tab.title
            }
            Row(
                Modifier
                    .heightIn(min = V5Sizes.touchTarget)
                    .widthIn(min = V5Sizes.touchTarget)
                    .clip(pillShape)
                    .drawBehind { drawRect(if (tab.selected) colors.surface else barColors.field) }
                    .then(
                        if (borderColor != null) {
                            Modifier.border(V5Sizes.groupBorder, borderColor, pillShape)
                        } else {
                            Modifier
                        },
                    )
                    .testTag(V5TabletTestTags.stripTab(tab.id))
                    .combinedClickable(
                        role = Role.Tab,
                        onClick = { onSelectTab(tab.id) },
                        onLongClick = {
                            view.performV5Haptic(V5Haptic.LongPress)
                            onTabLongPress(tab.id)
                        },
                    )
                    .semantics {
                        selected = tab.selected
                        contentDescription = spoken
                    }
                    .padding(
                        start = V5Spacing.space2,
                        end = if (tab.isPinned) V5Spacing.space2 else V5Spacing.space1,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(V5Spacing.space1),
            ) {
                if (tab.groupTile != null) {
                    Box(
                        Modifier
                            .size(V5Sizes.dot)
                            .clip(V5Theme.shapes.full)
                            .background(tab.groupTile.color),
                    )
                }
                V5SiteTile(tab.favicon, site = tab.title, size = V5Sizes.overviewFavicon)
                if (tab.isPinned) {
                    Icon(
                        imageVector = VolaIcons.PushPin,
                        contentDescription = null,
                        tint = if (tab.selected) colors.labelSecondary else barColors.onTintSecondary,
                        modifier = Modifier.size(V5Sizes.barCollapsedLock),
                    )
                } else {
                    Text(
                        text = tab.title,
                        style = V5Theme.type.footnote.copy(
                            fontWeight = if (tab.selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = pillTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .widthIn(max = V5Sizes.extensionPopupMin)
                            .clearAndSetSemantics {},
                    )
                    Box(
                        Modifier
                            .size(V5Sizes.touchTarget)
                            .clip(V5Theme.shapes.full)
                            .clickable(role = Role.Button, onClick = { onCloseTab(tab.id) })
                            .testTag(V5TabletTestTags.stripTabClose(tab.id)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(V5Sizes.overviewClosePlate)
                                .clip(V5Theme.shapes.full),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = VolaIcons.Close,
                                contentDescription = stringResource(R.string.v5_overview_close_named, tab.title),
                                tint = if (tab.selected) colors.labelSecondary else barColors.onTintSecondary,
                                modifier = Modifier.size(V5Sizes.overviewFavicon),
                            )
                        }
                    }
                }
            }
        }
        item(key = "tablet_strip_add") {
            Box(
                Modifier
                    .size(V5Sizes.touchTarget)
                    .clip(V5Theme.shapes.full)
                    .clickable(role = Role.Button, onClick = onNewTab),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(V5Sizes.tabletTabStrip - V5Spacing.space2)
                        .clip(V5Theme.shapes.full)
                        .drawBehind { drawRect(barColors.field) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = VolaIcons.Add,
                        contentDescription = stringResource(R.string.cd_new_tab),
                        tint = barColors.onTint,
                        modifier = Modifier.size(V5Sizes.iconSmall),
                    )
                }
            }
        }
    }
}

@Composable
private fun TabletLoadingLine(visible: Boolean, progress: Float) {
    val bar = LocalV5BarColors.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val width = remember { Animatable(0f) }
    val shown = remember { Animatable(0f) }
    val moves = V5Motion.rememberAnimationsEnabled()
    val target = progress.coerceIn(0f, 1f)
    LaunchedEffect(visible, target, moves) {
        val fastSpec = if (moves) V5Motion.effectsFast.spec<Float>() else V5Motion.reducedFade<Float>()
        val spec = if (moves) V5Motion.effects.spec<Float>() else V5Motion.reducedFade<Float>()
        if (visible) {
            if (target < width.value) width.snapTo(target)
            launch { shown.animateTo(1f, fastSpec) }
            width.animateTo(target, spec)
        } else if (shown.value > 0f) {
            width.animateTo(1f, fastSpec)
            shown.animateTo(0f, spec)
            width.snapTo(0f)
        }
    }
    Box(Modifier.fillMaxWidth().height(V5Sizes.barProgress)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(V5Sizes.barProgress)
                .graphicsLayer {
                    scaleX = width.value.coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                    alpha = shown.value.coerceIn(0f, 1f)
                }
                .drawBehind { drawRect(bar.onTint) },
        )
    }
}

/**
 * Collapsible [V5Sizes.tabletSidebar] (280 dp) sidebar for profiles, tab groups, and open tabs.
 * Animates via [V5Motion] when animations are enabled and fades with [V5Motion.reducedFade] when off.
 */
@Composable
internal fun V5TabletSidebar(
    state: V5TabletBarState,
    onCloseSidebar: () -> Unit,
    onSelectProfile: (String) -> Unit,
    onManageProfiles: () -> Unit,
    onToggleGroup: (String) -> Unit,
    onGroupLongPress: (String) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onTabLongPress: (String) -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val moves = V5Motion.rememberAnimationsEnabled()
    AnimatedVisibility(
        visible = state.sidebarOpen,
        enter = if (moves) {
            expandHorizontally(
                animationSpec = V5Motion.sheet.spec(),
                expandFrom = Alignment.Start,
            ) + fadeIn(V5Motion.effects.spec())
        } else {
            fadeIn(V5Motion.reducedFade())
        },
        exit = if (moves) {
            shrinkHorizontally(
                animationSpec = V5Motion.sheet.spec(),
                shrinkTowards = Alignment.Start,
            ) + fadeOut(V5Motion.effects.spec())
        } else {
            fadeOut(V5Motion.reducedFade())
        },
        modifier = modifier,
    ) {
        val colors = V5Theme.colors
        val tabsById = remember(state.tabs) { state.tabs.associateBy { it.id } }
        val groupedIds = remember(state.groups) { state.groups.flatMapTo(hashSetOf()) { it.tabIds } }
        val pinnedTabs = remember(state.tabs, groupedIds) {
            state.tabs.filter { it.isPinned && it.id !in groupedIds }
        }
        val ungroupedTabs = remember(state.tabs, groupedIds) {
            state.tabs.filter { !it.isPinned && it.id !in groupedIds }
        }
        Row(
            Modifier
                .width(V5Sizes.tabletSidebar)
                .fillMaxHeight()
                .background(colors.chrome)
                .testTag(V5TabletTestTags.Sidebar),
        ) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(V5SafeSides))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = V5Spacing.space3, vertical = V5Spacing.space3),
                verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.v5_tablet_sidebar_title),
                        style = V5Theme.type.headline,
                        color = colors.label,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = V5Spacing.space1)
                            .semantics { heading() },
                    )
                    IconButton(onClick = onCloseSidebar) {
                        Icon(
                            imageVector = VolaIcons.Close,
                            contentDescription = stringResource(R.string.v5_tablet_sidebar_hide),
                            tint = colors.labelSecondary,
                        )
                    }
                }
                if (state.profiles.isNotEmpty()) {
                    SidebarSectionHeader(stringResource(R.string.v5_tablet_sidebar_profiles))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(V5Theme.shapes.s)
                            .background(colors.surface),
                    ) {
                        state.profiles.forEach { profile ->
                            SidebarProfileRow(
                                profile = profile,
                                onClick = { onSelectProfile(profile.id) },
                            )
                        }
                        SidebarActionRow(
                            icon = VolaIcons.Workspaces,
                            label = stringResource(R.string.v5_tablet_sidebar_manage_profiles),
                            onClick = onManageProfiles,
                        )
                    }
                }
                if (state.groups.isNotEmpty()) {
                    SidebarSectionHeader(stringResource(R.string.v5_tablet_sidebar_groups))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(V5Theme.shapes.s)
                            .background(colors.surface),
                    ) {
                        state.groups.forEach { group ->
                            val groupTabs = group.tabIds.mapNotNull(tabsById::get)
                            if (groupTabs.isNotEmpty()) {
                                SidebarGroupHeader(
                                    group = group,
                                    count = groupTabs.size,
                                    onToggle = { onToggleGroup(group.id) },
                                    onLongPress = { onGroupLongPress(group.id) },
                                )
                                if (!group.collapsed) {
                                    groupTabs.forEach { tab ->
                                        SidebarTabRow(
                                            tab = tab,
                                            indented = true,
                                            onSelect = { onSelectTab(tab.id) },
                                            onClose = { onCloseTab(tab.id) },
                                            onLongPress = { onTabLongPress(tab.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (pinnedTabs.isNotEmpty()) {
                    SidebarSectionHeader(stringResource(R.string.v5_tablet_sidebar_pinned))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(V5Theme.shapes.s)
                            .background(colors.surface),
                    ) {
                        pinnedTabs.forEach { tab ->
                            SidebarTabRow(
                                tab = tab,
                                indented = false,
                                onSelect = { onSelectTab(tab.id) },
                                onClose = { onCloseTab(tab.id) },
                                onLongPress = { onTabLongPress(tab.id) },
                            )
                        }
                    }
                }
                SidebarSectionHeader(stringResource(R.string.v5_tablet_sidebar_tabs))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(V5Theme.shapes.s)
                        .background(colors.surface),
                ) {
                    ungroupedTabs.forEach { tab ->
                        SidebarTabRow(
                            tab = tab,
                            indented = false,
                            onSelect = { onSelectTab(tab.id) },
                            onClose = { onCloseTab(tab.id) },
                            onLongPress = { onTabLongPress(tab.id) },
                        )
                    }
                    SidebarActionRow(
                        icon = VolaIcons.Add,
                        label = stringResource(R.string.cd_new_tab),
                        onClick = onNewTab,
                    )
                    if (onNewPrivateTab != null) {
                        SidebarActionRow(
                            icon = VolaIcons.ShieldLock,
                            label = stringResource(R.string.v5_menu_new_private_tab),
                            onClick = onNewPrivateTab,
                        )
                    }
                }
            }
            Box(
                Modifier
                    .width(V5Spacing.hairline)
                    .fillMaxHeight()
                    .background(colors.separator),
            )
        }
    }
}

@Composable
private fun SidebarSectionHeader(title: String) {
    Text(
        text = title,
        style = V5Theme.type.footnote,
        color = V5Theme.colors.labelSecondary,
        modifier = Modifier
            .padding(horizontal = V5Spacing.space1)
            .semantics { heading() },
    )
}

@Composable
private fun SidebarProfileRow(
    profile: V5TabletSidebarProfile,
    onClick: () -> Unit,
) {
    val colors = V5Theme.colors
    val lockedLabel = stringResource(R.string.v5_profile_locked)
    val tabCountLabel = profile.tabCount?.let { count ->
        pluralStringResource(R.plurals.workspace_sheet_tabs, count, count)
    }
    val rowState = when {
        profile.locked -> lockedLabel
        tabCountLabel != null -> tabCountLabel
        else -> null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = V5Sizes.rowSingleLine)
            .background(if (profile.active) colors.accentSoft else colors.surface)
            .testTag(V5TabletTestTags.sidebarProfile(profile.id))
            .selectable(
                selected = profile.active,
                role = Role.Tab,
                onClick = onClick,
            )
            .semantics {
                if (rowState != null) stateDescription = rowState
            }
            .padding(horizontal = V5Spacing.space3, vertical = V5Spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        Box(
            Modifier
                .size(V5Sizes.rowTile)
                .clip(V5Theme.shapes.full)
                .background(profile.accent.fill(colors.isDark)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = profile.icon,
                contentDescription = null,
                tint = colors.onAccentFill,
                modifier = Modifier.size(V5Sizes.iconSmall),
            )
        }
        Text(
            text = profile.name,
            style = V5Theme.type.callout.copy(
                fontWeight = if (profile.active) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = colors.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (profile.locked) {
            Icon(
                imageVector = VolaIcons.Lock,
                contentDescription = null,
                tint = colors.labelSecondary,
                modifier = Modifier.size(V5Sizes.overviewFavicon),
            )
        } else if (profile.tabCount != null) {
            Text(
                text = profile.tabCount.toString(),
                style = V5Theme.type.footnote.tabular(),
                color = colors.labelSecondary,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SidebarGroupHeader(
    group: V5TabletSidebarGroup,
    count: Int,
    onToggle: () -> Unit,
    onLongPress: () -> Unit,
) {
    val colors = V5Theme.colors
    val view = LocalView.current
    val description = pluralStringResource(R.plurals.v5_overview_group_description, count, group.name, count)
    val stateLabel = stringResource(
        if (group.collapsed) R.string.v5_tablet_group_collapsed else R.string.v5_tablet_group_expanded,
    )
    val toggleLabel = stringResource(
        if (group.collapsed) R.string.v5_overview_group_expand else R.string.v5_overview_group_collapse,
    )
    val editLabel = stringResource(R.string.v5_group_edit_title)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = V5Sizes.touchTarget)
            .testTag(V5TabletTestTags.sidebarGroup(group.id))
            .combinedClickable(
                role = Role.Button,
                onClickLabel = toggleLabel,
                onClick = onToggle,
                onLongClickLabel = editLabel,
                onLongClick = {
                    view.performV5Haptic(V5Haptic.LongPress)
                    onLongPress()
                },
            )
            .semantics {
                contentDescription = description
                stateDescription = stateLabel
            }
            .padding(horizontal = V5Spacing.space3, vertical = V5Spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        Box(
            Modifier
                .size(V5Sizes.dot)
                .clip(V5Theme.shapes.full)
                .background(group.tile.color),
        )
        Text(
            text = group.name,
            style = V5Theme.type.callout.copy(fontWeight = FontWeight.SemiBold),
            color = colors.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .clearAndSetSemantics {},
        )
        Text(
            text = count.toString(),
            style = V5Theme.type.footnote.tabular(),
            color = colors.labelSecondary,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Icon(
            imageVector = if (group.collapsed) VolaIcons.KeyboardArrowRight else VolaIcons.KeyboardArrowDown,
            contentDescription = null,
            tint = colors.labelSecondary,
            modifier = Modifier.size(V5Sizes.iconSmall),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SidebarTabRow(
    tab: V5TabletTabItem,
    indented: Boolean,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onLongPress: () -> Unit,
) {
    val colors = V5Theme.colors
    val view = LocalView.current
    val pinnedLabel = stringResource(R.string.v5_newtab_pinned)
    val longClickLabel = stringResource(R.string.v5_group_move_title)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = V5Sizes.touchTarget)
            .background(if (tab.selected) colors.accentSoft else colors.surface)
            .testTag(V5TabletTestTags.sidebarTab(tab.id))
            .combinedClickable(
                role = Role.Tab,
                onClick = onSelect,
                onLongClickLabel = longClickLabel,
                onLongClick = {
                    view.performV5Haptic(V5Haptic.LongPress)
                    onLongPress()
                },
            )
            .semantics {
                selected = tab.selected
                if (tab.isPinned) stateDescription = pinnedLabel
            }
            .padding(
                start = if (indented) V5Spacing.space6 else V5Spacing.space3,
                end = V5Spacing.space1,
                top = V5Spacing.space1,
                bottom = V5Spacing.space1,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        V5SiteTile(tab.favicon, site = tab.title, size = V5Sizes.overviewFavicon)
        Text(
            text = tab.title,
            style = V5Theme.type.callout.copy(
                fontWeight = if (tab.selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = colors.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (tab.isPinned) {
            Icon(
                imageVector = VolaIcons.PushPin,
                contentDescription = null,
                tint = colors.labelSecondary,
                modifier = Modifier
                    .padding(end = V5Spacing.space2)
                    .size(V5Sizes.overviewFavicon),
            )
        } else {
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = VolaIcons.Close,
                    contentDescription = stringResource(R.string.v5_overview_close_named, tab.title),
                    tint = colors.labelSecondary,
                    modifier = Modifier.size(V5Sizes.overviewFavicon),
                )
            }
        }
    }
}

@Composable
private fun SidebarActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val colors = V5Theme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = V5Sizes.touchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = V5Spacing.space3, vertical = V5Spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(V5Sizes.iconSmall),
        )
        Text(
            text = label,
            style = V5Theme.type.callout.copy(fontWeight = FontWeight.Medium),
            color = colors.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val GROUP_BORDER_ALPHA = 0.55f
private const val TABLET_CAPSULE_ICONS_MAX_FONT_SCALE = 2f
