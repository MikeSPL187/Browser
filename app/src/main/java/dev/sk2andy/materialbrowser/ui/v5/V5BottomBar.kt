package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.lerp
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.SiteConnectionKind
import dev.sk2andy.materialbrowser.browser.safety.IdnDisplayRules
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.AddressBarControlRules
import dev.sk2andy.materialbrowser.ui.AddressBarTestTags
import dev.sk2andy.materialbrowser.ui.addressBarVerticalGesture
import dev.sk2andy.materialbrowser.ui.theme.v5.SmoothCornerShape
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTint
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type
import dev.sk2andy.materialbrowser.ui.theme.v5.v5IconSize
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type.tabular
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import java.util.Locale

/*
 * The v5 bottom bar (plan-v5.md V7, system-v5.md section 5.1): a 64 dp strip that runs on under
 * the system navigation, a 48 dp address capsule [shield · domain · reload] and two 48 dp round
 * buttons, tabs and the menu. There is no Back button: the system back gesture goes back.
 * A swipe along the capsule switches tabs, a swipe up opens the overview; both reuse the gestures
 * of the current bar, so the page follows the finger exactly as it does today. While the page
 * scrolls the bar collapses to a 28 dp strip with the domain; a tap brings it back. Shown only with
 * the ui.v5 flag and outside the address editor (V9 replaces that).
 * The strip is neutral `chrome` until V8 tints it with the site's color.
 */

internal object V5BarTestTags {
    const val Read = "v5_bar_read"
    const val Hidden = "v5_bar_hidden"
}

/** What the bar shows; everything else arrives as callbacks. */
@Immutable
internal data class V5BarState(
    val tabId: String,
    /** The domain without scheme and `www.`, or null on a new tab (the hint shows instead). */
    val domain: String?,
    val isLoading: Boolean,
    val progress: Float,
    val tabCount: Int,
    val siteAvailable: Boolean,
    val permissionActivity: Boolean,
    val connectionKind: SiteConnectionKind,
    val blockedCount: Int,
    /** The page reads as an article: «Read» joins the capsule (system-v5.md, section 5.1). */
    val readerAvailable: Boolean = false,
    /** «Hide distracting items» hides something on the page: the crossed-out eye joins the capsule. */
    val hidesItems: Boolean = false,
    /** A private tab: the mask and «Private» take the shield's place (system-v5.md, section 1.4). */
    val isPrivate: Boolean = false,
)

/** The gestures the bar shares with the current one. */
internal class V5BarGestures(
    val tabSwipeEnabled: Boolean,
    val onTabDrag: (Float) -> Unit,
    val onTabDragStopped: suspend (Float) -> Unit,
    val overviewEnabled: Boolean,
    val overviewProgress: FloatState,
    val onOverviewProgress: (Float) -> Unit,
    val onOverviewStarted: () -> Unit,
    val onOverviewCancelled: () -> Unit,
    /** Whether a swipe would find a tab after (+1) or before (−1) the current one: TalkBack offers the step. */
    val hasTab: (step: Int) -> Boolean = { false },
    /** The step a swipe makes, without the swipe: TalkBack's «Next tab» and «Previous tab». */
    val onStepTab: (step: Int) -> Unit = {},
)

