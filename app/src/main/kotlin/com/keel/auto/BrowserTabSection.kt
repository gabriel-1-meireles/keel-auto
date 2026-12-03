package com.keel.auto

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.input.VirtualCursorState
import com.keel.auto.feature.browser.BrowserClearTarget
import com.keel.auto.feature.browser.BrowserSearchEngine
import com.keel.auto.feature.browser.BrowserUiState
import kotlinx.coroutines.flow.StateFlow

private const val ZOOM_STEP_PERCENT = 10
private const val MAX_DETERMINATE_PROGRESS = 99
private const val FULL_PROGRESS = 100f
private val PROGRESS_HEIGHT = 4.dp

private enum class BrowserSheet {
    SETTINGS,
    PRIVACY,
    HISTORY
}

@Suppress("LongParameterList")
internal data class BrowserTabActions(
    val onLoadBrowserUrl: (String) -> Unit,
    val onAddCurrentBookmark: () -> Boolean,
    val onRemoveBookmark: (String) -> Unit,
    val onSetTextZoom: (Int) -> Unit,
    val onToggleDesktopMode: () -> Unit = {},
    val onToggleAdBlock: () -> Unit = {},
    val onToggleCookieBannerBlock: () -> Unit = {},
    val onToggleBackgroundAudio: () -> Unit = {},
    val onToggleEcoMode: () -> Unit = {},
    val onTogglePrivateMode: () -> Unit = {},
    val onSelectSearchEngine: (BrowserSearchEngine) -> Unit = {},
    val onClearHistory: () -> Unit = {},
    val onClearBrowsingData: (BrowserClearTarget) -> Unit = {},
    val onToggleHostAllowlist: (String) -> Unit = {},
    val onSaveSiteOverride: (String) -> Unit = {},
    val onRemoveSiteOverride: (String) -> Unit = {},
    val onUpdateBookmark: (id: String, title: String, url: String) -> Boolean = { _, _, _ -> false },
    val onMoveBookmark: (id: String, delta: Int) -> Unit = { _, _ -> },
    val onExportBookmarks: () -> Unit = {},
    val onImportBookmarks: () -> Unit = {},
    val onCreateTab: () -> Unit = {},
    val onSwitchTab: (String) -> Unit = {},
    val onCloseTab: (String) -> Unit = {},
    val onGoBack: () -> Unit = {},
    val onGoForward: () -> Unit = {},
    val onReload: () -> Unit = {},
    val onStopLoading: () -> Unit = {},
    val onOpenSpeedDial: () -> Unit = {},
    val onOpenDetectedStream: () -> Unit = {},
    val onSubmitRemoteInput: (text: String, submit: Boolean) -> Unit = { _, _ -> },
    val onDismissRemoteInput: () -> Unit = {}
)

