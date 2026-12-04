package dev.sk2andy.materialbrowser.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.BrowserWebDateTimeKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPrompt
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptChoice
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptRules
import dev.sk2andy.materialbrowser.browser.WebColorPromptRules
import dev.sk2andy.materialbrowser.browser.WebDateTimePromptRules
import dev.sk2andy.materialbrowser.ui.theme.v5.V5PromptPickerTokens
import dev.sk2andy.materialbrowser.ui.v5.V5ListDefaults
import dev.sk2andy.materialbrowser.ui.v5.V5ListGroup
import dev.sk2andy.materialbrowser.ui.v5.V5ListRow
import dev.sk2andy.materialbrowser.ui.v5.V5NameField
import dev.sk2andy.materialbrowser.ui.v5.V5PromptAction
import dev.sk2andy.materialbrowser.ui.v5.V5PromptRole
import dev.sk2andy.materialbrowser.ui.v5.V5PromptSheet
import dev.sk2andy.materialbrowser.ui.v5.V5RowTrailing

internal data class BrowserChoiceSection(
    val header: String?,
    val items: List<BrowserWebPromptChoice>,
)

internal fun partitionChoiceSections(
    choices: List<BrowserWebPromptChoice>,
): List<BrowserChoiceSection> {
    val visible = choices.filterNot(BrowserWebPromptChoice::separator)
    val headerStack = mutableListOf<Pair<Int, String>>()
    val sections = mutableListOf<BrowserChoiceSection>()
    for (entry in visible) {
        while (headerStack.isNotEmpty() && headerStack.last().first >= entry.groupDepth) {
            headerStack.removeAt(headerStack.lastIndex)
        }
        if (entry.isGroupHeader) {
            headerStack.add(entry.groupDepth to entry.label)
        } else {
            val activeHeader = headerStack.takeIf { it.isNotEmpty() }?.joinToString(" · ") { it.second }
            val lastSection = sections.lastOrNull()
            if (lastSection != null && lastSection.header == activeHeader) {
                sections[sections.lastIndex] = lastSection.copy(items = lastSection.items + entry)
            } else {
                sections.add(BrowserChoiceSection(header = activeHeader, items = listOf(entry)))
            }
        }
    }
    return sections
}

@Composable
internal fun BrowserWebPromptDialog(
    prompt: BrowserWebPrompt,
    onConfirm: (String?) -> Unit,
    onCancel: () -> Unit,
) {
    var value by remember(prompt.id) {
        mutableStateOf(
            when (prompt.kind) {
                BrowserWebPromptKind.DateTime -> WebDateTimePromptRules.defaultInitialValue(
                    kind = prompt.dateTimeKind ?: BrowserWebDateTimeKind.Date,
                    defaultValue = prompt.defaultValue,
                    minValue = prompt.minValue,
                    maxValue = prompt.maxValue,
                    stepValue = prompt.stepValue,
                )
                BrowserWebPromptKind.Color -> WebColorPromptRules.normalizeHexColor(prompt.defaultValue)
                    ?: V5PromptPickerTokens.curatedSwatches.first()
                else -> prompt.defaultValue.orEmpty()
            },
        )
    }
    var selectedChoices by remember(prompt.id) {
        mutableStateOf(
            prompt.choices
                .filter { !it.separator && !it.isGroupHeader && it.selected }
                .map(BrowserWebPromptChoice::id)
                .toSet(),
        )
    }
    // V28, B9b: under v5 on a phone the one v5 prompt sheet; closing it cancels, as Back did.
    BrowserWebPromptSheetV5(
        prompt = prompt,
        value = value,
        onValueChange = { value = it },
        selectedChoices = selectedChoices,
        onToggleChoice = { id ->
            val selected = id in selectedChoices
            selectedChoices = if (prompt.allowMultiple) {
                if (selected) selectedChoices - id else selectedChoices + id
            } else setOf(id)
        },
        onConfirm = onConfirm,
        onCancel = onCancel,
    )
}

internal object BrowserWebPromptTestTags {
    const val Dialog = "browser_web_prompt_dialog"
    const val Input = "browser_web_prompt_input"
    const val Confirm = "browser_web_prompt_confirm"
}

private val VALUE_KINDS = setOf(BrowserWebPromptKind.Text, BrowserWebPromptKind.Color, BrowserWebPromptKind.DateTime)

