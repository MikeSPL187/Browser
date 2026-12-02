package dev.sk2andy.materialbrowser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.BrowserSessionResidencyRules
import dev.sk2andy.materialbrowser.browser.LinkLongPressAction
import dev.sk2andy.materialbrowser.data.InactiveTabLifetime
import dev.sk2andy.materialbrowser.shared.ui.settings.SettingsCard
import dev.sk2andy.materialbrowser.shared.ui.settings.SettingsCardHeader
import dev.sk2andy.materialbrowser.shared.ui.settings.SettingsCardLinkRow
import dev.sk2andy.materialbrowser.shared.ui.settings.SettingsCardSliderRow
import dev.sk2andy.materialbrowser.shared.ui.settings.SettingsCardSwitchRow
import dev.sk2andy.materialbrowser.shared.ui.theme.SettingsCardTokens
import dev.sk2andy.materialbrowser.ui.theme.browserChromeColor

internal object TabSettingsTestTags {
    const val More = "tab_settings_more"
    const val ResidentTabLimit = "tab_settings_resident_limit"
    const val AutomaticSorting = "tab_settings_automatic_sorting"
    const val ClosedTabUndo = "tab_settings_closed_tab_undo"
    const val LinkLongPressAction = "tab_settings_link_long_press_action"
    const val ArchiveInactiveTabs = "tab_settings_archive_inactive_tabs"
    const val SnoozedTabs = "tab_settings_snoozed_tabs"
}

/** What the tabs page shows (board W-SetTabs). */
internal object TabSettingsRules {
    /** Under ui.v5 the gestures are the interface's own, so the page is just «Tabs». */
    fun title(layer: SettingsLayer): Int = when (layer) {
        SettingsLayer.Main -> R.string.settings_section_tabs
        SettingsLayer.More -> R.string.settings_appearance_advanced
    }
}

/**
 * Tabs settings (board W-SetTabs): auto-close, archive, snoozed tabs, sorting, closed-tab undo,
 * link long-press, and (under More) resident limit and profiles.
 */