@Suppress("LongParameterList")
@Composable
internal fun BrowserTabSection(
    browserStateProvider: () -> StateFlow<BrowserUiState>,
    actions: BrowserTabActions,
    bookmarksTransferStatus: StateFlow<String?>? = null,
    activeSourceMode: StateFlow<CarVideoSourceMode>? = null,
    onActivateBrowserMode: () -> Unit = {},
    cursorState: StateFlow<VirtualCursorState>? = null,
    onToggleCursorMode: () -> Unit = {}
) {
    val browserStateFlow = remember(browserStateProvider) { browserStateProvider() }
    val browserState by browserStateFlow.collectAsState()
    val transferStatus = bookmarksTransferStatus?.collectAsState()?.value
    val currentActiveMode = activeSourceMode?.collectAsState()?.value
    val cursorEnabled = cursorState?.collectAsState()?.value?.enabled ?: false
    var browserUrlInput by rememberSaveable(browserState.currentUrl) { mutableStateOf(browserState.currentUrl) }
    var bookmarkSavedHint by rememberSaveable(browserState.currentUrl) { mutableStateOf(false) }
    var activeSheet by rememberSaveable { mutableStateOf<BrowserSheet?>(null) }

    BrowserTabListContent(
        browserState = browserState,
        currentActiveMode = currentActiveMode,
        onActivateBrowserMode = onActivateBrowserMode,
        browserUrlInput = browserUrlInput,
        bookmarkSavedHint = bookmarkSavedHint,
        transferStatus = transferStatus,
        actions = actions,
        onUrlChange = { browserUrlInput = it },
        onSaveBookmark = { bookmarkSavedHint = actions.onAddCurrentBookmark() },
        onOpenSheet = { activeSheet = it }
    )

    activeSheet?.let { sheet ->
        BrowserModalSheetHost(
            sheet = sheet,
            browserState = browserState,
            cursorEnabled = cursorEnabled,
            onToggleCursorMode = onToggleCursorMode,
            actions = actions,
            onDismiss = { activeSheet = null }
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun BrowserTabListContent(
    browserState: BrowserUiState,
    currentActiveMode: CarVideoSourceMode?,
    onActivateBrowserMode: () -> Unit,
    browserUrlInput: String,
    bookmarkSavedHint: Boolean,
    transferStatus: String?,
    actions: BrowserTabActions,
    onUrlChange: (String) -> Unit,
    onSaveBookmark: () -> Unit,
    onOpenSheet: (BrowserSheet) -> Unit
) {
    val hasRemoteInput = browserState.activeInputRequest != null
    val hasDetectedStream = browserState.detectedStream != null
    val canBookmark = browserState.currentUrl.isNotBlank() && !browserState.isSpeedDialVisible

    LazyColumn(
        modifier = Modifier.fillMaxSize().imePadding(),
        contentPadding = PaddingValues(horizontal = KeelSpacing.lg, vertical = KeelSpacing.md),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.lg)
    ) {
        if (currentActiveMode != null && currentActiveMode != CarVideoSourceMode.WEB_BROWSER) {
            item(key = "browser_mode_banner", contentType = "banner") {
                ActiveModeBanner(
                    activeMode = currentActiveMode,
                    targetMode = CarVideoSourceMode.WEB_BROWSER,
                    onActivateMode = onActivateBrowserMode
                )
            }
        }
        browserState.activeInputRequest?.let { request ->
            item(key = "browser_remote_input", contentType = "remote_input") {
                BrowserRemoteInputCard(request, actions.onSubmitRemoteInput, actions.onDismissRemoteInput)
            }
        }
        item(key = "browser_omnibox", contentType = "omnibox") {
            BrowserOmniboxCard(
                browserState = browserState,
                browserUrlInput = browserUrlInput,
                bookmarkSavedHint = bookmarkSavedHint,
                usePrimaryOpenCta = !hasRemoteInput && !hasDetectedStream,
                onUrlChange = onUrlChange,
                onOpenUrl = { actions.onLoadBrowserUrl(browserUrlInput) },
                onSaveBookmark = onSaveBookmark,
                actions = actions
            )
        }
        item(key = "browser_utility_strip", contentType = "actions") {
            BrowserUtilityStrip(browserState.textZoom, browserState.history.size, onOpenSheet)
        }
        item(key = "browser_tabs_stream", contentType = "tabs") {
            BrowserTabsAndStreamCard(browserState, actions, usePrimaryStreamCta = !hasRemoteInput)
        }
        item(key = "browser_bookmarks", contentType = "bookmarks") {
            BrowserBookmarksCard(
                bookmarks = browserState.bookmarks,
                onOpenBookmark = actions.onLoadBrowserUrl,
                onRemoveBookmark = actions.onRemoveBookmark,
                onUpdateBookmark = actions.onUpdateBookmark,
                onMoveBookmark = actions.onMoveBookmark,
                onExportBookmarks = actions.onExportBookmarks,
                onImportBookmarks = actions.onImportBookmarks,
                transferStatusMessage = transferStatus,
                canBookmarkCurrentPage = canBookmark,
                onAddCurrentBookmark = onSaveBookmark
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BrowserUtilityStrip(textZoom: Int, historyCount: Int, onOpenSheet: (BrowserSheet) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        FilledTonalButton(
            onClick = { onOpenSheet(BrowserSheet.SETTINGS) },
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: icon inside 48dp FilledTonalButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_tune),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "${stringResource(R.string.browser_quick_settings)} · $textZoom%",
                style = MaterialTheme.typography.labelLarge.tabularNums(),
                maxLines = 1
            )
        }
        FilledTonalButton(
            onClick = { onOpenSheet(BrowserSheet.PRIVACY) },
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: icon inside 48dp FilledTonalButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_shield),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.browser_quick_privacy), maxLines = 1)
        }
        OutlinedButton(
            onClick = { onOpenSheet(BrowserSheet.HISTORY) },
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) {
            // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: icon inside 48dp OutlinedButton
            Icon(
                painter = painterResource(R.drawable.ic_ui_browser),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "${stringResource(R.string.browser_quick_history)} ($historyCount)",
                style = MaterialTheme.typography.labelLarge.tabularNums(),
                maxLines = 1
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BrowserOmniboxCard(
    browserState: BrowserUiState,
    browserUrlInput: String,
    bookmarkSavedHint: Boolean,
    usePrimaryOpenCta: Boolean,
    onUrlChange: (String) -> Unit,
    onOpenUrl: () -> Unit,
    onSaveBookmark: () -> Unit,
    actions: BrowserTabActions
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(KeelSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            OmniboxHeader(browserState = browserState)
            if (browserState.isLoading) {
                if (browserState.loadProgress in 1..MAX_DETERMINATE_PROGRESS) {
                    LinearProgressIndicator(
                        progress = { browserState.loadProgress / FULL_PROGRESS },
                        modifier = Modifier.fillMaxWidth().height(PROGRESS_HEIGHT).clip(CircleShape)
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(PROGRESS_HEIGHT).clip(CircleShape)
                    )
                }
            }
            OmniboxAddressRow(
                urlInput = browserUrlInput,
                usePrimary = usePrimaryOpenCta,
                onUrlChange = onUrlChange,
                onOpenUrl = onOpenUrl
            )
            OmniboxNavStrip(
                browserState = browserState,
                bookmarkSavedHint = bookmarkSavedHint,
                onSaveBookmark = onSaveBookmark,
                actions = actions
            )
            if (bookmarkSavedHint) {
                Text(
                    text = stringResource(R.string.browser_bookmark_saved),
                    style = MaterialTheme.typography.bodySmall,
                    color = KeelThemeDefaults.colors.success
                )
            }
            browserState.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = KeelThemeDefaults.colors.danger
                )
            }
        }
    }
}

@Composable
private fun OmniboxHeader(browserState: BrowserUiState) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = browserState.pageTitle.ifBlank { stringResource(R.string.browser_tab_title) },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (browserState.currentUrl.isNotBlank() && !browserState.isSpeedDialVisible) {
                Text(
                    text = browserState.currentHost ?: browserState.currentUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (browserState.isPrivateMode) {
            KeelStatusPill(label = stringResource(R.string.browser_private_mode), tone = KeelTone.Warning)
        }
    }
}

@Composable
private fun OmniboxAddressRow(
    urlInput: String,
    usePrimary: Boolean,
    onUrlChange: (String) -> Unit,
    onOpenUrl: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
    ) {
        OutlinedTextField(
            value = urlInput,
            onValueChange = onUrlChange,
            label = { Text(text = stringResource(R.string.source_browser_url_label)) },
            singleLine = true,
            shape = CircleShape,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { if (urlInput.isNotBlank()) onOpenUrl() }),
            modifier = Modifier.weight(1f)
        )
        BrowserOpenUrlCta(
            usePrimary = usePrimary,
            enabled = urlInput.isNotBlank(),
            onOpenUrl = onOpenUrl
        )
    }
}