/** The page's alert, confirm, prompt or select on the v5 prompt sheet (V28, B9b). */
@Composable
private fun BrowserWebPromptSheetV5(
    prompt: BrowserWebPrompt,
    value: String,
    onValueChange: (String) -> Unit,
    selectedChoices: Set<String>,
    onToggleChoice: (String) -> Unit,
    onConfirm: (String?) -> Unit,
    onCancel: () -> Unit,
) {
    val isConfirmEnabled = when (prompt.kind) {
        BrowserWebPromptKind.DateTime -> WebDateTimePromptRules.isValid(
            kind = prompt.dateTimeKind ?: BrowserWebDateTimeKind.Date,
            value = value,
            min = prompt.minValue,
            max = prompt.maxValue,
            step = prompt.stepValue,
        )
        else -> true
    }
    val confirm = {
        if (isConfirmEnabled) {
            onConfirm(
                when (prompt.kind) {
                    in VALUE_KINDS -> value
                    BrowserWebPromptKind.Choice -> selectedChoices.joinToString("\u001F")
                    else -> null
                },
            )
        }
    }
    val title = prompt.title ?: stringResource(
        when (prompt.kind) {
            BrowserWebPromptKind.BeforeUnload -> R.string.web_prompt_leave_title
            BrowserWebPromptKind.Repost -> R.string.web_prompt_repost_title
            else -> R.string.web_prompt_title
        },
    )
    val message = prompt.message ?: when (prompt.kind) {
        BrowserWebPromptKind.BeforeUnload -> stringResource(R.string.web_prompt_leave_message)
        BrowserWebPromptKind.Repost -> stringResource(R.string.web_prompt_repost_message)
        else -> null
    }
    val confirmLabel = stringResource(
        when (prompt.kind) {
            BrowserWebPromptKind.BeforeUnload -> R.string.web_prompt_leave
            BrowserWebPromptKind.Repost -> R.string.web_prompt_resend
            else -> R.string.web_prompt_ok
        },
    )
    // An alert only informs; every other question keeps its way out as a row too.
    val cancelLabel = stringResource(
        if (prompt.kind == BrowserWebPromptKind.BeforeUnload) R.string.web_prompt_stay else R.string.action_cancel,
    )
    V5PromptTheme {
        V5PromptSheet(
            visible = true,
            title = title,
            message = message,
            actions = listOfNotNull(
                V5PromptAction(
                    label = confirmLabel,
                    onClick = confirm,
                    role = V5PromptRole.Primary,
                    testTag = BrowserWebPromptTestTags.Confirm,
                    enabled = isConfirmEnabled,
                ),
                V5PromptAction(cancelLabel, onCancel).takeUnless { prompt.kind == BrowserWebPromptKind.Alert },
            ),
            onDismiss = onCancel,
            testTag = BrowserWebPromptTestTags.Dialog,
        ) {
            when (prompt.kind) {
                BrowserWebPromptKind.Text -> {
                    V5NameField(
                        value = value,
                        placeholder = stringResource(R.string.v5_web_prompt_answer),
                        onValueChange = onValueChange,
                        onDone = confirm,
                        maxLength = BrowserWebPromptRules.MAX_INPUT_LENGTH,
                        modifier = Modifier.testTag(BrowserWebPromptTestTags.Input),
                        capitalize = false,
                    )
                }

                BrowserWebPromptKind.DateTime -> {
                    WebDateTimePromptPicker(
                        prompt = prompt,
                        value = value,
                        onValueChange = onValueChange,
                    )
                }

                BrowserWebPromptKind.Color -> {
                    WebColorPromptPicker(
                        prompt = prompt,
                        value = value,
                        onValueChange = onValueChange,
                    )
                }

                BrowserWebPromptKind.Choice -> {
                    val sections = remember(prompt.choices) {
                        partitionChoiceSections(prompt.choices)
                    }
                    sections.forEach { section ->
                        V5ListGroup(
                            header = section.header,
                            dividerInset = V5ListDefaults.dividerInsetText,
                        ) {
                            section.items.forEach { choice ->
                                val isSelected = choice.id in selectedChoices
                                V5ListRow(
                                    title = choice.label,
                                    trailing = if (isSelected) V5RowTrailing.Check else V5RowTrailing.None,
                                    enabled = !choice.disabled,
                                    onClick = { onToggleChoice(choice.id) },
                                    modifier = Modifier.semantics { selected = isSelected },
                                )
                            }
                        }
                    }
                }

                else -> Unit
            }
        }
    }
}
