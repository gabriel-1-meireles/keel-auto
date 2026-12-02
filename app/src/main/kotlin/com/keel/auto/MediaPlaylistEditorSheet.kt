package com.keel.auto

import android.net.Uri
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.keel.auto.feature.mediaplayer.IptvPlaylist
import com.keel.auto.feature.mediaplayer.PlaylistCreateRequest
import com.keel.auto.feature.mediaplayer.PlaylistOperationResult
import com.keel.auto.feature.mediaplayer.PlaylistSourceType
import com.keel.auto.feature.mediaplayer.PlaylistUpdateRequest

private val EDITOR_M3U_MIME_TYPES =
    arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "application/x-mpegurl", "text/plain", "*/*")
private val AUTO_REFRESH_INTERVALS = listOf(0, 12, 24)

@Suppress("LongParameterList")
private data class PlaylistEditorFormState(
    val sourceType: PlaylistSourceType,
    val name: String,
    val sourceUrl: String,
    val xtreamUser: String,
    val xtreamPass: String,
    val rawM3u: String,
    val selectedFileUri: String?,
    val userAgent: String,
    val referer: String,
    val autoRefreshHours: Int,
    val showAdvanced: Boolean,
    val isSaving: Boolean,
    val errorMessage: String?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaPlaylistEditorSheet(editingPlaylist: IptvPlaylist?, actions: MediaTabActions, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var form by remember(editingPlaylist?.id) { mutableStateOf(initialEditorFormState(editingPlaylist)) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) form = form.copy(selectedFileUri = uri.toString())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        PlaylistEditorSheetBody(
            editingPlaylist = editingPlaylist,
            form = form,
            onUpdate = { form = it },
            onPickFile = { filePicker.launch(EDITOR_M3U_MIME_TYPES) },
            onSubmit = {
                form = form.copy(isSaving = true, errorMessage = null)
                submitPlaylistEditor(editingPlaylist, form, actions) { result ->
                    if (result.errorMessage.isNullOrBlank()) {
                        onDismiss()
                    } else {
                        form = form.copy(isSaving = false, errorMessage = result.errorMessage)
                    }
                }
            },
            onDismiss = onDismiss
        )
    }
}

private fun initialEditorFormState(editingPlaylist: IptvPlaylist?): PlaylistEditorFormState = PlaylistEditorFormState(
    sourceType = editingPlaylist?.sourceType ?: PlaylistSourceType.M3U_URL,
    name = editingPlaylist?.name.orEmpty(),
    sourceUrl = editingPlaylist?.sourceUrl.orEmpty(),
    xtreamUser = editingPlaylist?.xtreamUsername.orEmpty(),
    xtreamPass = "",
    rawM3u = "",
    selectedFileUri = null,
    userAgent = editingPlaylist?.userAgent.orEmpty(),
    referer = editingPlaylist?.referer.orEmpty(),
    autoRefreshHours = editingPlaylist?.autoRefreshIntervalHours ?: 0,
    showAdvanced = false,
    isSaving = false,
    errorMessage = null
)