@Composable
private fun OmniboxNavStrip(
    browserState: BrowserUiState,
    bookmarkSavedHint: Boolean,
    onSaveBookmark: () -> Unit,
    actions: BrowserTabActions
) {
    val isBookmarked =
        bookmarkSavedHint || browserState.bookmarks.any { it.url == browserState.currentUrl }
    val reloadOrStopIcon = if (browserState.isLoading) R.drawable.ic_ui_close else R.drawable.ic_ui_refresh
    val reloadOrStopDesc = stringResource(
        if (browserState.isLoading) R.string.browser_nav_stop else R.string.browser_nav_reload
    )
    val bookmarkIcon = if (isBookmarked) R.drawable.ic_ui_bookmark else R.drawable.ic_ui_bookmark_border

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = KeelSpacing.xs),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        OmniboxNavIconButton(
            iconRes = R.drawable.ic_ui_arrow_back,
            description = stringResource(R.string.browser_nav_back),
            enabled = browserState.canGoBack,
            onClick = actions.onGoBack
        )
        OmniboxNavIconButton(
            iconRes = R.drawable.ic_ui_arrow_forward,
            description = stringResource(R.string.browser_nav_forward),
            enabled = browserState.canGoForward,
            onClick = actions.onGoForward
        )
        OmniboxNavIconButton(
            iconRes = R.drawable.ic_ui_home,
            description = stringResource(R.string.browser_nav_home),
            onClick = actions.onOpenSpeedDial
        )
        OmniboxNavIconButton(
            iconRes = reloadOrStopIcon,
            description = reloadOrStopDesc,
            onClick = if (browserState.isLoading) actions.onStopLoading else actions.onReload
        )
        OmniboxNavIconButton(
            iconRes = bookmarkIcon,
            description = stringResource(R.string.browser_save_bookmark),
            enabled = browserState.currentUrl.isNotBlank() && !browserState.isSpeedDialVisible,
            tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = onSaveBookmark
        )
    }
}

