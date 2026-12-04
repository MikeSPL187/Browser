package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type

object V5FindInPageTestTags {
    const val Bar = "v5_find_in_page"
    const val Query = "v5_find_in_page_query"
    const val Previous = "v5_find_in_page_previous"
    const val Next = "v5_find_in_page_next"
    const val Done = "v5_find_in_page_done"
    const val Clear = "v5_find_in_page_clear"
}

/** What the find capsule says and may do; the labels come localized from the binding. */
data class V5FindInPageLabels(
    val placeholder: String,
    val counting: String,
    val previous: String,
    val next: String,
    val done: String,
    /** The clear button in the capsule (ПП-3). */
    val clear: String = "",
)

/**
 * Find in page (V28, B5; canvas screen «с1»): a capsule in the bar's place, above the keyboard
 * while it is open, as the address editor (screen «в»): the same height and «Done» on the right,
 * as in Safari. The count and the two arrows are inside the capsule; the field takes the focus at
 * once. «Search» on the keyboard goes to the next match, or searches again when there is none.
 */
@Composable
fun V5FindInPage(
    query: String,
    onQueryChange: (String) -> Unit,
    /** «2 of 7» or «Not found», or empty while there is no query. */
    matchText: String,
    isCounting: Boolean,
    canNavigate: Boolean,
    labels: V5FindInPageLabels,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = V5Theme.colors
    val focus = remember { FocusRequester() }
    // A query remembered from the last time comes in selected, so typing replaces it (FP-04).
    var field by remember { mutableStateOf(TextFieldValue(query, TextRange(0, query.length))) }
    if (field.text != query) field = TextFieldValue(query, TextRange(query.length))
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        withFrameNanos { }
        focus.requestFocus()
        keyboard?.show()
    }
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val countStyle = V5Theme.type.callout
    val doneStyle = V5Theme.type.body.copy(fontWeight = FontWeight.SemiBold)
    val hasCountIndicator = isCounting || matchText.isNotEmpty()
    val doneWidthDp = with(density) {
        measurer.measure(labels.done, style = doneStyle, maxLines = 1).size.width.toDp().value +
            V5Spacing.space2.value * 2
    }
    val countWidthDp = when {
        isCounting -> V5Sizes.iconSmall.value
        matchText.isNotEmpty() -> with(density) {
            measurer.measure(matchText, style = countStyle, maxLines = 1).size.width.toDp().value
        }
        else -> 0f
    }
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.chrome)
            .testTag(V5FindInPageTestTags.Bar),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Hairline separates the opaque find strip from the page content under or above it.
        Box(Modifier.fillMaxWidth().height(V5Spacing.hairline).background(colors.edge))
        BoxWithConstraints(
            Modifier
                .widthIn(max = V5Sizes.wideColumnMax)
                .fillMaxWidth()
                .padding(vertical = V5Spacing.space2),
        ) {
            val countOnItsOwnLine = V5FindInPageRules.countOnOwnLine(
                fontScale = density.fontScale,
                rowWidthDp = maxWidth.value,
                hasQuery = query.isNotEmpty(),
                hasCountIndicator = hasCountIndicator,
                doneWidthDp = doneWidthDp,
                countWidthDp = countWidthDp,
            )
            val showInlineCount = !countOnItsOwnLine && hasCountIndicator
            val capsuleEndPadding = if (query.isNotEmpty() && !showInlineCount) {
                V5Spacing.space0
            } else {
                V5Spacing.space3
            }
            Column(verticalArrangement = Arrangement.spacedBy(V5Spacing.space1)) {
                if (countOnItsOwnLine && hasCountIndicator) {
                    Box(Modifier.padding(horizontal = V5Spacing.space3)) {
                        FindCount(matchText = matchText, isCounting = isCounting, countingLabel = labels.counting)
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = V5Spacing.space3),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(V5Spacing.space1),
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = V5Sizes.barCapsule)
                            .clip(V5Theme.shapes.full)
                            .background(colors.surface)
                            .padding(start = V5Spacing.space3, end = capsuleEndPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(V5Spacing.space2),
                    ) {
                        Icon(VolaIcons.Search, contentDescription = null, tint = colors.labelSecondary, modifier = Modifier.size(V5Sizes.iconSmall))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                // The field carries the placeholder for TalkBack; this is what the eye reads.
                                Text(
                                    labels.placeholder,
                                    style = V5Theme.type.body,
                                    color = colors.labelTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                            BasicTextField(
                                value = field,
                                onValueChange = { value ->
                                    // Against the field's own last text: the field can report the same text
                                    // twice before [query] comes back, and the page was then searched twice.
                                    val changed = value.text != field.text
                                    field = value
                                    if (changed) onQueryChange(value.text)
                                },
                                singleLine = true,
                                textStyle = V5Theme.type.body.copy(color = colors.label),
                                cursorBrush = SolidColor(colors.accent),
                                // «Search» even with nothing to step to: the controller then searches again,
                                // the way to retry when the page gave no answer. No autocorrect: a rare word
                                // searched on the page must stay as typed (ПП-2).
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                                keyboardActions = KeyboardActions(onSearch = { onNext() }),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focus)
                                    // A hardware keyboard: Shift+Enter goes back, Esc closes, as «Done» (ПП-5).
                                    .onPreviewKeyEvent { event ->
                                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when {
                                            event.key == Key.Escape -> true.also { onDone() }
                                            event.key == Key.Enter && event.isShiftPressed -> true.also { onPrevious() }
                                            else -> false
                                        }
                                    }
                                    .v5FieldLabel(labels.placeholder, empty = field.text.isEmpty())
                                    .testTag(V5FindInPageTestTags.Query),
                            )
                        }
                        if (query.isNotEmpty()) {
                            val clearLabel = labels.clear.ifEmpty { stringResource(R.string.v5_editor_clear) }
                            IconButton(onClick = { onQueryChange("") }, modifier = Modifier.testTag(V5FindInPageTestTags.Clear)) {
                                Icon(
                                    VolaIcons.Close,
                                    contentDescription = clearLabel,
                                    tint = colors.labelTertiary,
                                    modifier = Modifier.size(V5Sizes.iconSmall),
                                )
                            }
                        }
                        if (showInlineCount) FindCount(matchText, isCounting, labels.counting)
                    }
                    // The steps stand beside the field on round plates (canvas «FindInPage»).
                    StepButton(VolaIcons.KeyboardArrowUp, labels.previous, canNavigate, onPrevious, V5FindInPageTestTags.Previous)
                    StepButton(VolaIcons.KeyboardArrowDown, labels.next, canNavigate, onNext, V5FindInPageTestTags.Next)
                    Box(
                        Modifier
                            .widthIn(min = V5Sizes.touchTarget)
                            .heightIn(min = V5Sizes.touchTarget)
                            .clip(V5Theme.shapes.full)
                            .clickable(role = Role.Button, onClick = onDone)
                            .padding(horizontal = V5Spacing.space2)
                            .testTag(V5FindInPageTestTags.Done),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            labels.done,
                            style = doneStyle,
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** «2 of 7», «Not found» or the counting ring; nothing while there is no query. */
@Composable
private fun FindCount(matchText: String, isCounting: Boolean, countingLabel: String, modifier: Modifier = Modifier) {
    val colors = V5Theme.colors
    when {
        isCounting -> CircularProgressIndicator(
            modifier = modifier
                .size(V5Sizes.iconSmall)
                .semantics { contentDescription = countingLabel },
            color = colors.labelSecondary,
            strokeWidth = V5Sizes.downloadRing,
        )
        matchText.isNotEmpty() -> Text(
            matchText,
            style = V5Theme.type.callout,
            color = colors.labelSecondary,
            maxLines = 1,
            // TalkBack hears the new count as the matches are counted and stepped through.
            modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** A step to the previous or next match: a 48 dp target around a round plate; faded when there is none. */
@Composable
private fun StepButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit, tag: String) {
    val colors = V5Theme.colors
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) {
        Box(
            Modifier
                .size(V5Sizes.findStep)
                .clip(V5Theme.shapes.full)
                .background(colors.fill),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = label,
                tint = if (enabled) colors.label else colors.labelTertiary,
                modifier = Modifier.size(V5Sizes.iconSmall),
            )
        }
    }
}

internal object V5FindInPageRules {
    fun countOnOwnLine(
        fontScale: Float,
        rowWidthDp: Float,
        hasQuery: Boolean,
        hasCountIndicator: Boolean,
        doneWidthDp: Float,
        countWidthDp: Float,
        minQueryWidthDp: Float = V5Sizes.findMinQueryWidth.value,
    ): Boolean {
        if (!fontScale.isFinite() || fontScale >= V5Type.LARGE_FONT_SCALE) return true
        if (!hasCountIndicator) return false
        if (!rowWidthDp.isFinite()) return false
        val doneSlotDp = maxOf(doneWidthDp, V5Sizes.touchTarget.value)
        val capsuleOverheadDp = V5Spacing.space3.value * 2 +
            V5Sizes.touchTarget.value * 2 +
            doneSlotDp +
            V5Spacing.space1.value * 3
        val capsuleWidthDp = (rowWidthDp - capsuleOverheadDp).coerceAtLeast(0f)
        val clearSlotDp = if (hasQuery) V5Sizes.touchTarget.value + V5Spacing.space2.value else 0f
        val inlineFixedDp = V5Spacing.space3.value * 2 +
            V5Sizes.iconSmall.value +
            V5Spacing.space2.value * 2 +
            clearSlotDp +
            countWidthDp
        return capsuleWidthDp - inlineFixedDp < minQueryWidthDp
    }
}