@Composable
internal fun BoxScope.V5BottomBar(
    state: V5BarState,
    gestures: V5BarGestures,
    tint: V5SiteTint,
    collapsed: Boolean,
    onExpand: () -> Unit,
    onAddress: () -> Unit,
    onShield: () -> Unit,
    onReloadOrStop: () -> Unit,
    onTabs: () -> Unit,
    onBarPositioned: (boundsInRoot: Rect, topInWindowPx: Int) -> Unit,
    menuButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onRead: () -> Unit = {},
    /** The crossed-out eye: back to choosing, where «Show hidden items» brings everything back. */
    onHidden: () -> Unit = {},
    /**
     * A second row above the bar, such as the listening mini player (V19b). It is part of the bar:
     * the page ends above it, and it folds away with the bar while scrolling.
     */
    accessory: (@Composable () -> Unit)? = null,
    /** When true, docks the bar at the top edge under the status bar instead of the bottom. */
    dockAtTop: Boolean = false,
    /** Neighbour tab's tint during horizontal tab swipe; blended in OKLab in the draw phase. */
    adjacentTint: V5SiteTint? = null,
    /** Current horizontal tab swipe progress in `0f..1f`, read in the draw phase. */
    tabSwipeFraction: () -> Float = { 0f },
) {
    val colors = V5Theme.colors
    val moves = V5Motion.rememberAnimationsEnabled()
    // The site's color follows navigation on the effects spring; text and icons switch at once,
    // because white and dark text mixed half way would be gray with poor contrast.
    val animatedContainer = animateColorAsState(
        targetValue = tint.container,
        animationSpec = if (moves) V5Motion.effects.spec() else V5Motion.reducedFade(),
        label = "v5 bar tint",
    )
    val tintState = rememberUpdatedState(tint)
    val adjacentTintState = rememberUpdatedState(adjacentTint)
    val swipeFractionState = rememberUpdatedState(tabSwipeFraction)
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
    // 0 = the 28 dp strip while scrolling, 1 = the full bar. Collapsing settles without overshoot,
    // coming back has a hint of it; with animations removed the bar only fades between the two.
    val expandedState = animateFloatAsState(
        targetValue = if (collapsed) 0f else 1f,
        animationSpec = when {
            !moves -> V5Motion.reducedFade()
            collapsed -> V5Motion.barCollapseSettle.spec()
            else -> V5Motion.barReveal.spec()
        },
        label = "v5 bar collapse",
    )
    val expandedAlpha by remember(expandedState) {
        derivedStateOf { V5CapsuleLayoutRules.expandedBarAlpha(expandedState.value) }
    }
    val collapsedAlpha by remember(expandedState) {
        derivedStateOf { V5CapsuleLayoutRules.collapsedBarAlpha(expandedState.value) }
    }
    val showExpanded by remember(expandedState) { derivedStateOf { expandedAlpha > 0f } }
    val showCollapsed by remember(expandedState) { derivedStateOf { collapsedAlpha > 0f } }
    val fullHeight = if (LocalDensity.current.fontScale >= V5Type.LARGE_FONT_SCALE) V5Sizes.barLargeFont else V5Sizes.bar
    val showBarLabel = stringResource(R.string.compact_mode_show_bar)
    val tabsLabel = stringResource(R.string.v5_bar_open_tabs)
    val bottomSystemInsets = WindowInsets.navigationBars
        .union(WindowInsets.mandatorySystemGestures)
        .only(WindowInsetsSides.Bottom)
    Column(
        modifier
            .align(if (dockAtTop) Alignment.TopCenter else Alignment.BottomCenter)
            .fillMaxWidth()
            .then(
                if (dockAtTop) {
                    Modifier.onGloballyPositioned { coordinates ->
                        onBarPositioned(
                            coordinates.boundsInRoot(),
                            coordinates.boundsInWindow().bottom.roundToInt(),
                        )
                    }
                } else {
                    Modifier
                },
            )
            .drawBehind { drawRect(barColors.container) }
            .then(
                // Collapsed, the strip and the navigation area under it are one target.
                if (collapsed) {
                    Modifier
                        .v5BarGestures(gestures, onTabs, swipeDown = dockAtTop)
                        .clickable(role = Role.Button, onClickLabel = showBarLabel, onClick = onExpand)
                        // The swipe up/down has a TalkBack action too: tabs without showing the bar first (П-8).
                        .semantics { customActions = listOf(CustomAccessibilityAction(tabsLabel) { onTabs(); true }) }
                } else {
                    Modifier
                },
            ),
    ) {
        CompositionLocalProvider(LocalV5BarColors provides barColors, LocalContentColor provides barColors.onTint) {
            if (dockAtTop) {
                Spacer(Modifier.windowInsetsTopHeight(WindowInsets.statusBars.union(WindowInsets.displayCutout)))
            } else {
                Box(Modifier.fillMaxWidth().height(V5Spacing.hairline).background(colors.edge))
                LoadingLine(visible = state.isLoading, progress = state.progress)
            }
            // The bar's inner edge, which the page ends at, includes any accessory row.
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (!dockAtTop) {
                            Modifier.onGloballyPositioned { coordinates ->
                                onBarPositioned(
                                    coordinates.boundsInRoot(),
                                    coordinates.boundsInWindow().top.roundToInt(),
                                )
                            }
                        } else {
                            Modifier
                        },
                    )
                    .windowInsetsPadding(V5SafeSides),
            ) {
                val accessorySlot: @Composable () -> Unit = {
                    if (accessory != null && showExpanded) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clipToBounds()
                                .layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    val heightPx = (placeable.height * expandedState.value.coerceIn(0f, 1f))
                                        .roundToInt()
                                        .coerceAtLeast(0)
                                    layout(placeable.width, heightPx) {
                                        placeable.place(0, 0)
                                    }
                                }
                                .graphicsLayer { alpha = expandedState.value.coerceIn(0f, 1f) },
                        ) {
                            accessory()
                        }
                    }
                }
                if (!dockAtTop) accessorySlot()
                Box(
                    Modifier
                        .fillMaxWidth()
                        .layout { measurable, constraints ->
                            val heightPx = lerp(V5Sizes.barCollapsed, fullHeight, expandedState.value)
                                .roundToPx()
                                .coerceIn(constraints.minHeight, constraints.maxHeight)
                            val placeable = measurable.measure(
                                constraints.copy(minHeight = heightPx, maxHeight = heightPx),
                            )
                            layout(placeable.width, heightPx) {
                                placeable.placeRelative(0, 0)
                            }
                        }
                        .clipToBounds()
                        .then(if (!dockAtTop && collapsed && gestures.tabSwipeEnabled) Modifier.systemGestureExclusion() else Modifier),
                ) {
                    if (showExpanded) {
                        Row(
                            Modifier
                                // The strip spans the window; its row keeps a phone's width on a tablet.
                                .align(Alignment.TopCenter)
                                .widthIn(max = V5Sizes.wideColumnMax)
                                .fillMaxWidth()
                                .wrapContentHeight(Alignment.Top, unbounded = true)
                                .heightIn(min = fullHeight)
                                .padding(horizontal = V5Spacing.space3, vertical = V5Spacing.space2)
                                .graphicsLayer { alpha = expandedAlpha },
                            horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AddressCapsule(
                                state = state,
                                gestures = gestures,
                                onAddress = onAddress,
                                onShield = onShield,
                                onReloadOrStop = onReloadOrStop,
                                onRead = onRead,
                                onHidden = onHidden,
                                onTabs = onTabs,
                                dockAtTop = dockAtTop,
                                modifier = Modifier.weight(1f),
                            )
                            TabsButton(tabCount = state.tabCount, onClick = onTabs)
                            RoundButton { menuButton() }
                        }
                    }
                    if (showCollapsed) {
                        // The strip keeps the connection beside the site (canvas «Bar», collapsed).
                        Row(
                            Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = V5Spacing.space6)
                                .graphicsLayer { alpha = collapsedAlpha },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(V5Spacing.space1),
                        ) {
                            stripLock(state)?.let { lock ->
                                Icon(
                                    lock,
                                    contentDescription = null,
                                    tint = barColors.onTintSecondary,
                                    modifier = Modifier.size(V5Sizes.barCollapsedLock),
                                )
                            }
                            Text(
                                text = state.domain ?: stringResource(R.string.address_empty_hint),
                                style = V5Theme.type.footnote.copy(fontWeight = FontWeight.SemiBold),
                                color = barColors.onTint,
                                maxLines = 1,
                                overflow = TextOverflow.MiddleEllipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    }
                }
                if (dockAtTop) accessorySlot()
            }
            if (dockAtTop) {
                LoadingLine(visible = state.isLoading, progress = state.progress)
                Box(Modifier.fillMaxWidth().height(V5Spacing.hairline).background(colors.edge))
            } else {
                // The strip runs on under the system navigation and mandatory bottom gestures (edge to edge).
                Spacer(Modifier.windowInsetsBottomHeight(bottomSystemInsets))
            }
        }
    }
}

