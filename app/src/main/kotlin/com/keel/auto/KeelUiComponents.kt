package com.keel.auto

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Tonal surface elevation levels aligned with Material 3 Expressive surfaceContainer stepping. */
enum class KeelSurfaceTone {
    Default,
    Elevated,
    Sunken
}

/** Semantic accent and status roles for pills, alerts, tiles, and metrics. */
enum class KeelTone {
    Neutral,
    Accent,
    Success,
    Warning,
    Danger
}

internal data class KeelToneColors(val container: Color, val content: Color, val indicator: Color)

private const val PILL_CORNER_PERCENT = 50
private val STATUS_DOT_SIZE = 7.dp
private val ICON_BADGE_SIZE = 36.dp
private val EMPTY_BADGE_SIZE = 56.dp
private val QUICK_TILE_MIN_HEIGHT = 68.dp

@Composable
internal fun surfaceToneColor(tone: KeelSurfaceTone): Color = when (tone) {
    KeelSurfaceTone.Default -> MaterialTheme.colorScheme.surfaceContainerLow
    KeelSurfaceTone.Elevated -> MaterialTheme.colorScheme.surfaceContainer
    KeelSurfaceTone.Sunken -> MaterialTheme.colorScheme.surfaceContainerLowest
}

@Composable
internal fun resolveToneColors(tone: KeelTone): KeelToneColors {
    val extended = KeelThemeDefaults.colors
    return when (tone) {
        KeelTone.Neutral -> KeelToneColors(
            container = MaterialTheme.colorScheme.surfaceContainerHigh,
            content = MaterialTheme.colorScheme.onSurfaceVariant,
            indicator = MaterialTheme.colorScheme.outline
        )
        KeelTone.Accent -> KeelToneColors(
            container = MaterialTheme.colorScheme.primaryContainer,
            content = MaterialTheme.colorScheme.onPrimaryContainer,
            indicator = MaterialTheme.colorScheme.primary
        )
        KeelTone.Success -> KeelToneColors(
            container = extended.successContainer,
            content = extended.onSuccessContainer,
            indicator = extended.success
        )
        KeelTone.Warning -> KeelToneColors(
            container = extended.warningContainer,
            content = extended.onWarningContainer,
            indicator = extended.warning
        )
        KeelTone.Danger -> KeelToneColors(
            container = extended.dangerContainer,
            content = extended.onDangerContainer,
            indicator = extended.danger
        )
    }
}

private fun bannerIconFor(tone: KeelTone): Int = when (tone) {
    KeelTone.Success -> R.drawable.ic_ui_check_circle
    KeelTone.Warning, KeelTone.Danger -> R.drawable.ic_ui_warning
    KeelTone.Neutral, KeelTone.Accent -> R.drawable.ic_ui_shield
}

/** Borderless Material 3 tonal container with expressive 20dp corners and smooth state tinting. */
@Composable
fun KeelSectionCard(
    modifier: Modifier = Modifier,
    tone: KeelSurfaceTone = KeelSurfaceTone.Default,
    highlighted: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    val targetColor = if (highlighted) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        surfaceToneColor(tone)
    }
    val containerColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = KeelMotionSpecs.effectFast(),
        label = "keel_section_card_color"
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = containerColor
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(KeelSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.md),
            content = content
        )
    }
}

/** Native Android Settings section label placed above grouped tonal containers. */
@Composable
fun KeelSectionHeader(title: String, modifier: Modifier = Modifier, trailing: (@Composable () -> Unit)? = null) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = KeelSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        trailing?.invoke()
    }
}

