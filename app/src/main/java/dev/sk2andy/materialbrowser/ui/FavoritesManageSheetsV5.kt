/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */

package dev.sk2andy.materialbrowser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import dev.sk2andy.materialbrowser.R
import dev.sk2andy.materialbrowser.data.BrowsingFavoritesRules
import dev.sk2andy.materialbrowser.data.FavoriteEntry
import dev.sk2andy.materialbrowser.data.FavoriteFolder
import dev.sk2andy.materialbrowser.data.FavoriteLibraryEntry
import dev.sk2andy.materialbrowser.shared.ui.icons.VolaIcons
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Spacing
import dev.sk2andy.materialbrowser.ui.theme.v5.V5Theme
import dev.sk2andy.materialbrowser.ui.v5.V5ListGroup
import dev.sk2andy.materialbrowser.ui.v5.V5ListRow
import dev.sk2andy.materialbrowser.ui.v5.V5NameField
import dev.sk2andy.materialbrowser.ui.v5.V5RowIcon
import dev.sk2andy.materialbrowser.ui.v5.V5RowTrailing
import dev.sk2andy.materialbrowser.ui.v5.V5SheetHeader
import dev.sk2andy.materialbrowser.ui.v5.V5WindowSheet

internal object FavoritesManageTestTags {
    const val ActionRename = "v5_favorites_action_rename"
    const val ActionEdit = "v5_favorites_action_edit"
    const val ActionMove = "v5_favorites_action_move"
    const val ActionDelete = "v5_favorites_action_delete"
    const val DeleteKeepChildren = "v5_favorites_delete_keep_children"
    const val DeleteWithChildren = "v5_favorites_delete_with_children"
    const val RenameField = "v5_favorites_rename_field"
    const val RenameSave = "v5_favorites_rename_save"
    const val EditTitleField = "v5_favorites_edit_title"
    const val EditUrlField = "v5_favorites_edit_url"
    const val EditSave = "v5_favorites_edit_save"
    const val FolderRoot = "v5_favorites_folder_root"
    fun folderOption(id: String) = "v5_favorites_folder_option:$id"
}

/** Long-press action sheet for a favorite folder or bookmark in [FavoritesLibraryV5]. */
@Composable
internal fun FavoriteEntryActionsSheet(
    entry: FavoriteLibraryEntry?,
    canMove: Boolean,
    onDismiss: () -> Unit,
    onRenameFolder: (FavoriteFolder) -> Unit,
    onEditFavorite: (FavoriteEntry) -> Unit,
    onMove: (FavoriteLibraryEntry) -> Unit,
    onDeleteFolder: (FavoriteFolder) -> Unit,
    onDeleteFavorite: (FavoriteEntry) -> Unit,
) {
    val visible = entry != null
    val title = when (entry) {
        is FavoriteFolder -> entry.title
        is FavoriteEntry -> entry.title.ifBlank { entry.url }
        null -> ""
    }
    V5WindowSheet(visible = visible, onDismiss = onDismiss, title = title) {
        if (entry == null) return@V5WindowSheet
        V5SheetHeader(title = title, onClose = onDismiss)
        Column(
            Modifier.padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            V5ListGroup {
                when (entry) {
                    is FavoriteFolder -> {
                        V5ListRow(
                            title = stringResource(R.string.favorites_rename),
                            icon = V5RowIcon(VolaIcons.Edit),
                            onClick = {
                                onDismiss()
                                onRenameFolder(entry)
                            },
                            modifier = Modifier.testTag(FavoritesManageTestTags.ActionRename),
                        )
                    }
                    is FavoriteEntry -> {
                        V5ListRow(
                            title = stringResource(R.string.v5_favorites_edit),
                            icon = V5RowIcon(VolaIcons.Edit),
                            onClick = {
                                onDismiss()
                                onEditFavorite(entry)
                            },
                            modifier = Modifier.testTag(FavoritesManageTestTags.ActionEdit),
                        )
                    }
                }
                if (canMove) {
                    V5ListRow(
                        title = stringResource(R.string.favorites_move),
                        icon = V5RowIcon(VolaIcons.Folder),
                        onClick = {
                            onDismiss()
                            onMove(entry)
                        },
                        modifier = Modifier.testTag(FavoritesManageTestTags.ActionMove),
                    )
                }
                V5ListRow(
                    title = stringResource(R.string.favorites_delete_action),
                    icon = V5RowIcon(VolaIcons.Delete),
                    titleColor = V5Theme.colors.danger,
                    onClick = {
                        onDismiss()
                        when (entry) {
                            is FavoriteFolder -> onDeleteFolder(entry)
                            is FavoriteEntry -> onDeleteFavorite(entry)
                        }
                    },
                    modifier = Modifier.testTag(FavoritesManageTestTags.ActionDelete),
                )
            }
        }
    }
}