/** A closed lock for HTTPS, an open one for plain HTTP; nothing where the connection says nothing. */
private fun stripLock(state: V5BarState) = when {
    state.domain == null -> null
    state.connectionKind == SiteConnectionKind.Https -> VolaIcons.Lock
    state.connectionKind == SiteConnectionKind.Http -> VolaIcons.LockOpen
    else -> null
}

/** Swipe along the bar switches tabs, swipe up (or down when docked at top) opens the overview. */
@Composable
private fun Modifier.v5BarGestures(
    gestures: V5BarGestures,
    onTabs: () -> Unit,
    swipeDown: Boolean = false,
): Modifier {
    val tabDrag = rememberDraggableState(gestures.onTabDrag)
    return this
        .addressBarVerticalGesture(
            enabled = gestures.overviewEnabled,
            swipeDown = swipeDown,
            initialProgress = gestures.overviewProgress,
            onProgress = gestures.onOverviewProgress,
            onStarted = gestures.onOverviewStarted,
            onCancelled = gestures.onOverviewCancelled,
            onSwipeUp = onTabs,
        )
        .draggable(
            state = tabDrag,
            orientation = Orientation.Horizontal,
            enabled = gestures.tabSwipeEnabled,
            onDragStopped = { velocity -> gestures.onTabDragStopped(velocity) },
        )
}


