package com.keel.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.feature.mediaplayer.IptvPlaylist
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import com.keel.auto.feature.mediaplayer.PlaylistSourceType
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private val PLAYLIST_PROGRESS_HEIGHT = 4.dp
private const val MS_PER_SECOND = 1_000L

internal data class PlaylistCardCallbacks(
    val onToggleEnabled: (String, Boolean) -> Unit,
    val onRefresh: (String) -> Unit,
    val onManageGroups: (IptvPlaylist) -> Unit,
    val onEdit: (IptvPlaylist) -> Unit,
    val onRequestDelete: (IptvPlaylist) -> Unit
)

internal fun LazyListScope.mediaPlaylistsItems(
    mediaState: MediaPlayerUiState,
    onAddPlaylist: () -> Unit,
    onRefreshAll: () -> Unit,
    callbacks: PlaylistCardCallbacks
) {
    val hasRemote =
        mediaState.playlists.any {
            it.enabled &&
                (it.sourceType == PlaylistSourceType.M3U_URL || it.sourceType == PlaylistSourceType.XTREAM_CODES)
        }
    item(key = "playlists_toolbar", contentType = "playlists_toolbar") {
        PlaylistToolbarRow(
            hasRemotePlaylists = hasRemote,
            isRefreshing = mediaState.isRefreshingPlaylists,
            onAddPlaylist = onAddPlaylist,
            onRefreshAll = onRefreshAll
        )
    }
    if (mediaState.playlists.isEmpty()) {
        item(key = "playlists_empty", contentType = "empty") {
            KeelEmptyState(
                iconRes = R.drawable.ic_ui_media,
                title = stringResource(R.string.media_playlists_empty_title),
                description = stringResource(R.string.media_playlists_empty_desc),
                ctaLabel = stringResource(R.string.media_playlists_add),
                onCta = onAddPlaylist
            )
        }
    } else {
        items(
            items = mediaState.playlists,
            key = { it.id },
            contentType = { "playlist_card" }
        ) { playlist ->
            IptvPlaylistCard(playlist = playlist, callbacks = callbacks)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaylistToolbarRow(
    hasRemotePlaylists: Boolean,
    isRefreshing: Boolean,
    onAddPlaylist: () -> Unit,
    onRefreshAll: () -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        FilledTonalButton(
            onClick = onAddPlaylist,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp FilledTonalButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_add),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.media_playlists_add), maxLines = 1)
        }
        if (hasRemotePlaylists) {
            OutlinedButton(
                onClick = onRefreshAll,
                enabled = !isRefreshing,
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
            ) {
                // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp OutlinedButton
                Icon(
                    painter = painterResource(R.drawable.ic_ui_refresh),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = stringResource(R.string.media_playlists_refresh_all), maxLines = 1)
            }
        }
    }
}

@Composable
private fun IptvPlaylistCard(playlist: IptvPlaylist, callbacks: PlaylistCardCallbacks) {
    val toggleDesc = stringResource(R.string.media_playlist_toggle_desc, playlist.name)
    KeelSectionCard(
        tone = if (playlist.enabled) KeelSurfaceTone.Default else KeelSurfaceTone.Sunken
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = playlistSubtitleText(playlist),
                    style = MaterialTheme.typography.bodySmall.tabularNums(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Switch(
                checked = playlist.enabled,
                onCheckedChange = { enabled -> callbacks.onToggleEnabled(playlist.id, enabled) },
                modifier = Modifier.semantics { contentDescription = toggleDesc }
            )
        }
        PlaylistMetaPillsRow(playlist = playlist)
        if (playlist.isRefreshing) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(PLAYLIST_PROGRESS_HEIGHT).clip(CircleShape)
            )
        }
        if (!playlist.lastError.isNullOrBlank()) {
            KeelAlertBanner(
                tone = KeelTone.Danger,
                title = stringResource(R.string.mirror_status_error),
                message = playlist.lastError.orEmpty(),
                embedded = true
            )
        }
        PlaylistActionRow(playlist = playlist, callbacks = callbacks)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaylistMetaPillsRow(playlist: IptvPlaylist) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.xs),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)
    ) {
        KeelStatusPill(
            label = sourceTypeLabel(playlist.sourceType),
            tone = if (playlist.enabled) KeelTone.Accent else KeelTone.Neutral,
            showDot = false
        )
        KeelStatusPill(
            label = stringResource(R.string.media_playlist_channels_count, playlist.itemCount),
            tone = KeelTone.Neutral,
            showDot = false
        )
        if (playlist.autoRefreshIntervalHours > 0) {
            KeelStatusPill(
                label = stringResource(R.string.media_playlist_auto_refresh_badge, playlist.autoRefreshIntervalHours),
                tone = KeelTone.Neutral,
                showDot = false
            )
        }
        if (playlist.hiddenGroups.isNotEmpty()) {
            KeelStatusPill(
                label = stringResource(R.string.media_playlist_hidden_groups_badge, playlist.hiddenGroups.size),
                tone = KeelTone.Warning,
                showDot = false
            )
        }
        XtreamMetaPill(playlist = playlist)
    }
}

