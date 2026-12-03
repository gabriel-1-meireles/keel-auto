package com.keel.auto

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import com.keel.auto.feature.launcher.LauncherScreen
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Phone onboarding, permission orchestration, share-to-car routing, and tabbed multi-source control activity. */
class MainActivity : ComponentActivity() {
    private val permissionSnapshot = MutableStateFlow(PermissionSnapshot())
    private val dndPolicyGranted = MutableStateFlow(false)
    private val requestedTabIndex = MutableStateFlow<Int?>(null)
    private val bookmarksTransferStatus = MutableStateFlow<String?>(null)
    private val ioExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "keel-main-io").apply { isDaemon = true }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
            (application as? KeelAutoApplication)?.startMirroring()
        }

    private val notificationOnlyLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
        }

    private val exportBookmarksLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(JSON_MIME_TYPE)) { uri ->
            if (uri != null) {
                exportBookmarksToUri(uri)
            }
        }

    private val importBookmarksLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                importBookmarksFromUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissions()
        val app = application as? KeelAutoApplication
        handleIncomingLinkIntent(intent, app)
        setContent {
            val dynamicColorEnabled = app?.dynamicColorEnabled?.collectAsState()?.value ?: false
            KeelAutoTheme(dynamicColor = dynamicColorEnabled) {
                if (app != null) RenderAppControlScreen(app) else LauncherScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingLinkIntent(intent, application as? KeelAutoApplication)
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    override fun onDestroy() {
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    @Composable
    private fun RenderAppControlScreen(app: KeelAutoApplication) {
        val flows = remember(app) {
            MainTabFlows(
                sessionState = app.mirroringSessionState,
                transformSnapshot = app.transformSnapshot,
                accessibilityEnabled = app.accessibilityEnabled,
                forceLandscapeActive = app.forceLandscapeActive,
                floatingDockActive = app.floatingDockActive,
                activeSourceMode = app.activeSourceMode,
                cursorState = app.cursorState,
                renderQuality = app.renderQuality,
                mirrorTelemetry = app.mirrorTelemetry,
                autoResumeEnabled = app.autoResumeEnabled,
                dynamicColorEnabled = app.dynamicColorEnabled,
                permissions = permissionSnapshot.asStateFlow(),
                mediaPlayerStateProvider = { app.mediaPlayerState },
                browserStateProvider = { app.browserState },
                requestedTabIndex = requestedTabIndex.asStateFlow(),
                bookmarksTransferStatus = bookmarksTransferStatus.asStateFlow(),
                mirrorProFlows =
                MirrorProFlows(
                    visualConfig = app.mirrorVisualConfig,
                    nextTapLongPressArmed = app.nextTapLongPressArmed,
                    globalDimmerActive = app.globalDimmerActive,
                    autoDndEnabled = app.autoDndEnabled,
                    captureMode = app.captureMode,
                    dndPolicyGranted = dndPolicyGranted.asStateFlow()
                )
            )
        }
        val actions = remember(app) {
            MainTabActions(
                mirrorActions = buildMirrorActions(app),
                mediaActions = buildMediaActions(app),
                browserActions = buildBrowserActions(app)
            )
        }
        MainTabbedScreen(
            flows = flows,
            actions = actions,
            onRequestedTabConsumed = { requestedTabIndex.value = null }
        )
    }

    private fun buildMirrorActions(app: KeelAutoApplication) = MirrorControlActions(
        onStartMirroring = { requestMirroringWithNotificationPermission(app) },
        onStopMirroring = { app.stopMirroring() },
        onEnableAccessibility = { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) },
        onRequestOverlay = { openSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, includePackageUri = true) },
        onRequestNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationOnlyLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        },
        onOpenCarLauncher = { app.openCarLauncher() },
        onToggleFloatingDock = { app.toggleFloatingDock() },
        onSetAutoResumeEnabled = app::setAutoResumeEnabled,
        onSetDynamicColorEnabled = app::setDynamicColorEnabled,
        sourceActions = SourceControlActions(
            onSelectSourceMode = app::selectSourceMode,
            onSelectRenderQuality = app::setRenderQuality,
            onToggleCursorMode = { app.toggleCursorMode() },
            onTriggerCursorLongPress = { app.triggerCursorLongPress() }
        ),
        mirrorProActions = buildMirrorProActions(app, ::refreshPermissions)
    )

    private fun buildMediaActions(app: KeelAutoApplication) = MediaTabActions(
        onPlayMediaUri = { uri -> app.playMediaUri(uri) },
        onImportM3uUrl = app::importM3uFromUrl,
        onImportM3uContentUri = app::importM3uFromContentUri,
        onAddLocalMediaUri = { uri -> app.addLocalMediaUri(uri) },
        onSelectCatalogItem = { id -> app.selectMediaItem(id) },
        onToggleFavorite = { id -> app.toggleMediaFavorite(id) },
        onRemoveCatalogItem = { id -> app.removeMediaItem(id) },
        onCyclePlaybackSpeed = { app.cycleMediaPlaybackSpeed() },
        onSelectAudioTrack = { trackId -> app.selectMediaAudioTrack(trackId) },
        onSelectSubtitleTrack = { trackId -> app.selectMediaSubtitleTrack(trackId) },
        onRefreshM3uSubscriptions = app::refreshMediaSubscriptions,
        onTogglePlayPause = { app.provideMediaPlayerController().togglePlayPause() },
        onPreviousTrack = { app.provideMediaPlayerController().previous() },
        onNextTrack = { app.provideMediaPlayerController().next() },
        onSeekBy = { deltaMs -> app.provideMediaPlayerController().seekBy(deltaMs) },
        onCreatePlaylist = { req, cb -> app.provideMediaPlayerController().createPlaylist(req, cb) },
        onImportLocalPlaylist = { name, uri, ua, ref, cb ->
            app.provideMediaPlayerController().importLocalPlaylist(name, uri, ua, ref, cb)
        },
        onUpdatePlaylist = { req, cb -> app.provideMediaPlayerController().updatePlaylist(req, cb) },
        onSetPlaylistEnabled = { id, enabled -> app.provideMediaPlayerController().setPlaylistEnabled(id, enabled) },
        onSetPlaylistHiddenGroups = { id, groups ->
            app.provideMediaPlayerController().setPlaylistHiddenGroups(id, groups)
        },
        onLoadPlaylistGroups = { id, cb -> app.provideMediaPlayerController().loadPlaylistGroups(id, cb) },
        onRefreshPlaylist = { id -> app.provideMediaPlayerController().refreshPlaylist(id) },
        onRefreshAllPlaylists = { app.provideMediaPlayerController().refreshAllPlaylists() },
        onDeletePlaylist = { id -> app.provideMediaPlayerController().deletePlaylist(id) },
        onQueryCatalog = { filter, cb -> app.provideMediaPlayerController().queryCatalogAsync(filter, cb) },
        onSetPreferSoftwareVideoDecoder = { enabled -> app.setMediaSoftwareDecoderEnabled(enabled) }
    )

    private fun buildBrowserActions(app: KeelAutoApplication): BrowserTabActions = BrowserTabActions(
        onLoadBrowserUrl = { url -> app.loadBrowserUrl(url) },
        onAddCurrentBookmark = app::addCurrentBrowserBookmark,
        onRemoveBookmark = { id -> app.removeBrowserBookmark(id) },
        onSetTextZoom = app::setBrowserTextZoom,
        onToggleDesktopMode = app::toggleBrowserDesktopMode,
        onToggleAdBlock = app::toggleBrowserAdBlock,
        onToggleCookieBannerBlock = { app.provideBrowserController().toggleCookieBannerBlock() },
        onToggleBackgroundAudio = { app.provideBrowserController().toggleBackgroundAudio() },
        onToggleEcoMode = { app.toggleBrowserEcoMode() },
        onTogglePrivateMode = { app.provideBrowserController().togglePrivateMode() },
        onSelectSearchEngine = app::setBrowserSearchEngine,
        onClearHistory = app::clearBrowserHistory,
        onClearBrowsingData = { target -> app.provideBrowserController().clearBrowsingData(target) },
        onToggleHostAllowlist = { host -> app.provideBrowserController().toggleHostAdBlockAllowlist(host) },
        onSaveSiteOverride = { host -> app.provideBrowserController().saveSiteOverrideForCurrentPage(host) },
        onRemoveSiteOverride = { host -> app.provideBrowserController().removeSiteOverride(host) },
        onUpdateBookmark = { id, title, url -> app.provideBrowserController().updateBookmark(id, title, url) },
        onMoveBookmark = { id, delta -> app.provideBrowserController().moveBookmark(id, delta) },
        onExportBookmarks = { exportBookmarksLauncher.launch(DEFAULT_EXPORT_FILENAME) },
        onImportBookmarks = { importBookmarksLauncher.launch(arrayOf(JSON_MIME_TYPE, TEXT_PLAIN_MIME)) },
        onCreateTab = { app.provideBrowserController().createTab() },
        onSwitchTab = { tabId -> app.provideBrowserController().switchTab(tabId) },
        onCloseTab = { tabId -> app.provideBrowserController().closeTab(tabId) },
        onGoBack = { app.provideBrowserController().goBack() },
        onGoForward = { app.provideBrowserController().goForward() },
        onReload = { app.provideBrowserController().reload() },
        onStopLoading = { app.provideBrowserController().stopLoading() },
        onOpenSpeedDial = { app.provideBrowserController().openSpeedDial() },
        onOpenDetectedStream = { app.openDetectedBrowserStreamInMediaPlayer() },
        onSubmitRemoteInput = { text, submit -> app.provideBrowserController().submitInputText(text, submit) },
        onDismissRemoteInput = { app.provideBrowserController().dismissInputRequest() }
    )

    private fun handleIncomingLinkIntent(incoming: Intent?, app: KeelAutoApplication?) {
        if (incoming == null || app == null) return
        val extracted =
            SharedLinkExtractor.extractFromIntentData(
                action = incoming.action,
                dataUri = incoming.dataString,
                sharedText = incoming.getStringExtra(Intent.EXTRA_TEXT)
            )
        if (extracted != null && app.loadBrowserUrl(extracted)) {
            requestedTabIndex.value = BROWSER_TAB_INDEX
        }
    }

    private fun exportBookmarksToUri(uri: Uri) {
        val app = application as? KeelAutoApplication ?: return
        val json = app.provideBrowserController().exportBookmarksJson()
        ioExecutor.execute {
            val exported =
                try {
                    contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(json.toByteArray(Charsets.UTF_8))
                    } != null
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            if (exported) {
                bookmarksTransferStatus.value = getString(R.string.browser_bookmarks_export_success)
            }
        }
    }

    private fun importBookmarksFromUri(uri: Uri) {
        val app = application as? KeelAutoApplication ?: return
        ioExecutor.execute {
            val rawJson =
                try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        readBoundedUtf8(stream, MAX_BOOKMARK_IMPORT_BYTES)
                    }
                } catch (_: IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            val count = rawJson?.let { app.provideBrowserController().importBookmarksJson(it) } ?: -1
            bookmarksTransferStatus.value =
                if (count > 0) {
                    getString(R.string.browser_bookmarks_import_success, count)
                } else {
                    getString(R.string.browser_bookmarks_import_empty)
                }
        }
    }

    private fun refreshPermissions() {
        val overlayGranted = Settings.canDrawOverlays(this)
        val notificationGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        permissionSnapshot.value = PermissionSnapshot(overlayGranted, notificationGranted)
        val app = application as? KeelAutoApplication
        dndPolicyGranted.value = app?.mirrorProCoordinator?.hasDndPolicyAccess() == true
    }

    private fun openSettings(action: String, includePackageUri: Boolean = false) {
        val uri = if (includePackageUri) Uri.parse("package:$packageName") else null
        startActivity(Intent(action, uri))
    }

    private fun requestMirroringWithNotificationPermission(app: KeelAutoApplication) {
        val requiresPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (requiresPermission) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            app.startMirroring()
        }
    }

    private companion object {
        const val BROWSER_TAB_INDEX = 3
        const val JSON_MIME_TYPE = "application/json"
        const val TEXT_PLAIN_MIME = "text/plain"
        const val DEFAULT_EXPORT_FILENAME = "keel-auto-bookmarks.json"
        const val MAX_BOOKMARK_IMPORT_BYTES = 512 * 1024
    }
}

