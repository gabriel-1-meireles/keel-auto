package com.keel.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.keel.auto.core.carbridge.CarVideoSourceMode

/** Contextual banner shown in dedicated mode tabs when another mode is currently active on the car screen. */
@Composable
internal fun ActiveModeBanner(
    activeMode: CarVideoSourceMode,
    targetMode: CarVideoSourceMode,
    onActivateMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (activeMode == targetMode) return
    val haptic = LocalHapticFeedback.current
    val activeLabel = sourceModeLabel(activeMode)
    val targetLabel = sourceModeLabel(targetMode)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(KeelSpacing.md),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
            ) {
                KeelRowIconBadge(iconRes = activeModeIcon(targetMode), highlighted = false)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)) {
                    Text(
                        text = stringResource(R.string.mode_banner_inactive_title, activeLabel),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.mode_banner_inactive_subtitle, targetLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            FilledTonalButton(
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onActivateMode()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
            ) {
                Text(
                    text = stringResource(R.string.mode_banner_activate_cta, targetLabel),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun activeModeIcon(mode: CarVideoSourceMode): Int = when (mode) {
    CarVideoSourceMode.SCREEN_MIRROR -> R.drawable.ic_ui_mirror
    CarVideoSourceMode.MEDIA_PLAYER -> R.drawable.ic_ui_media
    CarVideoSourceMode.WEB_BROWSER -> R.drawable.ic_ui_browser
}
