package com.keel.auto

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.keel.auto.core.mirroring.MirrorBrightnessBoost
import com.keel.auto.core.mirroring.MirrorFpsCap
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorViewportMode
import com.keel.auto.core.mirroring.MirrorVisualConfig

private val GLOBAL_OVERSCAN_OPTIONS = listOf(0, 2, 4, 6)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CarDisplaySettingsSheet(
    visual: MirrorVisualConfig,
    renderQuality: MirrorRenderQuality,
    onSelectRenderQuality: (MirrorRenderQuality) -> Unit,
    actions: MirrorProActions,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                title = stringResource(R.string.dashboard_display_settings_title),
                subtitle = stringResource(R.string.dashboard_display_settings_subtitle),
                onDismiss = onDismiss
            )
            KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
                CarDisplaySelectorsContent(
                    visual = visual,
                    renderQuality = renderQuality,
                    onSelectRenderQuality = onSelectRenderQuality,
                    actions = actions
                )
            }
            KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
                KeelToggleRow(
                    title = stringResource(R.string.mirror_pro_night_filter_label),
                    hint = stringResource(R.string.mirror_pro_night_filter_hint),
                    checked = visual.nightFilterEnabled,
                    onCheckedChange = actions.onSetNightFilter
                )
            }
        }
    }
}

@Composable
private fun CarDisplaySelectorsContent(
    visual: MirrorVisualConfig,
    renderQuality: MirrorRenderQuality,
    onSelectRenderQuality: (MirrorRenderQuality) -> Unit,
    actions: MirrorProActions
) {
    ViewportModeSelectorSection(
        viewportMode = visual.viewportMode,
        onSelectViewportMode = actions.onSelectViewportMode
    )
    BrightnessBoostSelectorSection(
        brightnessBoost = visual.brightnessBoost,
        onSelectBrightnessBoost = actions.onSelectBrightnessBoost
    )
    SegmentedOptionSelector(
        title = stringResource(R.string.source_quality_section_title),
        options = MirrorRenderQuality.entries,
        selected = renderQuality,
        labelFor = { renderQualityLabel(it) },
        onSelect = onSelectRenderQuality
    )
    SegmentedOptionSelector(
        title = stringResource(R.string.mirror_pro_fps_cap_label),
        options = MirrorFpsCap.entries,
        selected = visual.fpsCap,
        labelFor = { stringResource(R.string.mirror_pro_fps_value, it.fps) },
        onSelect = actions.onSelectFpsCap
    )
    SegmentedOptionSelector(
        title = stringResource(R.string.mirror_pro_overscan_label),
        options = GLOBAL_OVERSCAN_OPTIONS,
        selected = visual.overscan.percent,
        labelFor = { stringResource(R.string.mirror_pro_overscan_value, it) },
        onSelect = actions.onSelectOverscanPercent
    )
}

