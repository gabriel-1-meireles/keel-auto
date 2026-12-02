package com.keel.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.keel.auto.core.mirroring.MirrorBrightnessBoost
import com.keel.auto.core.mirroring.MirrorCaptureMode
import com.keel.auto.core.mirroring.MirrorFpsCap
import com.keel.auto.core.mirroring.MirrorRotation
import com.keel.auto.core.mirroring.MirrorViewportMode
import com.keel.auto.core.mirroring.MirrorVisualConfig
import kotlinx.coroutines.flow.StateFlow

/** Live state flows powering Mirroring Pro controls and global display settings. */
internal data class MirrorProFlows(
    val visualConfig: StateFlow<MirrorVisualConfig>,
    val nextTapLongPressArmed: StateFlow<Boolean>,
    val globalDimmerActive: StateFlow<Boolean>,
    val autoDndEnabled: StateFlow<Boolean>,
    val captureMode: StateFlow<MirrorCaptureMode>,
    val dndPolicyGranted: StateFlow<Boolean>
)

/** Callbacks for Mirroring Pro controls and global car display/system settings. */
@Suppress("LongParameterList")
internal data class MirrorProActions(
    val onTogglePrivacyCurtain: () -> Unit,
    val onArmNextTapLongPress: () -> Unit,
    val onSelectCaptureMode: (MirrorCaptureMode) -> Unit,
    val onSetGlobalDimmer: (Boolean) -> Unit,
    val onSetAutoDnd: (Boolean) -> Unit,
    val onOpenDndSettings: () -> Unit,
    val onSetCropSystemBars: (Boolean) -> Unit,
    val onSetNightFilter: (Boolean) -> Unit,
    val onSetAmbientPillarbox: (Boolean) -> Unit,
    val onSetThermalEco: (Boolean) -> Unit,
    val onSelectFpsCap: (MirrorFpsCap) -> Unit,
    val onSelectRotation: (MirrorRotation) -> Unit,
    val onSelectOverscanPercent: (Int) -> Unit,
    val onSelectViewportMode: (MirrorViewportMode) -> Unit = {},
    val onSelectBrightnessBoost: (MirrorBrightnessBoost) -> Unit = {}
)

@Composable
internal fun MirrorProSettingsCard(flows: MirrorProFlows, actions: MirrorProActions) {
    val visual by flows.visualConfig.collectAsState()
    val longPressArmed by flows.nextTapLongPressArmed.collectAsState()
    val dimmerActive by flows.globalDimmerActive.collectAsState()
    val captureMode by flows.captureMode.collectAsState()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.lg)
    ) {
        MirrorQuickTilesGrid(
            privacyActive = visual.privacyCurtainActive,
            longPressArmed = longPressArmed,
            dimmerActive = dimmerActive,
            actions = actions
        )
        MirrorSpecificSettingsCard(
            visual = visual,
            captureMode = captureMode,
            actions = actions
        )
    }
}

@Composable
private fun MirrorQuickTilesGrid(
    privacyActive: Boolean,
    longPressArmed: Boolean,
    dimmerActive: Boolean,
    actions: MirrorProActions
) {
    val onLabel = stringResource(R.string.mirror_quick_tile_on)
    val offLabel = stringResource(R.string.mirror_quick_tile_off)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelSectionHeader(title = stringResource(R.string.mirror_quick_controls_title))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
        ) {
            KeelQuickTile(
                title = stringResource(R.string.mirror_quick_privacy_title),
                subtitle = if (privacyActive) onLabel else offLabel,
                iconRes = R.drawable.ic_ui_eye_off,
                active = privacyActive,
                onClick = actions.onTogglePrivacyCurtain,
                modifier = Modifier.weight(1f)
            )
            KeelQuickTile(
                title = stringResource(R.string.mirror_quick_dimmer_title),
                subtitle = if (dimmerActive) onLabel else offLabel,
                iconRes = R.drawable.ic_ui_brightness,
                active = dimmerActive,
                onClick = { actions.onSetGlobalDimmer(!dimmerActive) },
                modifier = Modifier.weight(1f)
            )
        }
        KeelQuickTile(
            title = stringResource(R.string.mirror_quick_long_press_title),
            subtitle = stringResource(
                if (longPressArmed) R.string.mirror_pro_long_press_armed else R.string.mirror_pro_long_press_arm
            ),
            iconRes = R.drawable.ic_ui_cursor,
            active = longPressArmed,
            onClick = actions.onArmNextTapLongPress,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun MirrorSpecificSettingsCard(
    visual: MirrorVisualConfig,
    captureMode: MirrorCaptureMode,
    actions: MirrorProActions
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelSectionHeader(title = stringResource(R.string.mirror_specific_settings_title))
        KeelSectionCard {
            SegmentedOptionSelector(
                title = stringResource(R.string.mirror_pro_capture_mode_label),
                options = MirrorCaptureMode.entries,
                selected = captureMode,
                labelFor = { mode ->
                    stringResource(
                        if (mode == MirrorCaptureMode.FULL_SCREEN) {
                            R.string.mirror_pro_capture_full
                        } else {
                            R.string.mirror_pro_capture_single_app
                        }
                    )
                },
                onSelect = actions.onSelectCaptureMode
            )
            SegmentedOptionSelector(
                title = stringResource(R.string.mirror_pro_rotation_label),
                options = MirrorRotation.entries,
                selected = visual.rotation,
                labelFor = { stringResource(R.string.mirror_pro_rotation_value, it.degrees) },
                onSelect = actions.onSelectRotation
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            KeelToggleRow(
                title = stringResource(R.string.mirror_pro_crop_bars_label),
                hint = stringResource(R.string.mirror_pro_crop_bars_hint),
                checked = visual.cropSystemBars,
                onCheckedChange = actions.onSetCropSystemBars
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            KeelToggleRow(
                title = stringResource(R.string.mirror_pro_ambient_fit_label),
                hint = stringResource(R.string.mirror_pro_ambient_fit_hint),
                checked = visual.ambientPillarboxEnabled,
                onCheckedChange = actions.onSetAmbientPillarbox
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SegmentedOptionSelector(
    title: String,
    options: List<T>,
    selected: T,
    labelFor: @Composable (T) -> String,
    onSelect: (T) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = selected == option,
                    onClick = {
                        if (selected != option) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        onSelect(option)
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = options.size),
                    modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
                    label = {
                        Text(
                            text = labelFor(option),
                            style = MaterialTheme.typography.labelLarge.tabularNums(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
    }
}
