/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.ui.v5

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.browser.AddressResolver
import dev.sk2andy.materialbrowser.browser.ClosedTabRecord
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Sizes
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme

object V5RecentlyClosedTestTags {
    const val Sheet = "v5_recently_closed_sheet"
    const val Empty = "v5_recently_closed_empty"
    const val Clear = "v5_recently_closed_clear"
    fun row(id: String) = "v5_recently_closed_row:$id"
}

/** Sheet showing recently closed non-private tabs for the active profile. */
@Composable
internal fun V5RecentlyClosedSheet(
    visible: Boolean,
    entries: List<ClosedTabRecord>,
    onReopen: (ClosedTabRecord) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = stringResource(R.string.v5_recently_closed_title)
    V5WindowSheet(
        visible = visible,
        onDismiss = onDismiss,
        title = title,
        modifier = Modifier.testTag(V5RecentlyClosedTestTags.Sheet),
    ) {
        V5SheetHeader(title = title, onClose = onDismiss)
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.v5_recently_closed_empty),
                    style = V5Theme.type.callout,
                    color = V5Theme.colors.labelSecondary,
                    modifier = Modifier
                        .padding(horizontal = V5Spacing.marginPhone, vertical = V5Spacing.space4)
                        .testTag(V5RecentlyClosedTestTags.Empty),
                )
            } else {
                V5ListGroup {
                    entries.forEach { record ->
                        val host = AddressResolver.displayText(record.url)
                        V5ListRow(
                            title = record.title.ifBlank { host },
                            subtitle = host,
                            leading = {
                                V5SiteTile(favicon = null, site = host, size = V5Sizes.suggestionTile)
                            },
                            onClick = {
                                onDismiss()
                                onReopen(record)
                            },
                            modifier = Modifier.testTag(V5RecentlyClosedTestTags.row(record.id)),
                        )
                    }
                }
                V5ListGroup {
                    V5ListRow(
                        title = stringResource(R.string.v5_recently_closed_clear),
                        icon = V5RowIcon(VolaIcons.Delete),
                        titleColor = V5Theme.colors.danger,
                        onClick = {
                            onClear()
                            onDismiss()
                        },
                        modifier = Modifier.testTag(V5RecentlyClosedTestTags.Clear),
                    )
                }
            }
        }
    }
}
