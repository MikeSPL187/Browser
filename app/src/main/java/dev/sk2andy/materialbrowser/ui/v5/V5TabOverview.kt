package dev.sk2andy.materialbrowser.ui.v5

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.animate
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Elevation
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.V5ControlColors
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Materials
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5WindowSizeClass
import dev.sk2andy.materialbrowser.ui.theme.v5.currentV5WindowSizeClass
import dev.sk2andy.materialbrowser.ui.theme.v5.performV5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.rememberV5OpaqueMaterials
import dev.sk2andy.materialbrowser.ui.theme.v5.v5IconSize
import dev.sk2andy.materialbrowser.ui.theme.v5.v5Elevation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * The v5 tab overview (system-v5.md, section 10; canvas screen «d»): search at the top, the
 * «Tabs / Private» segment, a two-column grid of cards with the current one ringed in the accent,
 * and at the bottom edge [+], the profile chip and «Done», where the thumb is (Safari moved «+» back
 * down after complaints). A card swipes sideways to close (V10b); groups come with V12.
 */

object V5OverviewTestTags {
    const val Overview = "v5_tab_overview"
    const val Search = "v5_tab_overview_search"
    const val SegmentTabs = "v5_tab_overview_segment_tabs"
    const val SegmentPrivate = "v5_tab_overview_segment_private"
    const val NewTab = "v5_tab_overview_new_tab"
    const val Done = "v5_tab_overview_done"
    const val Profile = "v5_tab_overview_profile"
    const val CloseAll = "v5_tab_overview_close_all"
    const val RecentlyClosed = "v5_tab_overview_recently_closed"
    const val Empty = "v5_tab_overview_empty"
    const val EmptyNewTab = "v5_tab_overview_empty_new_tab"
    fun card(id: String) = "v5_tab_card:$id"
    fun close(id: String) = "v5_tab_card_close:$id"
}

/** What TalkBack says of a card besides its title: where it is in the grid and its group (system-v5.md 8). */
@Immutable
internal data class V5TabCardDescription(val position: Int, val total: Int, val group: String?)

/** One card; [preview] is null for private tabs and tabs without a snapshot yet. */
@Immutable
data class V5TabCard(
    val id: String,
    val title: String,
    val selected: Boolean,
    val preview: ImageBitmap?,
    val favicon: ImageBitmap?,
    /** False for pinned tabs: they have no close button and spring back when swiped. */
    val closable: Boolean = true,
    /** Shown on cross-profile search matches belonging to another unlocked profile. */
    val profileBadge: String? = null,
)

@Immutable
data class V5OverviewState(
    val cards: List<V5TabCard>,
    val privateSegment: Boolean,
    val counts: V5OverviewCounts,
    val query: String,
    /** The profile chip: the profile's name, after its symbol. */
    val profileLabel: String,
    /** The profile's tab groups (V12); empty keeps one flat grid. */
    val groups: List<V5OverviewGroup> = emptyList(),
    /** The profile's symbol on the chip (a Material Symbol for its stored emoji key). */
    val profileIcon: ImageVector? = null,
    /** Whether the profile can have private tabs: without them «+» leaves the private segment (О-2). */
    val canOpenPrivate: Boolean = true,
    /** The private tabs are locked: their segment shows the lock card instead of cards (canvas «PrivateLock»). */
    val privateLock: V5OverviewPrivateLock? = null,
    /** The profiles the bar pages through and the active one; null with a single profile. */
    val profileDots: V5ProfileDots? = null,
)

