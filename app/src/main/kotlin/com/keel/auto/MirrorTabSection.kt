package com.keel.auto

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.input.VirtualCursorState
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorTelemetry
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.feature.browser.BrowserUiState
import com.keel.auto.feature.mediaplayer.MediaPlayerUiState
import kotlinx.coroutines.flow.StateFlow

private val COMPACT_WIDTH_BREAKPOINT = 600.dp
private val NAV_ICON_SIZE = 24.dp
private val HEADER_LOGO_CONTAINER_SIZE = 36.dp
private val HEADER_LOGO_SIZE = 24.dp
private val MIRROR_CTA_HEIGHT = 50.dp
private val MIRROR_CTA_ICON_SIZE = 20.dp

internal enum class KeelTab(@StringRes val labelRes: Int, @DrawableRes val iconRes: Int) {
    HOME(R.string.tab_home, R.drawable.ic_ui_home),
    MIRROR(R.string.tab_mirror, R.drawable.ic_ui_mirror),
    MEDIA(R.string.tab_media, R.drawable.ic_ui_media),
    BROWSER(R.string.tab_browser, R.drawable.ic_ui_browser)
}

internal data class MirrorControlActions(
    val onStartMirroring: () -> Unit,
    val onStopMirroring: () -> Unit,
    val onEnableAccessibility: () -> Unit,
    val onRequestOverlay: () -> Unit,
    val onOpenCarLauncher: () -> Unit,
    val onToggleFloatingDock: () -> Unit,
    val onSetAutoResumeEnabled: (Boolean) -> Unit,
    val sourceActions: SourceControlActions,
    val mirrorProActions: MirrorProActions? = null,
    val onRequestNotifications: () -> Unit = {},
    val onSetDynamicColorEnabled: (Boolean) -> Unit = {}
)

internal data class PermissionSnapshot(val overlayGranted: Boolean = false, val notificationGranted: Boolean = true)

internal data class MainTabFlows(
    val sessionState: StateFlow<MirroringSessionState>,
    val transformSnapshot: StateFlow<TransformSnapshot>,
    val accessibilityEnabled: StateFlow<Boolean>,
    val forceLandscapeActive: StateFlow<Boolean>,
    val floatingDockActive: StateFlow<Boolean>,
    val activeSourceMode: StateFlow<CarVideoSourceMode>,
    val cursorState: StateFlow<VirtualCursorState>,
    val renderQuality: StateFlow<MirrorRenderQuality>,
    val mirrorTelemetry: StateFlow<MirrorTelemetry>,
    val autoResumeEnabled: StateFlow<Boolean>,
    val permissions: StateFlow<PermissionSnapshot>,
    val mediaPlayerStateProvider: () -> StateFlow<MediaPlayerUiState>,
    val browserStateProvider: () -> StateFlow<BrowserUiState>,
    val requestedTabIndex: StateFlow<Int?>? = null,
    val bookmarksTransferStatus: StateFlow<String?>? = null,
    val mirrorProFlows: MirrorProFlows? = null,
    val dynamicColorEnabled: StateFlow<Boolean>? = null
)