/** From this font scale «Read» and the eye leave the capsule for the menu. */
private const val CAPSULE_ICONS_MAX_FONT_SCALE = 2f

@Composable
private fun AddressCapsule(
    state: V5BarState,
    gestures: V5BarGestures,
    onAddress: () -> Unit,
    onShield: () -> Unit,
    onReloadOrStop: () -> Unit,
    onRead: () -> Unit,
    onHidden: () -> Unit,
    onTabs: () -> Unit,
    dockAtTop: Boolean,
    modifier: Modifier,
) {
    val bar = LocalV5BarColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val moves = V5Motion.rememberAnimationsEnabled()
    val scale by animateFloatAsState(
        targetValue = if (pressed && moves) V5Motion.PRESS_SCALE_BUTTON else 1f,
        animationSpec = V5Motion.press.spec(),
        label = "v5 capsule press",
    )
    val openLabel = stringResource(R.string.address_empty_hint)
    val nextLabel = stringResource(R.string.v5_bar_next_tab)
    val previousLabel = stringResource(R.string.v5_bar_previous_tab)
    val tabsLabel = stringResource(R.string.v5_bar_open_tabs)
    BoxWithConstraints(
        modifier
            .heightIn(min = V5Sizes.barCapsule)
            .then(if (gestures.tabSwipeEnabled) Modifier.systemGestureExclusion() else Modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(V5Theme.shapes.full)
            .drawBehind { drawRect(bar.field) }
            .testTag(AddressBarTestTags.PrimaryField)
            .v5BarGestures(gestures, onTabs, swipeDown = dockAtTop)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClickLabel = openLabel,
                onClick = onAddress,
            )
            // The capsule's swipes as TalkBack actions (system-v5.md 8): next, previous, all tabs.
            .semantics {
                customActions = buildList {
                    if (gestures.tabSwipeEnabled && gestures.hasTab(1)) {
                        add(CustomAccessibilityAction(nextLabel) { gestures.onStepTab(1); true })
                    }
                    if (gestures.tabSwipeEnabled && gestures.hasTab(-1)) {
                        add(CustomAccessibilityAction(previousLabel) { gestures.onStepTab(-1); true })
                    }
                    if (gestures.overviewEnabled) add(CustomAccessibilityAction(tabsLabel) { onTabs(); true })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val roomy = LocalDensity.current.fontScale < CAPSULE_ICONS_MAX_FONT_SCALE
        val capsuleLayout = V5CapsuleLayoutRules.resolve(
            capsuleWidthDp = maxWidth.value,
            readerAvailable = state.readerAvailable,
            hidesItems = state.hidesItems,
            roomy = roomy,
            leadingDp = V5CapsuleLayoutRules.leadingShieldDp(
                siteAvailable = state.siteAvailable,
                isPrivate = state.isPrivate,
                blockedCount = state.blockedCount,
            ),
        )
        V5AddressCapsuleLayout(
            leading = {
                if (state.siteAvailable) {
                    Box(Modifier.widthIn(min = V5Sizes.barCapsule), contentAlignment = Alignment.Center) {
                        V5BarShield(
                            tabId = state.tabId,
                            connectionKind = state.connectionKind,
                            blockedCount = state.blockedCount,
                            activityVisible = state.permissionActivity,
                            ink = bar.onTintSecondary,
                            onClick = onShield,
                            privateTab = state.isPrivate,
                        )
                    }
                }
            },
            center = {
                Text(
                    text = state.domain ?: openLabel,
                    style = if (state.domain != null) V5Theme.type.headline else V5Theme.type.body,
                    color = if (state.domain != null) bar.onTint else bar.onTintSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                    textAlign = TextAlign.Center,
                )
            },
            trailing = {
                if (state.domain != null) {
                    val actionIconSize = v5IconSize(V5Sizes.icon)
                    AnimatedVisibility(visible = capsuleLayout.showHidden, enter = readEnter(moves), exit = readExit(moves)) {
                        IconButton(onClick = onHidden, modifier = Modifier.testTag(V5BarTestTags.Hidden)) {
                            Icon(
                                imageVector = VolaIcons.VisibilityOff,
                                contentDescription = stringResource(R.string.v5_bar_hidden),
                                tint = bar.onTint,
                                modifier = Modifier.size(actionIconSize),
                            )
                        }
                    }
                    AnimatedVisibility(visible = capsuleLayout.showRead, enter = readEnter(moves), exit = readExit(moves)) {
                        IconButton(onClick = onRead, modifier = Modifier.testTag(V5BarTestTags.Read)) {
                            Icon(
                                imageVector = VolaIcons.FormatAlignLeft,
                                contentDescription = stringResource(R.string.v5_menu_read),
                                tint = bar.onTint,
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
                            tint = bar.onTint,
                            modifier = Modifier.size(actionIconSize),
                        )
                    }
                }
            },
        )
    }
}

/**
 * Lays out the capsule's [leading], [center] domain, and [trailing] actions without rigid mirror
 * spacers: short domains stay centered in the capsule whenever clearance allows, and longer ones
 * smoothly use all remaining room between [leading] and [trailing].
 */
@Composable
internal fun V5AddressCapsuleLayout(
    leading: @Composable () -> Unit,
    center: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { V5Spacing.space1.roundToPx() }
    val edgePadPx = with(density) { V5Spacing.space4.roundToPx() }
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Box(Modifier.layoutId(CAPSULE_SLOT_LEADING), contentAlignment = Alignment.Center) { leading() }
            Box(Modifier.layoutId(CAPSULE_SLOT_CENTER), contentAlignment = Alignment.Center) { center() }
            Row(Modifier.layoutId(CAPSULE_SLOT_TRAILING), verticalAlignment = Alignment.CenterVertically) { trailing() }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val leadingPlaceable = measurables.first { it.layoutId == CAPSULE_SLOT_LEADING }.measure(loose)
        val trailingMax = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - leadingPlaceable.width).coerceAtLeast(0)
        } else {
            Int.MAX_VALUE
        }
        val trailingPlaceable = measurables.first { it.layoutId == CAPSULE_SLOT_TRAILING }
            .measure(loose.copy(maxWidth = trailingMax))
        val centerMaxWidth = if (constraints.hasBoundedWidth) {
            V5CapsuleLayoutRules.maxDomainWidthPx(
                capsuleWidthPx = constraints.maxWidth,
                leadingWidthPx = leadingPlaceable.width,
                trailingWidthPx = trailingPlaceable.width,
                gapPx = gapPx,
                edgePadPx = edgePadPx,
            )
        } else {
            Int.MAX_VALUE
        }
        val centerPlaceable = measurables.first { it.layoutId == CAPSULE_SLOT_CENTER }
            .measure(loose.copy(maxWidth = centerMaxWidth))
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            val leftGap = if (leadingPlaceable.width > 0) gapPx else edgePadPx
            val rightGap = if (trailingPlaceable.width > 0) gapPx else edgePadPx
            (leadingPlaceable.width + leftGap + centerPlaceable.width + rightGap + trailingPlaceable.width)
                .coerceAtLeast(constraints.minWidth)
        }
        val height = maxOf(
            constraints.minHeight,
            leadingPlaceable.height,
            centerPlaceable.height,
            trailingPlaceable.height,
        )
        val centerX = V5CapsuleLayoutRules.resolveDomainX(
            capsuleWidthPx = width,
            leadingWidthPx = leadingPlaceable.width,
            trailingWidthPx = trailingPlaceable.width,
            measuredDomainWidthPx = centerPlaceable.width,
            gapPx = gapPx,
            edgePadPx = edgePadPx,
        )
        layout(width, height) {
            leadingPlaceable.placeRelative(0, (height - leadingPlaceable.height) / 2)
            centerPlaceable.placeRelative(centerX, (height - centerPlaceable.height) / 2)
            trailingPlaceable.placeRelative(width - trailingPlaceable.width, (height - trailingPlaceable.height) / 2)
        }
    }
}

