package dev.sk2andy.materialbrowser.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.sk2andy.materialbrowser.browser.BrowserWebDateTimeKind
import dev.sk2andy.materialbrowser.browser.BrowserWebPrompt
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptChoice
import dev.sk2andy.materialbrowser.browser.BrowserWebPromptKind
import dev.sk2andy.materialbrowser.ui.theme.MaterialBrowserTheme
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrowserWebPromptDialogInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun textPromptReturnsBoundedEnteredValue() {
        val confirmed = AtomicReference<String?>()
        composeRule.setContent {
            MaterialBrowserTheme {
                BrowserWebPromptDialog(
                    prompt = BrowserWebPrompt(
                        id = 1,
                        tabId = "tab-a",
                        kind = BrowserWebPromptKind.Text,
                        title = "Question",
                        message = "Answer",
                        defaultValue = "initial",
                    ),
                    onConfirm = confirmed::set,
                    onCancel = {},
                )
            }
        }

        // Text input goes in at the cursor, which a String field starts at the beginning.
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Input)
            .performTextInputSelection(TextRange("initial".length))
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Input).performTextInput(" candy")
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Confirm).performClick()

        assertEquals("initial candy", confirmed.get())
    }

    @Test
    fun datePromptRendersDatePickerAndConfirmsValue() {
        val confirmed = AtomicReference<String?>()
        composeRule.setContent {
            MaterialBrowserTheme {
                BrowserWebPromptDialog(
                    prompt = BrowserWebPrompt(
                        id = 2,
                        tabId = "tab-a",
                        kind = BrowserWebPromptKind.DateTime,
                        title = "Choose date",
                        message = null,
                        defaultValue = "2026-05-15",
                        dateTimeKind = BrowserWebDateTimeKind.Date,
                        minValue = "2026-01-01",
                        maxValue = "2026-12-31",
                    ),
                    onConfirm = confirmed::set,
                    onCancel = {},
                )
            }
        }

        composeRule.onNodeWithTag(BrowserWebPromptPickerTestTags.DatePicker).assertIsDisplayed()
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Confirm)
            .performScrollTo()
            .performClick()

        assertEquals("2026-05-15", confirmed.get())
    }

    @Test
    fun timePromptRendersTimePickerAndConfirmsValue() {
        val confirmed = AtomicReference<String?>()
        composeRule.setContent {
            MaterialBrowserTheme {
                BrowserWebPromptDialog(
                    prompt = BrowserWebPrompt(
                        id = 3,
                        tabId = "tab-a",
                        kind = BrowserWebPromptKind.DateTime,
                        title = "Choose time",
                        message = null,
                        defaultValue = "14:30",
                        dateTimeKind = BrowserWebDateTimeKind.Time,
                    ),
                    onConfirm = confirmed::set,
                    onCancel = {},
                )
            }
        }

        composeRule.onNodeWithTag(BrowserWebPromptPickerTestTags.TimePicker).assertIsDisplayed()
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Confirm)
            .performScrollTo()
            .performClick()

        assertEquals("14:30", confirmed.get())
    }

    @Test
    fun colorPromptSelectsPredefinedSwatchAndConfirmsNormalizedHex() {
        val confirmed = AtomicReference<String?>()
        composeRule.setContent {
            MaterialBrowserTheme {
                BrowserWebPromptDialog(
                    prompt = BrowserWebPrompt(
                        id = 4,
                        tabId = "tab-a",
                        kind = BrowserWebPromptKind.Color,
                        title = "Pick color",
                        message = null,
                        defaultValue = "#ef4444",
                        predefinedColors = listOf("#ef4444", "#22c55e"),
                    ),
                    onConfirm = confirmed::set,
                    onCancel = {},
                )
            }
        }

        composeRule.onNodeWithTag(BrowserWebPromptPickerTestTags.ColorPicker).assertIsDisplayed()
        composeRule.onNodeWithTag(BrowserWebPromptPickerTestTags.predefinedColorSwatch("#22c55e"))
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag(BrowserWebPromptPickerTestTags.ColorHex).assertTextEquals("#22C55E")
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Confirm)
            .performScrollTo()
            .performClick()

        assertEquals("#22c55e", confirmed.get())
    }

    @Test
    fun choicePromptRendersOptgroupHeadersAndConfirmsLeafChoice() {
        val confirmed = AtomicReference<String?>()
        composeRule.setContent {
            MaterialBrowserTheme {
                BrowserWebPromptDialog(
                    prompt = BrowserWebPrompt(
                        id = 5,
                        tabId = "tab-a",
                        kind = BrowserWebPromptKind.Choice,
                        title = "Select item",
                        message = null,
                        defaultValue = null,
                        choices = listOf(
                            BrowserWebPromptChoice(
                                id = "__group_0",
                                label = "Fruits",
                                selected = false,
                                disabled = true,
                                separator = false,
                                isGroupHeader = true,
                                groupDepth = 0,
                            ),
                            BrowserWebPromptChoice(
                                id = "apple",
                                label = "Apple",
                                selected = false,
                                disabled = false,
                                separator = false,
                                isGroupHeader = false,
                                groupDepth = 1,
                            ),
                            BrowserWebPromptChoice(
                                id = "other",
                                label = "Other",
                                selected = false,
                                disabled = false,
                                separator = false,
                                isGroupHeader = false,
                                groupDepth = 0,
                            ),
                        ),
                    ),
                    onConfirm = confirmed::set,
                    onCancel = {},
                )
            }
        }

        composeRule.onNodeWithText("Fruits").assertIsDisplayed()
        composeRule.onNodeWithText("Apple").assertIsDisplayed()
        composeRule.onNodeWithText("Other").assertIsDisplayed()
        composeRule.onNodeWithText("Apple").performClick()
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Confirm)
            .performScrollTo()
            .performClick()

        assertEquals("apple", confirmed.get())
    }

    @Test
    fun outOfRangeDateTimeShowsValidationErrorAndDisablesConfirm() {
        val confirmed = AtomicReference<String?>()
        composeRule.setContent {
            MaterialBrowserTheme {
                BrowserWebPromptDialog(
                    prompt = BrowserWebPrompt(
                        id = 6,
                        tabId = "tab-a",
                        kind = BrowserWebPromptKind.DateTime,
                        title = "Choose month",
                        message = null,
                        defaultValue = "2026-01",
                        dateTimeKind = BrowserWebDateTimeKind.Month,
                        minValue = "2026-05",
                        maxValue = "2026-10",
                    ),
                    onConfirm = confirmed::set,
                    onCancel = {},
                )
            }
        }

        composeRule.onNodeWithTag(BrowserWebPromptPickerTestTags.MonthPicker).assertIsDisplayed()
        composeRule.onNodeWithTag(BrowserWebPromptPickerTestTags.ValidationError)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag(BrowserWebPromptTestTags.Confirm)
            .performScrollTo()
            .assertIsNotEnabled()
        assertNull(confirmed.get())
    }
}