@Composable
fun V5TabOverview(
    state: V5OverviewState,
    onQueryChange: (String) -> Unit,
    onSegmentChange: (privateSegment: Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onNewTab: () -> Unit,
    onDone: () -> Unit,
    onCloseAll: () -> Unit,
    modifier: Modifier = Modifier,
    /** Where each card sits in the root, for the page that shrinks into its card (V10b). */
    onCardBounds: (String, Rect) -> Unit = { _, _ -> },
    /** A card drawn by the hero layer instead, while the page shrinks into it or grows out. */
    heroCardId: String? = null,
    /** A group's header or collapsed row was tapped: it folds or unfolds. */
    onToggleGroup: (String) -> Unit = {},
    /** A card was long-pressed: its tab moves into a group (V12b); null keeps cards tap-only. */
    onCardLongPress: ((String) -> Unit)? = null,
    /** A group's header or collapsed row was long-pressed: the group is edited (V12b). */
    onGroupLongPress: ((String) -> Unit)? = null,
    /** The profile chip was tapped: the profiles sheet opens (V11a); null keeps the chip a label. */
    onProfiles: (() -> Unit)? = null,
    /** A pinned card was swiped away: it stays, and the host says why (О-5). */
    onCloseRefused: () -> Unit = {},
    /** «Unlock» on the lock card of the private segment. */
    onUnlockPrivate: () -> Unit = {},
    /** «Close all private tabs» on the lock card. */
    onCloseAllPrivate: () -> Unit = {},
    /** A swipe on the bar or a TalkBack action steps to the next (+1) or previous (−1) profile. */
    onProfileStep: ((Int) -> Unit)? = null,
    /** Opens the recently closed tabs sheet (from «•••» menu and long-pressing «+»). */
    onRecentlyClosed: (() -> Unit)? = null,
) {
    val colors = V5Theme.colors
    val windowSizeClass = currentV5WindowSizeClass()
    val margin = windowSizeClass.horizontalMargin
    val items = remember(state.cards, state.groups, state.query) {
        V5OverviewGroupRules.items(state.cards.map { it.id }, state.groups, searching = state.query.isNotBlank())
    }
    val cardsById = remember(state.cards) { state.cards.associateBy { it.id } }
    // «Tab 2 of 5» in the order the grid shows the cards (system-v5.md 8).
    val positions = remember(items) {
        items.filterIsInstance<V5OverviewItem.Card>().mapIndexed { index, card -> card.id to index + 1 }.toMap()
    }
    Box(
        modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag(V5OverviewTestTags.Overview),
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            val lock = state.privateLock?.takeIf { state.privateSegment }
            // Behind the lock a new private tab would open out of sight: «+» waits for the unlock.
            val canAddTab = lock == null && V5TabOverviewRules.canAddTab(state.privateSegment, state.canOpenPrivate)
            Column(Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(V5SafeSides)) {
                Header(
                    query = state.query,
                    onQueryChange = onQueryChange,
                    onCloseAll = onCloseAll,
                    canCloseAll = state.cards.any(V5TabCard::closable),
                    onRecentlyClosed = onRecentlyClosed.takeUnless { state.privateSegment },
                    margin = margin,
                )
                Segments(state.privateSegment, state.counts, onSegmentChange, margin = margin)
                // Another profile's tabs come in from the side they were paged from.
                Box(Modifier.weight(1f).fillMaxWidth().v5ProfileSlide(state.profileDots?.active)) {
                if (lock != null) {
                    // Nothing of a locked tab is composed; the lock itself is the overlay below.
                } else if (state.cards.isEmpty()) {
                    Empty(
                        empty = V5TabOverviewRules.empty(state.query, state.privateSegment, state.canOpenPrivate),
                        query = state.query.trim(),
                        onNewTab = onNewTab,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    val frames = rememberV5GroupFrames(items)
                    // The others appear around the page's card (canvas «MotionOverview»): from 0.92 and
                    // transparent, one step of delay per card away from it. Cards scrolled in later are there at once.
                    val openedAt = remember { SystemClock.uptimeMillis() }
                    val selectedIndex = items.indexOfFirst { item -> item is V5OverviewItem.Card && cardsById[item.id]?.selected == true }
                    LazyVerticalGrid(
                        columns = remember(windowSizeClass) { V5OverviewColumns(windowSizeClass) },
                        // The grid opens on the selected card, so the page's card is on screen for the hero.
                        state = rememberLazyGridState(
                            initialFirstVisibleItemIndex = V5OverviewGroupRules.indexOf(
                                items,
                                state.cards.firstOrNull { it.selected }?.id,
                            ),
                        ),
                        modifier = Modifier.fillMaxSize().v5GroupFrames(frames),
                        contentPadding = PaddingValues(
                            start = margin,
                            end = margin,
                            top = V5Spacing.space3,
                            bottom = V5Spacing.space3,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(V5Sizes.tabGridGap),
                        verticalArrangement = Arrangement.spacedBy(V5Spacing.space4),
                    ) {
                        itemsIndexed(
                            items,
                            key = { _, item -> item.key },
                            span = { _, item -> GridItemSpan(if (item is V5OverviewItem.Card) 1 else maxLineSpan) },
                        ) { index, item ->
                            when (item) {
                                is V5OverviewItem.Card -> cardsById[item.id]?.let { card ->
                                    val entrance = rememberOverviewEntrance(
                                        order = V5TabOverviewRules.entranceOrder(index, selectedIndex),
                                        openedAt = openedAt,
                                    )
                                    TabCard(
                                        card = card,
                                        description = V5TabCardDescription(
                                            position = positions[card.id] ?: 0,
                                            total = positions.size,
                                            group = item.group?.name,
                                        ),
                                        onSelect = onSelect,
                                        onClose = onClose,
                                        onCloseRefused = onCloseRefused,
                                        onBounds = onCardBounds,
                                        hidden = card.id == heroCardId,
                                        onLongPress = onCardLongPress,
                                        modifier = Modifier
                                            .animateItem()
                                            .v5GroupFrameLine(frames, item.key)
                                            .graphicsLayer {
                                                val shown = entrance.value
                                                alpha = shown.coerceIn(0f, 1f)
                                                val scale = lerp(V5Motion.OVERVIEW_CARD_START_SCALE, 1f, shown)
                                                scaleX = scale
                                                scaleY = scale
                                            },
                                    )
                                }
                                is V5OverviewItem.GroupHeader -> GroupHeader(
                                    group = item.group,
                                    count = item.count,
                                    onToggle = { onToggleGroup(item.group.id) },
                                    onLongPress = onGroupLongPress?.let { edit -> { edit(item.group.id) } },
                                    modifier = Modifier.animateItem().v5GroupFrameLine(frames, item.key),
                                )
                                is V5OverviewItem.CollapsedGroup -> CollapsedGroup(
                                    group = item.group,
                                    count = item.count,
                                    previews = item.previewIds.mapNotNull(cardsById::get),
                                    onToggle = { onToggleGroup(item.group.id) },
                                    onLongPress = onGroupLongPress?.let { edit -> { edit(item.group.id) } },
                                    modifier = Modifier.animateItem(),
                                )
                                V5OverviewItem.UngroupedHeader -> SectionTitle(
                                    stringResource(R.string.v5_overview_ungrouped),
                                    modifier = Modifier.animateItem(),
                                )
                            }
                        }
                    }
                }
                V5OverviewPrivateLockOverlay(
                    lock = lock,
                    unlocked = state.privateSegment && state.privateLock == null,
                    onUnlock = onUnlockPrivate,
                    onCloseAll = onCloseAllPrivate,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            }
            Toolbar(
                state.profileLabel,
                state.profileIcon,
                onNewTab.takeIf { canAddTab },
                onDone,
                onProfiles,
                dots = state.profileDots,
                onProfileStep = onProfileStep,
                onRecentlyClosed = onRecentlyClosed.takeUnless { state.privateSegment },
            )
        }
    }
}

/** An empty grid says why, and offers the one thing to do next (О-3): never just «No tabs found». */
@Composable
private fun Empty(empty: V5OverviewEmpty, query: String, onNewTab: () -> Unit, modifier: Modifier) {
    val colors = V5Theme.colors
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .widthIn(max = V5Sizes.stateContentMax)
                .padding(horizontal = V5Spacing.space6)
                .testTag(V5OverviewTestTags.Empty),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            val title = when (empty) {
                V5OverviewEmpty.NoMatches -> stringResource(R.string.v5_overview_no_matches, query)
                V5OverviewEmpty.NoPrivateTabs -> stringResource(R.string.v5_overview_private_empty_title)
                V5OverviewEmpty.PrivateUnavailable -> stringResource(R.string.v5_overview_private_unavailable)
                V5OverviewEmpty.NoTabs -> stringResource(R.string.v5_overview_tabs_empty_title)
            }
            Text(
                title,
                style = V5Theme.type.headline,
                color = colors.label,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            if (empty == V5OverviewEmpty.NoPrivateTabs) {
                Text(
                    stringResource(R.string.v5_overview_private_empty_message),
                    style = V5Theme.type.callout,
                    color = colors.labelSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            val action = when (empty) {
                V5OverviewEmpty.NoPrivateTabs -> R.string.v5_menu_new_private_tab
                V5OverviewEmpty.NoTabs -> R.string.cd_new_tab
                V5OverviewEmpty.NoMatches, V5OverviewEmpty.PrivateUnavailable -> null
            }
            if (action != null) {
                V5StatePrimaryAction(
                    V5StateAction(
                        label = stringResource(action),
                        onClick = onNewTab,
                        icon = VolaIcons.Add,
                        testTag = V5OverviewTestTags.EmptyNewTab,
                    ),
                    modifier = Modifier.padding(top = V5Spacing.space2),
                )
            }
        }
    }
}

@Composable
private fun Header(
    query: String,
    onQueryChange: (String) -> Unit,
    onCloseAll: () -> Unit,
    canCloseAll: Boolean,
    onRecentlyClosed: (() -> Unit)? = null,
    margin: Dp = V5Spacing.marginPhone,
) {
    val colors = V5Theme.colors
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = margin, end = V5Spacing.space2, top = V5Spacing.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        V5SearchField(
            query = query,
            onQueryChange = onQueryChange,
            hint = stringResource(R.string.v5_overview_search),
            modifier = Modifier.weight(1f),
            fieldModifier = Modifier.testTag(V5OverviewTestTags.Search),
        )
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(
                    VolaIcons.MoreHoriz,
                    contentDescription = stringResource(R.string.cd_more_options),
                    tint = colors.label,
                    modifier = Modifier.size(v5IconSize(V5Sizes.icon)),
                )
            }
            // «More» offers recently closed tabs and closing every tab here.
            V5PromptSheet(
                visible = menu,
                title = stringResource(R.string.cd_more_options),
                message = null,
                actions = buildList {
                    if (onRecentlyClosed != null) {
                        add(
                            V5PromptAction(
                                label = stringResource(R.string.v5_recently_closed_title),
                                testTag = V5OverviewTestTags.RecentlyClosed,
                                onClick = {
                                    menu = false
                                    onRecentlyClosed()
                                },
                            ),
                        )
                    }
                    add(
                        V5PromptAction(
                            label = stringResource(R.string.action_close_all_tabs),
                            role = V5PromptRole.Destructive,
                            testTag = V5OverviewTestTags.CloseAll,
                            // Nothing in front to close (an empty segment, only pinned tabs): the row says so by fading.
                            enabled = canCloseAll,
                            onClick = {
                                menu = false
                                onCloseAll()
                            },
                        ),
                    )
                },
                onDismiss = { menu = false },
            )
        }
    }
}

@Composable
private fun Segments(
    privateSegment: Boolean,
    counts: V5OverviewCounts,
    onChange: (Boolean) -> Unit,
    margin: Dp = V5Spacing.marginPhone,
) {
    val colors = V5Theme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = margin, end = margin, top = V5Spacing.space3)
            .clip(V5Theme.shapes.full)
            .background(colors.fill)
            .padding(V5Spacing.space1)
            .selectableGroup(),
    ) {
        listOf(false, true).forEach { private ->
            val selected = private == privateSegment
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = V5Sizes.touchTarget)
                    .clip(V5Theme.shapes.full)
                    .background(if (selected) colors.surface else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab, onClick = { onChange(private) })
                    .testTag(if (private) V5OverviewTestTags.SegmentPrivate else V5OverviewTestTags.SegmentTabs),
                contentAlignment = Alignment.Center,
            ) {
                // The name and its count apart (canvas «Overview»): the count lighter, the private
                // segment after the mask. TalkBack reads them as one phrase, «Private · 2».
                val spoken = if (private) {
                    stringResource(R.string.v5_overview_private, counts.private)
                } else {
                    stringResource(R.string.v5_overview_tabs, counts.regular)
                }
                Row(
                    Modifier
                        .padding(horizontal = V5Spacing.space2)
                        .clearAndSetSemantics { contentDescription = spoken },
                    horizontalArrangement = Arrangement.spacedBy(V5Spacing.space1),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (private) {
                        Icon(
                            painterResource(R.drawable.ic_incognito_filled),
                            contentDescription = null,
                            tint = if (selected) colors.label else colors.labelSecondary,
                            modifier = Modifier.size(V5Sizes.overviewFavicon),
                        )
                    }
                    Text(
                        stringResource(if (private) R.string.v5_overview_private_label else R.string.v5_overview_tabs_label),
                        style = V5Theme.type.callout.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (selected) colors.label else colors.labelSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        (if (private) counts.private else counts.regular).toString(),
                        style = V5Theme.type.callout.copy(fontFeatureSettings = "tnum"),
                        color = colors.labelSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabCard(
    card: V5TabCard,
    description: V5TabCardDescription,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onCloseRefused: () -> Unit,
    onBounds: (String, Rect) -> Unit,
    hidden: Boolean,
    modifier: Modifier,
    onLongPress: ((String) -> Unit)? = null,
) {
    val colors = V5Theme.colors
    val shape = V5Theme.shapes.m
    val longPressLabel = stringResource(R.string.v5_group_move_title)
    val pinnedLabel = stringResource(R.string.v5_newtab_pinned)
    val spoken = description.group?.let { group ->
        stringResource(R.string.v5_overview_card_in_group, description.position, description.total, card.title, group)
    } ?: stringResource(R.string.v5_overview_card, description.position, description.total, card.title)
    val view = LocalView.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()
    val moves = V5Motion.rememberAnimationsEnabled()
    val currentMoves by rememberUpdatedState(moves)
    // Swipe sideways to close (system-v5.md, section 7.1): the card follows the finger, fades, and
    // past 40 % of its width or on a fling it leaves on the tabSwipe spring and the tab closes. The
    // tab closes once the card is off screen, so the leaving is seen (M-03) and the grid then closes
    // the gap; a pinned tab springs back, and the host says why.
    var offsetPx by remember(card.id) { mutableFloatStateOf(0f) }
    var settleJob by remember(card.id) { mutableStateOf<Job?>(null) }
    var widthPx by remember { mutableFloatStateOf(0f) }
    val dragState = rememberDraggableState { delta ->
        settleJob?.cancel()
        offsetPx += delta
    }
    Column(
        modifier
            .onSizeChanged { widthPx = it.width.toFloat() }
            .graphicsLayer {
                translationX = offsetPx
                alpha = if (hidden) 0f else V5TabOverviewRules.swipeAlpha(offsetPx, widthPx)
            }
            .draggable(
                state = dragState,
                orientation = Orientation.Horizontal,
                onDragStarted = { settleJob?.cancel() },
                onDragStopped = { velocity ->
                    settleJob?.cancel()
                    settleJob = scope.launch {
                        val closes = V5TabOverviewRules.closes(offsetPx, velocity, widthPx, density)
                        if (closes && card.closable) {
                            view.performV5Haptic(V5Haptic.Confirm)
                            if (currentMoves) {
                                val away = if (offsetPx < 0f) -widthPx * 2 else widthPx * 2
                                animate(offsetPx, away, velocity, V5Motion.tabSwipe.spec()) { value, _ ->
                                    offsetPx = value
                                }
                            }
                            onClose(card.id)
                            // A card still here a moment later was not closed (the overview is leaving): it comes back.
                            delay(V5SwipeToDeleteRules.RETURN_AFTER_MILLIS)
                            if (currentMoves) {
                                animate(offsetPx, 0f, animationSpec = V5Motion.tabSwipe.spec()) { value, _ ->
                                    offsetPx = value
                                }
                            } else {
                                offsetPx = 0f
                            }
                        } else if (closes) {
                            view.performV5Haptic(V5Haptic.Reject)
                            onCloseRefused()
                            if (currentMoves) {
                                animate(offsetPx, 0f, velocity, V5Motion.tabSwipe.spec()) { value, _ ->
                                    offsetPx = value
                                }
                            } else {
                                offsetPx = 0f
                            }
                        } else if (currentMoves) {
                            animate(offsetPx, 0f, velocity, V5Motion.tabSwipe.spec()) { value, _ ->
                                offsetPx = value
                            }
                        } else {
                            offsetPx = 0f
                        }
                    }
                },
            )
            .semantics {
                // «Tab 2 of 5, Recipes, group “Dinner”»; «selected» adds that it is the current one.
                contentDescription = spoken
                selected = card.selected
                // A pinned card has no «×»: TalkBack hears why (О-5).
                if (!card.closable) stateDescription = pinnedLabel
            }
            .combinedClickable(
                role = Role.Button,
                onClick = { onSelect(card.id) },
                onLongClickLabel = longPressLabel.takeIf { onLongPress != null },
                onLongClick = onLongPress?.let { press ->
                    {
                        view.performV5Haptic(V5Haptic.LongPress)
                        press(card.id)
                    }
                },
            )
            .testTag(V5OverviewTestTags.card(card.id)),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(V5Sizes.OVERVIEW_CARD_RATIO)
                .onGloballyPositioned { onBounds(card.id, Rect(it.positionInRoot(), it.size.toSize())) }
                // The current tab wears the accent ring outside its card, past a gap of the background
                // (canvas «Overview»), so the page picture keeps its whole size; a group's color frames
                // the whole group (V5GroupFrames).
                .drawBehind {
                    if (!card.selected) return@drawBehind
                    val ring = V5Sizes.overviewRing.toPx()
                    val inset = V5Sizes.overviewRingGap.toPx() + ring / 2
                    translate(-inset, -inset) {
                        drawOutline(
                            shape.createOutline(Size(size.width + inset * 2, size.height + inset * 2), layoutDirection, this),
                            color = colors.accent,
                            style = Stroke(width = ring),
                        )
                    }
                }
                // The page's card rises above the others (canvas «Overview»): e2, the rest e1.
                .v5Elevation(if (card.selected) V5Elevation.e2 else V5Elevation.e1, shape)
                .clip(shape)
                .background(colors.surfaceHighest),
        ) {
            if (card.preview != null) {
                Image(
                    bitmap = card.preview,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Favicon(card, size = V5Sizes.iconMax)
                }
            }
            if (card.closable) Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(V5Sizes.touchTarget)
                    .clickable(role = Role.Button, onClick = { onClose(card.id) })
                    .testTag(V5OverviewTestTags.close(card.id)),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(V5Sizes.overviewClosePlate)
                        .clip(V5Theme.shapes.full)
                        .background(V5ControlColors.cardClosePlate),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        VolaIcons.Close,
                        // Each card's «×» names its tab, as «Unpin %1$s» on the new tab page does (О-4).
                        contentDescription = stringResource(R.string.v5_overview_close_named, card.title),
                        tint = V5ControlColors.cardCloseGlyph,
                        modifier = Modifier.size(V5Sizes.overviewFavicon),
                    )
                }
            }
        }
        Row(
            Modifier.padding(top = V5Spacing.space2, start = V5Spacing.space1, end = V5Spacing.space1),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
        ) {
            Favicon(card, size = V5Sizes.overviewFavicon)
            Text(
                card.title,
                style = V5Theme.type.footnote,
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            // Seen as well as heard: a pinned card shows its pin where the others have nothing.
            if (!card.closable) {
                Icon(
                    VolaIcons.PushPin,
                    contentDescription = null,
                    tint = colors.labelSecondary,
                    modifier = Modifier.size(V5Sizes.overviewFavicon),
                )
            }
        }
        card.profileBadge?.takeIf(String::isNotBlank)?.let { badge ->
            Text(
                text = badge,
                style = V5Theme.type.caption,
                color = colors.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = V5Spacing.space1, start = V5Spacing.space1)
                    .clip(V5Theme.shapes.full)
                    .background(colors.accentSoft)
                    .padding(horizontal = V5Spacing.space2, vertical = V5Spacing.hairline),
            )
        }
    }
}