private const val CAPSULE_SLOT_LEADING = "leading"
private const val CAPSULE_SLOT_CENTER = "center"
private const val CAPSULE_SLOT_TRAILING = "trailing"

internal data class V5CapsuleAccessoryLayout(
    val showRead: Boolean,
    val showHidden: Boolean,
)

internal object V5CapsuleLayoutRules {
    private const val MIN_DOMAIN_SLOT_MULTIPLIER = 1.5f
    private const val COLLAPSED_FADE_END = 0.45f
    private const val EXPANDED_FADE_START = 0.55f

    fun leadingShieldDp(
        siteAvailable: Boolean,
        isPrivate: Boolean,
        blockedCount: Int,
        slotDp: Float = V5Sizes.barCapsule.value,
    ): Float = when {
        !siteAvailable -> 0f
        isPrivate -> V5Sizes.barShieldPrivate.value
        blockedCount > 0 -> V5Sizes.barShieldCounter.value
        else -> slotDp
    }

    fun resolve(
        capsuleWidthDp: Float,
        readerAvailable: Boolean,
        hidesItems: Boolean,
        roomy: Boolean,
        slotDp: Float = V5Sizes.barCapsule.value,
        actionDp: Float = V5Sizes.touchTarget.value,
        leadingDp: Float = slotDp,
    ): V5CapsuleAccessoryLayout {
        if (!roomy || !capsuleWidthDp.isFinite()) {
            return V5CapsuleAccessoryLayout(false, false)
        }
        val effectiveLeading = if (leadingDp.isFinite() && leadingDp >= 0f) leadingDp else slotDp
        val minBaseWidth = effectiveLeading + actionDp + slotDp * MIN_DOMAIN_SLOT_MULTIPLIER
        var remaining = capsuleWidthDp - minBaseWidth
        val showRead = readerAvailable && remaining >= actionDp
        if (showRead) remaining -= actionDp
        val showHidden = hidesItems && remaining >= actionDp
        return V5CapsuleAccessoryLayout(
            showRead = showRead,
            showHidden = showHidden,
        )
    }

