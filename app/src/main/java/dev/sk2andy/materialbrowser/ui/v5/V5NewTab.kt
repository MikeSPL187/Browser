package dev.sk2andy.materialbrowser.ui.v5

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.data.EssentialsRules
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Elevation
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.currentV5WindowSizeClass
import dev.sk2andy.materialbrowser.ui.theme.v5.performV5Haptic
import dev.sk2andy.materialbrowser.ui.theme.v5.rememberV5OpaqueMaterials
import dev.sk2andy.materialbrowser.ui.theme.v5.v5Elevation
import kotlinx.coroutines.launch

object V5NewTabTestTags {
    const val Page = "v5_new_tab"
    const val Profile = "v5_new_tab_profile"
    const val Edit = "v5_new_tab_edit"
    const val Add = "v5_new_tab_add"
    const val Report = "v5_new_tab_report"
    const val ReportMore = "v5_new_tab_report_more"
    const val PinnedNote = "v5_new_tab_pinned_note"
    fun pinned(id: String) = "v5_new_tab_pinned:$id"
    fun recent(id: String) = "v5_new_tab_recent:$id"
}

/** A pinned site: its name under the tile, and its icon if the site has one. */
@Immutable
data class V5PinnedSite(val id: String, val title: String, val icon: ImageBitmap?)

/** A tab used lately, to carry on with. */
@Immutable
data class V5RecentTab(val id: String, val title: String, val host: String, val favicon: ImageBitmap?)

/** The week of the privacy report as the new tab's card shows it. */
@Immutable
data class V5NewTabReport(val total: Int, val daily: List<Int>, val weekdays: List<String>)

@Immutable
data class V5NewTabState(
    /** The profile chip; null keeps the top empty. */
    val profileLabel: String?,
    val pinned: List<V5PinnedSite>,
    /** False once the profile pins as many sites as it may keep. */
    val canAdd: Boolean,
    /** Null when the user hid the card. */
    val report: V5NewTabReport?,
    val recent: List<V5RecentTab>,
    /** The profile's symbol on its accent; null shows the name's first letter. */
    val profileIcon: ImageVector? = null,
    /** False where nothing can be changed (a preview of the next tab): no «Edit» then (Н-8). */
    val canEdit: Boolean = true,
    /** Set while the profile has nothing of its own yet («EmptyStart»). */
    val fresh: V5NewTabFresh? = null,
)

/**
 * The v5 new tab (V13a, canvas screen «а», system-v5.md section 11): a light wash of the profile's
 * accent at the top, the profile, pinned sites four to a row — each tile is its own icon over a blurred
 * copy of it, Zen's trick — the week of the privacy report and the tabs used last. «Edit» turns a tap
 * on a tile into «remove»; back or «Done» ends it.
 */
@Composable
fun V5NewTab(
    state: V5NewTabState,
    onOpenPinned: (String) -> Unit,
    onRemovePinned: (String) -> Unit,
    onAddPinned: () -> Unit,
    onOpenReport: () -> Unit,
    onHideReport: () -> Unit,
    onOpenRecent: (String) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    /** A pinned site was dragged (or moved by TalkBack) to a new place among the pinned ones. */
    onMovePinned: (id: String, toIndex: Int) -> Unit = { _, _ -> },
    onCopyFavorites: () -> Unit = {},
    onMoveTabs: () -> Unit = {},
    /** Opens the profiles sheet when the profile chip is tapped; null keeps it non-interactive. */
    onProfiles: (() -> Unit)? = null,
) {
    val colors = V5Theme.colors
    val windowSizeClass = currentV5WindowSizeClass()
    val horizontalMargin = windowSizeClass.horizontalMargin
    val pinnedColumns = V5NewTabRules.columnsForWindow(
        widthDp = windowSizeClass.widthDp,
        fontScale = LocalDensity.current.fontScale,
    )
    var editing by rememberSaveable { mutableStateOf(false) }
    val nothingPinned = state.pinned.isEmpty()
    LaunchedEffect(nothingPinned) { if (nothingPinned) editing = false }
    BackHandler(enabled = editing) { editing = false }
    Box(
        modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag(V5NewTabTestTags.Page),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(V5Sizes.newTabWash)
                .background(Brush.verticalGradient(listOf(colors.accentSoft, Color.Transparent))),
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                // On a tablet the page keeps a phone's column, centered; it scrolls across the window.
                .wrapContentWidth(Alignment.CenterHorizontally)
                .widthIn(max = V5Sizes.wideColumnMax)
                .padding(contentPadding)
                .windowInsetsPadding(V5SafeSides)
                .padding(horizontal = horizontalMargin, vertical = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space6),
        ) {
            state.profileLabel?.let { ProfileChip(it, state.profileIcon, onProfiles) }
            state.fresh?.let { V5FreshTitle(it) }
            Pinned(
                state = state,
                columns = pinnedColumns,
                editing = editing,
                onEditingChange = { editing = it },
                onOpen = onOpenPinned,
                onRemove = onRemovePinned,
                onAdd = onAddPinned,
                onMove = onMovePinned,
            )
            // Pinned, then where to carry on, then the week's protection (canvas «Main»).
            val fresh = state.fresh
            if (fresh != null && (fresh.copyFrom != null || fresh.canMoveTabs)) {
                V5FreshCard(fresh, onCopy = onCopyFavorites, onMove = onMoveTabs)
            }
            if (state.recent.isNotEmpty()) Recent(state.recent, onOpenRecent)
            if (fresh == null) state.report?.let { ReportCard(it, onOpenReport, onHideReport) }
        }
    }
}