/** Rename an existing favorite folder. */
@Composable
internal fun RenameFavoriteFolderSheet(
    folder: FavoriteFolder?,
    onDismiss: () -> Unit,
    onSave: (folderId: String, title: String) -> Unit,
) {
    val visible = folder != null
    val sheetTitle = stringResource(R.string.v5_favorites_rename_folder_title)
    var name by rememberSaveable(folder?.id, visible) { mutableStateOf(folder?.title.orEmpty()) }
    val save = {
        val id = folder?.id
        val trimmed = name.trim()
        onDismiss()
        if (id != null && trimmed.isNotEmpty()) onSave(id, trimmed)
    }
    V5WindowSheet(visible = visible, onDismiss = onDismiss, title = sheetTitle) {
        V5SheetHeader(title = sheetTitle, onClose = onDismiss)
        Column(
            Modifier.padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space4),
        ) {
            V5NameField(
                value = name,
                placeholder = stringResource(R.string.favorites_name),
                onValueChange = { name = it },
                onDone = save,
                maxLength = BrowsingFavoritesRules.MAX_FOLDER_TITLE_CHARS,
                modifier = Modifier.testTag(FavoritesManageTestTags.RenameField),
            )
            V5ListGroup {
                V5ListRow(
                    title = stringResource(R.string.v5_favorites_save),
                    titleColor = V5Theme.colors.accent,
                    enabled = name.trim().isNotEmpty(),
                    onClick = save,
                    modifier = Modifier.testTag(FavoritesManageTestTags.RenameSave),
                )
            }
        }
    }
}

/** Confirmation sheet when deleting a folder: keep children (move up) or delete all contents. */
@Composable
internal fun DeleteFavoriteFolderSheet(
    folder: FavoriteFolder?,
    childCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (folderId: String, keepChildren: Boolean) -> Unit,
) {
    val visible = folder != null
    val sheetTitle = stringResource(R.string.v5_favorites_delete_folder_title)
    V5WindowSheet(visible = visible, onDismiss = onDismiss, title = sheetTitle) {
        if (folder == null) return@V5WindowSheet
        V5SheetHeader(title = sheetTitle, subtitle = folder.title, onClose = onDismiss)
        Column(
            Modifier.padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            Text(
                text = if (childCount > 0) {
                    stringResource(R.string.v5_favorites_delete_folder_message_nonempty, folder.title)
                } else {
                    stringResource(R.string.v5_favorites_delete_folder_message_empty, folder.title)
                },
                style = V5Theme.type.footnote,
                color = V5Theme.colors.labelSecondary,
                modifier = Modifier.padding(horizontal = V5Spacing.marginPhone),
            )
            V5ListGroup {
                if (childCount > 0) {
                    V5ListRow(
                        title = stringResource(R.string.v5_favorites_delete_keep_children),
                        subtitle = stringResource(R.string.v5_favorites_delete_keep_children_subtitle),
                        titleColor = V5Theme.colors.accent,
                        onClick = {
                            onDismiss()
                            onConfirm(folder.id, true)
                        },
                        modifier = Modifier.testTag(FavoritesManageTestTags.DeleteKeepChildren),
                    )
                    V5ListRow(
                        title = stringResource(R.string.v5_favorites_delete_with_children),
                        titleColor = V5Theme.colors.danger,
                        onClick = {
                            onDismiss()
                            onConfirm(folder.id, false)
                        },
                        modifier = Modifier.testTag(FavoritesManageTestTags.DeleteWithChildren),
                    )
                } else {
                    V5ListRow(
                        title = stringResource(R.string.favorites_delete_action),
                        titleColor = V5Theme.colors.danger,
                        onClick = {
                            onDismiss()
                            onConfirm(folder.id, true)
                        },
                        modifier = Modifier.testTag(FavoritesManageTestTags.DeleteKeepChildren),
                    )
                }
            }
        }
    }
}

