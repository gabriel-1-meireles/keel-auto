package com.keel.auto

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.mirroring.MirrorRenderQuality

private val SOURCE_MIN_TOUCH_TARGET = 48.dp
private val CHIP_ICON_SIZE = 18.dp

/** Callbacks for Phase 5 source switching, render quality selection, and virtual cursor controls. */
internal data class SourceControlActions(
    val onSelectSourceMode: (CarVideoSourceMode) -> Unit,
    val onSelectRenderQuality: (MirrorRenderQuality) -> Unit,
    val onToggleCursorMode: () -> Unit,
    val onTriggerCursorLongPress: () -> Unit
)

@Composable
internal fun SourceControlSection(
    uiState: MirrorControlUiState,
    actions: SourceControlActions,
    showCursorControls: Boolean = false
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        KeelSectionHeader(title = stringResource(R.string.source_section_title))
        KeelSectionCard {
            SourceModeChips(
                activeMode = uiState.activeSourceMode,
                onSelectSourceMode = actions.onSelectSourceMode
            )
            val supportsCursor =
                showCursorControls &&
                    (
                        uiState.activeSourceMode == CarVideoSourceMode.SCREEN_MIRROR ||
                            uiState.activeSourceMode == CarVideoSourceMode.WEB_BROWSER
                        )
            if (supportsCursor) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                CursorControls(
                    cursorEnabled = uiState.cursorModeEnabled,
                    allowLongPress = uiState.activeSourceMode == CarVideoSourceMode.SCREEN_MIRROR,
                    onToggleCursor = actions.onToggleCursorMode,
                    onLongPressCursor = actions.onTriggerCursorLongPress
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceModeChips(activeMode: CarVideoSourceMode, onSelectSourceMode: (CarVideoSourceMode) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        CarVideoSourceMode.entries.forEach { mode ->
            val selected = activeMode == mode
            val bgColor by animateColorAsState(
                targetValue = if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
                animationSpec = KeelMotionSpecs.effectFast(),
                label = "source_pill_bg"
            )
            val fgColor by animateColorAsState(
                targetValue = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                animationSpec = KeelMotionSpecs.effectFast(),
                label = "source_pill_fg"
            )
            Surface(
                modifier = Modifier
                    .heightIn(min = SOURCE_MIN_TOUCH_TARGET)
                    .clip(CircleShape)
                    .selectable(selected = selected, role = Role.RadioButton) {
                        if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectSourceMode(mode)
                    },
                shape = CircleShape,
                color = bgColor
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = KeelSpacing.lg, vertical = KeelSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
                ) {
                    Icon(
                        painter = painterResource(sourceModeIcon(mode)),
                        contentDescription = null,
                        // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 48dp tonal pill
                        modifier = Modifier.size(CHIP_ICON_SIZE),
                        tint = fgColor
                    )
                    Text(
                        text = sourceModeLabel(mode),
                        style = MaterialTheme.typography.labelLarge,
                        color = fgColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun CursorControls(
    cursorEnabled: Boolean,
    allowLongPress: Boolean,
    onToggleCursor: () -> Unit,
    onLongPressCursor: () -> Unit
) {
    val statusHint = stringResource(
        if (cursorEnabled) R.string.source_cursor_enabled else R.string.source_cursor_disabled
    )
    KeelToggleRow(
        title = stringResource(R.string.source_cursor_label),
        hint = statusHint,
        checked = cursorEnabled,
        onCheckedChange = { onToggleCursor() },
        iconRes = R.drawable.ic_ui_cursor
    )
    if (cursorEnabled && allowLongPress) {
        FilledTonalButton(
            onClick = onLongPressCursor,
            modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(text = stringResource(R.string.source_cursor_long_press), maxLines = 1)
        }
    }
}

@Composable
internal fun VirtualCursorCard(
    cursorEnabled: Boolean,
    allowLongPress: Boolean,
    onToggleCursor: () -> Unit,
    onLongPressCursor: () -> Unit
) {
    KeelSectionCard {
        CursorControls(
            cursorEnabled = cursorEnabled,
            allowLongPress = allowLongPress,
            onToggleCursor = onToggleCursor,
            onLongPressCursor = onLongPressCursor
        )
    }
}

private fun sourceModeIcon(mode: CarVideoSourceMode): Int = when (mode) {
    CarVideoSourceMode.SCREEN_MIRROR -> R.drawable.ic_ui_mirror
    CarVideoSourceMode.MEDIA_PLAYER -> R.drawable.ic_ui_media
    CarVideoSourceMode.WEB_BROWSER -> R.drawable.ic_ui_browser
}

@Composable
internal fun sourceModeLabel(mode: CarVideoSourceMode): String = when (mode) {
    CarVideoSourceMode.SCREEN_MIRROR -> stringResource(R.string.source_mode_mirror)
    CarVideoSourceMode.MEDIA_PLAYER -> stringResource(R.string.source_mode_media)
    CarVideoSourceMode.WEB_BROWSER -> stringResource(R.string.source_mode_browser)
}

@Composable
internal fun renderQualityLabel(quality: MirrorRenderQuality): String = when (quality) {
    MirrorRenderQuality.BALANCED -> stringResource(R.string.mirror_quality_balanced)
    MirrorRenderQuality.HIGH_SHARPNESS -> stringResource(R.string.mirror_quality_high_sharpness)
}
