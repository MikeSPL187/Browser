package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.DistractionPickingStep
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Materials
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Motion
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Tile
import dev.sk2andy.materialbrowser.ui.theme.v5.rememberV5OpaqueMaterials

object V5DistractionsPanelTestTags {
    const val Panel = "v5_distractions_panel"
    const val ShowHidden = "v5_distractions_show_hidden"
    const val Undo = "v5_distractions_undo"
    const val Done = "v5_distractions_done"
    const val Step = "v5_distractions_step"
    const val Choice = "v5_distractions_choice"
    const val ChoiceHide = "v5_distractions_choice_hide"
    const val ChoiceLarger = "v5_distractions_choice_larger"
    const val ChoiceCancel = "v5_distractions_choice_cancel"
}

/**
 * The «Hide distracting items» hint while a page is in choosing mode (V20, canvas screen «k1»,
 * system-v5.md section 12): at the top edge, since the bar is at the bottom. A tap on the page
 * outlines a block, a second tap hides it; «Undo» brings back the block hidden last, «Show hidden
 * items» all of the site's, and «Done» ends choosing. In a private tab the choice lasts only until
 * the private tabs close.
 */
@Composable
fun V5DistractionsPanel(
    visible: Boolean,
    site: String,
    privateTab: Boolean,
    /** Whether the site has blocks hidden, which «Show hidden items» brings back. */
    hasHidden: Boolean,
    /** A block was hidden since choosing started: «Undo» takes the place of «Show hidden items». */
    canUndo: Boolean,
    /** What the last tap did, said under the hint, so TalkBack hears the outline and the hiding. */
    step: DistractionPickingStep,
    onUndo: () -> Unit,
    onShowHidden: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    /** Set false when the caller's top clearance already includes the status bar (tablet/top bar). */
    includeStatusBarPadding: Boolean = true,
) {
    // Without system animations the panel only fades (plan-v5.md, section 5).
    val animated = V5Motion.rememberAnimationsEnabled()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (animated) slideInVertically { -it } + fadeIn() else fadeIn(V5Motion.reducedFade()),
        exit = if (animated) slideOutVertically { -it } + fadeOut() else fadeOut(V5Motion.reducedFade()),
    ) {
        val colors = V5Theme.colors
        val opaque = rememberV5OpaqueMaterials()
        val shape = V5Theme.shapes.l
        val title = stringResource(R.string.v5_distractions_hint)
        Box(
            Modifier
                .fillMaxWidth()
                .then(if (includeStatusBarPadding) Modifier.statusBarsPadding() else Modifier)
                .windowInsetsPadding(V5SafeSides),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier
                    .widthIn(max = V5Sizes.wideColumnMax)
                    .fillMaxWidth()
                    .padding(horizontal = V5Spacing.marginPhone, vertical = V5Spacing.space2)
                    .clip(shape)
                    .background(V5Materials.thick.tint(dark = colors.isDark, blurAvailable = false, reduceTransparency = opaque))
                    .border(V5Spacing.hairline, colors.edge, shape)
                    .semantics { paneTitle = title }
                    .padding(V5Spacing.space4)
                    .testTag(V5DistractionsPanelTestTags.Panel),
                verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
            ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(V5Spacing.space3),
            ) {
                Box(
                    Modifier
                        .size(V5Sizes.suggestionTile)
                        .clip(V5Theme.shapes.xs)
                        .background(V5Tile.Blue.color),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(VolaIcons.VisibilityOff, contentDescription = null, tint = V5Tile.Blue.glyph, modifier = Modifier.size(V5Sizes.iconSmall))
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = V5Theme.type.headline, color = colors.label)
                    // What the last tap did takes the line's place, in a polite live region: TalkBack
                    // says the outline and the hiding, which only show on the page.
                    Text(
                        when {
                            step == DistractionPickingStep.Selected -> stringResource(R.string.v5_distractions_selected)
                            step == DistractionPickingStep.Hidden -> stringResource(R.string.v5_distractions_hidden)
                            privateTab -> stringResource(R.string.v5_distractions_private)
                            else -> stringResource(R.string.v5_distractions_site, site)
                        },
                        style = V5Theme.type.footnote,
                        color = colors.labelSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .testTag(V5DistractionsPanelTestTags.Step)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            PanelActionsRow(
                canUndo = canUndo,
                hasHidden = hasHidden,
                onUndo = onUndo,
                onShowHidden = onShowHidden,
                onDone = onDone,
            )
        }
        }
    }
}