@Composable
private fun ViewportModeSelectorSection(
    viewportMode: MirrorViewportMode,
    onSelectViewportMode: (MirrorViewportMode) -> Unit
) {
    SegmentedOptionSelector(
        title = stringResource(R.string.mirror_pro_viewport_mode_label),
        options = MirrorViewportMode.entries,
        selected = viewportMode,
        labelFor = { mode ->
            stringResource(
                if (mode == MirrorViewportMode.FULL_SCREEN) {
                    R.string.mirror_pro_viewport_full_screen
                } else {
                    R.string.mirror_pro_viewport_safe_area
                }
            )
        },
        onSelect = onSelectViewportMode
    )
    Text(
        text = stringResource(
            if (viewportMode == MirrorViewportMode.FULL_SCREEN) {
                R.string.mirror_pro_viewport_full_screen_hint
            } else {
                R.string.mirror_pro_viewport_safe_area_hint
            }
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun BrightnessBoostSelectorSection(
    brightnessBoost: MirrorBrightnessBoost,
    onSelectBrightnessBoost: (MirrorBrightnessBoost) -> Unit
) {
    SegmentedOptionSelector(
        title = stringResource(R.string.mirror_pro_brightness_boost_label),
        options = MirrorBrightnessBoost.entries,
        selected = brightnessBoost,
        labelFor = { boost ->
            if (boost == MirrorBrightnessBoost.NORMAL) {
                stringResource(R.string.mirror_pro_brightness_boost_normal)
            } else {
                stringResource(R.string.mirror_pro_brightness_boost_value, boost.percent)
            }
        },
        onSelect = onSelectBrightnessBoost
    )
    Text(
        text = stringResource(R.string.mirror_pro_brightness_boost_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SystemPrivacySettingsSheet(
    autoDnd: Boolean,
    dndGranted: Boolean,
    thermalEcoEnabled: Boolean,
    autoResumeEnabled: Boolean,
    proActions: MirrorProActions?,
    onSetAutoResumeEnabled: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                title = stringResource(R.string.dashboard_system_settings_title),
                subtitle = stringResource(R.string.dashboard_system_settings_subtitle),
                onDismiss = onDismiss
            )
            KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
                if (proActions != null) {
                    KeelToggleRow(
                        title = stringResource(R.string.mirror_pro_auto_dnd_label),
                        hint = stringResource(R.string.mirror_pro_auto_dnd_hint),
                        checked = autoDnd,
                        onCheckedChange = proActions.onSetAutoDnd
                    )
                    if (autoDnd && !dndGranted) {
                        FilledTonalButton(
                            onClick = proActions.onOpenDndSettings,
                            modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
                        ) { Text(text = stringResource(R.string.mirror_pro_auto_dnd_grant)) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    KeelToggleRow(
                        title = stringResource(R.string.mirror_pro_thermal_eco_label),
                        hint = stringResource(R.string.mirror_pro_thermal_eco_hint),
                        checked = thermalEcoEnabled,
                        onCheckedChange = proActions.onSetThermalEco
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
                KeelToggleRow(
                    title = stringResource(R.string.mirror_auto_resume_label),
                    hint = stringResource(R.string.mirror_auto_resume_hint),
                    checked = autoResumeEnabled,
                    onCheckedChange = onSetAutoResumeEnabled
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppearancePermissionsSheet(
    uiState: MirrorControlUiState,
    dndGranted: Boolean,
    dynamicColorEnabled: Boolean,
    actions: MirrorControlActions,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                title = stringResource(R.string.dashboard_appearance_permissions_title),
                subtitle = stringResource(R.string.dashboard_appearance_permissions_subtitle),
                onDismiss = onDismiss
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
                    KeelToggleRow(
                        title = stringResource(R.string.settings_dynamic_color_label),
                        hint = stringResource(R.string.settings_dynamic_color_hint),
                        checked = dynamicColorEnabled,
                        onCheckedChange = actions.onSetDynamicColorEnabled
                    )
                }
            }
            PermissionsShortcutsCard(uiState = uiState, dndGranted = dndGranted, actions = actions)
        }
    }
}

@Composable
private fun PermissionsShortcutsCard(
    uiState: MirrorControlUiState,
    dndGranted: Boolean,
    actions: MirrorControlActions
) {
    KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
        PermissionShortcutRow(
            titleRes = R.string.mirror_accessibility_label,
            summaryRes = R.string.dashboard_perm_accessibility_hint,
            granted = uiState.accessibilityEnabled,
            grantedRes = R.string.mirror_accessibility_enabled,
            deniedRes = R.string.mirror_accessibility_disabled,
            onClick = actions.onEnableAccessibility
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        PermissionShortcutRow(
            titleRes = R.string.mirror_overlay_label,
            summaryRes = R.string.dashboard_perm_overlay_hint,
            granted = uiState.overlayPermissionGranted,
            grantedRes = R.string.mirror_permission_granted,
            deniedRes = R.string.mirror_permission_required,
            onClick = actions.onRequestOverlay
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        PermissionShortcutRow(
            titleRes = R.string.mirror_notifications_label,
            summaryRes = R.string.dashboard_perm_notifications_hint,
            granted = uiState.notificationPermissionGranted,
            grantedRes = R.string.mirror_notifications_granted,
            deniedRes = R.string.mirror_notifications_required,
            onClick = actions.onRequestNotifications
        )
        actions.mirrorProActions?.let { proActions ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            PermissionShortcutRow(
                titleRes = R.string.mirror_pro_auto_dnd_label,
                summaryRes = R.string.mirror_pro_auto_dnd_hint,
                granted = dndGranted,
                grantedRes = R.string.mirror_permission_granted,
                deniedRes = R.string.mirror_permission_required,
                deniedIconRes = R.drawable.ic_ui_shield,
                onClick = proActions.onOpenDndSettings
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun PermissionShortcutRow(
    titleRes: Int,
    summaryRes: Int,
    granted: Boolean,
    grantedRes: Int,
    deniedRes: Int,
    deniedIconRes: Int = R.drawable.ic_ui_warning,
    onClick: () -> Unit
) {
    KeelNavigationRow(
        title = stringResource(titleRes),
        summary = stringResource(summaryRes),
        iconRes = if (granted) R.drawable.ic_ui_check_circle else deniedIconRes,
        badgeText = stringResource(if (granted) grantedRes else deniedRes),
        badgeTone = if (granted) KeelTone.Success else KeelTone.Warning,
        onClick = onClick
    )
}
