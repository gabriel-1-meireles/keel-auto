package com.keel.auto

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.feature.browser.BrowserBookmark

@Suppress("LongParameterList")
@Composable
internal fun BrowserBookmarksCard(
    bookmarks: List<BrowserBookmark>,
    onOpenBookmark: (String) -> Unit,
    onRemoveBookmark: (String) -> Unit,
    onUpdateBookmark: (id: String, title: String, url: String) -> Boolean = { _, _, _ -> false },
    onMoveBookmark: (id: String, delta: Int) -> Unit = { _, _ -> },
    onExportBookmarks: () -> Unit = {},
    onImportBookmarks: () -> Unit = {},
    transferStatusMessage: String? = null,
    canBookmarkCurrentPage: Boolean = false,
    onAddCurrentBookmark: () -> Unit = {}
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editTitle by rememberSaveable { mutableStateOf("") }
    var editUrl by rememberSaveable { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelSectionHeader(title = stringResource(R.string.browser_bookmarks_title, bookmarks.size))
        KeelSectionCard {
            BookmarksTransferActions(
                transferStatusMessage = transferStatusMessage,
                onExportBookmarks = onExportBookmarks,
                onImportBookmarks = onImportBookmarks
            )
            if (bookmarks.isEmpty()) {
                KeelEmptyState(
                    iconRes = R.drawable.ic_ui_bookmark_border,
                    title = stringResource(R.string.browser_bookmarks_title, 0),
                    description = stringResource(R.string.browser_bookmarks_empty),
                    ctaLabel = if (canBookmarkCurrentPage) {
                        stringResource(R.string.browser_bookmarks_empty_cta)
                    } else {
                        null
                    },
                    onCta = if (canBookmarkCurrentPage) onAddCurrentBookmark else null,
                    embedded = true
                )
            } else {
                BookmarksListRows(
                    bookmarks = bookmarks,
                    editingId = editingId,
                    editTitle = editTitle,
                    editUrl = editUrl,
                    onEditTitleChange = { editTitle = it },
                    onEditUrlChange = { editUrl = it },
                    onStartEdit = { bm ->
                        editingId = bm.id
                        editTitle = bm.title
                        editUrl = bm.url
                    },
                    onSaveEdit = { id -> if (onUpdateBookmark(id, editTitle, editUrl)) editingId = null },
                    onCancelEdit = { editingId = null },
                    onOpenBookmark = onOpenBookmark,
                    onMoveBookmark = onMoveBookmark,
                    onRemoveBookmark = onRemoveBookmark
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BookmarksListRows(
    bookmarks: List<BrowserBookmark>,
    editingId: String?,
    editTitle: String,
    editUrl: String,
    onEditTitleChange: (String) -> Unit,
    onEditUrlChange: (String) -> Unit,
    onStartEdit: (BrowserBookmark) -> Unit,
    onSaveEdit: (String) -> Unit,
    onCancelEdit: () -> Unit,
    onOpenBookmark: (String) -> Unit,
    onMoveBookmark: (String, Int) -> Unit,
    onRemoveBookmark: (String) -> Unit
) {
    bookmarks.forEachIndexed { index, bookmark ->
        if (index > 0) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        }
        key(bookmark.id) {
            BookmarkEntryItem(
                bookmark = bookmark,
                isEditing = editingId == bookmark.id,
                editTitle = editTitle,
                editUrl = editUrl,
                canMoveUp = index > 0,
                canMoveDown = index < bookmarks.lastIndex,
                onEditTitleChange = onEditTitleChange,
                onEditUrlChange = onEditUrlChange,
                onStartEdit = { onStartEdit(bookmark) },
                onSaveEdit = { onSaveEdit(bookmark.id) },
                onCancelEdit = onCancelEdit,
                onOpen = { onOpenBookmark(bookmark.url) },
                onMove = { delta -> onMoveBookmark(bookmark.id, delta) },
                onRemove = { onRemoveBookmark(bookmark.id) }
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BookmarkEntryItem(
    bookmark: BrowserBookmark,
    isEditing: Boolean,
    editTitle: String,
    editUrl: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onEditTitleChange: (String) -> Unit,
    onEditUrlChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onSaveEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onOpen: () -> Unit,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit
) {
    if (isEditing) {
        BookmarkInlineEditor(
            title = editTitle,
            url = editUrl,
            onTitleChange = onEditTitleChange,
            onUrlChange = onEditUrlChange,
            onSave = onSaveEdit,
            onCancel = onCancelEdit
        )
    } else {
        BookmarkRow(
            bookmark = bookmark,
            canMoveUp = canMoveUp,
            canMoveDown = canMoveDown,
            onOpen = onOpen,
            onEdit = onStartEdit,
            onMoveUp = { onMove(-1) },
            onMoveDown = { onMove(1) },
            onRemove = onRemove
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookmarksTransferActions(
    transferStatusMessage: String?,
    onExportBookmarks: () -> Unit,
    onImportBookmarks: () -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        OutlinedButton(
            onClick = onExportBookmarks,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_bookmarks_export), maxLines = 1) }
        OutlinedButton(
            onClick = onImportBookmarks,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_bookmarks_import), maxLines = 1) }
    }
    if (!transferStatusMessage.isNullOrBlank()) {
        Text(
            text = transferStatusMessage,
            style = MaterialTheme.typography.bodySmall.tabularNums(),
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun BookmarkInlineEditor(
    title: String,
    url: String,
    onTitleChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onSave: () -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = KeelSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = onTitleChange,
            label = { Text(text = stringResource(R.string.browser_bookmark_edit_title_label)) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = url,
            onValueChange = onUrlChange,
            label = { Text(text = stringResource(R.string.browser_bookmark_edit_url_label)) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)) {
            FilledTonalButton(
                onClick = onSave,
                enabled = url.isNotBlank(),
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
            ) { Text(text = stringResource(R.string.browser_bookmark_save_changes)) }
            TextButton(
                onClick = onCancel,
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
            ) { Text(text = stringResource(R.string.browser_bookmark_cancel_edit)) }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BookmarkRow(
    bookmark: BrowserBookmark,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
    ) {
        KeelRowIconBadge(iconRes = R.drawable.ic_ui_bookmark, highlighted = false)
        Column(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = KeelSpacing.minTouch)
                .clickable(onClick = onOpen)
                .padding(vertical = KeelSpacing.sm),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = bookmark.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = bookmark.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        BookmarkOverflowMenu(
            bookmarkTitle = bookmark.title,
            canMoveUp = canMoveUp,
            canMoveDown = canMoveDown,
            onMoveUp = onMoveUp,
            onMoveDown = onMoveDown,
            onEdit = onEdit,
            onRemove = onRemove
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun BookmarkOverflowMenu(
    bookmarkTitle: String,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val moreDesc = "${stringResource(R.string.browser_bookmark_more)}: $bookmarkTitle"

    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.size(KeelSpacing.minTouch).semantics { contentDescription = moreDesc }
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_more_vert),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
            BookmarkMenuItems(
                canMoveUp = canMoveUp,
                canMoveDown = canMoveDown,
                onDismiss = { menuExpanded = false },
                onMoveUp = onMoveUp,
                onMoveDown = onMoveDown,
                onEdit = onEdit,
                onRemove = onRemove
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BookmarkMenuItems(
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onDismiss: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit
) {
    DropdownMenuItem(
        text = { Text(text = stringResource(R.string.browser_bookmark_move_up)) },
        leadingIcon = { BookmarkMenuIcon(R.drawable.ic_ui_arrow_up) },
        enabled = canMoveUp,
        onClick = {
            onDismiss()
            onMoveUp()
        }
    )
    DropdownMenuItem(
        text = { Text(text = stringResource(R.string.browser_bookmark_move_down)) },
        leadingIcon = { BookmarkMenuIcon(R.drawable.ic_ui_arrow_down) },
        enabled = canMoveDown,
        onClick = {
            onDismiss()
            onMoveDown()
        }
    )
    DropdownMenuItem(
        text = { Text(text = stringResource(R.string.browser_bookmark_edit_short)) },
        leadingIcon = { BookmarkMenuIcon(R.drawable.ic_ui_edit) },
        onClick = {
            onDismiss()
            onEdit()
        }
    )
    DropdownMenuItem(
        text = {
            Text(
                text = stringResource(R.string.browser_bookmark_remove),
                color = KeelThemeDefaults.colors.danger
            )
        },
        leadingIcon = { BookmarkMenuIcon(R.drawable.ic_ui_delete, KeelThemeDefaults.colors.danger) },
        onClick = {
            onDismiss()
            onRemove()
        }
    )
}

@Composable
private fun BookmarkMenuIcon(iconRes: Int, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside DropdownMenuItem
    Icon(
        painter = painterResource(iconRes),
        contentDescription = null,
        modifier = Modifier.size(20.dp),
        tint = tint
    )
}
