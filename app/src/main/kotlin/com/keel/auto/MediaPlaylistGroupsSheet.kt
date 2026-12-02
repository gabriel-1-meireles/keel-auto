package com.keel.auto

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.feature.mediaplayer.IptvPlaylist
import com.keel.auto.feature.mediaplayer.PlaylistGroupCount

private val GROUPS_LIST_MAX_HEIGHT = 360.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaPlaylistGroupsSheet(playlist: IptvPlaylist, actions: MediaTabActions, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var groups by remember(playlist.id) { mutableStateOf<List<PlaylistGroupCount>>(emptyList()) }
    var hiddenSet by remember(playlist.id) {
        mutableStateOf<Set<String>>(playlist.hiddenGroups.mapTo(linkedSetOf()) { it.trim().lowercase() })
    }
    var search by rememberSaveable(playlist.id) { mutableStateOf("") }

    LaunchedEffect(playlist.id) {
        actions.onLoadPlaylistGroups(playlist.id) { loaded ->
            groups = loaded
            hiddenSet = loaded.filter { it.hidden }.mapTo(linkedSetOf()) { it.groupTitle.trim().lowercase() }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        PlaylistGroupsSheetBody(
            playlistName = playlist.name,
            groups = groups,
            hiddenSet = hiddenSet,
            search = search,
            onSearchChange = { search = it },
            onHiddenSetChange = { hiddenSet = it },
            onSave = {
                val displayHidden =
                    groups.filter { it.groupTitle.trim().lowercase() in hiddenSet }
                        .mapTo(linkedSetOf()) { it.groupTitle }
                actions.onSetPlaylistHiddenGroups(playlist.id, displayHidden)
                onDismiss()
            },
            onDismiss = onDismiss
        )
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaylistGroupsSheetBody(
    playlistName: String,
    groups: List<PlaylistGroupCount>,
    hiddenSet: Set<String>,
    search: String,
    onSearchChange: (String) -> Unit,
    onHiddenSetChange: (Set<String>) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit
) {
    val filteredGroups =
        remember(groups, search) {
            val q = search.trim()
            if (q.isEmpty()) groups else groups.filter { it.groupTitle.contains(q, ignoreCase = true) }
        }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = KeelSpacing.lg)
            .padding(bottom = KeelSpacing.xl)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
    ) {
        KeelBottomSheetHeader(
            title = stringResource(R.string.media_playlist_groups_title),
            subtitle = stringResource(R.string.media_playlist_groups_subtitle, playlistName),
            onDismiss = onDismiss
        )
        if (groups.isEmpty()) {
            Text(
                text = stringResource(R.string.media_playlist_groups_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            OutlinedTextField(
                value = search,
                onValueChange = onSearchChange,
                label = { Text(text = stringResource(R.string.media_playlist_groups_search)) },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            PlaylistGroupBulkActions(
                onShowAll = { onHiddenSetChange(emptySet()) },
                onHideAll = { onHiddenSetChange(groups.mapTo(linkedSetOf()) { it.groupTitle.trim().lowercase() }) }
            )
            PlaylistGroupsChecklist(filteredGroups, hiddenSet, onHiddenSetChange)
            Button(
                onClick = onSave,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
            ) { Text(text = stringResource(R.string.media_playlist_groups_save)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaylistGroupBulkActions(onShowAll: () -> Unit, onHideAll: () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)
    ) {
        OutlinedButton(onClick = onShowAll, modifier = Modifier.heightIn(min = KeelSpacing.minTouch)) {
            Text(text = stringResource(R.string.media_playlist_groups_show_all), maxLines = 1)
        }
        OutlinedButton(onClick = onHideAll, modifier = Modifier.heightIn(min = KeelSpacing.minTouch)) {
            Text(text = stringResource(R.string.media_playlist_groups_hide_all), maxLines = 1)
        }
    }
}

@Composable
private fun PlaylistGroupsChecklist(
    filteredGroups: List<PlaylistGroupCount>,
    hiddenSet: Set<String>,
    onHiddenSetChange: (Set<String>) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth().heightIn(max = GROUPS_LIST_MAX_HEIGHT),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)
    ) {
        items(items = filteredGroups, key = { it.groupTitle.lowercase() }) { group ->
            val keyLower = group.groupTitle.trim().lowercase()
            val visible = keyLower !in hiddenSet
            PlaylistGroupToggleRow(
                group = group,
                visible = visible,
                onToggle = { nextVisible ->
                    onHiddenSetChange(
                        hiddenSet.toMutableSet().apply {
                            if (nextVisible) remove(keyLower) else add(keyLower)
                        }
                    )
                }
            )
        }
    }
}

@Composable
private fun PlaylistGroupToggleRow(group: PlaylistGroupCount, visible: Boolean, onToggle: (Boolean) -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = KeelSpacing.minTouch)
                .clickable { onToggle(!visible) }
                .padding(horizontal = KeelSpacing.md, vertical = KeelSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
        ) {
            Checkbox(checked = visible, onCheckedChange = onToggle)
            Text(
                text = group.groupTitle,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = group.itemCount.toString(),
                style = MaterialTheme.typography.labelMedium.tabularNums(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
