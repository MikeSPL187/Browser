package dev.sk2andy.materialbrowser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.shared.ui.settings.SettingsHomeEntry
import dev.sk2andy.materialbrowser.shared.ui.settings.SettingsHomeItem
import dev.sk2andy.materialbrowser.ui.theme.v5.V5SiteTintSetting
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Tile
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Type
import dev.sk2andy.materialbrowser.ui.theme.v5.currentV5WindowSizeClass
import dev.sk2andy.materialbrowser.ui.theme.v5.rememberV5Preference
import dev.sk2andy.materialbrowser.ui.v5.V5ListGroup
import dev.sk2andy.materialbrowser.ui.v5.V5ListRow
import dev.sk2andy.materialbrowser.ui.v5.V5RowIcon
import dev.sk2andy.materialbrowser.ui.v5.V5RowTrailing
import dev.sk2andy.materialbrowser.ui.v5.V5SafeSides
import dev.sk2andy.materialbrowser.ui.v5.V5SettingsHomeRules

internal object SettingsHomeV5TestTags {
    const val SiteTint = "settings_home_v5_site_tint"
}

/**
 * The v5 settings home (canvas screen «ж», V15c): «Settings» in the large title, a search field, the
 * same pages as the current home in Safari-like groups with section tiles and their current values,
 * and the «tint the bar» switch next to Appearance. Search, the pages and the default-browser banner
 * are the current ones; a long press on «About» still unlocks the developer options.
 */
@Composable
internal fun SettingsHomeV5(
    entries: List<SettingsHomeEntry>,
    isDefaultBrowser: Boolean,
    onOpenDefaultBrowserSettings: () -> Unit,
    onOpen: (SettingsHomeItem) -> Unit,
    onSearch: () -> Unit,
    onDismiss: () -> Unit,
    developerOptionsUnlocked: Boolean,
    onUnlockDeveloperOptions: (() -> Unit)?,
    /** The profile card under the search (canvas «Settings»); null leaves it out. */
    profileCard: (@Composable () -> Unit)? = null,
) {
    val byItem = entries.associateBy { it.item }
    val groups = V5SettingsHomeRules.groups(entries.map { it.item })
    var siteTint by rememberV5Preference(V5SiteTintSetting)
    val colors = V5Theme.colors
    val horizontalMargin = currentV5WindowSizeClass().horizontalMargin
    val backStartPad = (horizontalMargin - V5Spacing.space3).coerceAtLeast(V5Spacing.space1)
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .navigationBarsPadding()
            .windowInsetsPadding(V5SafeSides)
            .padding(bottom = V5Spacing.space8),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = V5Sizes.wideColumnMax)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space6),
        ) {
            Column {
                IconButton(onClick = onDismiss, modifier = Modifier.padding(start = backStartPad)) {
                    Icon(VolaIcons.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = colors.accent)
                }
                Text(
                    stringResource(R.string.settings_title),
                    style = V5Type.cappedLargeTitle(),
                    color = colors.label,
                    modifier = Modifier
                        .padding(horizontal = horizontalMargin)
                        .semantics { heading() },
                )
                SearchField(horizontalMargin, onSearch)
                profileCard?.let { card ->
                    Box(Modifier.padding(top = V5Spacing.space4)) { card() }
                }
            }
            if (!isDefaultBrowser) {
                Row(Modifier.padding(horizontal = horizontalMargin)) {
                    DefaultBrowserBanner(onMakeDefault = onOpenDefaultBrowserSettings)
                }
            }
            groups.forEach { group ->
                V5ListGroup(horizontalPadding = horizontalMargin) {
                    group.forEach { item ->
                        val entry = byItem.getValue(item)
                        val aboutUnlocks = item.destination == SettingsDestination.AboutLegal &&
                            !developerOptionsUnlocked && onUnlockDeveloperOptions != null
                        val appearance = item.destination == SettingsDestination.Appearance
                        V5ListRow(
                            title = entry.title,
                            // The theme is one word: it stands at the end, as on the canvas («As in system»).
                            subtitle = entry.summary.takeUnless { appearance },
                            value = entry.summary.takeIf { appearance },
                            icon = V5RowIcon(settingsHomeIcon(item.icon), V5SettingsHomeRules.tile(item)),
                            trailing = V5RowTrailing.Chevron,
                            onClick = { onOpen(item) },
                            onLongClick = onUnlockDeveloperOptions.takeIf { aboutUnlocks },
                            onLongClickLabel = stringResource(R.string.developer_options_unlock_action)
                                .takeIf { aboutUnlocks },
                        )
                        // «Tint the bar» belongs to how the browser looks: right under Appearance.
                        if (appearance) {
                            V5ListRow(
                                title = stringResource(R.string.settings_v5_site_tint),
                                icon = V5RowIcon(VolaIcons.Contrast, V5Tile.Pink),
                                trailing = V5RowTrailing.Toggle(siteTint, { siteTint = it }),
                                modifier = Modifier.testTag(SettingsHomeV5TestTags.SiteTint),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** «Search settings»: a field-shaped button into the current settings search. */
@Composable
private fun SearchField(horizontalMargin: Dp, onSearch: () -> Unit) {
    val colors = V5Theme.colors
    val label = stringResource(R.string.settings_search_open)
    Row(
        Modifier
            .padding(horizontal = horizontalMargin, vertical = V5Spacing.space2)
            .fillMaxWidth()
            .heightIn(min = V5Sizes.touchTarget)
            .clip(V5Theme.shapes.s)
            .background(colors.fill)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onSearch)
            .padding(horizontal = V5Spacing.space3)
            .testTag(SettingsSearchTestTags.Open),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(VolaIcons.Search, contentDescription = null, tint = colors.labelSecondary, modifier = Modifier.size(V5Sizes.iconSmall))
        Text(
            label,
            style = V5Theme.type.body,
            color = colors.labelSecondary,
            modifier = Modifier.padding(start = V5Spacing.space2),
        )
    }
}
