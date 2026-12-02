package dev.sk2andy.materialbrowser.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.LinkLongPressAction
import dev.sk2andy.materialbrowser.data.InactiveTabLifetime
import dev.sk2andy.materialbrowser.ui.theme.MaterialBrowserTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TabSettingsScreenInstrumentedTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun archiveSwitchAppearsOnlyForLifetimesCountedInDays() {
        var lifetime by mutableStateOf(InactiveTabLifetime.WhenAppCloses)
        var archive by mutableStateOf(true)
        composeRule.setContent {
            MaterialBrowserTheme {
                TabsAndGesturesSettingsPage(
                    inactiveTabLifetime = lifetime,
                    residentTabLimit = 10,
                    automaticTabSortingEnabled = false,
                    profilesEnabled = true,
                    archiveInactiveTabs = archive,
                    onInactiveTabLifetimeChanged = {},
                    onArchiveInactiveTabsChanged = { archive = it },
                    onResidentTabLimitChanged = {},
                    onAutomaticTabSortingEnabledChanged = {},
                    onProfilesEnabledChanged = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(TabSettingsTestTags.ArchiveInactiveTabs).assertDoesNotExist()
        composeRule.runOnIdle { lifetime = InactiveTabLifetime.SevenDays }
        composeRule.onNodeWithTag(TabSettingsTestTags.ArchiveInactiveTabs)
            .performScrollTo().performClick()
        composeRule.runOnIdle { assertFalse(archive) }
    }

    @Test
    fun closedTabUndoSettingReflectsStateAndInvokesCallback() {
        var enabled by mutableStateOf(false)
        composeRule.setContent {
            MaterialBrowserTheme {
                TabsAndGesturesSettingsPage(
                    inactiveTabLifetime = InactiveTabLifetime.Never,
                    residentTabLimit = 10,
                    automaticTabSortingEnabled = false,
                    isClosedTabUndoEnabled = enabled,
                    profilesEnabled = true,
                    onInactiveTabLifetimeChanged = {},
                    onResidentTabLimitChanged = {},
                    onAutomaticTabSortingEnabledChanged = {},
                    onClosedTabUndoEnabledChanged = { enabled = it },
                    onProfilesEnabledChanged = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(TabSettingsTestTags.ClosedTabUndo)
            .performScrollTo().performClick()
        composeRule.runOnIdle { assertTrue(enabled) }
        composeRule.onNodeWithTag(TabSettingsTestTags.ClosedTabUndo).performClick()
        composeRule.runOnIdle { assertFalse(enabled) }
    }

    @Test
    fun linkLongPressChoiceShowsAllActionsAndUpdatesSetting() {
        var action by mutableStateOf(LinkLongPressAction.LinkPeek)
        composeRule.setContent {
            MaterialBrowserTheme {
                TabsAndGesturesSettingsPage(
                    inactiveTabLifetime = InactiveTabLifetime.Never,
                    residentTabLimit = 10,
                    automaticTabSortingEnabled = false,
                    profilesEnabled = true,
                    linkLongPressAction = action,
                    onInactiveTabLifetimeChanged = {},
                    onResidentTabLimitChanged = {},
                    onAutomaticTabSortingEnabledChanged = {},
                    onProfilesEnabledChanged = {},
                    onLinkLongPressActionChanged = { action = it },
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag(TabSettingsTestTags.LinkLongPressAction)
            .performScrollTo()
            .performClick()

        val actions = listOf(
            LinkLongPressAction.LinkPeek to R.string.link_peek_title,
            LinkLongPressAction.CopyLink to R.string.external_link_preview_copy_link,
            LinkLongPressAction.Share to R.string.action_share,
            LinkLongPressAction.DownloadLink to R.string.action_download_link,
            LinkLongPressAction.OpenInNewTabInBackground to
                R.string.action_open_link_background_tab,
            LinkLongPressAction.OpenInNewTabInForeground to
                R.string.action_open_link_foreground_tab,
            LinkLongPressAction.OpenInPrivateTabInBackground to
                R.string.action_open_link_private_background_tab,
            LinkLongPressAction.OpenInPrivateTabInForeground to
                R.string.action_open_link_private_foreground_tab,
        )
        actions.forEach { (candidate, label) ->
            composeRule.onNode(
                hasText(context.getString(label)) and
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.Selected,
                        candidate == LinkLongPressAction.LinkPeek,
                    ),
            ).assertExists()
        }
        composeRule.onNodeWithText(
            context.getString(R.string.external_link_preview_copy_link),
        ).performClick()

        assertEquals(LinkLongPressAction.CopyLink, action)
    }

    @Test
    fun residentTabSliderUpdatesDisplayedLimit() {
        composeRule.setContent {
            MaterialBrowserTheme {
                TabsAndGesturesSettingsPage(
                    layer = SettingsLayer.More,
                    inactiveTabLifetime = InactiveTabLifetime.Never,
                    residentTabLimit = 10,
                    automaticTabSortingEnabled = false,
                    profilesEnabled = true,
                    onInactiveTabLifetimeChanged = {},
                    onResidentTabLimitChanged = {},
                    onAutomaticTabSortingEnabledChanged = {},
                    onProfilesEnabledChanged = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText(
            context.resources.getQuantityString(
                R.plurals.settings_resident_tab_limit_summary,
                10,
                10,
            ),
        ).assertExists()
        composeRule.onNodeWithTag(TabSettingsTestTags.ResidentTabLimit)
            .performSemanticsAction(SemanticsActions.SetProgress) { setProgress ->
                setProgress(15f)
            }
        composeRule.onNodeWithText(
            context.resources.getQuantityString(
                R.plurals.settings_resident_tab_limit_summary,
                15,
                15,
            ),
        ).assertExists()
    }
}