    fun maxDomainWidthPx(
        capsuleWidthPx: Int,
        leadingWidthPx: Int,
        trailingWidthPx: Int,
        gapPx: Int,
        edgePadPx: Int,
    ): Int {
        val leftBound = if (leadingWidthPx > 0) leadingWidthPx + gapPx else edgePadPx
        val rightBound = capsuleWidthPx - if (trailingWidthPx > 0) trailingWidthPx + gapPx else edgePadPx
        return (rightBound - leftBound).coerceAtLeast(0)
    }

    fun resolveDomainX(
        capsuleWidthPx: Int,
        leadingWidthPx: Int,
        trailingWidthPx: Int,
        measuredDomainWidthPx: Int,
        gapPx: Int,
        edgePadPx: Int,
    ): Int {
        val leftBound = if (leadingWidthPx > 0) leadingWidthPx + gapPx else edgePadPx
        val rightBound = capsuleWidthPx - if (trailingWidthPx > 0) trailingWidthPx + gapPx else edgePadPx
        val available = (rightBound - leftBound).coerceAtLeast(0)
        val placed = measuredDomainWidthPx.coerceIn(0, available)
        val centeredX = (capsuleWidthPx - placed) / 2
        val maxX = (rightBound - placed).coerceAtLeast(leftBound)
        return centeredX.coerceIn(leftBound, maxX)
    }

    fun expandedBarAlpha(expandedFraction: Float): Float {
        if (!expandedFraction.isFinite()) return 0f
        return ((expandedFraction - EXPANDED_FADE_START) / (1f - EXPANDED_FADE_START)).coerceIn(0f, 1f)
    }

    fun collapsedBarAlpha(expandedFraction: Float): Float {
        if (!expandedFraction.isFinite()) return 0f
        return ((COLLAPSED_FADE_END - expandedFraction) / COLLAPSED_FADE_END).coerceIn(0f, 1f)
    }
}

/** How «Read» and its mirror on the other side come in: v5 springs, or only a fade without animations. */
private fun readEnter(moves: Boolean): EnterTransition = if (moves) {
    expandHorizontally(V5Motion.effects.spec()) + fadeIn(V5Motion.effects.spec())
} else {
    fadeIn(V5Motion.reducedFade())
}

private fun readExit(moves: Boolean): ExitTransition = if (moves) {
    shrinkHorizontally(V5Motion.effects.spec()) + fadeOut(V5Motion.effects.spec())
} else {
    fadeOut(V5Motion.reducedFade())
}

