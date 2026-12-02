package dev.sk2andy.materialbrowser.browser.gecko

import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptRequest
import dev.sk2andy.materialbrowser.browser.BrowserEngineWebPromptResponse
import dev.sk2andy.materialbrowser.browser.BrowserWebDateTimeKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptChoice
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import dev.sk2andy.materialbrowser.browser.PopupPromptPolicyRules
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ChoicePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.ColorPrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.DateTimePrompt
import org.mozilla.geckoview.GeckoSession.PromptDelegate.PopupPrompt

internal object GeckoWebPromptMapper {
    const val MAX_CHOICE_DEPTH = 4
    const val MAX_TOTAL_CHOICES = 200

    fun flattenChoices(choices: Array<out ChoicePrompt.Choice>?): List<BrowserWebPromptChoice> {
        if (choices.isNullOrEmpty()) return emptyList()
        val result = ArrayList<BrowserWebPromptChoice>(choices.size.coerceAtMost(MAX_TOTAL_CHOICES))
        flattenInto(
            choices = choices,
            depth = 0,
            parentDisabled = false,
            prefix = "",
            out = result,
        )
        return result
    }

    private fun flattenInto(
        choices: Array<out ChoicePrompt.Choice>,
        depth: Int,
        parentDisabled: Boolean,
        prefix: String,
        out: MutableList<BrowserWebPromptChoice>,
    ) {
        if (depth > MAX_CHOICE_DEPTH || out.size >= MAX_TOTAL_CHOICES) return
        for (index in choices.indices) {
            if (out.size >= MAX_TOTAL_CHOICES) break
            val choice = choices[index]
            val indexPath = if (prefix.isEmpty()) index.toString() else "${prefix}_$index"
            val effectiveDisabled = parentDisabled || choice.disabled
            val children = choice.items
            if (children != null) {
                if (depth < MAX_CHOICE_DEPTH) {
                    if (choice.label.isNotBlank()) {
                        out += BrowserWebPromptChoice(
                            id = choice.id.ifBlank { "__group_$indexPath" },
                            label = choice.label,
                            selected = false,
                            disabled = true,
                            separator = false,
                            isGroupHeader = true,
                            groupDepth = depth,
                        )
                    }
                    if (out.size < MAX_TOTAL_CHOICES) {
                        flattenInto(
                            choices = children,
                            depth = depth + 1,
                            parentDisabled = effectiveDisabled,
                            prefix = indexPath,
                            out = out,
                        )
                    }
                }
            } else {
                out += BrowserWebPromptChoice(
                    id = choice.id,
                    label = choice.label,
                    selected = choice.selected && !effectiveDisabled,
                    disabled = effectiveDisabled,
                    separator = choice.separator,
                    isGroupHeader = false,
                    groupDepth = depth,
                )
            }
        }
    }

    fun findChoiceById(
        choices: Array<out ChoicePrompt.Choice>?,
        targetId: String,
    ): ChoicePrompt.Choice? = findChoiceById(choices, targetId, depth = 0)

    private fun findChoiceById(
        choices: Array<out ChoicePrompt.Choice>?,
        targetId: String,
        depth: Int,
    ): ChoicePrompt.Choice? {
        if (choices.isNullOrEmpty() || depth > MAX_CHOICE_DEPTH) return null
        for (choice in choices) {
            val children = choice.items
            if (children != null) {
                val match = findChoiceById(children, targetId, depth + 1)
                if (match != null) return match
            } else if (choice.id == targetId) {
                return choice
            }
        }
        return null
    }

    fun toDateTimeKind(geckoType: Int): BrowserWebDateTimeKind = when (geckoType) {
        DateTimePrompt.Type.DATE -> BrowserWebDateTimeKind.Date
        DateTimePrompt.Type.TIME -> BrowserWebDateTimeKind.Time
        DateTimePrompt.Type.DATETIME_LOCAL -> BrowserWebDateTimeKind.DateTimeLocal
        DateTimePrompt.Type.MONTH -> BrowserWebDateTimeKind.Month
        DateTimePrompt.Type.WEEK -> BrowserWebDateTimeKind.Week
        else -> BrowserWebDateTimeKind.Date
    }

    fun mapDateTimePrompt(
        prompt: DateTimePrompt,
        response: BrowserEngineWebPromptResponse,
    ): BrowserEngineWebPromptRequest = BrowserEngineWebPromptRequest(
        kind = BrowserWebPromptKind.DateTime,
        title = prompt.title,
        message = null,
        defaultValue = prompt.defaultValue,
        dateTimeKind = toDateTimeKind(prompt.type),
        minValue = prompt.minValue,
        maxValue = prompt.maxValue,
        stepValue = prompt.stepValue,
        response = response,
    )

    fun mapColorPrompt(
        prompt: ColorPrompt,
        response: BrowserEngineWebPromptResponse,
    ): BrowserEngineWebPromptRequest = BrowserEngineWebPromptRequest(
        kind = BrowserWebPromptKind.Color,
        title = prompt.title,
        message = null,
        defaultValue = prompt.defaultValue,
        predefinedColors = prompt.predefinedValues.orEmpty().toList(),
        response = response,
    )

    fun mapPopupPrompt(
        prompt: PopupPrompt,
        response: BrowserEngineWebPromptResponse,
    ): BrowserEngineWebPromptRequest = BrowserEngineWebPromptRequest(
        kind = BrowserWebPromptKind.Popup,
        title = PopupPromptPolicyRules.targetHostOrNull(prompt.targetUri),
        message = null,
        defaultValue = null,
        shareUri = prompt.targetUri,
        response = response,
    )
}