@Suppress("LongParameterList")
@Composable
private fun PlaylistEditorSheetBody(
    editingPlaylist: IptvPlaylist?,
    form: PlaylistEditorFormState,
    onUpdate: (PlaylistEditorFormState) -> Unit,
    onPickFile: () -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit
) {
    val isEditing = editingPlaylist != null
    val headerTitleRes =
        if (isEditing) R.string.media_playlist_editor_edit_title else R.string.media_playlist_editor_add_title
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
            title = stringResource(headerTitleRes),
            subtitle = stringResource(R.string.media_playlist_editor_subtitle),
            onDismiss = onDismiss
        )
        if (!isEditing) {
            PlaylistSourceTypeSelector(form.sourceType) { onUpdate(form.copy(sourceType = it)) }
        }
        KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
            OutlinedTextField(
                value = form.name,
                onValueChange = { onUpdate(form.copy(name = it)) },
                label = { Text(text = stringResource(R.string.media_playlist_name_label)) },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
            PlaylistSourceFields(isEditing, form, onUpdate, onPickFile)
        }
        PlaylistAdvancedOptionsSection(form, onUpdate)
        if (form.isSaving) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (!form.errorMessage.isNullOrBlank()) {
            KeelAlertBanner(
                tone = KeelTone.Danger,
                title = stringResource(R.string.mirror_status_error),
                message = form.errorMessage,
                embedded = true
            )
        }
        Button(
            onClick = onSubmit,
            enabled = !form.isSaving && canSubmitPlaylistForm(isEditing, form),
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(
                text = stringResource(
                    if (form.isSaving) R.string.media_playlist_saving else R.string.media_playlist_save_cta
                )
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistSourceTypeSelector(selected: PlaylistSourceType, onSelect: (PlaylistSourceType) -> Unit) {
    val types = PlaylistSourceType.entries
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        types.forEachIndexed { index, type ->
            SegmentedButton(
                selected = selected == type,
                onClick = { onSelect(type) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = types.size),
                label = { Text(text = sourceTypeLabel(type), maxLines = 1) }
            )
        }
    }
}

@Composable
private fun PlaylistSourceFields(
    isEditing: Boolean,
    form: PlaylistEditorFormState,
    onUpdate: (PlaylistEditorFormState) -> Unit,
    onPickFile: () -> Unit
) {
    when (form.sourceType) {
        PlaylistSourceType.M3U_URL -> {
            OutlinedTextField(
                value = form.sourceUrl,
                onValueChange = { onUpdate(form.copy(sourceUrl = it)) },
                label = { Text(text = stringResource(R.string.media_m3u_url_label)) },
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            )
        }
        PlaylistSourceType.XTREAM_CODES -> XtreamCredentialFields(isEditing, form, onUpdate)
        PlaylistSourceType.LOCAL_FILE -> if (!isEditing) LocalFilePickerFields(form.selectedFileUri, onPickFile)
        PlaylistSourceType.RAW_TEXT -> {
            if (!isEditing) {
                OutlinedTextField(
                    value = form.rawM3u,
                    onValueChange = { onUpdate(form.copy(rawM3u = it)) },
                    label = { Text(text = stringResource(R.string.media_playlist_raw_label)) },
                    minLines = 4,
                    maxLines = 8,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun XtreamCredentialFields(
    isEditing: Boolean,
    form: PlaylistEditorFormState,
    onUpdate: (PlaylistEditorFormState) -> Unit
) {
    OutlinedTextField(
        value = form.sourceUrl,
        onValueChange = { onUpdate(form.copy(sourceUrl = it)) },
        label = { Text(text = stringResource(R.string.media_playlist_xtream_server_label)) },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = form.xtreamUser,
        onValueChange = { onUpdate(form.copy(xtreamUser = it)) },
        label = { Text(text = stringResource(R.string.media_playlist_xtream_user_label)) },
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    )
    OutlinedTextField(
        value = form.xtreamPass,
        onValueChange = { onUpdate(form.copy(xtreamPass = it)) },
        label = { Text(text = stringResource(R.string.media_playlist_xtream_pass_label)) },
        placeholder = if (isEditing) {
            { Text(text = stringResource(R.string.media_playlist_xtream_pass_keep_hint)) }
        } else {
            null
        },
        visualTransformation = PasswordVisualTransformation(),
        singleLine = true,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun LocalFilePickerFields(selectedFileUri: String?, onPickFile: () -> Unit) {
    OutlinedButton(
        onClick = onPickFile,
        modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
    ) { Text(text = stringResource(R.string.media_playlist_pick_file), maxLines = 1) }
    if (!selectedFileUri.isNullOrBlank()) {
        Text(
            text = stringResource(R.string.media_playlist_file_selected, selectedFileUri.substringAfterLast('/')),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaylistAdvancedOptionsSection(form: PlaylistEditorFormState, onUpdate: (PlaylistEditorFormState) -> Unit) {
    KeelExpandableSection(
        title = stringResource(R.string.media_playlist_advanced_title),
        summary = stringResource(R.string.media_playlist_advanced_summary),
        expanded = form.showAdvanced,
        onToggle = { onUpdate(form.copy(showAdvanced = !form.showAdvanced)) },
        iconRes = R.drawable.ic_ui_tune,
        tone = KeelSurfaceTone.Elevated
    ) {
        OutlinedTextField(
            value = form.userAgent,
            onValueChange = { onUpdate(form.copy(userAgent = it)) },
            label = { Text(text = stringResource(R.string.media_playlist_user_agent_label)) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = form.referer,
            onValueChange = { onUpdate(form.copy(referer = it)) },
            label = { Text(text = stringResource(R.string.media_playlist_referer_label)) },
            singleLine = true,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth()
        )
        if (form.sourceType == PlaylistSourceType.M3U_URL || form.sourceType == PlaylistSourceType.XTREAM_CODES) {
            Text(
                text = stringResource(R.string.media_playlist_auto_refresh_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)
            ) {
                AUTO_REFRESH_INTERVALS.forEach { hours ->
                    val labelRes =
                        when (hours) {
                            12 -> R.string.media_playlist_refresh_12h
                            24 -> R.string.media_playlist_refresh_24h
                            else -> R.string.media_playlist_refresh_manual
                        }
                    FilterChip(
                        selected = form.autoRefreshHours == hours,
                        onClick = { onUpdate(form.copy(autoRefreshHours = hours)) },
                        modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
                        label = { Text(text = stringResource(labelRes), maxLines = 1) }
                    )
                }
            }
        }
    }
}

private fun canSubmitPlaylistForm(isEditing: Boolean, form: PlaylistEditorFormState): Boolean = if (isEditing) {
    when (form.sourceType) {
        PlaylistSourceType.M3U_URL -> form.sourceUrl.isNotBlank()
        PlaylistSourceType.XTREAM_CODES -> form.sourceUrl.isNotBlank() && form.xtreamUser.isNotBlank()
        else -> true
    }
} else {
    when (form.sourceType) {
        PlaylistSourceType.M3U_URL -> form.sourceUrl.isNotBlank()
        PlaylistSourceType.XTREAM_CODES ->
            form.sourceUrl.isNotBlank() && form.xtreamUser.isNotBlank() && form.xtreamPass.isNotBlank()
        PlaylistSourceType.LOCAL_FILE -> !form.selectedFileUri.isNullOrBlank()
        PlaylistSourceType.RAW_TEXT -> form.rawM3u.isNotBlank()
    }
}

private fun submitPlaylistEditor(
    editingPlaylist: IptvPlaylist?,
    form: PlaylistEditorFormState,
    actions: MediaTabActions,
    onComplete: (PlaylistOperationResult) -> Unit
) {
    if (editingPlaylist != null) {
        actions.onUpdatePlaylist(
            PlaylistUpdateRequest(
                playlistId = editingPlaylist.id,
                name = form.name,
                sourceUrl = form.sourceUrl,
                xtreamUsername = form.xtreamUser,
                xtreamPassword = form.xtreamPass.takeIf { it.isNotBlank() },
                userAgent = form.userAgent,
                referer = form.referer,
                autoRefreshIntervalHours = form.autoRefreshHours
            ),
            onComplete
        )
    } else if (form.sourceType == PlaylistSourceType.LOCAL_FILE && !form.selectedFileUri.isNullOrBlank()) {
        actions.onImportLocalPlaylist(
            form.name,
            Uri.parse(form.selectedFileUri),
            form.userAgent,
            form.referer,
            onComplete
        )
    } else {
        actions.onCreatePlaylist(
            PlaylistCreateRequest(
                name = form.name,
                sourceType = form.sourceType,
                sourceUrl = form.sourceUrl,
                rawContent = form.rawM3u,
                xtreamUsername = form.xtreamUser,
                xtreamPassword = form.xtreamPass,
                userAgent = form.userAgent,
                referer = form.referer,
                autoRefreshIntervalHours = form.autoRefreshHours
            ),
            onComplete
        )
    }
}