@Composable
private fun RoundButton(content: @Composable () -> Unit) {
    val bar = LocalV5BarColors.current
    Box(
        Modifier
            .size(V5Sizes.barCapsule)
            .clip(V5Theme.shapes.full)
            .drawBehind { drawRect(bar.field) },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * The tabs button (canvas «Bar»): the count in an outlined square on the round field. At 200 % font
 * the square grows a step with the bar instead of the number growing out of it.
 */
@Composable
private fun TabsButton(tabCount: Int, onClick: () -> Unit) {
    val bar = LocalV5BarColors.current
    val density = LocalDensity.current
    val large = density.fontScale >= V5Type.LARGE_FONT_SCALE
    val description = pluralStringResource(R.plurals.cd_open_tab_overview_count, tabCount, tabCount)
    val square = remember { SmoothCornerShape(V5Sizes.barTabGlyphRadius) }
    Box(
        Modifier
            .size(V5Sizes.barCapsule)
            .clip(V5Theme.shapes.full)
            .drawBehind { drawRect(bar.field) }
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(AddressBarTestTags.TabButton)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(if (large) V5Sizes.barTabGlyphLarge else V5Sizes.barTabGlyph)
                .border(V5Sizes.barTabGlyphBorder, bar.onTint, square)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            Text(
                AddressBarControlRules.tabCountLabel(tabCount),
                style = V5Theme.type.caption.tabular().copy(
                    fontSize = with(density) { (if (large) V5Sizes.barTabGlyphTextLarge else V5Sizes.barTabGlyphText).toSp() },
                    fontWeight = FontWeight.Bold,
                ),
                color = bar.onTint,
                maxLines = 1,
            )
        }
    }
}

/**
 * The 2 dp loading line along the top edge of the strip, as Safari draws it: a new load starts from
 * its own beginning instead of running the last page's full line backwards, and a finished one
 * runs to the end before it fades, rather than fading half way.
 */
@Composable
private fun LoadingLine(visible: Boolean, progress: Float) {
    val bar = LocalV5BarColors.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val width = remember { Animatable(0f) }
    val shown = remember { Animatable(0f) }
    val moves = V5Motion.rememberAnimationsEnabled()
    val target = progress.coerceIn(0f, 1f)
    LaunchedEffect(visible, target, moves) {
        val fastSpec = if (moves) V5Motion.effectsFast.spec<Float>() else V5Motion.reducedFade<Float>()
        val stdSpec = if (moves) V5Motion.effects.spec<Float>() else V5Motion.reducedFade<Float>()
        if (visible) {
            if (target < width.value) width.snapTo(target)
            launch { shown.animateTo(1f, fastSpec) }
            width.animateTo(target, stdSpec)
        } else if (shown.value > 0f) {
            width.animateTo(1f, fastSpec)
            shown.animateTo(0f, stdSpec)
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
                    alpha = shown.value.coerceIn(0f, 1f)
                    transformOrigin = TransformOrigin(if (rtl) 1f else 0f, 0.5f)
                }
                .drawBehind { drawRect(bar.onTint) },
        )
    }
}

/**
 * The domain the bar shows: no scheme, no `www.`, no path, no closing dot; null for a page without a
 * host, which then shows its address as typed. The authority ends at `/`, `?`, `#` and also at `\`,
 * as a browser reads `http(s)` addresses (WHATWG), so `https://evil.com\@good.com/` shows
 * `evil.com`, the host the page comes from (П-1). An address inside another scheme, such as
 * `view-source:https://…`, is not the page itself and has no domain here (П-3). An international
 * name reads in its letters only when it cannot pass for another site, else as `xn--…` (П-4).
 */
internal fun v5BarDomain(url: String): String? {
    val scheme = url.substringBefore("://", missingDelimiterValue = "")
    if (scheme.isEmpty() || !scheme.all { it.isLetterOrDigit() || it == '+' || it == '-' || it == '.' }) return null
    val afterScheme = url.substring(scheme.length + "://".length)
    val authority = afterScheme.substringBefore('/').substringBefore('\\').substringBefore('?').substringBefore('#')
        .substringAfterLast('@')
    val host = if (authority.startsWith("[")) {
        authority.substringBefore(']') + "]"
    } else {
        authority.substringBefore(':')
    }
    val shown = host.lowercase(Locale.ROOT).removePrefix("www.").removeSuffix(".").takeIf { it.isNotBlank() && it != "[]" }
    return shown?.let(IdnDisplayRules::displayHost)
}
