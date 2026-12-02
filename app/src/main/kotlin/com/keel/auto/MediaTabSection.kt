package com.keel.auto

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.feature.mediaplayer.CatalogQueryFilter
import com.keel.auto.feature.mediaplayer.IptvPlaylist
import com.keel.auto.feature.mediaplayer.MediaCategory
import com.keel.auto.feature.mediaplayer.MediaPlayerStatus
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import com.keel.auto.feature.mediaplayer.MediaSourceItem
import com.keel.auto.feature.mediaplayer.PlaylistCreateRequest
import com.keel.auto.feature.mediaplayer.PlaylistGroupCount
import com.keel.auto.feature.mediaplayer.PlaylistOperationResult
import com.keel.auto.feature.mediaplayer.PlaylistUpdateRequest
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private const val SPEED_EPSILON = 0.01f
private const val SEEK_STEP_MS = 10_000L
private const val MS_PER_SECOND = 1000L
private const val SECONDS_PER_MINUTE = 60L
private const val MINUTES_PER_HOUR = 60L
private const val SEGMENT_CHANNELS = 0
private const val PAGE_STEP = 200
private val PLAY_BUTTON_SIZE = 56.dp
private val PLAY_CORNER_PLAYING = 18.dp
private val PLAY_CORNER_PAUSED = 28.dp
private val ARTWORK_BADGE_SIZE = 48.dp
private val PROGRESS_HEIGHT = 6.dp

@Suppress("LongParameterList")
internal data class MediaTabActions(
    val onPlayMediaUri: (String) -> Unit,
    val onImportM3uUrl: (String, (Int, String?) -> Unit) -> Unit,
    val onImportM3uContentUri: (Uri, (Int) -> Unit) -> Unit,
    val onAddLocalMediaUri: (Uri) -> Unit,
    val onSelectCatalogItem: (String) -> Unit,
    val onToggleFavorite: (String) -> Unit,
    val onRemoveCatalogItem: (String) -> Unit,
    val onCyclePlaybackSpeed: () -> Unit = {},
    val onSelectAudioTrack: (String) -> Unit = {},
    val onSelectSubtitleTrack: (String?) -> Unit = {},
    val onRefreshM3uSubscriptions: ((Int, String?) -> Unit) -> Unit = {},
    val onTogglePlayPause: () -> Unit = {},
    val onPreviousTrack: () -> Unit = {},
    val onNextTrack: () -> Unit = {},
    val onSeekBy: (Long) -> Unit = {},
    val onCreatePlaylist: (PlaylistCreateRequest, (PlaylistOperationResult) -> Unit) -> Unit = { _, cb ->
        cb(PlaylistOperationResult())
    },
    val onImportLocalPlaylist: (String, Uri, String, String, (PlaylistOperationResult) -> Unit) -> Unit =
        { _, _, _, _, cb -> cb(PlaylistOperationResult()) },
    val onUpdatePlaylist: (PlaylistUpdateRequest, (PlaylistOperationResult) -> Unit) -> Unit = { _, cb ->
        cb(PlaylistOperationResult())
    },
    val onSetPlaylistEnabled: (String, Boolean) -> Unit = { _, _ -> },
    val onSetPlaylistHiddenGroups: (String, Set<String>) -> Unit = { _, _ -> },
    val onLoadPlaylistGroups: (String, (List<PlaylistGroupCount>) -> Unit) -> Unit = { _, cb -> cb(emptyList()) },
    val onRefreshPlaylist: (String) -> Unit = {},
    val onRefreshAllPlaylists: () -> Unit = {},
    val onDeletePlaylist: (String) -> Unit = {},
    val onQueryCatalog: (CatalogQueryFilter, (List<MediaSourceItem>) -> Unit) -> Unit = { _, cb -> cb(emptyList()) },
    val onSetPreferSoftwareVideoDecoder: (Boolean) -> Unit = {}
)

