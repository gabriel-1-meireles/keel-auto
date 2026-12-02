package com.keel.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.feature.browser.BrowserDetectedStream
import com.keel.auto.feature.browser.BrowserTabSummary
import com.keel.auto.feature.browser.BrowserUiState

private const val MAX_TABS = 4

@Composable
internal fun BrowserTabsAndStreamCard(
    browserState: BrowserUiState,
    actions: BrowserTabActions,
    usePrimaryStreamCta: Boolean = true
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
    ) {
        browserState.detectedStream?.let { stream ->
            DetectedStreamCard(
                stream = stream,
                usePrimaryCta = usePrimaryStreamCta,
                onOpenStream = actions.onOpenDetectedStream
            )
        }
        KeelSectionCard {
            TabsHeaderRow(tabCount = browserState.tabs.size, onCreateTab = actions.onCreateTab)
            TabsPillFlowSection(
                tabs = browserState.tabs,
                onSwitchTab = actions.onSwitchTab,
                onCloseTab = actions.onCloseTab
            )
        }
    }
}

@Composable
private fun DetectedStreamCard(stream: BrowserDetectedStream, usePrimaryCta: Boolean, onOpenStream: () -> Unit) {
    KeelSectionCard(tone = KeelSurfaceTone.Elevated, highlighted = true) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            KeelRowIconBadge(iconRes = R.drawable.ic_ui_play, highlighted = true)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.browser_stream_detected_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stream.pageTitle.ifBlank { stream.url },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (usePrimaryCta) {
            Button(
                onClick = onOpenStream,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
            ) {
                Text(text = stringResource(R.string.browser_stream_open_media_player))
            }
        } else {
            FilledTonalButton(
                onClick = onOpenStream,
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch)
            ) {
                Text(text = stringResource(R.string.browser_stream_open_media_player))
            }
        }
    }
}

@Composable
private fun TabsHeaderRow(tabCount: Int, onCreateTab: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.browser_tabs_title, tabCount.coerceAtLeast(1)),
            style = MaterialTheme.typography.titleMedium.tabularNums(),
            color = MaterialTheme.colorScheme.onSurface
        )
        FilledTonalButton(
            onClick = onCreateTab,
            enabled = tabCount < MAX_TABS,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp FilledTonalButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_add),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(KeelSpacing.xs))
            Text(text = stringResource(R.string.browser_tabs_new), maxLines = 1)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TabsPillFlowSection(
    tabs: List<BrowserTabSummary>,
    onSwitchTab: (String) -> Unit,
    onCloseTab: (String) -> Unit
) {
    val closePrefix = stringResource(R.string.browser_tabs_close)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        tabs.forEach { tab ->
            key(tab.id) {
                TabPill(
                    tab = tab,
                    closePrefix = closePrefix,
                    onSwitch = { onSwitchTab(tab.id) },
                    onClose = { onCloseTab(tab.id) }
                )
            }
        }
    }
}

@Composable
private fun TabPill(tab: BrowserTabSummary, closePrefix: String, onSwitch: () -> Unit, onClose: () -> Unit) {
    val tabLabel = tab.title.ifBlank { tab.url }
    val closeDesc = "$closePrefix: $tabLabel"
    val colors = MaterialTheme.colorScheme
    val containerColor = if (tab.isActive) colors.primaryContainer else colors.surfaceContainerHigh
    val contentColor = if (tab.isActive) colors.onPrimaryContainer else colors.onSurface

    Surface(
        shape = CircleShape,
        color = containerColor
    ) {
        Row(
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = KeelSpacing.minTouch)
                    .selectable(selected = tab.isActive, role = Role.Tab, onClick = onSwitch)
                    .padding(start = KeelSpacing.md, end = KeelSpacing.xs),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tabLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 180.dp)
                )
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(KeelSpacing.minTouch).semantics { contentDescription = closeDesc }
            ) {
                // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
                Icon(
                    painter = painterResource(R.drawable.ic_ui_close),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = contentColor
                )
            }
        }
    }
}
