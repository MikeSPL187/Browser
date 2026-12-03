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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing

object V5TabCardActionsTestTags {
    const val Sheet = "v5_tab_card_actions_sheet"
    const val MoveToGroup = "v5_tab_action_move_group"
    const val TogglePin = "v5_tab_action_toggle_pin"
    const val MoveToProfile = "v5_tab_action_move_profile"
    const val CopyUrl = "v5_tab_action_copy_url"
    const val Duplicate = "v5_tab_action_duplicate"
}

/** Long-press action sheet for a tab card in the v5 tab overview. */
@Composable
internal fun V5TabCardActionsSheet(
    visible: Boolean,
    title: String,
    subtitle: String?,
    isPinned: Boolean,
    canMoveToGroup: Boolean,
    canPin: Boolean,
    canMoveToProfile: Boolean,
    canCopyUrl: Boolean,
    canDuplicate: Boolean,
    onMoveToGroup: () -> Unit,
    onTogglePin: () -> Unit,
    onMoveToProfile: () -> Unit,
    onCopyUrl: () -> Unit,
    onDuplicate: () -> Unit,
    onDismiss: () -> Unit,
) {
    V5WindowSheet(
        visible = visible,
        onDismiss = onDismiss,
        title = title,
        modifier = Modifier.testTag(V5TabCardActionsTestTags.Sheet),
    ) {
        V5SheetHeader(title = title, subtitle = subtitle, onClose = onDismiss)
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            V5ListGroup {
                if (canMoveToGroup) {
                    V5ListRow(
                        title = stringResource(R.string.v5_group_move_title),
                        icon = V5RowIcon(VolaIcons.TabGroup),
                        onClick = {
                            onDismiss()
                            onMoveToGroup()
                        },
                        modifier = Modifier.testTag(V5TabCardActionsTestTags.MoveToGroup),
                    )
                }
                if (canPin) {
                    V5ListRow(
                        title = stringResource(
                            if (isPinned) R.string.v5_menu_unpin_tab else R.string.action_pin_tab,
                        ),
                        icon = V5RowIcon(VolaIcons.PushPin),
                        onClick = {
                            onDismiss()
                            onTogglePin()
                        },
                        modifier = Modifier.testTag(V5TabCardActionsTestTags.TogglePin),
                    )
                }
                if (canMoveToProfile) {
                    V5ListRow(
                        title = stringResource(R.string.action_move_tab_to_profile),
                        icon = V5RowIcon(VolaIcons.Workspaces),
                        onClick = {
                            onDismiss()
                            onMoveToProfile()
                        },
                        modifier = Modifier.testTag(V5TabCardActionsTestTags.MoveToProfile),
                    )
                }
                if (canCopyUrl) {
                    V5ListRow(
                        title = stringResource(R.string.v5_tab_action_copy_url),
                        icon = V5RowIcon(VolaIcons.ContentCopy),
                        onClick = {
                            onDismiss()
                            onCopyUrl()
                        },
                        modifier = Modifier.testTag(V5TabCardActionsTestTags.CopyUrl),
                    )
                }
                if (canDuplicate) {
                    V5ListRow(
                        title = stringResource(R.string.action_duplicate_tab),
                        icon = V5RowIcon(VolaIcons.Tab),
                        onClick = {
                            onDismiss()
                            onDuplicate()
                        },
                        modifier = Modifier.testTag(V5TabCardActionsTestTags.Duplicate),
                    )
                }
            }
        }
    }
}