@Composable
internal fun MediaTabSection(
    mediaStateProvider: () -> StateFlow<MediaPlayerUiState>,
    actions: MediaTabActions,
    activeSourceMode: StateFlow<CarVideoSourceMode>? = null,
    onActivateMediaMode: () -> Unit = {}
) {
    val mediaStateFlow = remember(mediaStateProvider) { mediaStateProvider() }
    val mediaState by remember(mediaStateFlow) {
        mediaStateFlow.map { it.copy(positionMs = 0L, durationMs = 0L) }.distinctUntilChanged()
    }.collectAsState(initial = mediaStateFlow.value.copy(positionMs = 0L, durationMs = 0L))
    val currentActiveMode = activeSourceMode?.collectAsState()?.value

    var activeSegment by rememberSaveable { mutableIntStateOf(SEGMENT_CHANNELS) }
    val modals = remember { MediaModalsState() }

    val catalogBinding = rememberCatalogQueryBinding(mediaState, actions)
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) actions.onAddLocalMediaUri(uri)
    }

    MediaTabContentList(
        mediaState = mediaState,
        mediaStateFlow = mediaStateFlow,
        currentActiveMode = currentActiveMode,
        onActivateMediaMode = onActivateMediaMode,
        activeSegment = activeSegment,
        onSelectSegment = { activeSegment = it },
        catalogBinding = catalogBinding,
        actions = actions,
        onOpenSources = { modals.showSourcesSheet = true },
        onPickLocalVideo = { videoPicker.launch(arrayOf("video/*")) },
        onOpenPlaybackOptions = { modals.showPlaybackSheet = true },
        onAddPlaylist = { modals.openEditor(null) },
        onEditPlaylist = { modals.openEditor(it.id) },
        onManageGroups = { modals.managingGroupsPlaylistId = it.id },
        onDeletePlaylist = { modals.deletingPlaylistId = it.id }
    )

    MediaTabSheetsHost(
        mediaState = mediaState,
        actions = actions,
        showSourcesSheet = modals.showSourcesSheet,
        onDismissSources = { modals.showSourcesSheet = false },
        showPlaybackSheet = modals.showPlaybackSheet,
        onDismissPlayback = { modals.showPlaybackSheet = false },
        showPlaylistEditor = modals.showPlaylistEditor,
        editingPlaylist = mediaState.playlists.firstOrNull { it.id == modals.editingPlaylistId },
        onDismissEditor = { modals.closeEditor() },
        managingGroupsPlaylist = mediaState.playlists.firstOrNull { it.id == modals.managingGroupsPlaylistId },
        onDismissGroups = { modals.managingGroupsPlaylistId = null },
        deletingPlaylist = mediaState.playlists.firstOrNull { it.id == modals.deletingPlaylistId },
        onDismissDelete = { modals.deletingPlaylistId = null },
        onPickLocalVideo = { videoPicker.launch(arrayOf("video/*")) }
    )
}

private class MediaModalsState {
    var showSourcesSheet by mutableStateOf(false)
    var showPlaybackSheet by mutableStateOf(false)
    var showPlaylistEditor by mutableStateOf(false)
    var editingPlaylistId by mutableStateOf<String?>(null)
    var managingGroupsPlaylistId by mutableStateOf<String?>(null)
    var deletingPlaylistId by mutableStateOf<String?>(null)

    fun openEditor(playlistId: String?) {
        editingPlaylistId = playlistId
        showPlaylistEditor = true
    }

    fun closeEditor() {
        showPlaylistEditor = false
        editingPlaylistId = null
    }
}

private data class CatalogQueryBinding(
    val displayedItems: List<MediaSourceItem>,
    val filterState: CatalogFilterState,
    val callbacks: CatalogFilterCallbacks
)

@Composable
private fun rememberCatalogQueryBinding(mediaState: MediaPlayerUiState, actions: MediaTabActions): CatalogQueryBinding {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var pageLimit by rememberSaveable { mutableIntStateOf(PAGE_STEP) }
    var queriedItems by remember { mutableStateOf<List<MediaSourceItem>?>(null) }
    val selectedCategory = MediaCategory.entries.firstOrNull { it.name == selectedCategoryName }
    val filterState = CatalogFilterState(searchQuery, selectedCategory, selectedPlaylistId, selectedGroup, pageLimit)

    LaunchedEffect(
        searchQuery,
        selectedCategoryName,
        selectedPlaylistId,
        selectedGroup,
        pageLimit,
        mediaState.totalCatalogCount,
        mediaState.catalog
    ) {
        if (filterState.hasActiveFilters() || pageLimit > PAGE_STEP) {
            actions.onQueryCatalog(
                CatalogQueryFilter(searchQuery, selectedCategory, selectedPlaylistId, selectedGroup, pageLimit, 0)
            ) { queriedItems = it }
        } else {
            queriedItems = null
        }
    }
    val callbacks =
        CatalogFilterCallbacks(
            onSearchChange = {
                searchQuery = it
                pageLimit = PAGE_STEP
            },
            onSelectCategory = {
                selectedCategoryName = it?.name
                pageLimit = PAGE_STEP
            },
            onSelectPlaylist = {
                selectedPlaylistId = it
                pageLimit = PAGE_STEP
            },
            onSelectGroup = {
                selectedGroup = it
                pageLimit = PAGE_STEP
            },
            onResetFilters = {
                searchQuery = ""
                selectedCategoryName = null
                selectedPlaylistId = null
                selectedGroup = null
                pageLimit = PAGE_STEP
            },
            onLoadMore = { pageLimit += PAGE_STEP }
        )
    return CatalogQueryBinding(queriedItems ?: mediaState.catalog.take(pageLimit), filterState, callbacks)
}