@Composable
private fun PanelActionsRow(
    canUndo: Boolean,
    hasHidden: Boolean,
    onUndo: () -> Unit,
    onShowHidden: () -> Unit,
    onDone: () -> Unit,
) {
    val colors = V5Theme.colors
    val density = LocalDensity.current
    val gapPx = with(density) { V5Spacing.space2.roundToPx() }
    val minTouchHeightPx = with(density) { V5Sizes.touchTarget.roundToPx() }
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        content = {
            if (canUndo) {
                PanelButton(
                    text = stringResource(R.string.v5_distractions_undo),
                    background = colors.fill,
                    content = colors.label,
                    onClick = onUndo,
                    modifier = Modifier.testTag(V5DistractionsPanelTestTags.Undo),
                )
            }
            if (hasHidden) {
                PanelButton(
                    text = stringResource(R.string.v5_distractions_show_all),
                    background = colors.fill,
                    content = colors.label,
                    onClick = onShowHidden,
                    modifier = Modifier.testTag(V5DistractionsPanelTestTags.ShowHidden),
                )
            }
            PanelButton(
                text = stringResource(R.string.v5_distractions_done),
                background = colors.accentFill,
                content = colors.onAccentFill,
                onClick = onDone,
                modifier = Modifier.testTag(V5DistractionsPanelTestTags.Done),
            )
        },
    ) { measurables, constraints ->
        val maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val maxHeight = constraints.maxHeight
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        fun safeMinHeight(desired: Int): Int =
            if (constraints.hasBoundedHeight) desired.coerceIn(0, maxHeight) else desired.coerceAtLeast(0)

        val prefWidths = measurables.map { it.maxIntrinsicWidth(Int.MAX_VALUE) }
        val plan = V5DistractionsPanelRules.planActions(
            maxWidthPx = maxWidth,
            gapPx = gapPx,
            prefWidthsPx = prefWidths,
        )
        if (plan.singleRow) {
            val intrinsicHeights = measurables.mapIndexed { idx, measurable ->
                val widthForHeight = if (constraints.hasBoundedWidth) prefWidths[idx].coerceIn(0, maxWidth) else Int.MAX_VALUE
                measurable.maxIntrinsicHeight(widthForHeight)
            }
            val minRowHeight = safeMinHeight(maxOf(constraints.minHeight, minTouchHeightPx, intrinsicHeights.maxOrNull() ?: 0))
            // Single pass per Measurable: Compose forbids calling measure() more than once.
            val placed = measurables.map { measurable ->
                measurable.measure(loose.copy(maxWidth = maxWidth, minHeight = minRowHeight))
            }
            val rowHeight = maxOf(minRowHeight, placed.maxOfOrNull { it.height } ?: 0)
            val width = if (constraints.hasBoundedWidth) {
                maxWidth
            } else {
                (placed.sumOf { it.width } + gapPx * (placed.size - 1).coerceAtLeast(0))
                    .coerceAtLeast(constraints.minWidth)
            }
            layout(width, rowHeight) {
                var startX = 0
                val lastIdx = placed.lastIndex
                placed.forEachIndexed { idx, placeable ->
                    val y = (rowHeight - placeable.height) / 2
                    if (idx < lastIdx) {
                        placeable.placeRelative(startX, y)
                        startX += placeable.width + gapPx
                    } else {
                        placeable.placeRelative((width - placeable.width).coerceAtLeast(startX), y)
                    }
                }
            }
        } else {
            val secondaryCount = measurables.size - 1
            val row1IntrinsicHeights = (0 until secondaryCount).map { idx ->
                measurables[idx].maxIntrinsicHeight(plan.secondaryWidthsPx[idx].coerceAtLeast(0))
            }
            val row1MinHeight = safeMinHeight(maxOf(minTouchHeightPx, row1IntrinsicHeights.maxOrNull() ?: 0))
            // Single pass per Measurable: secondary row pills share height via row1MinHeight.
            val row1Placed = (0 until secondaryCount).map { idx ->
                val w = plan.secondaryWidthsPx[idx].coerceIn(0, maxWidth)
                measurables[idx].measure(loose.copy(minWidth = w, maxWidth = w, minHeight = row1MinHeight))
            }
            val doneMinHeight = safeMinHeight(minTouchHeightPx)
            val donePlaced = measurables.last().measure(
                loose.copy(minWidth = maxWidth, maxWidth = maxWidth, minHeight = doneMinHeight),
            )
            val row1Height = row1Placed.maxOfOrNull { it.height } ?: row1MinHeight
            val totalHeight = (row1Height + gapPx + donePlaced.height).coerceAtLeast(constraints.minHeight)
            layout(maxWidth, totalHeight) {
                var x = 0
                row1Placed.forEach { p ->
                    p.placeRelative(x, (row1Height - p.height) / 2)
                    x += p.width + gapPx
                }
                donePlaced.placeRelative(0, row1Height + gapPx)
            }
        }
    }
}

internal data class V5DistractionActionsPlan(
    val singleRow: Boolean,
    val secondaryWidthsPx: List<Int>,
)