@Composable
private fun ProfileChip(label: String, icon: ImageVector?, onClick: (() -> Unit)? = null) {
    val colors = V5Theme.colors
    val chooseLabel = stringResource(R.string.v5_profiles_choose)
    Box(
        Modifier
            .heightIn(min = V5Sizes.touchTarget)
            .then(
                if (onClick != null) {
                    Modifier
                        .clip(V5Theme.shapes.full)
                        .clickable(role = Role.Button, onClickLabel = chooseLabel, onClick = onClick)
                        .testTag(V5NewTabTestTags.Profile)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .heightIn(min = V5Sizes.profileChip)
                .clip(V5Theme.shapes.full)
                .background(colors.surface)
                .padding(start = V5Spacing.space1, end = V5Spacing.space4, top = V5Spacing.space1, bottom = V5Spacing.space1),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
        ) {
            Box(
                Modifier
                    .size(V5Sizes.overviewAvatar)
                    .clip(V5Theme.shapes.full)
                    .background(colors.accentFill),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = colors.onAccentFill,
                        modifier = Modifier.size(V5Sizes.overviewFavicon),
                    )
                } else {
                    Text(V5NewTabRules.letter(label), style = V5Theme.type.footnote, color = colors.onAccentFill)
                }
            }
            Text(label, style = V5Theme.type.headline, color = colors.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    action: String? = null,
    onAction: () -> Unit = {},
    actionTag: String = "",
    /** A quiet count after the title, such as «8 of 12». */
    count: String? = null,
) {
    val colors = V5Theme.colors
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
        ) {
            Text(
                title,
                style = V5Theme.type.title,
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .alignByBaseline()
                    .semantics { heading() },
            )
            if (!count.isNullOrEmpty()) {
                Text(
                    count,
                    style = V5Theme.type.footnote,
                    color = colors.labelSecondary,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline(),
                )
            }
        }
        if (action != null) {
            Box(
                Modifier
                    .heightIn(min = V5Sizes.touchTarget)
                    .clip(V5Theme.shapes.full)
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = V5Spacing.space2)
                    .testTag(actionTag),
                contentAlignment = Alignment.Center,
            ) {
                Text(action, style = V5Theme.type.body, color = colors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The pinned sites. While editing, a long press lifts a tile and it follows the finger; the others
 * make room at once and the drop saves the new place. Outside editing a long press starts it.
 */
@Composable
private fun Pinned(
    state: V5NewTabState,
    columns: Int,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onOpen: (String) -> Unit,
    onRemove: (String) -> Unit,
    onAdd: () -> Unit,
    onMove: (String, Int) -> Unit,
) {
    val view = LocalView.current
    val ids = state.pinned.map { it.id }
    val byId = state.pinned.associateBy { it.id }
    // Where each tile sits in the root, before any drag offset, to find the tile under the finger.
    val bounds = remember { HashMap<String, Rect>() }
    var dragId by remember { mutableStateOf<String?>(null) }
    var dragOrder by remember { mutableStateOf(emptyList<String>()) }
    var pointer by remember { mutableStateOf(Offset.Zero) }
    var grab by remember { mutableStateOf(Offset.Zero) }
    val currentIds by rememberUpdatedState(ids)
    val move by rememberUpdatedState(onMove)
    val shown = if (dragId == null) ids else dragOrder
    val moveEarlier = stringResource(R.string.v5_newtab_move_earlier)
    val moveLater = stringResource(R.string.v5_newtab_move_later)
    // Unpinned sites leave no bounds behind (Н-7).
    bounds.keys.retainAll(ids.toSet())
    // Motion (Н-2): each tile's last place in the section, so a tile that moves (another unpinned,
    // the order changed) glides there on the tabSwipe spring instead of jumping; an unpinned tile
    // fades first; a dropped tile lands from under the finger. Without animations they only fade.
    var section by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val places = remember { HashMap<String, Offset>() }
    places.keys.retainAll(ids.toSet())
    var removingId by remember { mutableStateOf<String?>(null) }
    var landingId by remember { mutableStateOf<String?>(null) }
    var landingFrom by remember { mutableStateOf(Offset.Zero) }
    val remove by rememberUpdatedState(onRemove)
    val scope = rememberCoroutineScope()
    Column(
        Modifier
            .onGloballyPositioned { section = it }
            .then(
                if (editing) {
                    Modifier.pointerInput(Unit) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { local ->
                                val rootPoint = section?.takeIf { it.isAttached }?.localToRoot(local)
                                    ?: return@detectDragGesturesAfterLongPress
                                val picked = currentIds.firstOrNull { candidate ->
                                    bounds[candidate]?.contains(rootPoint) == true
                                } ?: return@detectDragGesturesAfterLongPress
                                val start = bounds[picked] ?: return@detectDragGesturesAfterLongPress
                                grab = rootPoint - start.topLeft
                                pointer = rootPoint
                                dragOrder = currentIds
                                dragId = picked
                                view.performV5Haptic(V5Haptic.DragStart)
                            },
                            onDrag = { change, amount ->
                                val activeId = dragId ?: return@detectDragGesturesAfterLongPress
                                change.consume()
                                pointer += amount
                                val under = dragOrder.firstOrNull { other ->
                                    other != activeId && bounds[other]?.contains(pointer) == true
                                }
                                if (under != null) {
                                    dragOrder = V5NewTabRules.moved(dragOrder, activeId, dragOrder.indexOf(under))
                                    view.performV5Haptic(V5Haptic.SegmentTick)
                                }
                            },
                            onDragEnd = {
                                val activeId = dragId ?: return@detectDragGesturesAfterLongPress
                                val to = dragOrder.indexOf(activeId)
                                // The tile lands from where it was let go (Н-7а).
                                landingFrom = pointer - grab
                                landingId = activeId
                                dragId = null
                                if (to >= 0 && to != currentIds.indexOf(activeId)) move(activeId, to)
                            },
                            onDragCancel = { dragId = null },
                        )
                    }
                } else {
                    Modifier
                },
            ),
        verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
    ) {
        SectionHeader(
            title = stringResource(R.string.v5_newtab_pinned),
            action = when {
                state.pinned.isEmpty() || !state.canEdit -> null
                editing -> stringResource(R.string.v5_newtab_done)
                else -> stringResource(R.string.v5_newtab_edit)
            },
            onAction = { onEditingChange(!editing) },
            actionTag = V5NewTabTestTags.Edit,
            // How many of the twelve are taken, so the limit is never a surprise (canvas «Main»).
            count = if (state.pinned.isNotEmpty() && state.canEdit) {
                stringResource(R.string.v5_newtab_pinned_count, state.pinned.size, EssentialsRules.MAX_ENTRIES)
            } else {
                null
            },
        )
        val note = V5NewTabRules.pinnedNote(pinnedCount = state.pinned.size, canAdd = state.canAdd, editing = editing)
        // A fresh profile shows empty slots instead of the note.
        if (note != null && state.fresh == null) {
            Text(
                stringResource(
                    when (note) {
                        V5NewTabRules.PinnedNote.Empty -> R.string.v5_newtab_pinned_empty
                        V5NewTabRules.PinnedNote.Full -> R.string.v5_newtab_pinned_full
                    },
                ),
                style = V5Theme.type.footnote,
                color = V5Theme.colors.labelSecondary,
                modifier = Modifier.testTag(V5NewTabTestTags.PinnedNote),
            )
        }
        V5NewTabRules.rows(shown.size, canAdd = state.canAdd && !editing, columns = columns).forEach { row ->
            val lifted = row.any { it is V5NewTabRules.Cell.Site && shown[it.index] == dragId }
            Row(Modifier.fillMaxWidth().zIndex(if (lifted) 1f else 0f)) {
                row.forEach { cell ->
                    val cellModifier = Modifier.weight(1f)
                    when (cell) {
                        is V5NewTabRules.Cell.Site -> {
                            val id = shown[cell.index]
                            key(id) {
                            val site = byId[id]
                            if (site == null) {
                                Spacer(cellModifier)
                            } else {
                                val index = cell.index
                                val dragging = id == dragId
                                val glide = remember(id) { Animatable(Offset.Zero, Offset.VectorConverter) }
                                val fade = remember(id) { Animatable(1f) }
                                LaunchedEffect(removingId == id) {
                                    if (removingId != id) return@LaunchedEffect
                                    fade.animateTo(0f, if (V5Motion.animationsEnabled) V5Motion.effects.spec() else V5Motion.reducedFade())
                                    removingId = null
                                    remove(id)
                                }
                                LaunchedEffect(landingId == id) {
                                    if (landingId != id) return@LaunchedEffect
                                    val base = bounds[id]
                                    if (base != null && V5Motion.animationsEnabled) {
                                        glide.snapTo(landingFrom - base.topLeft)
                                        glide.animateTo(Offset.Zero, V5Motion.tabSwipe.spec())
                                    }
                                    landingId = null
                                }
                                PinnedTile(
                                    site = site,
                                    editing = editing,
                                    onClick = {
                                        if (!editing) onOpen(id) else if (dragId == null && removingId == null) removingId = id
                                    },
                                    // While editing, omit onLongClick so parent detectDragGesturesAfterLongPress
                                    // receives pointer moves; dragId != null suppresses tap-to-unpin on lift.
                                    onLongClick = if (editing) {
                                        null
                                    } else {
                                        {
                                            view.performV5Haptic(V5Haptic.LongPress)
                                            onEditingChange(true)
                                        }
                                    },
                                    modifier = cellModifier
                                        .onGloballyPositioned { coordinates ->
                                            bounds[id] = coordinates.boundsInRoot()
                                            val place = section?.takeIf { it.isAttached }?.localPositionOf(coordinates, Offset.Zero)
                                            val before = place?.let { places.put(id, it) }
                                            if (place != null && before != null && before != place && !dragging &&
                                                landingId != id && V5Motion.animationsEnabled
                                            ) {
                                                scope.launch {
                                                    glide.snapTo(glide.value + before - place)
                                                    glide.animateTo(Offset.Zero, V5Motion.tabSwipe.spec())
                                                }
                                            }
                                        }
                                        .graphicsLayer {
                                            val base = bounds[id]
                                            alpha = fade.value
                                            if (dragging && base != null) {
                                                translationX = pointer.x - grab.x - base.left
                                                translationY = pointer.y - grab.y - base.top
                                                scaleX = PINNED_LIFT_SCALE
                                                scaleY = PINNED_LIFT_SCALE
                                            } else {
                                                translationX = glide.value.x
                                                translationY = glide.value.y
                                            }
                                        }
                                        .semantics {
                                            if (editing) {
                                                customActions = buildList {
                                                    if (index > 0) {
                                                        add(CustomAccessibilityAction(moveEarlier) { move(id, index - 1); true })
                                                    }
                                                    if (index < shown.lastIndex) {
                                                        add(CustomAccessibilityAction(moveLater) { move(id, index + 1); true })
                                                    }
                                                }
                                            }
                                        },
                                )
                            }
                            }
                        }
                        V5NewTabRules.Cell.Add -> AddTile(onAdd, cellModifier, inviting = state.fresh != null)
                    }
                }
                repeat((columns - row.size).coerceAtLeast(0)) {
                    if (state.fresh != null) V5FreshSlot(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun PinnedTile(
    site: V5PinnedSite,
    editing: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier,
) {
    val colors = V5Theme.colors
    // TalkBack reads the name under the tile; while editing, the action says it removes the site.
    val removeLabel = stringResource(R.string.v5_newtab_remove_pinned, site.title)
    TileCell(
        label = site.title,
        onClick = onClick,
        onClickLabel = if (editing) removeLabel else null,
        onLongClick = onLongClick,
        onLongClickLabel = if (editing) null else stringResource(R.string.v5_newtab_edit),
        modifier = modifier.testTag(V5NewTabTestTags.pinned(site.id)),
    ) {
        Box(
            Modifier
                .size(V5Sizes.pinnedTile)
                .v5Elevation(V5Elevation.e1, V5Theme.shapes.m)
                .clip(V5Theme.shapes.m),
            contentAlignment = Alignment.Center,
        ) {
            val icon = site.icon
            if (icon != null) {
                val opaque = rememberV5OpaqueMaterials()
                val blurred: ImageBitmap? = remember(icon, opaque) {
                    if (!V5NewTabRules.showsPinnedBlur(hasIcon = true, opaque = opaque)) {
                        null
                    } else {
                        val source = icon.asAndroidBitmap()
                        if (!source.isRecycled && source.width > 0 && source.height > 0) {
                            val (width, height) = V5NewTabRules.pinnedBlurredSize(source.width, source.height)
                            if (width > 0 && height > 0) {
                                Bitmap.createScaledBitmap(source, width, height, true).asImageBitmap()
                            } else {
                                null
                            }
                        } else {
                            null
                        }
                    }
                }
                if (blurred != null) {
                    // The site's own colors behind it, without anyone choosing them.
                    Image(
                        bitmap = blurred,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.matchParentSize(),
                    )
                    Box(Modifier.matchParentSize().background(colors.surface.copy(alpha = PINNED_VEIL_ALPHA)))
                } else {
                    Box(Modifier.matchParentSize().background(colors.surface))
                }
                Image(
                    icon,
                    contentDescription = null,
                    modifier = Modifier.size(V5Sizes.pinnedFavicon).clip(V5Theme.shapes.xs),
                )
            } else {
                val tile = V5NewTabRules.letterTile(site.id)
                Box(Modifier.matchParentSize().background(tile.color))
                Text(V5NewTabRules.letter(site.title), style = V5Theme.type.title, color = tile.glyph)
            }
        }
        // The «−» badges come in with the edit mode on a short spring; without animations they fade.
        val moves = V5Motion.rememberAnimationsEnabled()
        AnimatedVisibility(
            visible = editing,
            enter = if (moves) scaleIn(V5Motion.glance.spec()) + fadeIn(V5Motion.effects.spec()) else fadeIn(V5Motion.reducedFade()),
            exit = if (moves) scaleOut(V5Motion.effects.spec()) + fadeOut(V5Motion.effects.spec()) else fadeOut(V5Motion.reducedFade()),
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = -V5Spacing.space1, y = -V5Spacing.space1),
        ) {
            Box(
                Modifier
                    .size(V5Sizes.pinnedBadge)
                    .clip(V5Theme.shapes.full)
                    .background(colors.labelSecondary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(VolaIcons.Remove, contentDescription = null, tint = colors.background, modifier = Modifier.size(V5Sizes.iconSmall))
            }
        }
    }
}

@Composable
private fun AddTile(onAdd: () -> Unit, modifier: Modifier, inviting: Boolean = false) {
    val colors = V5Theme.colors
    val label = stringResource(R.string.v5_newtab_add)
    // On a fresh profile «Add» is the first thing to do, so it takes the accent (EmptyStart).
    TileCell(
        label = label,
        onClick = onAdd,
        onClickLabel = null,
        modifier = modifier.testTag(V5NewTabTestTags.Add),
        labelColor = if (inviting) colors.accent else colors.labelSecondary,
    ) {
        Box(
            Modifier
                .size(V5Sizes.pinnedTile)
                .clip(V5Theme.shapes.m)
                .background(if (inviting) colors.accentSoft else colors.fill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                VolaIcons.Add,
                contentDescription = null,
                tint = if (inviting) colors.accent else colors.labelSecondary,
                modifier = Modifier.size(V5Sizes.icon),
            )
        }
    }
}

/** A tile with its name under it; the tile box is [tile]'s scope, so a badge can sit on its corner. */
@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun TileCell(
    label: String,
    onClick: () -> Unit,
    onClickLabel: String?,
    modifier: Modifier,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    labelColor: Color = V5Theme.colors.labelSecondary,
    tile: @Composable BoxScope.() -> Unit,
) {
    Column(
        modifier
            .clip(V5Theme.shapes.m)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = onClickLabel,
                onClick = onClick,
                onLongClickLabel = onLongClickLabel.takeIf { onLongClick != null },
                onLongClick = onLongClick,
            )
            .padding(vertical = V5Spacing.space1),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(V5Spacing.space1),
    ) {
        Box(content = tile)
        Text(
            label,
            style = V5Theme.type.caption,
            color = labelColor,
            // Two lines, as Safari's favorites: a large font still leaves a name readable (Н-5).
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = V5Spacing.space1),
        )
    }
}

/** The week of the privacy report; a tap opens the whole report, «•••» hides the card. */
@Composable
private fun ReportCard(report: V5NewTabReport, onOpen: () -> Unit, onHide: () -> Unit) {
    val colors = V5Theme.colors
    val more = stringResource(R.string.v5_newtab_report_more)
    val moreLabel = stringResource(R.string.v5_newtab_more)
    var menu by remember { mutableStateOf(false) }
    // A card on the new tab has the `l` corner (system-v5.md 3) and lifts by e1.
    Column(
        Modifier
            .fillMaxWidth()
            .v5Elevation(V5Elevation.e1, V5Theme.shapes.l)
            .clip(V5Theme.shapes.l)
            .background(colors.surface)
            .clickable(role = Role.Button, onClickLabel = more, onClick = onOpen)
            .padding(start = V5Spacing.space4, end = V5Spacing.space1, top = V5Spacing.space1, bottom = V5Spacing.space4)
            .testTag(V5NewTabTestTags.Report),
        verticalArrangement = Arrangement.spacedBy(V5Spacing.space2),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2)) {
            Icon(VolaIcons.ShieldLock, contentDescription = null, tint = colors.accent, modifier = Modifier.size(V5Sizes.iconSmall))
            Text(
                stringResource(R.string.v5_report_title),
                style = V5Theme.type.headline,
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box {
                Box(
                    Modifier
                        .size(V5Sizes.touchTarget)
                        .clip(V5Theme.shapes.full)
                        .clickable(role = Role.Button, onClick = { menu = true })
                        .semantics { contentDescription = moreLabel }
                        .testTag(V5NewTabTestTags.ReportMore),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(VolaIcons.MoreHoriz, contentDescription = null, tint = colors.labelSecondary, modifier = Modifier.size(V5Sizes.iconSmall))
                }
                V5PromptSheet(
                    visible = menu,
                    title = stringResource(R.string.v5_report_title),
                    // Hiding has no «Undo»: the sheet says where the card comes back (Н-6).
                    message = stringResource(R.string.v5_report_hide_card_message),
                    actions = listOf(
                        V5PromptAction(
                            label = stringResource(R.string.v5_report_hide_card),
                            onClick = {
                                menu = false
                                onHide()
                            },
                        ),
                    ),
                    onDismiss = { menu = false },
                )
            }
        }
        Column(
            Modifier.padding(end = V5Spacing.space3),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space2),
        ) {
            V5ReportTotal(report.total)
            if (report.total > 0) {
                V5ReportChart(report.daily)
                Row(horizontalArrangement = Arrangement.spacedBy(V5Sizes.reportBarGap)) {
                    report.weekdays.forEach { day ->
                        Text(
                            day,
                            style = V5Theme.type.caption,
                            color = colors.labelSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                Text(stringResource(R.string.v5_report_empty), style = V5Theme.type.footnote, color = colors.labelSecondary)
            }
            Text(more, style = V5Theme.type.footnote, color = colors.accent)
        }
    }
}

@Composable
private fun Recent(tabs: List<V5RecentTab>, onOpen: (String) -> Unit) {
    val colors = V5Theme.colors
    Column(verticalArrangement = Arrangement.spacedBy(V5Spacing.space3)) {
        SectionHeader(stringResource(R.string.v5_newtab_recent))
        Column(
            Modifier
                .fillMaxWidth()
                .v5Elevation(V5Elevation.e1, V5Theme.shapes.m)
                .clip(V5Theme.shapes.m)
                .background(colors.surface),
        ) {
            tabs.forEach { tab ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = V5Sizes.rowTwoLine)
                        .clickable(role = Role.Button, onClick = { onOpen(tab.id) })
                        .padding(horizontal = V5Spacing.space4, vertical = V5Spacing.space2)
                        .testTag(V5NewTabTestTags.recent(tab.id)),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(V5Spacing.space3),
                ) {
                    V5SiteTile(tab.favicon, site = tab.host, size = V5Sizes.iconSmall)
                    Column(Modifier.weight(1f)) {
                        Text(tab.title, style = V5Theme.type.body, color = colors.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(tab.host, style = V5Theme.type.footnote, color = colors.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** A lifted tile grows a little under the finger. */
private const val PINNED_LIFT_SCALE = 1.08f

/** How much of the surface lies over a tile's blurred icon, so the icon on top stands out. */
private const val PINNED_VEIL_ALPHA = 0.35f