@Composable
private fun Favicon(card: V5TabCard, size: Dp) {
    V5SiteTile(card.favicon, site = card.title, size = size)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Toolbar(
    profileLabel: String,
    profileIcon: ImageVector?,
    /** Null where the segment in front cannot have a new tab: no «+» at all rather than a wrong tab. */
    onNewTab: (() -> Unit)?,
    onDone: () -> Unit,
    onProfiles: (() -> Unit)?,
    dots: V5ProfileDots? = null,
    onProfileStep: ((Int) -> Unit)? = null,
    onRecentlyClosed: (() -> Unit)? = null,
) {
    val colors = V5Theme.colors
    val view = LocalView.current
    val opaque = rememberV5OpaqueMaterials()
    val gapPx = with(LocalDensity.current) { V5Spacing.space2.roundToPx() }
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .background(V5Materials.regular.tint(dark = colors.isDark, blurAvailable = false, reduceTransparency = opaque))
            // A sideways swipe on the bar pages through the profiles; on the grid it closes a card.
            .v5ProfileSwipe(dots, onProfileStep)
            .windowInsetsPadding(WindowInsets.navigationBars.union(V5SafeSides))
            .heightIn(min = V5Sizes.bar)
            .padding(horizontal = V5Spacing.space2),
        content = {
            if (onNewTab != null) {
                // «+» on a round plate, as the bar's round buttons (canvas «Overview»); long-press opens recently closed.
                val recentlyClosedLabel = stringResource(R.string.v5_recently_closed_title)
                val newTabClickModifier = if (onRecentlyClosed != null) {
                    Modifier.combinedClickable(
                        role = Role.Button,
                        onClick = onNewTab,
                        onLongClickLabel = recentlyClosedLabel,
                        onLongClick = {
                            view.performV5Haptic(V5Haptic.LongPress)
                            onRecentlyClosed()
                        },
                    )
                } else {
                    Modifier.clickable(role = Role.Button, onClick = onNewTab)
                }
                Box(
                    Modifier
                        .layoutId(TOOLBAR_SLOT_START)
                        .size(V5Sizes.barCapsule)
                        .clip(V5Theme.shapes.full)
                        .background(colors.fill)
                        .then(newTabClickModifier)
                        .testTag(V5OverviewTestTags.NewTab),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        VolaIcons.Add,
                        contentDescription = stringResource(R.string.cd_new_tab),
                        tint = colors.label,
                        modifier = Modifier.size(v5IconSize(V5Sizes.icon)),
                    )
                }
            } else {
                // Keep empty leading target width so the profile chip layout stays symmetric.
                Box(Modifier.layoutId(TOOLBAR_SLOT_START).size(V5Sizes.touchTarget))
            }
            Box(Modifier.layoutId(TOOLBAR_SLOT_CENTER), contentAlignment = Alignment.Center) {
                // The chip keeps its look; tapping it lists the profiles, its touch target is the bar's.
                val chooseLabel = stringResource(R.string.v5_profiles_choose)
                val nextLabel = stringResource(R.string.v5_overview_next_profile)
                val previousLabel = stringResource(R.string.v5_overview_previous_profile)
                val chip = if (onProfiles != null) {
                    Modifier
                        .heightIn(min = V5Sizes.touchTarget)
                        .clickable(role = Role.Button, onClickLabel = chooseLabel, onClick = onProfiles)
                        .semantics {
                            // The swipe's actions for TalkBack (system-v5.md 8: «Next profile»).
                            if (dots != null && onProfileStep != null) {
                                customActions = listOfNotNull(
                                    CustomAccessibilityAction(nextLabel) { onProfileStep(1); true }
                                        .takeIf { V5ProfileDotsRules.target(dots, 1) != null },
                                    CustomAccessibilityAction(previousLabel) { onProfileStep(-1); true }
                                        .takeIf { V5ProfileDotsRules.target(dots, -1) != null },
                                )
                            }
                        }
                        .testTag(V5OverviewTestTags.Profile)
                } else {
                    Modifier
                }
                Box(chip, contentAlignment = Alignment.Center) {
                    Row(
                        Modifier
                            .clip(V5Theme.shapes.full)
                            .background(colors.fill)
                            .padding(start = V5Spacing.space1, end = V5Spacing.space3, top = V5Spacing.space1, bottom = V5Spacing.space1),
                        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The profile's avatar: its symbol, or its first letter, white on its accent.
                        Box(
                            Modifier
                                .size(V5Sizes.overviewAvatar)
                                .clip(V5Theme.shapes.full)
                                .background(colors.accentFill),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (profileIcon != null) {
                                Icon(
                                    profileIcon,
                                    contentDescription = null,
                                    tint = colors.onAccentFill,
                                    modifier = Modifier.size(V5Sizes.overviewFavicon),
                                )
                            } else {
                                Text(V5NewTabRules.letter(profileLabel), style = V5Theme.type.caption, color = colors.onAccentFill)
                            }
                        }
                        Text(
                            profileLabel,
                            style = V5Theme.type.callout.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        dots?.takeIf { it.count > 1 }?.let { V5ProfileDotsRow(it) }
                    }
                }
            }
            Box(
                Modifier
                    .layoutId(TOOLBAR_SLOT_END)
                    .widthIn(min = V5Sizes.touchTarget)
                    .heightIn(min = V5Sizes.touchTarget)
                    .clip(V5Theme.shapes.full)
                    .clickable(role = Role.Button, onClick = onDone)
                    .padding(horizontal = V5Spacing.space2)
                    .testTag(V5OverviewTestTags.Done),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(R.string.action_done),
                    style = V5Theme.type.body.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val startPlaceable = measurables.first { it.layoutId == TOOLBAR_SLOT_START }.measure(loose)
        val endPlaceable = measurables.first { it.layoutId == TOOLBAR_SLOT_END }.measure(loose)
        val centerMaxWidth = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - startPlaceable.width - endPlaceable.width - gapPx * 2).coerceAtLeast(0)
        } else {
            Int.MAX_VALUE
        }
        val centerPlaceable = measurables.first { it.layoutId == TOOLBAR_SLOT_CENTER }
            .measure(loose.copy(maxWidth = centerMaxWidth))
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            (startPlaceable.width + endPlaceable.width + centerPlaceable.width + gapPx * 2)
                .coerceAtLeast(constraints.minWidth)
        }
        val height = maxOf(constraints.minHeight, startPlaceable.height, centerPlaceable.height, endPlaceable.height)
        val centerX = V5TabOverviewRules.toolbarCenterItemX(
            widthPx = width,
            startWidthPx = startPlaceable.width,
            endWidthPx = endPlaceable.width,
            itemWidthPx = centerPlaceable.width,
            gapPx = gapPx,
        )
        layout(width, height) {
            startPlaceable.placeRelative(0, (height - startPlaceable.height) / 2)
            centerPlaceable.placeRelative(centerX, (height - centerPlaceable.height) / 2)
            endPlaceable.placeRelative(width - endPlaceable.width, (height - endPlaceable.height) / 2)
        }
    }
}

