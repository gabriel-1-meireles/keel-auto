package com.keel.auto

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.core.mirroring.MirrorTelemetry
import kotlinx.coroutines.flow.StateFlow

private val CTA_HEIGHT = 54.dp
private val CTA_ICON_SIZE = 20.dp
private val PROGRESS_SIZE = 20.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MirrorStatusCard(
    uiState: MirrorControlUiState,
    telemetryFlow: StateFlow<MirrorTelemetry>? = null,
    onStartMirroring: () -> Unit = {},
    onStopMirroring: () -> Unit = {}
) {
    val telemetry = if (telemetryFlow != null) {
        telemetryFlow.collectAsState().value
    } else {
        uiState.telemetry
    }
    var showDiagnosticsSheet by rememberSaveable { mutableStateOf(false) }

    val heroColor by animateColorAsState(
        targetValue = when (uiState) {
            is MirrorControlUiState.Active, is MirrorControlUiState.Error ->
                MaterialTheme.colorScheme.surfaceContainerHigh
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = KeelMotionSpecs.effectDefault(),
        label = "mirror_hero_bg"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = heroColor
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(KeelSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            HeroStatusHeader(uiState = uiState)
            MirrorStateDetails(uiState = uiState)
            HeroKpiRow(uiState = uiState, telemetry = telemetry)
            MirrorPrimaryCta(
                uiState = uiState,
                onStartMirroring = onStartMirroring,
                onStopMirroring = onStopMirroring
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            KeelNavigationRow(
                title = stringResource(R.string.mirror_diagnostics_title),
                summary = stringResource(R.string.mirror_diagnostics_summary),
                iconRes = R.drawable.ic_ui_speed,
                onClick = { showDiagnosticsSheet = true }
            )
        }
    }

    if (showDiagnosticsSheet) {
        DiagnosticsBottomSheet(
            uiState = uiState,
            telemetry = telemetry,
            onDismiss = { showDiagnosticsSheet = false }
        )
    }
}

@Composable
private fun HeroStatusHeader(uiState: MirrorControlUiState) {
    val (pillLabelRes, pillTone, headlineRes) = when (uiState) {
        is MirrorControlUiState.Active ->
            Triple(R.string.status_pill_mirror_active, KeelTone.Success, R.string.mirror_status_active)
        is MirrorControlUiState.Loading ->
            Triple(R.string.status_pill_mirror_starting, KeelTone.Accent, R.string.mirror_status_loading)
        is MirrorControlUiState.Ready ->
            Triple(R.string.status_pill_mirror_ready, KeelTone.Neutral, R.string.mirror_status_section_title)
        is MirrorControlUiState.Error ->
            Triple(R.string.status_pill_mirror_error, KeelTone.Danger, R.string.mirror_status_error)
    }
    Column(verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)) {
        KeelStatusPill(label = stringResource(pillLabelRes), tone = pillTone)
        Text(
            text = stringResource(headlineRes),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MirrorStateDetails(uiState: MirrorControlUiState) {
    when (uiState) {
        is MirrorControlUiState.Ready -> Text(
            text = stringResource(R.string.mirror_ready_description),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        is MirrorControlUiState.Loading -> Row(
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(PROGRESS_SIZE),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.mirror_loading_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        is MirrorControlUiState.Active -> TelemetryRow(
            label = stringResource(R.string.source_active_label),
            value = sourceModeLabel(uiState.activeSourceMode),
            valueColor = MaterialTheme.colorScheme.primary
        )
        is MirrorControlUiState.Error -> KeelAlertBanner(
            tone = KeelTone.Danger,
            title = stringResource(R.string.mirror_status_error),
            message = uiState.message
        )
    }
}

@Composable
private fun HeroKpiRow(uiState: MirrorControlUiState, telemetry: MirrorTelemetry) {
    val isLive = uiState is MirrorControlUiState.Active
    val fpsValue = if (isLive || telemetry.actualFps > 0f) {
        stringResource(R.string.mirror_telemetry_fps_format, telemetry.actualFps)
    } else {
        stringResource(R.string.mirror_telemetry_inactive)
    }
    val fpsColor = if (isLive) KeelThemeDefaults.colors.success else MaterialTheme.colorScheme.onSurface
    val resValue = when {
        uiState is MirrorControlUiState.Active && uiState.captureWidth > 0 ->
            stringResource(R.string.mirror_resolution_format, uiState.captureWidth, uiState.captureHeight)
        telemetry.captureWidth > 0 && telemetry.captureHeight > 0 ->
            stringResource(R.string.mirror_resolution_format, telemetry.captureWidth, telemetry.captureHeight)
        uiState is MirrorControlUiState.Ready && uiState.captureWidth > 0 ->
            stringResource(R.string.mirror_resolution_format, uiState.captureWidth, uiState.captureHeight)
        else -> stringResource(R.string.mirror_telemetry_inactive)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelMetricTile(
            label = stringResource(R.string.mirror_telemetry_fps_label),
            value = fpsValue,
            valueColor = fpsColor,
            modifier = Modifier.weight(1f)
        )
        KeelMetricTile(
            label = stringResource(R.string.mirror_capture_res_label),
            value = resValue,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MirrorPrimaryCta(uiState: MirrorControlUiState, onStartMirroring: () -> Unit, onStopMirroring: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val (ctaRes, iconRes, onClick) = when (uiState) {
        is MirrorControlUiState.Loading -> Triple(null, null, null)
        is MirrorControlUiState.Ready -> Triple(R.string.mirror_cta_start, R.drawable.ic_ui_play, onStartMirroring)
        is MirrorControlUiState.Active -> Triple(R.string.mirror_cta_stop, R.drawable.ic_ui_close, onStopMirroring)
        is MirrorControlUiState.Error -> Triple(R.string.mirror_cta_retry, R.drawable.ic_ui_refresh, onStartMirroring)
    }
    if (ctaRes != null && iconRes != null && onClick != null) {
        val colors = if (uiState is MirrorControlUiState.Active) {
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer
            )
        } else {
            ButtonDefaults.buttonColors()
        }
        Button(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
            shape = CircleShape,
            colors = colors,
            modifier = Modifier.fillMaxWidth().heightIn(min = CTA_HEIGHT)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 54dp Button
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(CTA_ICON_SIZE)
            )
            Spacer(modifier = Modifier.width(KeelSpacing.sm))
            Text(text = stringResource(ctaRes), style = MaterialTheme.typography.titleSmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiagnosticsBottomSheet(uiState: MirrorControlUiState, telemetry: MirrorTelemetry, onDismiss: () -> Unit) {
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
                title = stringResource(R.string.mirror_diagnostics_title),
                subtitle = stringResource(R.string.mirror_diagnostics_summary),
                onDismiss = onDismiss
            )
            KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
                LiveTelemetryRows(uiState = uiState, telemetry = telemetry)
            }
            KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
                DiagnosticsRows(uiState = uiState)
            }
        }
    }
}

@Composable
private fun LiveTelemetryRows(uiState: MirrorControlUiState, telemetry: MirrorTelemetry) {
    TelemetryRow(stringResource(R.string.source_active_label), sourceModeLabel(uiState.activeSourceMode))
    TelemetryRow(stringResource(R.string.mirror_scale_mode_label), uiState.scaleMode.name)
    TelemetryRow(stringResource(R.string.mirror_render_quality_label), renderQualityLabel(uiState.renderQuality))
    if (uiState is MirrorControlUiState.Active) {
        TelemetryRow(
            stringResource(R.string.mirror_drawn_res_label),
            stringResource(R.string.mirror_resolution_format, uiState.drawnWidth, uiState.drawnHeight)
        )
    }
    TelemetryRow(stringResource(R.string.mirror_telemetry_drops_label), telemetry.droppedFrames.toString())
    val captureOutputValue =
        if (telemetry.captureWidth > 0 && telemetry.outputWidth > 0) {
            stringResource(
                R.string.mirror_telemetry_capture_output_format,
                telemetry.captureWidth,
                telemetry.captureHeight,
                telemetry.outputWidth,
                telemetry.outputHeight
            )
        } else {
            stringResource(R.string.mirror_telemetry_inactive)
        }
    TelemetryRow(stringResource(R.string.mirror_telemetry_capture_output_label), captureOutputValue)
}

@Composable
private fun DiagnosticsRows(uiState: MirrorControlUiState) {
    val activeColor = KeelThemeDefaults.colors.success
    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant
    val a11yRes = if (uiState.accessibilityEnabled) {
        R.string.mirror_accessibility_enabled
    } else {
        R.string.mirror_accessibility_disabled
    }
    val overlayRes = if (uiState.overlayPermissionGranted) {
        R.string.mirror_permission_granted
    } else {
        R.string.mirror_permission_required
    }
    val notifRes = if (uiState.notificationPermissionGranted) {
        R.string.mirror_notifications_granted
    } else {
        R.string.mirror_notifications_required
    }
    val cursorRes = if (uiState.cursorModeEnabled) R.string.source_cursor_enabled else R.string.source_cursor_disabled
    TelemetryRow(
        stringResource(R.string.mirror_accessibility_label),
        stringResource(a11yRes),
        if (uiState.accessibilityEnabled) activeColor else inactiveColor
    )
    TelemetryRow(
        stringResource(R.string.mirror_overlay_label),
        stringResource(overlayRes),
        if (uiState.overlayPermissionGranted) activeColor else inactiveColor
    )
    TelemetryRow(
        stringResource(R.string.mirror_notifications_label),
        stringResource(notifRes),
        if (uiState.notificationPermissionGranted) activeColor else inactiveColor
    )
    TelemetryRow(
        stringResource(R.string.source_cursor_label),
        stringResource(cursorRes),
        if (uiState.cursorModeEnabled) activeColor else inactiveColor
    )
}

@Composable
private fun TelemetryRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium.tabularNums(),
            color = valueColor,
            textAlign = TextAlign.End
        )
    }
}