/** Android Quick Settings-style tactile tile with tonal active morph and haptic feedback. */
@Suppress("LongParameterList")
@Composable
fun KeelQuickTile(
    title: String,
    subtitle: String,
    iconRes: Int,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val containerColor by animateColorAsState(
        targetValue = if (active) colors.primaryContainer else colors.surfaceContainerHigh,
        animationSpec = KeelMotionSpecs.effectFast(),
        label = "keel_quick_tile_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = if (active) colors.onPrimaryContainer else colors.onSurface,
        animationSpec = KeelMotionSpecs.effectFast(),
        label = "keel_quick_tile_fg"
    )
    val subtitleColor = if (active) contentColor.copy(alpha = 0.82f) else colors.onSurfaceVariant
    Surface(
        modifier = modifier
            .heightIn(min = QUICK_TILE_MIN_HEIGHT)
            .clip(MaterialTheme.shapes.large)
            .toggleable(
                value = active,
                role = Role.Switch,
                onValueChange = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            ),
        shape = MaterialTheme.shapes.large,
        color = containerColor
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(KeelSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = contentColor
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/** Compact tonal status capsule with live indicator dot and non-overshooting color transitions. */
@Composable
fun KeelStatusPill(label: String, tone: KeelTone, modifier: Modifier = Modifier, showDot: Boolean = true) {
    val colors = resolveToneColors(tone)
    val containerColor by animateColorAsState(
        targetValue = colors.container,
        animationSpec = KeelMotionSpecs.effectFast(),
        label = "keel_status_pill_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = colors.content,
        animationSpec = KeelMotionSpecs.effectFast(),
        label = "keel_status_pill_fg"
    )
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(percent = PILL_CORNER_PERCENT),
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = KeelSpacing.md, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(STATUS_DOT_SIZE)
                        .clip(CircleShape)
                        .background(colors.indicator)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.tabularNums(),
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Tonal alert banner with circular icon badge and optional tonal recovery action. */
@Suppress("LongParameterList")
@Composable
fun KeelAlertBanner(
    tone: KeelTone,
    title: String,
    message: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    embedded: Boolean = false
) {
    val colors = resolveToneColors(tone)
    if (embedded) {
        KeelAlertBannerBody(
            tone = tone,
            colors = colors,
            title = title,
            message = message,
            actionLabel = actionLabel,
            onAction = onAction,
            modifier = modifier.fillMaxWidth().padding(vertical = KeelSpacing.xs)
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = colors.container
        ) {
            KeelAlertBannerBody(
                tone = tone,
                colors = colors,
                title = title,
                message = message,
                actionLabel = actionLabel,
                onAction = onAction,
                modifier = Modifier.fillMaxWidth().padding(KeelSpacing.lg)
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun KeelAlertBannerBody(
    tone: KeelTone,
    colors: KeelToneColors,
    title: String,
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            Box(
                modifier = Modifier
                    .size(ICON_BADGE_SIZE)
                    .clip(CircleShape)
                    .background(colors.indicator.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(bannerIconFor(tone)),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = colors.content
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.content
            )
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = colors.content.copy(alpha = 0.88f)
        )
        if (actionLabel != null && onAction != null) {
            FilledTonalButton(
                onClick = onAction,
                modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
            ) {
                Text(text = actionLabel)
            }
        }
    }
}

/** Constructive empty-state container with circular tonal icon badge and optional CTA. */
@Suppress("LongParameterList")
@Composable
fun KeelEmptyState(
    iconRes: Int,
    title: String,
    description: String,
    ctaLabel: String? = null,
    onCta: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    embedded: Boolean = false
) {
    if (embedded) {
        KeelEmptyStateBody(
            iconRes = iconRes,
            title = title,
            description = description,
            ctaLabel = ctaLabel,
            onCta = onCta,
            modifier = modifier.fillMaxWidth().padding(vertical = KeelSpacing.md)
        )
    } else {
        KeelSectionCard(modifier = modifier, tone = KeelSurfaceTone.Default) {
            KeelEmptyStateBody(
                iconRes = iconRes,
                title = title,
                description = description,
                ctaLabel = ctaLabel,
                onCta = onCta,
                modifier = Modifier.fillMaxWidth().padding(vertical = KeelSpacing.sm)
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun KeelEmptyStateBody(
    iconRes: Int,
    title: String,
    description: String,
    ctaLabel: String?,
    onCta: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        Box(
            modifier = Modifier
                .size(EMPTY_BADGE_SIZE)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (ctaLabel != null && onCta != null) {
            FilledTonalButton(
                onClick = onCta,
                modifier = Modifier.padding(top = KeelSpacing.xs).heightIn(min = KeelSpacing.minTouch)
            ) {
                Text(text = ctaLabel)
            }
        }
    }
}

/** Borderless tonal tabular-nums metric cell for hero telemetry strips (no nested card borders). */
@Composable
fun KeelMetricTile(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.72f))
            .padding(horizontal = KeelSpacing.md, vertical = KeelSpacing.md),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.tabularNums(),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
