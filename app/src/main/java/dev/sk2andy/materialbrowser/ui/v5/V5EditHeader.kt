package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme

object V5EditHeaderTestTags {
    const val Cancel = "v5_edit_header_cancel"
}

/**
 * The header of a sheet that edits something (canvas «GroupEditor», «NewProfile»): «Cancel» at the
 * start, the title in the middle, the saving action ([done], semibold) at the end, as iOS edits. Both
 * actions are accent text with a 48 dp target; [doneEnabled] false fades the action and stops it.
 */
@Composable
fun V5EditHeader(
    title: String,
    cancel: String,
    onCancel: () -> Unit,
    done: String,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    doneEnabled: Boolean = true,
    doneTestTag: String? = null,
) {
    val colors = V5Theme.colors
    val gapPx = with(LocalDensity.current) { V5Spacing.space2.roundToPx() }
    Layout(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = V5Sizes.rowTwoLine)
            .padding(horizontal = V5Spacing.space2),
        content = {
            HeaderAction(
                label = cancel,
                bold = false,
                enabled = true,
                onClick = onCancel,
                modifier = Modifier.layoutId(EDIT_SLOT_CANCEL),
                testTag = V5EditHeaderTestTags.Cancel,
            )
            Text(
                title,
                style = V5Theme.type.headline,
                color = colors.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.layoutId(EDIT_SLOT_TITLE).semantics { heading() },
            )
            HeaderAction(
                label = done,
                bold = true,
                enabled = doneEnabled,
                onClick = onDone,
                modifier = Modifier.layoutId(EDIT_SLOT_DONE),
                testTag = doneTestTag,
            )
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val sideBudget = if (constraints.hasBoundedWidth) {
            ((constraints.maxWidth - gapPx * 2) / 2).coerceAtLeast(0)
        } else {
            Int.MAX_VALUE
        }
        val cancelPlaceable = measurables.first { it.layoutId == EDIT_SLOT_CANCEL }
            .measure(loose.copy(maxWidth = sideBudget))
        val donePlaceable = measurables.first { it.layoutId == EDIT_SLOT_DONE }
            .measure(loose.copy(maxWidth = sideBudget))
        val titleMaxWidth = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - cancelPlaceable.width - donePlaceable.width - gapPx * 2).coerceAtLeast(0)
        } else {
            Int.MAX_VALUE
        }
        val titlePlaceable = measurables.first { it.layoutId == EDIT_SLOT_TITLE }
            .measure(loose.copy(maxWidth = titleMaxWidth))
        val width = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            (cancelPlaceable.width + titlePlaceable.width + donePlaceable.width + gapPx * 2)
                .coerceAtLeast(constraints.minWidth)
        }
        val height = maxOf(constraints.minHeight, cancelPlaceable.height, titlePlaceable.height, donePlaceable.height)
        val minTitleX = cancelPlaceable.width + gapPx
        val maxTitleX = (width - donePlaceable.width - gapPx - titlePlaceable.width).coerceAtLeast(minTitleX)
        val titleX = ((width - titlePlaceable.width) / 2).coerceIn(minTitleX, maxTitleX)
        layout(width, height) {
            cancelPlaceable.placeRelative(0, (height - cancelPlaceable.height) / 2)
            titlePlaceable.placeRelative(titleX, (height - titlePlaceable.height) / 2)
            donePlaceable.placeRelative(width - donePlaceable.width, (height - donePlaceable.height) / 2)
        }
    }
}

private const val EDIT_SLOT_CANCEL = "cancel"
private const val EDIT_SLOT_TITLE = "title"
private const val EDIT_SLOT_DONE = "done"

@Composable
private fun HeaderAction(
    label: String,
    bold: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    testTag: String?,
) {
    Box(
        modifier
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .widthIn(min = V5Sizes.touchTarget)
            .heightIn(min = V5Sizes.touchTarget)
            .clip(V5Theme.shapes.full)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .padding(horizontal = V5Spacing.space2),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = if (bold) V5Theme.type.body.copy(fontWeight = FontWeight.SemiBold) else V5Theme.type.body,
            color = V5Theme.colors.accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** A header action that cannot run now, as on Android: faded, still read by TalkBack. */
private const val DISABLED_ALPHA = 0.38f
