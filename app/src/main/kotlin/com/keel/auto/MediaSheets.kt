package com.keel.auto

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import com.keel.auto.feature.mediaplayer.MediaTrackOption
import kotlin.math.abs

private const val SPEED_EPSILON = 0.01f
private val M3U_MIME_TYPES =
    arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "application/x-mpegurl", "text/plain", "*/*")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaSourcesBottomSheet(
    hasSubscriptions: Boolean,
    onPickLocalVideo: () -> Unit,
    actions: MediaTabActions,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var mediaUrlInput by rememberSaveable { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = KeelSpacing.lg)
                .padding(bottom = KeelSpacing.xl)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            KeelBottomSheetHeader(
                title = stringResource(R.string.media_sheet_sources_title),
                subtitle = stringResource(R.string.media_import_section_summary),
                onDismiss = onDismiss
            )
            KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
                OutlinedTextField(
                    value = mediaUrlInput,
                    onValueChange = { mediaUrlInput = it },
                    label = { Text(text = stringResource(R.string.source_media_url_label)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        actions.onPlayMediaUri(mediaUrlInput)
                        onDismiss()
                    },
                    enabled = mediaUrlInput.isNotBlank(),
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
                ) { Text(text = stringResource(R.string.source_media_play)) }
            }
            M3uImportSectionCard(
                hasSubscriptions = hasSubscriptions,
                onPickLocalVideo = onPickLocalVideo,
                actions = actions
            )
        }
    }
}

@Composable
private fun M3uImportSectionCard(hasSubscriptions: Boolean, onPickLocalVideo: () -> Unit, actions: MediaTabActions) {
    var m3uUrlInput by rememberSaveable { mutableStateOf("") }
    var importCount by rememberSaveable { mutableStateOf<Int?>(null) }
    var importError by rememberSaveable { mutableStateOf<String?>(null) }
    val m3uPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            actions.onImportM3uContentUri(uri) { count ->
                importCount = count
                importError = null
            }
        }
    }

    KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
        OutlinedTextField(
            value = m3uUrlInput,
            onValueChange = { m3uUrlInput = it },
            label = { Text(text = stringResource(R.string.media_m3u_url_label)) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        )
        FilledTonalButton(
            onClick = {
                actions.onImportM3uUrl(m3uUrlInput) { count, err ->
                    importCount = count
                    importError = err
                }
            },
            enabled = m3uUrlInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.media_m3u_import_url)) }
        if (hasSubscriptions) {
            OutlinedButton(
                onClick = {
                    actions.onRefreshM3uSubscriptions { count, err ->
                        importCount = count
                        importError = err
                    }
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
            ) { Text(text = stringResource(R.string.media_m3u_refresh)) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        MediaLocalImportButtons(
            onPickM3u = { m3uPicker.launch(M3U_MIME_TYPES) },
            onPickLocalVideo = onPickLocalVideo
        )
        ImportStatusText(importCount = importCount, importError = importError)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaLocalImportButtons(onPickM3u: () -> Unit, onPickLocalVideo: () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        OutlinedButton(
            onClick = onPickM3u,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(text = stringResource(R.string.media_m3u_import_local), maxLines = 1)
        }
        OutlinedButton(
            onClick = onPickLocalVideo,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(text = stringResource(R.string.media_open_local_video), maxLines = 1)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaPlaybackOptionsSheet(
    mediaState: MediaPlayerUiState,
    actions: MediaTabActions,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val speedLabel = formatSpeedLabel(mediaState.playbackSpeed)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = KeelSpacing.lg)
                .padding(bottom = KeelSpacing.xl)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            KeelBottomSheetHeader(
                title = stringResource(R.string.media_sheet_playback_title),
                subtitle = stringResource(R.string.media_playback_controls_summary, speedLabel),
                onDismiss = onDismiss
            )
            CurrentTrackOptionsCard(mediaState = mediaState, speedLabel = speedLabel, actions = actions)
            PlayerSettingsOptionsCard(
                preferSoftwareVideoDecoder = mediaState.preferSoftwareVideoDecoder,
                onSetPreferSoftwareVideoDecoder = actions.onSetPreferSoftwareVideoDecoder
            )
        }
    }
}

@Composable
private fun CurrentTrackOptionsCard(mediaState: MediaPlayerUiState, speedLabel: String, actions: MediaTabActions) {
    KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
        Text(
            text = stringResource(R.string.media_sheet_current_track_section),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        FilterChip(
            selected = abs(mediaState.playbackSpeed - 1.0f) > SPEED_EPSILON,
            onClick = actions.onCyclePlaybackSpeed,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
            label = {
                Text(
                    text = "${stringResource(R.string.media_speed_label)}: $speedLabel",
                    style = MaterialTheme.typography.labelLarge.tabularNums(),
                    maxLines = 1
                )
            }
        )
        if (mediaState.audioTracks.isNotEmpty()) {
            TrackSelectorRow(
                title = stringResource(R.string.media_audio_tracks_label),
                tracks = mediaState.audioTracks,
                includeOffOption = false,
                onSelect = { id -> if (id != null) actions.onSelectAudioTrack(id) }
            )
        }
        if (mediaState.subtitleTracks.isNotEmpty()) {
            TrackSelectorRow(
                title = stringResource(R.string.media_subtitle_tracks_label),
                tracks = mediaState.subtitleTracks,
                includeOffOption = true,
                onSelect = actions.onSelectSubtitleTrack
            )
        }
    }
}

@Composable
private fun PlayerSettingsOptionsCard(
    preferSoftwareVideoDecoder: Boolean,
    onSetPreferSoftwareVideoDecoder: (Boolean) -> Unit
) {
    KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
        Text(
            text = stringResource(R.string.media_sheet_player_settings_section),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        KeelToggleRow(
            title = stringResource(R.string.media_decoder_compat_chip),
            hint = stringResource(R.string.media_decoder_compat_hint),
            checked = preferSoftwareVideoDecoder,
            onCheckedChange = onSetPreferSoftwareVideoDecoder
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackSelectorRow(
    title: String,
    tracks: List<MediaTrackOption>,
    includeOffOption: Boolean,
    onSelect: (String?) -> Unit
) {
    Text(text = title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        if (includeOffOption) {
            FilterChip(
                selected = tracks.none { it.selected },
                onClick = { onSelect(null) },
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
                label = { Text(text = stringResource(R.string.media_subtitle_off), maxLines = 1) }
            )
        }
        tracks.forEach { track ->
            FilterChip(
                selected = track.selected,
                onClick = { onSelect(track.id) },
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
                label = { Text(text = track.label.ifBlank { track.language }, maxLines = 1) }
            )
        }
    }
}

@Composable
private fun ImportStatusText(importCount: Int?, importError: String?) {
    if (!importError.isNullOrBlank()) {
        Text(text = importError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    } else if (importCount != null) {
        val msg =
            if (importCount > 0) {
                stringResource(R.string.media_import_success, importCount)
            } else {
                stringResource(R.string.media_import_empty)
            }
        Text(text = msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