/** Edit an existing bookmark's title and URL. */
@Composable
internal fun EditFavoriteSheet(
    favorite: FavoriteEntry?,
    onDismiss: () -> Unit,
    onSave: (entryId: String, title: String, url: String) -> Unit,
) {
    val visible = favorite != null
    val sheetTitle = stringResource(R.string.v5_favorites_edit_title)
    var title by rememberSaveable(favorite?.id, visible) { mutableStateOf(favorite?.title.orEmpty()) }
    var url by rememberSaveable(favorite?.id, visible) { mutableStateOf(favorite?.url.orEmpty()) }
    val urlValid = BrowsingFavoritesRules.isValidFavoriteUrl(url)
    val save = {
        val id = favorite?.id
        if (id != null && urlValid) {
            onDismiss()
            onSave(id, title, url)
        }
    }
    V5WindowSheet(visible = visible, onDismiss = onDismiss, title = sheetTitle) {
        V5SheetHeader(title = sheetTitle, onClose = onDismiss)
        Column(
            Modifier.padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            V5NameField(
                value = title,
                placeholder = stringResource(R.string.favorites_name),
                label = stringResource(R.string.favorites_name),
                onValueChange = { title = it },
                onDone = {},
                maxLength = BrowsingFavoritesRules.MAX_FOLDER_TITLE_CHARS,
                imeAction = ImeAction.Next,
                modifier = Modifier.testTag(FavoritesManageTestTags.EditTitleField),
            )
            V5NameField(
                value = url,
                placeholder = stringResource(R.string.v5_favorites_url_label),
                label = stringResource(R.string.v5_favorites_url_label),
                onValueChange = { url = it },
                onDone = save,
                maxLength = MAX_EDIT_URL_CHARS,
                capitalize = false,
                keyboardType = KeyboardType.Uri,
                modifier = Modifier.testTag(FavoritesManageTestTags.EditUrlField),
            )
            if (url.isNotBlank() && !urlValid) {
                Text(
                    text = stringResource(R.string.v5_favorites_invalid_url),
                    style = V5Theme.type.footnote,
                    color = V5Theme.colors.danger,
                    modifier = Modifier.padding(horizontal = V5Spacing.marginPhone),
                )
            }
            V5ListGroup {
                V5ListRow(
                    title = stringResource(R.string.v5_favorites_save),
                    titleColor = V5Theme.colors.accent,
                    enabled = urlValid,
                    onClick = save,
                    modifier = Modifier.testTag(FavoritesManageTestTags.EditSave),
                )
            }
        }
    }
}

/** Pick a destination folder (or top-level Favorites) for moving or saving a bookmark/folder. */
@Composable
internal fun FavoriteFolderPickerSheet(
    visible: Boolean,
    title: String,
    currentFolderId: String?,
    folders: List<FavoriteFolder>,
    onDismiss: () -> Unit,
    onSelectFolder: (folderId: String?) -> Unit,
) {
    V5WindowSheet(visible = visible, onDismiss = onDismiss, title = title) {
        V5SheetHeader(title = title, onClose = onDismiss)
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(top = V5Spacing.space3, bottom = V5Spacing.space4),
            verticalArrangement = Arrangement.spacedBy(V5Spacing.space3),
        ) {
            V5ListGroup {
                V5ListRow(
                    title = stringResource(R.string.v5_favorites_root_folder),
                    icon = V5RowIcon(VolaIcons.Star),
                    trailing = if (currentFolderId == null) V5RowTrailing.Check else V5RowTrailing.None,
                    onClick = {
                        onDismiss()
                        onSelectFolder(null)
                    },
                    modifier = Modifier.testTag(FavoritesManageTestTags.FolderRoot),
                )
                folders.forEach { folder ->
                    V5ListRow(
                        title = folder.title,
                        icon = V5RowIcon(VolaIcons.Folder),
                        trailing = if (currentFolderId == folder.id) V5RowTrailing.Check else V5RowTrailing.None,
                        onClick = {
                            onDismiss()
                            onSelectFolder(folder.id)
                        },
                        modifier = Modifier.testTag(FavoritesManageTestTags.folderOption(folder.id)),
                    )
                }
            }
        }
    }
}

private const val MAX_EDIT_URL_CHARS = 2048
