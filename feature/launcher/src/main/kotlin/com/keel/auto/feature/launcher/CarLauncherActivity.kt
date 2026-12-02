package com.keel.auto.feature.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Landscape-locked car launcher host displaying installed apps, favorites, search,
 * per-app display profiles, and overlay controls (1x1 force-landscape & floating dock).
 */
class CarLauncherActivity : ComponentActivity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val catalogState = MutableStateFlow(LauncherUiState(isLoading = true))

    private lateinit var repository: AppCatalogRepository
    private lateinit var iconLoader: LauncherIconLoader
    private lateinit var overlayManager: OverlayManager
    private var ownsOverlayManager: Boolean = false
    private var hasLoadedCatalog: Boolean = false
    private var needsCatalogRefresh: Boolean = true
    private var isPackageReceiverRegistered: Boolean = false
    private var catalogRefreshJob: Job? = null

    private val packageChangeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                if (
                    action != Intent.ACTION_PACKAGE_ADDED &&
                    action != Intent.ACTION_PACKAGE_REMOVED &&
                    action != Intent.ACTION_PACKAGE_CHANGED
                ) {
                    return
                }
                val packageName = intent.data?.schemeSpecificPart
                repository.invalidateCatalogCache(packageName)
                iconLoader.invalidatePackage(packageName)
                needsCatalogRefresh = true
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    refreshCatalog(forceRefresh = true)
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        initDependencies()

        val mergedUiState = createMergedUiState()
        setContent {
            LauncherTheme {
                val state by mergedUiState.collectAsState(initial = catalogState.value)
                LauncherScreen(
                    state = state,
                    modifier = Modifier.fillMaxSize(),
                    onSearchChange = ::handleSearchChange,
                    onAppClick = ::handleAppClick,
                    onToggleFavorite = ::handleToggleFavorite,
                    onToggleForceLandscape = {
                        toggleOverlay(overlayManager.isForceLandscapeActive.value, overlayManager::setForceLandscape)
                    },
                    onToggleDock = {
                        toggleOverlay(overlayManager.isFloatingDockActive.value, overlayManager::setFloatingDockEnabled)
                    },
                    onToggleScreenDim = ::handleToggleScreenDim,
                    onRetry = { refreshCatalog(forceRefresh = true) },
                    icons = iconLoader.icons,
                    onRequestIcon = iconLoader::request,
                    onEditProfile = ::handleEditProfile,
                    onSaveProfile = ::handleSaveProfile,
                    onDismissProfileEditor = {
                        catalogState.update { it.copy(editingApp = null, editingProfile = null) }
                    }
                )
            }
        }

        refreshCatalog(forceRefresh = false)
    }

    private fun initDependencies() {
        val profileApplier = applicationContext as? AppProfileApplier
        repository =
            AppCatalogRepository(
                context = applicationContext,
                onAppProfileResolved = { profile -> profileApplier?.applyAppProfile(profile.packageName) }
            )
        iconLoader = LauncherIconLoader(repository = repository, scope = activityScope)
        val sharedOverlay = (applicationContext as? OverlayManagerProvider)?.provideOverlayManager()
        ownsOverlayManager = sharedOverlay == null
        overlayManager =
            sharedOverlay ?: OverlayManager(
                context = this,
                onOpenLauncher = ::reopenLauncher,
                onToggleDimScreen = ::handleToggleScreenDim
            )
        val packageFilter =
            IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
        ContextCompat.registerReceiver(
            this,
            packageChangeReceiver,
            packageFilter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isPackageReceiverRegistered = true
    }

    private fun createMergedUiState(): Flow<LauncherUiState> = combine(
        catalogState,
        overlayManager.isForceLandscapeActive,
        overlayManager.isFloatingDockActive
    ) { current, forceLandscape, floatingDock ->
        current.copy(
            isForceLandscape = forceLandscape,
            isFloatingDockEnabled = floatingDock,
            hasOverlayPermission = overlayManager.canDrawOverlays()
        )
    }

    override fun onResume() {
        super.onResume()
        val hasOverlay = overlayManager.canDrawOverlays()
        if (needsCatalogRefresh || !hasLoadedCatalog) {
            catalogState.update { it.copy(hasOverlayPermission = hasOverlay) }
            refreshCatalog(forceRefresh = false)
        } else {
            activityScope.launch {
                val profiles = withContext(Dispatchers.IO) { repository.getAllProfiles() }
                catalogState.update {
                    it.copy(
                        hasOverlayPermission = hasOverlay,
                        appProfiles = profiles
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        if (isPackageReceiverRegistered) {
            runCatching { unregisterReceiver(packageChangeReceiver) }
            isPackageReceiverRegistered = false
        }
        window.applyDimBrightness(dimmed = false)
        if (ownsOverlayManager) {
            overlayManager.release()
        }
        activityScope.cancel()
        super.onDestroy()
    }

    private fun refreshCatalog(forceRefresh: Boolean) {
        if (!forceRefresh && catalogRefreshJob?.isActive == true) {
            return
        }
        catalogRefreshJob?.cancel()
        needsCatalogRefresh = false
        catalogState.update { it.copy(isLoading = true, errorMessage = null) }
        iconLoader.resetUnavailable()
        catalogRefreshJob =
            activityScope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        repository.loadApps(forceRefresh = forceRefresh) to repository.getAllProfiles()
                    }
                }.onSuccess { (loadedApps, loadedProfiles) ->
                    hasLoadedCatalog = true
                    catalogState.update { current ->
                        val favorites = loadedApps.filter { it.isFavorite }.mapTo(mutableSetOf()) { it.packageName }
                        val visible = LauncherStateReducer.buildCatalog(loadedApps, favorites, current.searchQuery)
                        current.copy(
                            allApps = loadedApps,
                            visibleApps = visible,
                            isLoading = false,
                            errorMessage = null,
                            hasOverlayPermission = overlayManager.canDrawOverlays(),
                            appProfiles = loadedProfiles
                        )
                    }
                    iconLoader.retainInstalledPackages(loadedApps.mapTo(mutableSetOf()) { it.packageName })
                    iconLoader.preload(loadedApps)
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    needsCatalogRefresh = true
                    catalogState.update { current ->
                        current.copy(
                            isLoading = false,
                            errorMessage = error.message ?: "Falha ao carregar aplicativos."
                        )
                    }
                }
            }
    }

    private fun handleEditProfile(app: LaunchableApp) {
        val currentProfile =
            catalogState.value.appProfiles[app.packageName] ?: repository.getProfile(app.packageName)
        catalogState.update { it.copy(editingApp = app, editingProfile = currentProfile) }
    }

    private fun handleSaveProfile(profile: AppDisplayProfile) {
        repository.saveProfile(profile)
        val resolved = repository.getProfile(profile.packageName)
        catalogState.update { current ->
            current.copy(
                appProfiles = current.appProfiles + (resolved.packageName to resolved),
                editingApp = null,
                editingProfile = null
            )
        }
    }

    private fun handleSearchChange(query: String) {
        catalogState.update { current ->
            val favorites = current.allApps.filter { it.isFavorite }.mapTo(mutableSetOf()) { it.packageName }
            val visible = LauncherStateReducer.buildCatalog(current.allApps, favorites, query)
            current.copy(searchQuery = query, visibleApps = visible)
        }
    }

    private fun handleAppClick(app: LaunchableApp) {
        val launched = repository.launchApp(app.packageName)
        if (!launched) {
            catalogState.update { current ->
                current.copy(errorMessage = "Não foi possível abrir ${app.label}.")
            }
        }
    }

    private fun handleToggleFavorite(packageName: String) {
        val updatedFavorites = repository.toggleFavorite(packageName)
        catalogState.update { current ->
            val updatedAll = LauncherStateReducer.buildCatalog(current.allApps, updatedFavorites, "")
            val updatedVisible =
                LauncherStateReducer.buildCatalog(updatedAll, updatedFavorites, current.searchQuery)
            current.copy(allApps = updatedAll, visibleApps = updatedVisible)
        }
    }

    private fun toggleOverlay(isCurrentlyActive: Boolean, setter: (Boolean) -> Boolean) {
        if (!overlayManager.canDrawOverlays()) {
            val intent =
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            startActivity(intent)
        } else {
            setter(!isCurrentlyActive)
        }
    }

    private fun handleToggleScreenDim() {
        val nextDimmed = !catalogState.value.isScreenDimmed
        catalogState.update { it.copy(isScreenDimmed = nextDimmed) }
        window.applyDimBrightness(dimmed = nextDimmed)
    }

    private fun reopenLauncher() {
        val intent =
            Intent(this, CarLauncherActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
        startActivity(intent)
    }
}

private const val DIMMED_SCREEN_BRIGHTNESS = 0.01f

private fun Window.applyDimBrightness(dimmed: Boolean) {
    val targetBrightness =
        if (dimmed) {
            DIMMED_SCREEN_BRIGHTNESS
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    attributes = attributes.apply { screenBrightness = targetBrightness }
}

internal class LauncherIconLoader(
    private val repository: AppCatalogRepository,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val batchDelayMs: Long = ICON_BATCH_DELAY_MS
) {
    private val _icons = mutableStateMapOf<String, ImageBitmap>()
    val icons: Map<String, ImageBitmap> = _icons

    private val inFlight = mutableSetOf<String>()
    private val unavailable = mutableSetOf<String>()
    private val pendingUpdates = linkedMapOf<String, ImageBitmap>()
    private val insertionOrder = ArrayDeque<String>()
    private var flushJob: Job? = null

    fun resetUnavailable() {
        unavailable.clear()
    }

    fun invalidatePackage(packageName: String?) {
        val normalized = packageName?.trim().orEmpty()
        if (normalized.isEmpty()) {
            unavailable.clear()
            return
        }
        unavailable.remove(normalized)
        pendingUpdates.remove(normalized)
        _icons.remove(normalized)
        insertionOrder.remove(normalized)
    }

    fun retainInstalledPackages(installedPackages: Set<String>) {
        val staleKeys = _icons.keys.filter { !installedPackages.contains(it) }
        if (staleKeys.isNotEmpty()) {
            staleKeys.forEach { key ->
                _icons.remove(key)
                insertionOrder.remove(key)
            }
        }
        pendingUpdates.keys.retainAll(installedPackages)
    }

    fun preload(apps: List<LaunchableApp>) {
        val preloadPackages = apps.asSequence().take(INITIAL_ICON_PRELOAD_COUNT).map { it.packageName }.toList()
        val cachedHits = linkedMapOf<String, ImageBitmap>()
        val packagesToLoad = mutableListOf<String>()
        for (pkg in preloadPackages) {
            val cached = repository.getCachedAppIcon(pkg)
            if (cached != null) {
                if (!_icons.containsKey(pkg)) {
                    cachedHits[pkg] = cached
                }
            } else if (!inFlight.contains(pkg) && !unavailable.contains(pkg)) {
                packagesToLoad.add(pkg)
            }
        }
        if (cachedHits.isNotEmpty()) {
            applyIconBatch(cachedHits)
        }
        if (packagesToLoad.isNotEmpty()) {
            inFlight.addAll(packagesToLoad)
            scope.launch {
                val (loaded, failed) =
                    withContext(ioDispatcher) {
                        val loadedMap = linkedMapOf<String, ImageBitmap>()
                        val failedList = mutableListOf<String>()
                        for (pkg in packagesToLoad) {
                            val bitmap = repository.loadAppIcon(pkg)
                            if (bitmap != null) loadedMap[pkg] = bitmap else failedList.add(pkg)
                        }
                        loadedMap to failedList
                    }
                inFlight.removeAll(packagesToLoad.toSet())
                unavailable.addAll(failed)
                if (loaded.isNotEmpty()) {
                    applyIconBatch(loaded)
                }
            }
        }
    }

    fun request(packageName: String) {
        if (inFlight.contains(packageName) || unavailable.contains(packageName)) return
        val cached = repository.getCachedAppIcon(packageName)
        if (cached != null) {
            if (!_icons.containsKey(packageName) && !pendingUpdates.containsKey(packageName)) {
                enqueueIconUpdate(packageName, cached)
            }
            return
        }
        inFlight.add(packageName)
        scope.launch {
            val loaded = withContext(ioDispatcher) { repository.loadAppIcon(packageName) }
            inFlight.remove(packageName)
            if (loaded != null) enqueueIconUpdate(packageName, loaded) else unavailable.add(packageName)
        }
    }

    private fun enqueueIconUpdate(packageName: String, bitmap: ImageBitmap) {
        pendingUpdates[packageName] = bitmap
        if (flushJob?.isActive != true) {
            flushJob =
                scope.launch {
                    delay(batchDelayMs)
                    flushPendingUpdates()
                }
        }
    }

    private fun flushPendingUpdates() {
        if (pendingUpdates.isEmpty()) return
        val batch = LinkedHashMap(pendingUpdates)
        pendingUpdates.clear()
        applyIconBatch(batch)
    }

    private fun applyIconBatch(batch: Map<String, ImageBitmap>) {
        if (batch.isEmpty()) return
        _icons.putAll(batch)
        for (key in batch.keys) {
            insertionOrder.remove(key)
            insertionOrder.addLast(key)
        }
        while (_icons.size > MAX_DISPLAYED_ICONS && insertionOrder.isNotEmpty()) {
            val oldest = insertionOrder.removeFirst()
            if (!batch.containsKey(oldest)) {
                _icons.remove(oldest)
            }
        }
    }

    private companion object {
        const val INITIAL_ICON_PRELOAD_COUNT = 16
        const val MAX_DISPLAYED_ICONS = 64
        const val ICON_BATCH_DELAY_MS = 24L
    }
}
