package com.keel.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.core.mirroring.MirrorBrightnessBoost
import com.keel.auto.core.mirroring.MirrorViewportMode
import com.keel.auto.core.mirroring.MirrorVisualConfig

private enum class DashboardSheet {
    DISPLAY,
    SYSTEM,
    APPEARANCE
}

private const val CORE_PERMISSIONS_TOTAL = 3
private val LAUNCHER_BUTTON_ICON_SIZE = 18.dp

@Composable
internal fun DashboardTabSection(flows: MainTabFlows, actions: MirrorControlActions) {
    val uiState = rememberMirrorControlUiState(flows)
    val dynamicColorEnabled = flows.dynamicColorEnabled?.collectAsState()?.value ?: false
    val proFlows = flows.mirrorProFlows
    val visual = proFlows?.visualConfig?.collectAsState()?.value
    val autoDnd = proFlows?.autoDndEnabled?.collectAsState()?.value ?: false
    val dndGranted = proFlows?.dndPolicyGranted?.collectAsState()?.value ?: false
    var activeSheet by rememberSaveable { mutableStateOf<DashboardSheet?>(null) }

    DashboardLazyContent(
        uiState = uiState,
        flows = flows,
        actions = actions,
        visual = visual,
        autoDnd = autoDnd,
        dynamicColorEnabled = dynamicColorEnabled,
        onOpenSheet = { activeSheet = it }
    )

    activeSheet?.let { sheet ->
        DashboardSheetHost(
            sheet = sheet,
            uiState = uiState,
            visual = visual,
            autoDnd = autoDnd,
            dndGranted = dndGranted,
            dynamicColorEnabled = dynamicColorEnabled,
            actions = actions,
            onDismiss = { activeSheet = null }
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun DashboardLazyContent(
    uiState: MirrorControlUiState,
    flows: MainTabFlows,
    actions: MirrorControlActions,
    visual: MirrorVisualConfig?,
    autoDnd: Boolean,
    dynamicColorEnabled: Boolean,
    onOpenSheet: (DashboardSheet) -> Unit
) {
    val hasMissingPermissions =
        !uiState.accessibilityEnabled || !uiState.overlayPermissionGranted || !uiState.notificationPermissionGranted
    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(
            start = KeelSpacing.lg,
            end = KeelSpacing.lg,
            top = KeelSpacing.sm,
            bottom = KeelSpacing.xl
        ),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.lg)
    ) {
        if (hasMissingPermissions) {
            item(key = "dashboard_permissions", contentType = "alert") {
                PermissionsAlertBannerSection(uiState = uiState, actions = actions)
            }
        }
        item(key = "dashboard_hero", contentType = "hero") {
            MirrorStatusCard(
                uiState = uiState,
                telemetryFlow = flows.mirrorTelemetry,
                onStartMirroring = actions.onStartMirroring,
                onStopMirroring = actions.onStopMirroring
            )
        }
        item(key = "dashboard_source", contentType = "segmented") {
            SourceControlSection(
                uiState = uiState,
                actions = actions.sourceActions,
                showCursorControls = false
            )
        }
        item(key = "dashboard_launcher", contentType = "launcher") {
            DashboardLauncherCard(
                isFloatingDockEnabled = uiState.isFloatingDockEnabled,
                onOpenCarLauncher = actions.onOpenCarLauncher,
                onToggleFloatingDock = actions.onToggleFloatingDock
            )
        }
        item(key = "dashboard_global_settings", contentType = "settings") {
            GlobalSettingsGroupCard(
                uiState = uiState,
                visual = visual,
                hasDisplaySettings = visual != null && actions.mirrorProActions != null,
                autoDnd = autoDnd,
                dynamicColorEnabled = dynamicColorEnabled,
                onOpenSheet = onOpenSheet
            )
        }
    }
}

@Composable
private fun DashboardLauncherCard(
    isFloatingDockEnabled: Boolean,
    onOpenCarLauncher: () -> Unit,
    onToggleFloatingDock: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelSectionHeader(title = stringResource(R.string.dashboard_launcher_title))
        KeelSectionCard {
            KeelToggleRow(
                title = stringResource(R.string.launcher_dock_toggle_title),
                hint = stringResource(R.string.launcher_dock_toggle_hint),
                checked = isFloatingDockEnabled,
                onCheckedChange = { onToggleFloatingDock() },
                iconRes = R.drawable.ic_ui_mirror
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            FilledTonalButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onOpenCarLauncher()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
            ) {
                // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp FilledTonalButton
                Icon(
                    painter = painterResource(R.drawable.ic_ui_launcher),
                    contentDescription = null,
                    modifier = Modifier.size(LAUNCHER_BUTTON_ICON_SIZE)
                )
                Spacer(modifier = Modifier.width(KeelSpacing.sm))
                Text(text = stringResource(R.string.mirror_cta_open_launcher), maxLines = 1)
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun GlobalSettingsGroupCard(
    uiState: MirrorControlUiState,
    visual: MirrorVisualConfig?,
    hasDisplaySettings: Boolean,
    autoDnd: Boolean,
    dynamicColorEnabled: Boolean,
    onOpenSheet: (DashboardSheet) -> Unit
) {
    val permissionsGrantedCount = listOf(
        uiState.accessibilityEnabled,
        uiState.overlayPermissionGranted,
        uiState.notificationPermissionGranted
    ).count { it }
    val displaySummary = buildDisplaySummary(uiState, visual)
    val systemSummary = buildSystemSummary(autoDnd, visual?.thermalEcoEnabled == true, uiState.autoResumeEnabled)
    val permissionsSummary = stringResource(
        R.string.dashboard_appearance_permissions_summary,
        permissionsGrantedCount,
        CORE_PERMISSIONS_TOTAL,
        stringResource(
            if (dynamicColorEnabled) R.string.dashboard_theme_dynamic else R.string.dashboard_theme_keel
        )
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelSectionHeader(title = stringResource(R.string.dashboard_general_settings_title))
        KeelSectionCard {
            if (hasDisplaySettings) {
                KeelNavigationRow(
                    title = stringResource(R.string.dashboard_display_settings_title),
                    summary = displaySummary,
                    iconRes = R.drawable.ic_ui_tune,
                    onClick = { onOpenSheet(DashboardSheet.DISPLAY) }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            }
            KeelNavigationRow(
                title = stringResource(R.string.dashboard_system_settings_title),
                summary = systemSummary,
                iconRes = R.drawable.ic_ui_shield,
                onClick = { onOpenSheet(DashboardSheet.SYSTEM) }
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            KeelNavigationRow(
                title = stringResource(R.string.dashboard_appearance_permissions_title),
                summary = permissionsSummary,
                iconRes = if (permissionsGrantedCount == CORE_PERMISSIONS_TOTAL) {
                    R.drawable.ic_ui_check_circle
                } else {
                    R.drawable.ic_ui_warning
                },
                onClick = { onOpenSheet(DashboardSheet.APPEARANCE) }
            )
        }
    }
}

@Composable
private fun buildDisplaySummary(uiState: MirrorControlUiState, visual: MirrorVisualConfig?): String {
    if (visual == null) return renderQualityLabel(uiState.renderQuality)
    val fpsText = stringResource(R.string.mirror_pro_fps_value, visual.fpsCap.fps)
    val viewportText = stringResource(
        if (visual.viewportMode == MirrorViewportMode.FULL_SCREEN) {
            R.string.mirror_pro_viewport_full_screen
        } else {
            R.string.mirror_pro_viewport_safe_area
        }
    )
    val brightnessPart = if (visual.brightnessBoost == MirrorBrightnessBoost.NORMAL) {
        ""
    } else {
        " · +${visual.brightnessBoost.percent}%"
    }
    return "${renderQualityLabel(uiState.renderQuality)} · $fpsText · $viewportText$brightnessPart"
}

@Composable
private fun buildSystemSummary(autoDnd: Boolean, thermalEco: Boolean, autoResume: Boolean): String {
    val activeLabels = buildList {
        if (autoDnd) add(stringResource(R.string.dashboard_system_tag_dnd))
        if (thermalEco) add(stringResource(R.string.dashboard_system_tag_eco))
        if (autoResume) add(stringResource(R.string.dashboard_system_tag_resume))
    }
    return if (activeLabels.isEmpty()) {
        stringResource(R.string.dashboard_system_settings_subtitle)
    } else {
        activeLabels.joinToString(" · ")
    }
}

@Suppress("LongParameterList")
@Composable
private fun DashboardSheetHost(
    sheet: DashboardSheet,
    uiState: MirrorControlUiState,
    visual: MirrorVisualConfig?,
    autoDnd: Boolean,
    dndGranted: Boolean,
    dynamicColorEnabled: Boolean,
    actions: MirrorControlActions,
    onDismiss: () -> Unit
) {
    when (sheet) {
        DashboardSheet.DISPLAY -> {
            val proActions = actions.mirrorProActions
            if (visual != null && proActions != null) {
                CarDisplaySettingsSheet(
                    visual = visual,
                    renderQuality = uiState.renderQuality,
                    onSelectRenderQuality = actions.sourceActions.onSelectRenderQuality,
                    actions = proActions,
                    onDismiss = onDismiss
                )
            }
        }
        DashboardSheet.SYSTEM -> SystemPrivacySettingsSheet(
            autoDnd = autoDnd,
            dndGranted = dndGranted,
            thermalEcoEnabled = visual?.thermalEcoEnabled ?: false,
            autoResumeEnabled = uiState.autoResumeEnabled,
            proActions = actions.mirrorProActions,
            onSetAutoResumeEnabled = actions.onSetAutoResumeEnabled,
            onDismiss = onDismiss
        )
        DashboardSheet.APPEARANCE -> AppearancePermissionsSheet(
            uiState = uiState,
            dndGranted = dndGranted,
            dynamicColorEnabled = dynamicColorEnabled,
            actions = actions,
            onDismiss = onDismiss
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PermissionsAlertBannerSection(uiState: MirrorControlUiState, actions: MirrorControlActions) {
    val missingActions = buildList {
        if (!uiState.accessibilityEnabled) {
            add(R.string.permissions_action_accessibility to actions.onEnableAccessibility)
        }
        if (!uiState.overlayPermissionGranted) {
            add(R.string.permissions_action_overlay to actions.onRequestOverlay)
        }
        if (!uiState.notificationPermissionGranted) {
            add(R.string.permissions_action_notifications to actions.onRequestNotifications)
        }
    }
    if (missingActions.isEmpty()) return

    val baseMessage = stringResource(R.string.permissions_banner_message)
    val bannerMessage = if (!uiState.accessibilityEnabled) {
        val restrictedTitle = stringResource(R.string.mirror_restricted_settings_title)
        val restrictedGuide = stringResource(R.string.mirror_restricted_settings_guide)
        "$baseMessage\n\n$restrictedTitle: $restrictedGuide"
    } else {
        baseMessage
    }
    val primaryAction = missingActions.first()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelAlertBanner(
            tone = KeelTone.Warning,
            title = stringResource(R.string.permissions_banner_title),
            message = bannerMessage,
            actionLabel = stringResource(primaryAction.first),
            onAction = primaryAction.second
        )
        if (missingActions.size > 1) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
            ) {
                missingActions.drop(1).forEach { (labelRes, onClick) ->
                    FilledTonalButton(
                        onClick = onClick,
                        modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
                    ) {
                        Text(text = stringResource(labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