@Suppress("LongParameterList")
@Composable
private fun MediaTabContentList(
    mediaState: MediaPlayerUiState,
    mediaStateFlow: StateFlow<MediaPlayerUiState>,
    currentActiveMode: CarVideoSourceMode?,
    onActivateMediaMode: () -> Unit,
    activeSegment: Int,
    onSelectSegment: (Int) -> Unit,
    catalogBinding: CatalogQueryBinding,
    actions: MediaTabActions,
    onOpenSources: () -> Unit,
    onPickLocalVideo: () -> Unit,
    onOpenPlaybackOptions: () -> Unit,
    onAddPlaylist: () -> Unit,
    onEditPlaylist: (IptvPlaylist) -> Unit,
    onManageGroups: (IptvPlaylist) -> Unit,
    onDeletePlaylist: (IptvPlaylist) -> Unit
) {
    val playlistCallbacks =
        PlaylistCardCallbacks(
            onToggleEnabled = actions.onSetPlaylistEnabled,
            onRefresh = actions.onRefreshPlaylist,
            onManageGroups = onManageGroups,
            onEdit = onEditPlaylist,
            onRequestDelete = onDeletePlaylist
        )
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(KeelSpacing.lg, KeelSpacing.sm, KeelSpacing.lg, KeelSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.lg)
    ) {
        if (currentActiveMode != null && currentActiveMode != CarVideoSourceMode.MEDIA_PLAYER) {
            item(key = "media_mode_banner", contentType = "banner") {
                ActiveModeBanner(
                    activeMode = currentActiveMode,
                    targetMode = CarVideoSourceMode.MEDIA_PLAYER,
                    onActivateMode = onActivateMediaMode
                )
            }
        }
        item(key = "media_hero", contentType = "hero") {
            MediaNowPlayingHeroCard(mediaState = mediaState, mediaStateFlow = mediaStateFlow, actions = actions)
        }
        item(key = "media_segment_switch", contentType = "segment") {
            MediaSubViewSelector(activeSegment, mediaState.playlists.size, onSelectSegment)
        }
        if (activeSegment == SEGMENT_CHANNELS) {
            item(key = "media_quick_actions", contentType = "actions") {
                MediaQuickActionStrip(
                    speedLabel = formatSpeedLabel(mediaState.playbackSpeed),
                    onOpenSources = onOpenSources,
                    onPickLocalVideo = onPickLocalVideo,
                    onOpenPlaybackOptions = onOpenPlaybackOptions
                )
            }
            mediaCatalogItems(
                mediaState = mediaState,
                displayedItems = catalogBinding.displayedItems,
                filterState = catalogBinding.filterState,
                filterCallbacks = catalogBinding.callbacks,
                actions = actions,
                onEmptyCta = onAddPlaylist
            )
        } else {
            mediaPlaylistsItems(mediaState, onAddPlaylist, actions.onRefreshAllPlaylists, playlistCallbacks)
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun MediaTabSheetsHost(
    mediaState: MediaPlayerUiState,
    actions: MediaTabActions,
    showSourcesSheet: Boolean,
    onDismissSources: () -> Unit,
    showPlaybackSheet: Boolean,
    onDismissPlayback: () -> Unit,
    showPlaylistEditor: Boolean,
    editingPlaylist: IptvPlaylist?,
    onDismissEditor: () -> Unit,
    managingGroupsPlaylist: IptvPlaylist?,
    onDismissGroups: () -> Unit,
    deletingPlaylist: IptvPlaylist?,
    onDismissDelete: () -> Unit,
    onPickLocalVideo: () -> Unit
) {
    if (showSourcesSheet) {
        MediaSourcesBottomSheet(
            hasSubscriptions = mediaState.m3uSubscriptions.isNotEmpty() || mediaState.playlists.isNotEmpty(),
            onPickLocalVideo = onPickLocalVideo,
            actions = actions,
            onDismiss = onDismissSources
        )
    }
    if (showPlaybackSheet) {
        MediaPlaybackOptionsSheet(
            mediaState = mediaState,
            actions = actions,
            onDismiss = onDismissPlayback
        )
    }
    if (showPlaylistEditor) {
        MediaPlaylistEditorSheet(
            editingPlaylist = editingPlaylist,
            actions = actions,
            onDismiss = onDismissEditor
        )
    }
    if (managingGroupsPlaylist != null) {
        MediaPlaylistGroupsSheet(
            playlist = managingGroupsPlaylist,
            actions = actions,
            onDismiss = onDismissGroups
        )
    }
    if (deletingPlaylist != null) {
        DeletePlaylistConfirmDialog(
            playlist = deletingPlaylist,
            onConfirm = {
                actions.onDeletePlaylist(deletingPlaylist.id)
                onDismissDelete()
            },
            onDismiss = onDismissDelete
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaSubViewSelector(activeSegment: Int, playlistCount: Int, onSelectSegment: (Int) -> Unit) {
    val labels =
        listOf(
            stringResource(R.string.media_segment_channels),
            stringResource(R.string.media_segment_playlists, playlistCount)
        )
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(
                selected = activeSegment == index,
                onClick = { onSelectSegment(index) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = labels.size),
                label = {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.tabularNums(),
                        maxLines = 1
                    )
                }
            )
        }
    }
}

@Composable
private fun MediaNowPlayingHeroCard(
    mediaState: MediaPlayerUiState,
    mediaStateFlow: StateFlow<MediaPlayerUiState>,
    actions: MediaTabActions
) {
    val containerColor = if (mediaState.currentItem != null) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = containerColor
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(KeelSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            NowPlayingHeader(mediaState = mediaState)
            if (!mediaState.errorMessage.isNullOrBlank()) {
                KeelAlertBanner(
                    tone = KeelTone.Danger,
                    title = stringResource(R.string.mirror_status_error),
                    message = mediaState.errorMessage.orEmpty(),
                    embedded = true
                )
            }
            NowPlayingProgressRow(
                mediaStateFlow = mediaStateFlow,
                isBuffering = mediaState.status == MediaPlayerStatus.BUFFERING
            )
            TransportControlsRow(mediaState = mediaState, actions = actions)
        }
    }
}

@Composable
private fun NowPlayingHeader(mediaState: MediaPlayerUiState) {
    val current = mediaState.currentItem
    val (pillLabelRes, pillTone) = when (mediaState.status) {
        MediaPlayerStatus.PLAYING -> R.string.source_media_now_playing to KeelTone.Success
        MediaPlayerStatus.BUFFERING -> R.string.mirror_status_loading to KeelTone.Accent
        MediaPlayerStatus.PAUSED -> R.string.media_action_pause to KeelTone.Neutral
        MediaPlayerStatus.ERROR -> R.string.mirror_status_error to KeelTone.Danger
        MediaPlayerStatus.IDLE -> R.string.source_mode_media to KeelTone.Neutral
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(ARTWORK_BADGE_SIZE)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_ui_media),
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = current?.title ?: stringResource(R.string.media_now_playing_idle),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (current != null && current.groupTitle.isNotBlank()) {
                Text(
                    text = current.groupTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        KeelStatusPill(label = stringResource(pillLabelRes), tone = pillTone)
    }
}

@Composable
private fun NowPlayingProgressRow(mediaStateFlow: StateFlow<MediaPlayerUiState>, isBuffering: Boolean) {
    val progressSeconds by remember(mediaStateFlow) {
        mediaStateFlow
            .map { (it.positionMs / MS_PER_SECOND) to (it.durationMs / MS_PER_SECOND) }
            .distinctUntilChanged()
    }.collectAsState(
        initial = (mediaStateFlow.value.positionMs / MS_PER_SECOND) to
            (mediaStateFlow.value.durationMs / MS_PER_SECOND)
    )
    val (positionSec, durationSec) = progressSeconds
    if (durationSec > 0L) {
        val fraction = (positionSec.toFloat() / durationSec.toFloat()).coerceIn(0f, 1f)
        Column(verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)) {
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(PROGRESS_HEIGHT).clip(CircleShape)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = formatDuration(positionSec),
                    style = MaterialTheme.typography.labelMedium.tabularNums(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formatDuration(durationSec),
                    style = MaterialTheme.typography.labelMedium.tabularNums(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    } else if (isBuffering) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(PROGRESS_HEIGHT).clip(CircleShape))
    }
}

@Composable
private fun TransportControlsRow(mediaState: MediaPlayerUiState, actions: MediaTabActions) {
    val haptic = LocalHapticFeedback.current
    val hasItem = mediaState.currentItem != null
    val hasQueueNeighbors = mediaState.queue.size > 1
    val isPlaying = mediaState.status == MediaPlayerStatus.PLAYING
    val playCorner by animateDpAsState(
        targetValue = if (isPlaying) PLAY_CORNER_PLAYING else PLAY_CORNER_PAUSED,
        animationSpec = KeelMotionSpecs.spatialFast(),
        label = "media_play_shape_morph"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        TransportIconButton(
            iconRes = R.drawable.ic_ui_skip_previous,
            description = stringResource(R.string.media_action_previous),
            enabled = hasQueueNeighbors,
            onClick = actions.onPreviousTrack
        )
        SeekStepButton(
            label = "-10s",
            description = stringResource(R.string.media_action_seek_back),
            enabled = hasItem,
            onClick = { actions.onSeekBy(-SEEK_STEP_MS) }
        )
        FilledIconButton(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                actions.onTogglePlayPause()
            },
            enabled = hasItem,
            shape = RoundedCornerShape(playCorner),
            modifier = Modifier.size(PLAY_BUTTON_SIZE)
        ) {
            Icon(
                painter = painterResource(if (isPlaying) R.drawable.ic_ui_pause else R.drawable.ic_ui_play),
                contentDescription = stringResource(
                    if (isPlaying) R.string.media_action_pause else R.string.media_action_play
                ),
                // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 56.dp FilledIconButton
                modifier = Modifier.size(26.dp)
            )
        }
        SeekStepButton(
            label = "+10s",
            description = stringResource(R.string.media_action_seek_forward),
            enabled = hasItem,
            onClick = { actions.onSeekBy(SEEK_STEP_MS) }
        )
        TransportIconButton(
            iconRes = R.drawable.ic_ui_skip_next,
            description = stringResource(R.string.media_action_next),
            enabled = hasQueueNeighbors,
            onClick = actions.onNextTrack
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaQuickActionStrip(
    speedLabel: String,
    onOpenSources: () -> Unit,
    onPickLocalVideo: () -> Unit,
    onOpenPlaybackOptions: () -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        FilledTonalButton(
            onClick = onOpenSources,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp FilledTonalButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_add),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.media_quick_add_url), maxLines = 1)
        }
        FilledTonalButton(
            onClick = onPickLocalVideo,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp FilledTonalButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_folder_open),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.media_quick_local_video), maxLines = 1)
        }
        OutlinedButton(
            onClick = onOpenPlaybackOptions,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp OutlinedButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_speed),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "${stringResource(R.string.media_playback_action_short)} · $speedLabel",
                style = MaterialTheme.typography.labelLarge.tabularNums(),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TransportIconButton(iconRes: Int, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(KeelSpacing.minTouch)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = description,
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun SeekStepButton(label: String, description: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(KeelSpacing.minTouch).semantics { contentDescription = description }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.tabularNums(),
            maxLines = 1
        )
    }
}

internal fun formatSpeedLabel(speed: Float): String = when {
    abs(speed - 1.0f) < SPEED_EPSILON -> "1.0x"
    abs(speed - 1.25f) < SPEED_EPSILON -> "1.25x"
    abs(speed - 1.5f) < SPEED_EPSILON -> "1.5x"
    abs(speed - 2.0f) < SPEED_EPSILON -> "2.0x"
    else -> "${speed}x"
}

private fun formatDuration(totalSeconds: Long): String {
    val safeSeconds = totalSeconds.coerceAtLeast(0L)
    val hours = safeSeconds / (SECONDS_PER_MINUTE * MINUTES_PER_HOUR)
    val minutes = (safeSeconds / SECONDS_PER_MINUTE) % MINUTES_PER_HOUR
    val seconds = safeSeconds % SECONDS_PER_MINUTE
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}
