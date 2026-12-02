package com.keel.auto

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.feature.browser.BrowserHistoryEntry

private const val MAX_VISIBLE_HISTORY = 12

@Composable
internal fun BrowserHistorySheetContent(
    history: List<BrowserHistoryEntry>,
    onOpenUrl: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    val visibleHistory = history.take(MAX_VISIBLE_HISTORY)
    if (visibleHistory.isEmpty()) {
        KeelEmptyState(
            iconRes = R.drawable.ic_ui_browser,
            title = stringResource(R.string.browser_history_title, 0),
            description = stringResource(R.string.browser_history_empty)
        )
    } else {
        HistoryClearRow(onClearHistory = onClearHistory)
        KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
            visibleHistory.forEachIndexed { index, entry ->
                if (index > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                }
                key("${entry.url}-${entry.visitedAtMs}") {
                    HistoryEntryRow(entry = entry, onOpen = { onOpenUrl(entry.url) })
                }
            }
        }
    }
}

@Composable
private fun HistoryClearRow(onClearHistory: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilledTonalButton(
            onClick = onClearHistory,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp FilledTonalButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_delete),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(KeelSpacing.xs))
            Text(text = stringResource(R.string.browser_history_clear), maxLines = 1)
        }
    }
}

@Composable
private fun HistoryEntryRow(entry: BrowserHistoryEntry, onOpen: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = KeelSpacing.minTouch)
            .clickable(onClick = onOpen)
            .padding(vertical = KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = entry.title.ifBlank { entry.url },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = entry.url,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
