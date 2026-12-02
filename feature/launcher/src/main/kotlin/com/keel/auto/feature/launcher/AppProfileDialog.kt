package com.keel.auto.feature.launcher

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private val DIALOG_TOUCH_TARGET_MIN = 48.dp

/**
 * Material 3 dialog editing per-app [AppDisplayProfile] settings (orientation, system-bar crop,
 * global dimmer, night filter, scale mode, FPS cap, and rotation) using [LauncherTheme] OKLCH
 * surface tokens and >= 48dp touch targets.
 */
@Composable
fun AppProfileDialog(
    app: LaunchableApp,
    initialProfile: AppDisplayProfile,
    onSave: (AppDisplayProfile) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember(app.packageName, initialProfile) {
        mutableStateOf(initialProfile.copy(packageName = app.packageName))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = { AppProfileDialogTitle(appLabel = app.label) },
        text = {
            AppProfileDialogBody(
                draft = draft,
                onDraftChange = { draft = it }
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        draft.copy(
                            packageName = app.packageName,
                            updatedAtMs = System.currentTimeMillis()
                        )
                    )
                },
                modifier = Modifier.heightIn(min = DIALOG_TOUCH_TARGET_MIN)
            ) {
                Text(text = stringResource(R.string.launcher_profile_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = DIALOG_TOUCH_TARGET_MIN)
            ) {
                Text(text = stringResource(R.string.launcher_profile_cancel))
            }
        }
    )
}

@Composable
private fun AppProfileDialogTitle(appLabel: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.launcher_profile_title),
            style = MaterialTheme.typography.titleLarge
        )
        Text(
            text = appLabel,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AppProfileDialogBody(draft: AppDisplayProfile, onDraftChange: (AppDisplayProfile) -> Unit) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = draft.packageName,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        ProfileSwitchRow(
            label = stringResource(R.string.launcher_profile_force_landscape),
            checked = draft.forceLandscape,
            onCheckedChange = { onDraftChange(draft.copy(forceLandscape = it)) }
        )
        ProfileSwitchRow(
            label = stringResource(R.string.launcher_profile_crop_system_bars),
            checked = draft.cropSystemBars,
            onCheckedChange = { onDraftChange(draft.copy(cropSystemBars = it)) }
        )
        ProfileSwitchRow(
            label = stringResource(R.string.launcher_profile_dim_phone_screen),
            checked = draft.dimPhoneScreen,
            onCheckedChange = { onDraftChange(draft.copy(dimPhoneScreen = it)) }
        )
        ProfileSwitchRow(
            label = stringResource(R.string.launcher_profile_night_filter),
            checked = draft.nightFilter,
            onCheckedChange = { onDraftChange(draft.copy(nightFilter = it)) }
        )
        ProfileChipSection(
            title = stringResource(R.string.launcher_profile_scale_mode),
            options = ProfileScaleMode.entries,
            selected = draft.scaleMode,
            labelFor = { mode -> stringResource(scaleModeLabelRes(mode)) },
            onSelect = { onDraftChange(draft.copy(scaleMode = it)) }
        )
        ProfileChipSection(
            title = stringResource(R.string.launcher_profile_fps_cap),
            options = AppDisplayProfile.SUPPORTED_FPS_CAPS,
            selected = draft.fpsCap,
            labelFor = { fps -> stringResource(R.string.launcher_profile_fps_value, fps) },
            onSelect = { onDraftChange(draft.copy(fpsCap = it)) },
            tabularNums = true
        )
        ProfileChipSection(
            title = stringResource(R.string.launcher_profile_rotation),
            options = AppDisplayProfile.SUPPORTED_ROTATIONS,
            selected = draft.rotationDegrees,
            labelFor = { degrees -> stringResource(R.string.launcher_profile_rotation_value, degrees) },
            onSelect = { onDraftChange(draft.copy(rotationDegrees = it)) },
            tabularNums = true
        )
    }
}

@Composable
private fun ProfileSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DIALOG_TOUCH_TARGET_MIN)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = null
        )
    }
}

@Composable
@Suppress("LongParameterList")
private fun <T> ProfileChipSection(
    title: String,
    options: List<T>,
    selected: T,
    labelFor: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    tabularNums: Boolean = false
) {
    val labelStyle =
        if (tabularNums) {
            MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
        } else {
            MaterialTheme.typography.labelLarge
        }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { option ->
                FilterChip(
                    selected = selected == option,
                    onClick = { onSelect(option) },
                    modifier = Modifier.heightIn(min = DIALOG_TOUCH_TARGET_MIN),
                    label = { Text(text = labelFor(option), style = labelStyle, maxLines = 1) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                )
            }
        }
    }
}

private fun scaleModeLabelRes(mode: ProfileScaleMode): Int = when (mode) {
    ProfileScaleMode.FIT -> R.string.launcher_profile_scale_fit
    ProfileScaleMode.FILL -> R.string.launcher_profile_scale_fill
    ProfileScaleMode.CROP -> R.string.launcher_profile_scale_crop
}