private const val IO_BUFFER_BYTES = 8 * 1024

private fun buildMirrorProActions(app: KeelAutoApplication, onRefreshPermissions: () -> Unit) = MirrorProActions(
    onTogglePrivacyCurtain = { app.mirrorProCoordinator.togglePrivacyCurtain() },
    onArmNextTapLongPress = { app.mirrorProCoordinator.armNextTapLongPress() },
    onSelectCaptureMode = { app.mirrorProCoordinator.setCaptureMode(it) },
    onSetGlobalDimmer = { app.mirrorProCoordinator.setGlobalDimmerEnabled(it) },
    onSetAutoDnd = {
        app.mirrorProCoordinator.setAutoDndEnabled(it)
        onRefreshPermissions()
    },
    onOpenDndSettings = { app.openDndPolicySettings() },
    onSetCropSystemBars = { app.mirrorProCoordinator.setCropSystemBars(it) },
    onSetNightFilter = { app.mirrorProCoordinator.setNightFilterEnabled(it) },
    onSetAmbientPillarbox = { app.mirrorProCoordinator.setAmbientPillarboxEnabled(it) },
    onSetThermalEco = { app.mirrorProCoordinator.setThermalEcoEnabled(it) },
    onSelectFpsCap = { app.mirrorProCoordinator.setFpsCap(it) },
    onSelectRotation = { app.mirrorProCoordinator.setRotation(it) },
    onSelectOverscanPercent = { app.mirrorProCoordinator.setOverscanPercent(it) },
    onSelectViewportMode = { app.mirrorProCoordinator.setViewportMode(it) },
    onSelectBrightnessBoost = { app.mirrorProCoordinator.setBrightnessBoost(it) }
)

private fun readBoundedUtf8(stream: InputStream, maxBytes: Int): String? {
    val buffer = ByteArray(IO_BUFFER_BYTES)
    val out = ByteArrayOutputStream()
    var total = 0
    var exceeded = false
    while (!exceeded) {
        val read = stream.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) {
            exceeded = true
        } else {
            out.write(buffer, 0, read)
        }
    }
    return if (exceeded) null else out.toString(Charsets.UTF_8.name())
}