@Composable
private fun OmniboxNavIconButton(
    iconRes: Int,
    description: String,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(KeelSpacing.minTouch).semantics { contentDescription = description }
    ) {
        // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: visual icon inside 48.dp IconButton
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = if (enabled) tint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        )
    }
}

@Composable
private fun BrowserOpenUrlCta(usePrimary: Boolean, enabled: Boolean, onOpenUrl: () -> Unit) {
    if (usePrimary) {
        Button(
            onClick = onOpenUrl,
            enabled = enabled,
            shape = CircleShape,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_omnibox_go), maxLines = 1) }
    } else {
        FilledTonalButton(
            onClick = onOpenUrl,
            enabled = enabled,
            shape = CircleShape,
            modifier = Modifier.heightIn(min = KeelSpacing.minTouch)
        ) { Text(text = stringResource(R.string.browser_omnibox_go), maxLines = 1) }
    }
}

@Suppress("LongParameterList")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserModalSheetHost(
    sheet: BrowserSheet,
    browserState: BrowserUiState,
    cursorEnabled: Boolean,
    onToggleCursorMode: () -> Unit,
    actions: BrowserTabActions,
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
            when (sheet) {
                BrowserSheet.SETTINGS -> {
                    KeelBottomSheetHeader(
                        title = stringResource(R.string.browser_sheet_settings_title),
                        subtitle = stringResource(R.string.browser_prefs_section_summary, browserState.textZoom),
                        onDismiss = onDismiss
                    )
                    BrowserSettingsSheetContent(
                        browserState = browserState,
                        cursorEnabled = cursorEnabled,
                        onToggleCursorMode = onToggleCursorMode,
                        actions = actions
                    )
                }
                BrowserSheet.PRIVACY -> {
                    KeelBottomSheetHeader(
                        title = stringResource(R.string.browser_privacy_title),
                        subtitle = stringResource(R.string.browser_privacy_section_summary),
                        onDismiss = onDismiss
                    )
                    BrowserPrivacySheetContent(browserState = browserState, actions = actions)
                }
                BrowserSheet.HISTORY -> {
                    KeelBottomSheetHeader(
                        title = stringResource(R.string.browser_sheet_history_title),
                        subtitle = stringResource(R.string.browser_history_section_summary, browserState.history.size),
                        onDismiss = onDismiss
                    )
                    BrowserHistorySheetContent(
                        history = browserState.history,
                        onOpenUrl = { url ->
                            actions.onLoadBrowserUrl(url)
                            onDismiss()
                        },
                        onClearHistory = actions.onClearHistory
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowserSettingsSheetContent(
    browserState: BrowserUiState,
    cursorEnabled: Boolean,
    onToggleCursorMode: () -> Unit,
    actions: BrowserTabActions
) {
    KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
        TextZoomRow(textZoom = browserState.textZoom, onSetTextZoom = actions.onSetTextZoom)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        SegmentedOptionSelector(
            title = stringResource(R.string.browser_search_engine_label),
            options = BrowserSearchEngine.entries,
            selected = browserState.searchEngine,
            labelFor = { it.displayName },
            onSelect = actions.onSelectSearchEngine
        )
    }
    BrowserToggleSettingsCard(
        browserState = browserState,
        cursorEnabled = cursorEnabled,
        onToggleCursorMode = onToggleCursorMode,
        actions = actions
    )
}

@Composable
private fun BrowserToggleSettingsCard(
    browserState: BrowserUiState,
    cursorEnabled: Boolean,
    onToggleCursorMode: () -> Unit,
    actions: BrowserTabActions
) {
    val adBlockLabel =
        if (browserState.blockedAdCount > 0) {
            stringResource(R.string.browser_adblock_count, browserState.blockedAdCount)
        } else {
            stringResource(R.string.browser_adblock)
        }
    KeelSectionCard(tone = KeelSurfaceTone.Elevated) {
        KeelToggleRow(
            title = stringResource(R.string.source_cursor_label),
            hint = stringResource(
                if (cursorEnabled) R.string.source_cursor_enabled else R.string.source_cursor_disabled
            ),
            checked = cursorEnabled,
            onCheckedChange = { onToggleCursorMode() },
            iconRes = R.drawable.ic_ui_cursor
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        KeelToggleRow(
            title = stringResource(R.string.browser_desktop_mode),
            hint = stringResource(R.string.browser_desktop_mode_hint),
            checked = browserState.isDesktopMode,
            onCheckedChange = { actions.onToggleDesktopMode() }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        KeelToggleRow(
            title = adBlockLabel,
            hint = stringResource(R.string.browser_adblock_hint),
            checked = browserState.isAdBlockEnabled,
            onCheckedChange = { actions.onToggleAdBlock() }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        KeelToggleRow(
            title = stringResource(R.string.browser_cookie_banner),
            hint = stringResource(R.string.browser_cookie_banner_hint),
            checked = browserState.isCookieBannerBlockEnabled,
            onCheckedChange = { actions.onToggleCookieBannerBlock() }
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        BrowserExtraToggleRows(browserState = browserState, actions = actions)
    }
}

@Composable
private fun BrowserExtraToggleRows(browserState: BrowserUiState, actions: BrowserTabActions) {
    KeelToggleRow(
        title = stringResource(R.string.browser_eco_mode),
        hint = stringResource(R.string.browser_eco_mode_hint),
        checked = browserState.isEcoModeEnabled,
        onCheckedChange = { actions.onToggleEcoMode() }
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    KeelToggleRow(
        title = stringResource(R.string.browser_bg_audio),
        hint = stringResource(R.string.browser_bg_audio_hint),
        checked = browserState.isBackgroundAudioEnabled,
        onCheckedChange = { actions.onToggleBackgroundAudio() }
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    KeelToggleRow(
        title = stringResource(R.string.browser_private_mode),
        hint = stringResource(R.string.browser_private_mode_hint),
        checked = browserState.isPrivateMode,
        onCheckedChange = { actions.onTogglePrivateMode() }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextZoomRow(textZoom: Int, onSetTextZoom: (Int) -> Unit) {
    val decDesc = stringResource(R.string.browser_zoom_decrease)
    val incDesc = stringResource(R.string.browser_zoom_increase)
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
        itemVerticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.browser_text_zoom_label),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = { onSetTextZoom((textZoom - ZOOM_STEP_PERCENT).coerceAtLeast(BrowserUiState.MIN_TEXT_ZOOM)) },
                enabled = textZoom > BrowserUiState.MIN_TEXT_ZOOM,
                modifier = Modifier.widthIn(min = KeelSpacing.minTouch).heightIn(min = KeelSpacing.minTouch)
                    .semantics { contentDescription = decDesc }
            ) { Text(text = "-") }
            Text(
                text = stringResource(R.string.browser_zoom_percent, textZoom),
                style = MaterialTheme.typography.titleSmall.tabularNums(),
                color = MaterialTheme.colorScheme.primary
            )
            FilledTonalButton(
                onClick = { onSetTextZoom((textZoom + ZOOM_STEP_PERCENT).coerceAtMost(BrowserUiState.MAX_TEXT_ZOOM)) },
                enabled = textZoom < BrowserUiState.MAX_TEXT_ZOOM,
                modifier = Modifier.widthIn(min = KeelSpacing.minTouch).heightIn(min = KeelSpacing.minTouch)
                    .semantics { contentDescription = incDesc }
            ) { Text(text = "+") }
        }
    }
}