internal data class MainTabActions(
    val mirrorActions: MirrorControlActions,
    val mediaActions: MediaTabActions,
    val browserActions: BrowserTabActions
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MainTabbedScreen(
    flows: MainTabFlows,
    actions: MainTabActions,
    onRequestedTabConsumed: () -> Unit = {},
    initialTabIndex: Int = 0
) {
    var selectedTabIndex by rememberSaveable { mutableIntStateOf(initialTabIndex) }
    val tabs = KeelTab.entries
    val requestedTab = flows.requestedTabIndex?.collectAsState()?.value
    val sessionState by flows.sessionState.collectAsState()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    LaunchedEffect(requestedTab) {
        if (requestedTab != null && requestedTab in tabs.indices) {
            selectedTabIndex = requestedTab
            onRequestedTabConsumed()
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isCompact = maxWidth < COMPACT_WIDTH_BREAKPOINT
        Scaffold(
            modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                AppTopHeader(
                    selectedTab = tabs[selectedTabIndex],
                    sessionState = sessionState,
                    scrollBehavior = scrollBehavior
                )
            },
            bottomBar = {
                if (isCompact) {
                    KeelBottomNavBar(
                        tabs = tabs,
                        selectedIndex = selectedTabIndex,
                        onSelect = { selectedTabIndex = it }
                    )
                }
            }
        ) { innerPadding ->
            AdaptiveTabContent(
                isCompact = isCompact,
                tabs = tabs,
                selectedTabIndex = selectedTabIndex,
                onSelectTab = { selectedTabIndex = it },
                flows = flows,
                actions = actions,
                modifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding)
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun AdaptiveTabContent(
    isCompact: Boolean,
    tabs: List<KeelTab>,
    selectedTabIndex: Int,
    onSelectTab: (Int) -> Unit,
    flows: MainTabFlows,
    actions: MainTabActions,
    modifier: Modifier = Modifier
) {
    if (isCompact) {
        AnimatedTabBody(
            tab = tabs[selectedTabIndex],
            flows = flows,
            actions = actions,
            modifier = modifier
        )
    } else {
        Row(modifier = modifier) {
            KeelNavRail(
                tabs = tabs,
                selectedIndex = selectedTabIndex,
                onSelect = onSelectTab
            )
            AnimatedTabBody(
                tab = tabs[selectedTabIndex],
                flows = flows,
                actions = actions,
                modifier = Modifier.weight(1f).fillMaxSize()
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppTopHeader(
    selectedTab: KeelTab,
    sessionState: MirroringSessionState,
    scrollBehavior: TopAppBarScrollBehavior
) {
    val (pillLabelRes, pillTone) = when (sessionState) {
        is MirroringSessionState.Active -> R.string.status_pill_mirror_active to KeelTone.Success
        MirroringSessionState.Starting -> R.string.status_pill_mirror_starting to KeelTone.Accent
        MirroringSessionState.WaitingConsent -> R.string.status_pill_mirror_ready to KeelTone.Neutral
        is MirroringSessionState.Error -> R.string.status_pill_mirror_error to KeelTone.Danger
    }
    val showTopPill = selectedTab != KeelTab.HOME ||
        sessionState is MirroringSessionState.Active ||
        sessionState is MirroringSessionState.Error
    TopAppBar(
        scrollBehavior = scrollBehavior,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            titleContentColor = MaterialTheme.colorScheme.onBackground
        ),
        title = {
            if (selectedTab == KeelTab.HOME) {
                AppTopHeaderBrand()
            } else {
                Text(
                    text = stringResource(selectedTab.labelRes),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        },
        actions = {
            if (showTopPill) {
                KeelStatusPill(
                    label = stringResource(pillLabelRes),
                    tone = pillTone,
                    modifier = Modifier.padding(end = KeelSpacing.md)
                )
            }
        }
    )
}

@Composable
private fun AppTopHeaderBrand() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md)
    ) {
        Box(
            modifier = Modifier
                .size(HEADER_LOGO_CONTAINER_SIZE)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_keel_auto_logo),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(HEADER_LOGO_SIZE)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.app_header_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun KeelBottomNavBar(tabs: List<KeelTab>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    val haptic = LocalHapticFeedback.current
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp
    ) {
        tabs.forEachIndexed { index, tab ->
            NavigationBarItem(
                selected = selectedIndex == index,
                onClick = {
                    if (selectedIndex != index) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    onSelect(index)
                },
                icon = {
                    Icon(
                        painter = painterResource(tab.iconRes),
                        contentDescription = null,
                        // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: 24dp icon inside 80dp NavigationBarItem
                        modifier = Modifier.size(NAV_ICON_SIZE)
                    )
                },
                label = {
                    Text(
                        text = stringResource(tab.labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
    }
}

@Composable
private fun KeelNavRail(tabs: List<KeelTab>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    val haptic = LocalHapticFeedback.current
    NavigationRail(
        modifier = Modifier.fillMaxHeight(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        tabs.forEachIndexed { index, tab ->
            NavigationRailItem(
                selected = selectedIndex == index,
                onClick = {
                    if (selectedIndex != index) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    onSelect(index)
                },
                icon = {
                    Icon(
                        painter = painterResource(tab.iconRes),
                        contentDescription = null,
                        // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: 24dp icon inside NavigationRailItem
                        modifier = Modifier.size(NAV_ICON_SIZE)
                    )
                },
                label = {
                    Text(
                        text = stringResource(tab.labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationRailItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.onSurface,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            )
        }
    }
}

@Composable
private fun AnimatedTabBody(tab: KeelTab, flows: MainTabFlows, actions: MainTabActions, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = tab,
        modifier = modifier,
        transitionSpec = {
            fadeIn(KeelMotionSpecs.effectFast()) togetherWith fadeOut(KeelMotionSpecs.effectFast())
        },
        label = "keel_tab_crossfade"
    ) { activeTab ->
        when (activeTab) {
            KeelTab.HOME -> DashboardTabSection(flows = flows, actions = actions.mirrorActions)
            KeelTab.MIRROR -> MirrorLazyTabContent(flows = flows, actions = actions.mirrorActions)
            KeelTab.MEDIA -> MediaTabSection(
                mediaStateProvider = flows.mediaPlayerStateProvider,
                actions = actions.mediaActions,
                activeSourceMode = flows.activeSourceMode,
                onActivateMediaMode = {
                    actions.mirrorActions.sourceActions.onSelectSourceMode(CarVideoSourceMode.MEDIA_PLAYER)
                }
            )
            KeelTab.BROWSER -> BrowserTabSection(
                browserStateProvider = flows.browserStateProvider,
                actions = actions.browserActions,
                bookmarksTransferStatus = flows.bookmarksTransferStatus,
                activeSourceMode = flows.activeSourceMode,
                onActivateBrowserMode = {
                    actions.mirrorActions.sourceActions.onSelectSourceMode(CarVideoSourceMode.WEB_BROWSER)
                },
                cursorState = flows.cursorState,
                onToggleCursorMode = actions.mirrorActions.sourceActions.onToggleCursorMode
            )
        }
    }
}

@Composable
internal fun rememberMirrorControlUiState(flows: MainTabFlows): MirrorControlUiState {
    val sessionState by flows.sessionState.collectAsState()
    val snapshot by flows.transformSnapshot.collectAsState()
    val accessibilityEnabled by flows.accessibilityEnabled.collectAsState()
    val forceLandscape by flows.forceLandscapeActive.collectAsState()
    val floatingDock by flows.floatingDockActive.collectAsState()
    val activeSourceMode by flows.activeSourceMode.collectAsState()
    val cursorState by flows.cursorState.collectAsState()
    val renderQuality by flows.renderQuality.collectAsState()
    val autoResumeEnabled by flows.autoResumeEnabled.collectAsState()
    val permissions by flows.permissions.collectAsState()
    return MirrorControlStateMapper.map(
        sessionState = sessionState,
        snapshot = snapshot,
        accessibilityEnabled = accessibilityEnabled,
        overlayPermissionGranted = permissions.overlayGranted,
        notificationPermissionGranted = permissions.notificationGranted,
        isForceLandscape = forceLandscape,
        isFloatingDockEnabled = floatingDock,
        activeSourceMode = activeSourceMode,
        cursorModeEnabled = cursorState.enabled,
        renderQuality = renderQuality,
        autoResumeEnabled = autoResumeEnabled
    )
}

@Composable
private fun MirrorLazyTabContent(flows: MainTabFlows, actions: MirrorControlActions) {
    val uiState = rememberMirrorControlUiState(flows)
    val proFlows = flows.mirrorProFlows
    val proActions = actions.mirrorProActions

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
        if (uiState.activeSourceMode != CarVideoSourceMode.SCREEN_MIRROR) {
            item(key = "mirror_mode_banner", contentType = "banner") {
                ActiveModeBanner(
                    activeMode = uiState.activeSourceMode,
                    targetMode = CarVideoSourceMode.SCREEN_MIRROR,
                    onActivateMode = { actions.sourceActions.onSelectSourceMode(CarVideoSourceMode.SCREEN_MIRROR) }
                )
            }
        }
        item(key = "mirror_session_compact", contentType = "hero") {
            MirrorSessionCompactCard(
                uiState = uiState,
                onStartMirroring = actions.onStartMirroring,
                onStopMirroring = actions.onStopMirroring
            )
        }
        item(key = "mirror_cursor", contentType = "cursor") {
            VirtualCursorCard(
                cursorEnabled = uiState.cursorModeEnabled,
                allowLongPress = true,
                onToggleCursor = actions.sourceActions.onToggleCursorMode,
                onLongPressCursor = actions.sourceActions.onTriggerCursorLongPress
            )
        }
        if (proFlows != null && proActions != null) {
            item(key = "mirror_pro_controls", contentType = "settings") {
                MirrorProSettingsCard(
                    flows = proFlows,
                    actions = proActions
                )
            }
        }
    }
}

@Composable
private fun MirrorSessionCompactCard(
    uiState: MirrorControlUiState,
    onStartMirroring: () -> Unit,
    onStopMirroring: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val (pillLabelRes, pillTone, subtitle) = mirrorSessionBadgeAndSubtitle(uiState)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(KeelSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(KeelSpacing.md)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(KeelSpacing.sm)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(KeelSpacing.xs)) {
                    Text(
                        text = stringResource(R.string.mirror_status_section_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.tabularNums(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                KeelStatusPill(label = stringResource(pillLabelRes), tone = pillTone)
            }
            MirrorCompactSessionAction(
                uiState = uiState,
                onStartMirroring = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onStartMirroring()
                },
                onStopMirroring = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onStopMirroring()
                }
            )
        }
    }
}

@Composable
private fun mirrorSessionBadgeAndSubtitle(uiState: MirrorControlUiState): Triple<Int, KeelTone, String> =
    when (uiState) {
        is MirrorControlUiState.Active -> Triple(
            R.string.status_pill_mirror_active,
            KeelTone.Success,
            stringResource(R.string.mirror_resolution_format, uiState.captureWidth, uiState.captureHeight)
        )
        is MirrorControlUiState.Loading -> Triple(
            R.string.status_pill_mirror_starting,
            KeelTone.Accent,
            stringResource(R.string.mirror_loading_description)
        )
        is MirrorControlUiState.Ready -> Triple(
            R.string.status_pill_mirror_ready,
            KeelTone.Neutral,
            stringResource(R.string.mirror_ready_description)
        )
        is MirrorControlUiState.Error -> Triple(
            R.string.status_pill_mirror_error,
            KeelTone.Danger,
            uiState.message
        )
    }

@Composable
private fun MirrorCompactSessionAction(
    uiState: MirrorControlUiState,
    onStartMirroring: () -> Unit,
    onStopMirroring: () -> Unit
) {
    if (uiState is MirrorControlUiState.Loading) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(KeelSpacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(MIRROR_CTA_ICON_SIZE),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = stringResource(R.string.mirror_loading_description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }
    val (ctaRes, iconRes, onClick) = when (uiState) {
        is MirrorControlUiState.Active -> Triple(R.string.mirror_cta_stop, R.drawable.ic_ui_close, onStopMirroring)
        is MirrorControlUiState.Error -> Triple(R.string.mirror_cta_retry, R.drawable.ic_ui_refresh, onStartMirroring)
        else -> Triple(R.string.mirror_cta_start, R.drawable.ic_ui_play, onStartMirroring)
    }
    val colors = if (uiState is MirrorControlUiState.Active) {
        ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer
        )
    } else {
        ButtonDefaults.buttonColors()
    }
    Button(
        onClick = onClick,
        shape = CircleShape,
        colors = colors,
        modifier = Modifier.fillMaxWidth().heightIn(min = MIRROR_CTA_HEIGHT)
    ) {
        // @ui-craft-allow MOBILE_TOUCH_TARGET_TOO_SMALL: leading icon inside 50dp Button
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(MIRROR_CTA_ICON_SIZE)
        )
        Spacer(modifier = Modifier.width(KeelSpacing.sm))
        Text(text = stringResource(ctaRes), style = MaterialTheme.typography.titleSmall)
    }
}