internal object V5DistractionsPanelRules {
    fun planActions(
        maxWidthPx: Int,
        gapPx: Int,
        prefWidthsPx: List<Int>,
    ): V5DistractionActionsPlan {
        if (prefWidthsPx.size <= 1 || maxWidthPx == Int.MAX_VALUE) {
            return V5DistractionActionsPlan(singleRow = true, secondaryWidthsPx = emptyList())
        }
        val safeGap = gapPx.coerceAtLeast(0)
        val totalWithGaps = prefWidthsPx.sumOf { it.coerceAtLeast(0) } + safeGap * (prefWidthsPx.size - 1)
        if (totalWithGaps <= maxWidthPx) {
            return V5DistractionActionsPlan(singleRow = true, secondaryWidthsPx = emptyList())
        }
        val safeWidth = maxWidthPx.coerceAtLeast(0)
        val secondaryCount = prefWidthsPx.size - 1
        val secondaryWidths = if (secondaryCount == 2) {
            val w0 = prefWidthsPx[0].coerceAtLeast(0)
            val w1 = prefWidthsPx[1].coerceAtLeast(0)
            val budget = (safeWidth - safeGap).coerceAtLeast(0)
            if (w0 + w1 <= budget) {
                val extra = budget - (w0 + w1)
                listOf(w0 + extra / 2, w1 + (extra - extra / 2))
            } else {
                val alloc = V5ListRules.allocateTitleAndValuePx(
                    availableWidthPx = safeWidth,
                    gapPx = safeGap,
                    titlePrefPx = w1,
                    valuePrefPx = w0,
                )
                listOf(alloc.valueWidthPx, alloc.titleWidthPx)
            }
        } else {
            listOf(safeWidth)
        }
        return V5DistractionActionsPlan(singleRow = false, secondaryWidthsPx = secondaryWidths)
    }
}

/**
 * The card for the outlined block (canvas screen «HideMode»), above the bar: «Hide» it, «Choose
 * larger» — the block around it, when there is one — or «Cancel» to let it go. A second tap on the
 * block still hides it, so the card only adds a way, it takes none.
 */
@Composable
fun V5DistractionChoice(
    visible: Boolean,
    canPickLarger: Boolean,
    onHide: () -> Unit,
    onLarger: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    bottomBarPresent: Boolean = true,
) {
    val animated = V5Motion.rememberAnimationsEnabled()
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = if (animated) slideInVertically { it } + fadeIn() else fadeIn(V5Motion.reducedFade()),
        exit = if (animated) slideOutVertically { it } + fadeOut() else fadeOut(V5Motion.reducedFade()),
    ) {
        val colors = V5Theme.colors
        val shape = V5Theme.shapes.l
        val title = stringResource(R.string.v5_distractions_selected)
        val bottomGap = if (bottomBarPresent) V5Sizes.bar + V5Spacing.space4 else V5Spacing.space4
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars.union(V5SafeSides)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Column(
                Modifier
                    .widthIn(max = V5Sizes.wideColumnMax)
                    .fillMaxWidth()
                    .padding(horizontal = V5Spacing.space3)
                    .padding(bottom = bottomGap)
                    .clip(shape)
                    .background(colors.surface)
                    .border(V5Spacing.hairline, colors.edge, shape)
                    .semantics { paneTitle = title }
                    .padding(V5Spacing.space3)
                    .testTag(V5DistractionsPanelTestTags.Choice),
                verticalArrangement = Arrangement.spacedBy(V5Spacing.space2),
            ) {
                PanelButton(
                    text = stringResource(R.string.v5_distractions_choice_hide),
                    background = colors.accentFill,
                    content = colors.onAccentFill,
                    onClick = onHide,
                    modifier = Modifier.fillMaxWidth().testTag(V5DistractionsPanelTestTags.ChoiceHide),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2)) {
                    // Without a larger block around the outlined one the button goes, rather than
                    // staying greyed out with no word why.
                    if (canPickLarger) {
                        PanelButton(
                            text = stringResource(R.string.v5_distractions_choice_larger),
                            background = colors.fill,
                            content = colors.label,
                            onClick = onLarger,
                            modifier = Modifier.weight(1f).testTag(V5DistractionsPanelTestTags.ChoiceLarger),
                        )
                    }
                    PanelButton(
                        text = stringResource(R.string.v5_distractions_choice_cancel),
                        background = colors.fill,
                        content = colors.label,
                        onClick = onCancel,
                        modifier = Modifier.weight(1f).testTag(V5DistractionsPanelTestTags.ChoiceCancel),
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelButton(text: String, background: Color, content: Color, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier
            .heightIn(min = V5Sizes.touchTarget)
            .clip(V5Theme.shapes.full)
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = V5Spacing.space3, vertical = V5Spacing.space2),
        contentAlignment = Alignment.Center,
    ) {
        // Two lines rather than an ellipsis: at the largest font a label still reads whole.
        Text(
            text,
            style = V5Theme.type.headline,
            color = content,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