@Composable
internal fun TabsAndGesturesSettingsPage(
    inactiveTabLifetime: InactiveTabLifetime,
    residentTabLimit: Int,
    automaticTabSortingEnabled: Boolean,
    isClosedTabUndoEnabled: Boolean = false,
    profilesEnabled: Boolean,
    archiveInactiveTabs: Boolean = true,
    snoozedTabCount: Int = 0,
    linkLongPressAction: LinkLongPressAction = LinkLongPressAction.LinkPeek,
    onInactiveTabLifetimeChanged: (InactiveTabLifetime) -> Unit,
    onArchiveInactiveTabsChanged: (Boolean) -> Unit = {},
    onOpenSnoozedTabs: (() -> Unit)? = null,
    onResidentTabLimitChanged: (Int) -> Unit,
    onAutomaticTabSortingEnabledChanged: (Boolean) -> Unit,
    onClosedTabUndoEnabledChanged: (Boolean) -> Unit = {},
    onProfilesEnabledChanged: (Boolean) -> Unit,
    onLinkLongPressActionChanged: (LinkLongPressAction) -> Unit = {},
    onBack: () -> Unit,
    layer: SettingsLayer = SettingsLayer.Main,
    onOpenMore: () -> Unit = {},
) {
    val cardColor = browserChromeColor(MaterialTheme.colorScheme.surfaceContainerHigh)
    val dividerColor = MaterialTheme.colorScheme.surfaceContainerHighest
    var residentLimit by remember(residentTabLimit) { mutableIntStateOf(residentTabLimit) }
    val linkLongPressRow: CardRow = { divider ->
        SettingsCardDropdownRow(
            title = stringResource(R.string.settings_link_long_press_action),
            selected = linkLongPressAction,
            options = LinkLongPressAction.entries,
            label = { action -> stringResource(action.labelRes()) },
            dividerColor = dividerColor,
            divider = divider,
            onSelected = onLinkLongPressActionChanged,
            modifier = Modifier.testTag(TabSettingsTestTags.LinkLongPressAction),
        )
    }
    val sortingRow: CardRow = { divider ->
        SettingsCardSwitchRow(
            title = stringResource(R.string.settings_automatic_tab_sorting_title),
            summary = stringResource(R.string.settings_automatic_tab_sorting_subtitle),
            checked = automaticTabSortingEnabled,
            summaryMaxLines = Int.MAX_VALUE,
            dividerColor = dividerColor,
            divider = divider,
            onCheckedChange = onAutomaticTabSortingEnabledChanged,
            modifier = Modifier.testTag(TabSettingsTestTags.AutomaticSorting),
        )
    }
    val closedTabUndoRow: CardRow = { divider ->
        SettingsCardSwitchRow(
            title = stringResource(R.string.settings_closed_tab_undo_title),
            summary = stringResource(R.string.settings_closed_tab_undo_summary),
            checked = isClosedTabUndoEnabled,
            summaryMaxLines = Int.MAX_VALUE,
            dividerColor = dividerColor,
            divider = divider,
            onCheckedChange = onClosedTabUndoEnabledChanged,
            modifier = Modifier.testTag(TabSettingsTestTags.ClosedTabUndo),
        )
    }
    val residentLimitRow: CardRow = { divider ->
        val residentTitle = stringResource(R.string.settings_resident_tab_limit)
        SettingsCardSliderRow(
            title = residentTitle,
            summary = pluralStringResource(
                R.plurals.settings_resident_tab_limit_summary,
                residentLimit,
                residentLimit,
            ),
            dividerColor = dividerColor,
            divider = divider,
        ) {
            SettingsCardSlider(
                value = residentTabLimit,
                range = BrowserSessionResidencyRules.MIN_LIMIT..
                    BrowserSessionResidencyRules.MAX_LIMIT,
                label = residentTitle,
                onValueChange = { residentLimit = it },
                onValueChangeFinished = onResidentTabLimitChanged,
                modifier = Modifier.testTag(TabSettingsTestTags.ResidentTabLimit),
            )
        }
    }
    val autoCloseRow: CardRow = { divider ->
        SettingsCardDropdownRow(
            title = stringResource(R.string.settings_auto_close_tabs),
            selected = inactiveTabLifetime,
            options = InactiveTabLifetime.entries,
            label = { lifetime -> lifetime.displayName() },
            dividerColor = dividerColor,
            divider = divider,
            onSelected = onInactiveTabLifetimeChanged,
        )
    }
    // Only the lifetimes counted in days can archive; the others close every tab on leaving.
    val archiveRow: CardRow? = if (inactiveTabLifetime.maxAgeMillis != null) {
        { divider ->
            SettingsCardSwitchRow(
                title = stringResource(R.string.settings_archive_inactive_tabs_title),
                summary = stringResource(R.string.settings_archive_inactive_tabs_summary),
                checked = archiveInactiveTabs,
                summaryMaxLines = Int.MAX_VALUE,
                dividerColor = dividerColor,
                divider = divider,
                onCheckedChange = onArchiveInactiveTabsChanged,
                modifier = Modifier.testTag(TabSettingsTestTags.ArchiveInactiveTabs),
            )
        }
    } else {
        null
    }
    val snoozedTabsRow: CardRow? = onOpenSnoozedTabs?.let { openSnoozedTabs ->
        { divider ->
            SettingsCardLinkRow(
                title = stringResource(R.string.snoozed_tabs_title),
                summary = if (snoozedTabCount > 0) {
                    pluralStringResource(
                        R.plurals.snoozed_tabs_settings_count,
                        snoozedTabCount,
                        snoozedTabCount,
                    )
                } else {
                    stringResource(R.string.snoozed_tabs_settings_summary)
                },
                dividerColor = dividerColor,
                divider = divider,
                onClick = openSnoozedTabs,
                modifier = Modifier.testTag(TabSettingsTestTags.SnoozedTabs),
            )
        }
    }
    val profilesRow: CardRow = { divider ->
        SettingsCardSwitchRow(
            title = stringResource(R.string.settings_profiles_title),
            summary = stringResource(R.string.settings_profiles_subtitle),
            checked = profilesEnabled,
            summaryMaxLines = Int.MAX_VALUE,
            dividerColor = dividerColor,
            divider = divider,
            onCheckedChange = onProfilesEnabledChanged,
        )
    }
    val cards: List<Pair<Int, List<CardRow>>> = when (layer) {
        SettingsLayer.Main -> listOf(
            R.string.settings_section_tabs to listOfNotNull(
                autoCloseRow,
                archiveRow,
                snoozedTabsRow,
                sortingRow,
                closedTabUndoRow,
            ),
            R.string.settings_browser_group_links to listOf(linkLongPressRow),
        )
        SettingsLayer.More -> listOf(
            R.string.settings_section_tabs to listOf(residentLimitRow, profilesRow),
        )
    }
    SettingsPage(
        title = stringResource(TabSettingsRules.title(layer)),
        onBack = onBack,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(SettingsCardTokens.cardGap)) {
            cards.forEach { (header, rows) ->
                SettingsCardHeader(stringResource(header))
                SettingsCard(containerColor = cardColor) { CardRows(rows) }
            }
            if (layer == SettingsLayer.Main) {
                SettingsCard(containerColor = cardColor) {
                    SettingsCardLinkRow(
                        title = stringResource(R.string.settings_appearance_advanced),
                        summary = stringResource(R.string.settings_tabs_more_summary),
                        dividerColor = dividerColor,
                        onClick = onOpenMore,
                        modifier = Modifier.testTag(TabSettingsTestTags.More),
                    )
                }
            }
        }
    }
}

private fun LinkLongPressAction.labelRes(): Int = when (this) {
    LinkLongPressAction.LinkPeek -> R.string.link_peek_title
    LinkLongPressAction.CopyLink -> R.string.external_link_preview_copy_link
    LinkLongPressAction.Share -> R.string.action_share
    LinkLongPressAction.DownloadLink -> R.string.action_download_link
    LinkLongPressAction.OpenInNewTabInBackground -> R.string.action_open_link_background_tab
    LinkLongPressAction.OpenInNewTabInForeground -> R.string.action_open_link_foreground_tab
    LinkLongPressAction.OpenInPrivateTabInBackground ->
        R.string.action_open_link_private_background_tab
    LinkLongPressAction.OpenInPrivateTabInForeground ->
        R.string.action_open_link_private_foreground_tab
}
