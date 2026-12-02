package dev.sk2andy.materialbrowser.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserWebPromptRulesTest {
    @Test
    fun `invalid id or blank tabId is rejected`() {
        assertNull(
            BrowserWebPromptRules.sanitized(
                id = 0,
                tabId = "tab-1",
                kind = BrowserWebPromptKind.Alert,
                title = "Hi",
                message = null,
                defaultValue = null,
            ),
        )
        assertNull(
            BrowserWebPromptRules.sanitized(
                id = 1,
                tabId = "   ",
                kind = BrowserWebPromptKind.Alert,
                title = "Hi",
                message = null,
                defaultValue = null,
            ),
        )
    }

    @Test
    fun `choice sanitization preserves optgroup headers enforces limits and drops malformed items`() {
        val choices = buildList {
            add(
                BrowserWebPromptChoice(
                    id = "  grp-1  ",
                    label = "  Fruits  ",
                    selected = true,
                    disabled = false,
                    separator = false,
                    isGroupHeader = true,
                    groupDepth = 99,
                ),
            )
            add(
                BrowserWebPromptChoice(
                    id = "",
                    label = "Missing id leaf",
                    selected = false,
                    disabled = false,
                    separator = false,
                ),
            )
            add(
                BrowserWebPromptChoice(
                    id = "unsafe",
                    label = "Bad\u202Elabel",
                    selected = false,
                    disabled = false,
                    separator = false,
                ),
            )
            repeat(205) { index ->
                add(
                    BrowserWebPromptChoice(
                        id = "opt-$index",
                        label = "Option $index",
                        selected = index == 0,
                        disabled = false,
                        separator = false,
                        groupDepth = 1,
                    ),
                )
            }
        }

        val prompt = requireNotNull(
            BrowserWebPromptRules.sanitized(
                id = 7L,
                tabId = "tab-a",
                kind = BrowserWebPromptKind.Choice,
                title = "Select",
                message = null,
                defaultValue = null,
                choices = choices,
            ),
        )

        // take(200) runs before filtering malformed entries: 1 group + 2 dropped + 197 valid leaves = 198.
        assertEquals(198, prompt.choices.size)
        val header = prompt.choices.first()
        assertEquals("grp-1", header.id)
        assertEquals("Fruits", header.label)
        assertTrue(header.isGroupHeader)
        assertFalse(header.selected)
        assertTrue(header.disabled)
        assertEquals(4, header.groupDepth)

        assertEquals("opt-0", prompt.choices[1].id)
        assertEquals("opt-196", prompt.choices.last().id)
    }

    @Test
    fun `choice count caps at 200 valid entries`() {
        val choices = (1..250).map { index ->
            BrowserWebPromptChoice(
                id = "id-$index",
                label = "Item $index",
                selected = false,
                disabled = false,
                separator = false,
            )
        }

        val prompt = requireNotNull(
            BrowserWebPromptRules.sanitized(
                id = 8L,
                tabId = "tab-a",
                kind = BrowserWebPromptKind.Choice,
                title = null,
                message = null,
                defaultValue = null,
                choices = choices,
            ),
        )

        assertEquals(200, prompt.choices.size)
        assertEquals("id-200", prompt.choices.last().id)
    }

    @Test
    fun `sanitized request overload preserves and sanitizes datetime and color fields`() {
        val request = BrowserEngineWebPromptRequest(
            kind = BrowserWebPromptKind.DateTime,
            title = "  Appointment  ",
            message = "Pick slot",
            defaultValue = "2026-05-15",
            dateTimeKind = BrowserWebDateTimeKind.Date,
            minValue = " 2026-05-01 ",
            maxValue = "2026-05-31\u0000",
            stepValue = " 2 ",
            predefinedColors = listOf("#ABC", "#aabbcc", "not-a-color", "#112233") +
                (1..40).map { index -> "#%06x".format(index) },
            response = object : BrowserEngineWebPromptResponse {
                override fun confirm(value: String?) = Unit
                override fun dismiss() = Unit
            },
        )

        val prompt = BrowserWebPromptRules.sanitized(id = 42L, tabId = "tab-z", request = request)
        assertNotNull(prompt)
        requireNotNull(prompt)
        assertEquals(BrowserWebDateTimeKind.Date, prompt.dateTimeKind)
        assertEquals("2026-05-01", prompt.minValue)
        assertNull(prompt.maxValue)
        assertEquals("2", prompt.stepValue)
        assertEquals(32, prompt.predefinedColors.size)
        assertEquals("#aabbcc", prompt.predefinedColors[0])
        assertEquals("#112233", prompt.predefinedColors[1])
    }
}
