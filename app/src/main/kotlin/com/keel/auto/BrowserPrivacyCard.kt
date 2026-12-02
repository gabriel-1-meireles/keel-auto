package com.keel.auto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.feature.browser.BrowserClearTarget
import com.keel.auto.feature.browser.BrowserSiteOverride
import com.keel.auto.feature.browser.BrowserSiteSettingsResolver
import com.keel.auto.feature.browser.BrowserUiState

@Composable
internal fun BrowserPrivacySheetContent(browserState: BrowserUiState, actions: BrowserTabActions) {
    var clearConfirmation by rememberSaveable { mutableStateOf(false) }
    val host = browserState.currentHost
    val isAllowlisted =
        host != null && BrowserSiteSettingsResolver.isHostAllowlisted(host, browserState.adBlockAllowlist)

    if (host != null) {
        KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
            CurrentSiteSection(
                host = host,
                isAllowlisted = isAllowlisted,
                onToggleAllowlist = { actions.onToggleHostAllowlist(host) },
                onSaveOverride = { actions.onSaveSiteOverride(host) }
            )
        }
    }
    if (browserState.siteOverrides.isNotEmpty()) {
        KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
            SavedOverridesSection(
                overrides = browserState.siteOverrides.values.sortedBy { it.host },
                onRemoveOverride = actions.onRemoveSiteOverride
            )
        }
    }
    KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
        ClearDataSection(
            clearConfirmation = clearConfirmation,
            onClear = { target ->
                actions.onClearBrowsingData(target)
                clearConfirmation = true
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CurrentSiteSection(
    host: String,
    isAllowlisted: Boolean,
    onToggleAllowlist: () -> Unit,
    onSaveOverride: () -> Unit
) {
    Text(
        text = stringResource(R.string.browser_site_current_label, host),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        FilterChip(
            selected = isAllowlisted,
            onClick = onToggleAllowlist,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch),
            label = {
                Text(
                    text = stringResource(
                        if (isAllowlisted) R.string.browser_site_allowlist_on else R.string.browser_site_allowlist_off
                    ),
                    maxLines = 1
                )
            }
        )
        FilledTonalButton(
            onClick = onSaveOverride,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            Text(text = stringResource(R.string.browser_site_save_override), maxLines = 1)
        }
    }
}

@Composable
private fun SavedOverridesSection(overrides: List<BrowserSiteOverride>, onRemoveOverride: (String) -> Unit) {
    Text(
        text = stringResource(R.string.browser_site_overrides_label, overrides.size),
        style = MaterialTheme.typography.titleSmall.tabularNums(),
        color = MaterialTheme.colorScheme.onSurface
    )
    overrides.forEach { item ->
        val removeDesc = stringResource(R.string.browser_site_override_remove, item.host)
        val summary = buildOverrideSummary(item)
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = KeelSpacing.minTouch),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.host,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall.tabularNums(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = { onRemoveOverride(item.host) },
                modifier = Modifier.size(KeelSpacing.minTouch).semantics { contentDescription = removeDesc }
            ) {
                // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
                Icon(
                    painter = painterResource(R.drawable.ic_ui_close),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClearDataSection(clearConfirmation: Boolean, onClear: (BrowserClearTarget) -> Unit) {
    Text(
        text = stringResource(R.string.browser_clear_data_label),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        OutlinedButton(
            onClick = { onClear(BrowserClearTarget.CACHE) },
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_clear_cache), maxLines = 1) }
        OutlinedButton(
            onClick = { onClear(BrowserClearTarget.COOKIES) },
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_clear_cookies), maxLines = 1) }
        OutlinedButton(
            onClick = { onClear(BrowserClearTarget.SITE_STORAGE) },
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_clear_storage), maxLines = 1) }
        FilledTonalButton(
            onClick = { onClear(BrowserClearTarget.ALL) },
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_clear_all), maxLines = 1) }
    }
    if (clearConfirmation) {
        Text(
            text = stringResource(R.string.browser_clear_done),
            style = MaterialTheme.typography.bodySmall,
            color = KeelThemeDefaults.colors.success
        )
    }
}

@Composable
private fun buildOverrideSummary(item: BrowserSiteOverride): String {
    val desktopLabel = stringResource(R.string.browser_site_override_desktop)
    val mobileLabel = stringResource(R.string.browser_site_override_mobile)
    val adBlockOnLabel = stringResource(R.string.browser_site_override_adblock_on)
    val adBlockOffLabel = stringResource(R.string.browser_site_override_adblock_off)
    return buildList {
        item.desktopMode?.let { add(if (it) desktopLabel else mobileLabel) }
        item.textZoom?.let { add("$it%") }
        item.adBlockEnabled?.let { add(if (it) adBlockOnLabel else adBlockOffLabel) }
    }.joinToString(" • ")
}