@Composable
private fun XtreamMetaPill(playlist: IptvPlaylist) {
    val info = playlist.xtreamAccountInfo ?: return
    val expirySec = info.expiresAtEpochSec
    val nowSec = System.currentTimeMillis() / MS_PER_SECOND
    val isExpired =
        (expirySec != null && expirySec < nowSec) ||
            info.status.equals("Expired", ignoreCase = true) ||
            info.status.equals("Disabled", ignoreCase = true)
    val label =
        when {
            expirySec != null -> stringResource(
                R.string.media_playlist_xtream_expires,
                formatShortDate(
                    expirySec * MS_PER_SECOND
                )
            )
            info.status.isNotBlank() -> stringResource(R.string.media_playlist_xtream_status, info.status)
            else -> return
        }
    KeelStatusPill(
        label = label,
        tone = if (isExpired) KeelTone.Danger else KeelTone.Success,
        showDot = true
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaylistActionRow(playlist: IptvPlaylist, callbacks: PlaylistCardCallbacks) {
    val canRefresh = playlist.sourceType != PlaylistSourceType.RAW_TEXT
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)
    ) {
        if (canRefresh) {
            PlaylistActionChipButton(
                iconRes = R.drawable.ic_ui_refresh,
                label = stringResource(R.string.media_playlist_action_refresh),
                enabled = !playlist.isRefreshing,
                onClick = { callbacks.onRefresh(playlist.id) }
            )
        }
        PlaylistActionChipButton(
            iconRes = R.drawable.ic_ui_tune,
            label = stringResource(R.string.media_playlist_action_groups),
            enabled = playlist.itemCount > 0,
            onClick = { callbacks.onManageGroups(playlist) }
        )
        PlaylistActionChipButton(
            iconRes = R.drawable.ic_ui_edit,
            label = stringResource(R.string.media_playlist_action_edit),
            enabled = true,
            onClick = { callbacks.onEdit(playlist) }
        )
        PlaylistActionChipButton(
            iconRes = R.drawable.ic_ui_delete,
            label = stringResource(R.string.media_playlist_action_delete),
            enabled = true,
            onClick = { callbacks.onRequestDelete(playlist) }
        )
    }
}

@Composable
private fun PlaylistActionChipButton(iconRes: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
    ) {
        // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp OutlinedButton
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = label, maxLines = 1)
    }
}

@Composable
internal fun DeletePlaylistConfirmDialog(playlist: IptvPlaylist, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.media_playlist_delete_title)) },
        text = {
            Text(
                text = stringResource(R.string.media_playlist_delete_message, playlist.name, playlist.itemCount)
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.media_playlist_delete_confirm),
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(R.string.media_playlist_delete_cancel))
            }
        }
    )
}

@Composable
private fun playlistSubtitleText(playlist: IptvPlaylist): String {
    val updatedLabel =
        if (playlist.lastUpdatedMs > 0L) {
            stringResource(R.string.media_playlist_updated_at, formatShortDateTime(playlist.lastUpdatedMs))
        } else {
            stringResource(R.string.media_playlist_never_updated)
        }
    val origin =
        when (playlist.sourceType) {
            PlaylistSourceType.XTREAM_CODES -> playlist.xtreamUsername.ifBlank { playlist.sourceUrl }
            PlaylistSourceType.M3U_URL -> playlist.sourceUrl
            else -> ""
        }
    return if (origin.isNotBlank()) "$origin · $updatedLabel" else updatedLabel
}

@Composable
internal fun sourceTypeLabel(type: PlaylistSourceType): String = when (type) {
    PlaylistSourceType.M3U_URL -> stringResource(R.string.media_playlist_type_m3u_url)
    PlaylistSourceType.XTREAM_CODES -> stringResource(R.string.media_playlist_type_xtream)
    PlaylistSourceType.LOCAL_FILE -> stringResource(R.string.media_playlist_type_local)
    PlaylistSourceType.RAW_TEXT -> stringResource(R.string.media_playlist_type_raw)
}

private fun formatShortDate(epochMs: Long): String =
    DateFormat.getDateInstance(DateFormat.SHORT, Locale.getDefault()).format(Date(epochMs))

private fun formatShortDateTime(epochMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Locale.getDefault()).format(Date(epochMs))