private const val TOOLBAR_SLOT_START = "start"
private const val TOOLBAR_SLOT_CENTER = "center"
private const val TOOLBAR_SLOT_END = "end"

/**
 * A card's entrance into the overview: 0 → 1 on the overviewEnter spring after [order] steps of
 * [V5Motion.OVERVIEW_CARD_STAGGER_MILLIS]. Already 1 for a card composed after the overview opened
 * (scrolled in) and without system animations, where the overview only fades in as a whole.
 */
@Composable
private fun rememberOverviewEntrance(order: Int, openedAt: Long): Animatable<Float, AnimationVector1D> {
    val animated = V5Motion.rememberAnimationsEnabled()
    val entrance = remember {
        val opening = SystemClock.uptimeMillis() - openedAt < V5Motion.OVERVIEW_ENTRANCE_WINDOW_MILLIS
        Animatable(if (animated && opening) 0f else 1f)
    }
    LaunchedEffect(Unit) {
        if (entrance.value < 1f) {
            delay(order.toLong() * V5Motion.OVERVIEW_CARD_STAGGER_MILLIS)
            entrance.animateTo(1f, V5Motion.overviewEnter.spec())
        }
    }
    return entrance
}

/** Two cards a row on a phone (one on narrow screens at 180%+ font), more on Medium/Expanded ([V5TabOverviewRules.columnsForWindow]). */
private data class V5OverviewColumns(
    private val windowSizeClass: V5WindowSizeClass,
) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val count = V5TabOverviewRules.columnsForWindow(
            availableWidthDp = availableSize.toDp().value,
            windowWidthDp = windowSizeClass.widthDp,
            minCardWidthDp = V5Sizes.tabCardMinWidth.value,
            gapDp = spacing.toDp().value,
            fontScale = fontScale,
        )
        val cells = availableSize - spacing * (count - 1)
        return List(count) { index -> cells / count + if (index < cells % count) 1 else 0 }
    }
}
