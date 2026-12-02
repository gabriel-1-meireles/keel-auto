package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Internal coordinator for Room-backed catalog persistence, legacy M3U subscriptions compatibility,
 * managed IPTV playlists, and bounded watch-history resume positions.
 */
@Suppress("TooManyFunctions", "LongParameterList")
internal class MediaCatalogCoordinator(
    private val appContext: Context,
    private val catalogStore: MediaCatalogStore,
    private val repository: MediaCatalogRepository,
    private val uiState: MutableStateFlow<MediaPlayerUiState>,
    private val httpFetcher: (String, StreamHttpHeaders) -> String,
    useStreamingM3uFetch: Boolean,
    private val isReleased: () -> Boolean,
    private val resumePersistDispatcher: ((() -> Unit) -> Unit) = { task -> task() }
) {
    private val catalogLock = Any()
    private val resumeThrottler = MediaResumeThrottler()
    private val playlistCoordinator =
        IptvPlaylistCoordinator(
            appContext = appContext,
            repository = repository,
            httpFetcher = httpFetcher,
            useStreamingM3uFetch = useStreamingM3uFetch,
            isReleased = isReleased,
            onStateChanged = ::publishRepositorySnapshot
        )

    @Volatile
    private var catalogMutated = false

    @Volatile
    private var catalogCleared = false

    @Volatile
    private var subscriptionsMutated = false

    @Volatile
    private var _catalogItems: List<MediaSourceItem> = emptyList()

    var catalogItems: List<MediaSourceItem>
        get() = _catalogItems
        set(value) {
            catalogMutated = true
            _catalogItems = value
            repository.replaceStandaloneCatalog(value)
        }

    fun hydrateFromStore() {
        repository.migrateLegacyIfNeeded(catalogStore)
        val persistedCatalog = repository.queryVisibleChannels(CatalogQueryFilter(limit = UI_CATALOG_SNAPSHOT_LIMIT))
        val persistedSubscriptions = catalogStore.getM3uSubscriptions()
        synchronized(catalogLock) {
            if (isReleased()) return
            val nextCatalog =
                when {
                    catalogCleared -> _catalogItems
                    !catalogMutated -> {
                        if (persistedCatalog.isNotEmpty()) {
                            _catalogItems = persistedCatalog
                        }
                        persistedCatalog
                    }
                    persistedCatalog.isNotEmpty() -> {
                        val existingUris = _catalogItems.mapTo(HashSet()) { it.uri }
                        val merged = _catalogItems + persistedCatalog.filter { existingUris.add(it.uri) }
                        _catalogItems = merged
                        merged
                    }
                    else -> _catalogItems
                }
            val playlists = repository.getPlaylists()
            val nextSubs =
                if (subscriptionsMutated) {
                    uiState.value.m3uSubscriptions
                } else {
                    mergeSubscriptions(persistedSubscriptions, playlists)
                }
            val totalCount = repository.countVisibleChannels().coerceAtLeast(nextCatalog.size)
            val groups = repository.getVisibleGroupNames()
            if (nextCatalog.isNotEmpty() || nextSubs.isNotEmpty() || playlists.isNotEmpty()) {
                uiState.update { state ->
                    state.copy(
                        catalog = if (catalogCleared) state.catalog else nextCatalog,
                        m3uSubscriptions = nextSubs,
                        playlists = playlists,
                        totalCatalogCount = if (catalogCleared) 0 else totalCount,
                        visibleGroups = if (catalogCleared) emptyList() else groups
                    )
                }
            }
        }
    }

    fun createAndSyncPlaylist(request: PlaylistCreateRequest): PlaylistOperationResult =
        playlistCoordinator.createAndSyncPlaylist(request)

    fun importLocalFilePlaylist(
        name: String,
        uri: Uri,
        userAgent: String = "",
        referer: String = ""
    ): PlaylistOperationResult {
        takePersistablePermissionBestEffort(appContext, uri)
        return playlistCoordinator.importLocalFilePlaylist(name, uri, userAgent, referer)
    }

    fun updatePlaylist(request: PlaylistUpdateRequest): PlaylistOperationResult =
        playlistCoordinator.updatePlaylist(request)

    fun refreshPlaylist(playlistId: String): PlaylistOperationResult =
        playlistCoordinator.syncExistingPlaylist(playlistId)

    fun refreshAllPlaylists(onlyDue: Boolean = false): PlaylistOperationResult =
        playlistCoordinator.refreshRemotePlaylists(onlyDue = onlyDue)

    fun setPlaylistEnabled(playlistId: String, enabled: Boolean): Boolean =
        playlistCoordinator.setPlaylistEnabled(playlistId, enabled)

    fun setPlaylistHiddenGroups(playlistId: String, hiddenGroups: Set<String>): Boolean =
        playlistCoordinator.setPlaylistHiddenGroups(playlistId, hiddenGroups)

    fun deletePlaylist(playlistId: String): Boolean = playlistCoordinator.deletePlaylist(playlistId)

    fun getPlaylistGroups(playlistId: String): List<PlaylistGroupCount> = playlistCoordinator.getGroupCounts(playlistId)

    fun queryCatalog(filter: CatalogQueryFilter): List<MediaSourceItem> = repository.queryVisibleChannels(filter)

    fun getChannelById(itemId: String): MediaSourceItem? =
        repository.getChannelById(itemId) ?: catalogItems.firstOrNull { it.id == itemId }

    fun importM3uContent(content: String, category: MediaCategory): Int {
        val parsed =
            if (isReleased() || content.isBlank()) {
                emptyList()
            } else {
                M3uPlaylistParser.parse(content, defaultCategory = category)
            }
        if (parsed.isEmpty()) return 0
        return synchronized(catalogLock) {
            if (isReleased()) {
                0
            } else {
                val existingUris = catalogItems.mapTo(HashSet()) { it.uri }
                val uniqueNewItems =
                    parsed.filter { item ->
                        M3uPlaylistParser.isValidMediaUri(item.uri) && existingUris.add(item.uri)
                    }
                if (uniqueNewItems.isEmpty()) {
                    0
                } else {
                    repository.upsertStandaloneItems(uniqueNewItems)
                    val updated = catalogStore.saveCatalog(_catalogItems + uniqueNewItems)
                    _catalogItems = updated
                    publishRepositorySnapshot(playlistCoordinator.snapshotRefreshingIds())
                    uniqueNewItems.size
                }
            }
        }
    }

    fun readM3uFromContentUri(uri: Uri): Int = try {
        val parsed =
            appContext.contentResolver?.openInputStream(uri)?.use { stream ->
                IptvHttpFetcher.parseM3uFromStream(stream)
            }.orEmpty()
        if (parsed.isEmpty()) {
            0
        } else {
            val content =
                parsed.joinToString("\n") { "#EXTINF:-1 group-title=\"${it.groupTitle}\",${it.title}\n${it.uri}" }
            importM3uContent(content, MediaCategory.IPTV_STREAMS)
        }
    } catch (_: IOException) {
        0
    } catch (_: SecurityException) {
        0
    } catch (_: NullPointerException) {
        0
    }

    fun fetchAndImportM3uUrl(trimmedUrl: String, importFailedMessage: String): Pair<Int, String?> = try {
        val content = httpFetcher(trimmedUrl, StreamHttpHeaders())
        val parsedCount = M3uPlaylistParser.parse(content).size
        val addedCount = importM3uContent(content, MediaCategory.IPTV_STREAMS)
        synchronized(catalogLock) {
            if (!isReleased()) {
                subscriptionsMutated = true
                val updatedSubs =
                    catalogStore.upsertM3uSubscription(
                        M3uSubscription(
                            url = trimmedUrl,
                            lastUpdatedMs = System.currentTimeMillis(),
                            itemCount = parsedCount
                        )
                    )
                ensureManagedM3uPlaylistRecord(trimmedUrl, parsedCount)
                val playlists = repository.getPlaylists()
                uiState.update {
                    it.copy(
                        m3uSubscriptions = mergeSubscriptions(updatedSubs, playlists),
                        playlists = playlists
                    )
                }
            }
        }
        addedCount to null
    } catch (error: IOException) {
        0 to (error.localizedMessage ?: importFailedMessage)
    } catch (error: SecurityException) {
        0 to (error.localizedMessage ?: importFailedMessage)
    }

    fun snapshotSubscriptions(): List<M3uSubscription> = synchronized(catalogLock) {
        mergeSubscriptions(catalogStore.getM3uSubscriptions(), repository.getPlaylists())
    }

    fun refreshSubscriptions(subscriptions: List<M3uSubscription>, importFailedMessage: String): Pair<Int, String?> {
        var totalAdded = 0
        var firstError: String? = null
        val managedResult = playlistCoordinator.refreshRemotePlaylists(onlyDue = false)
        totalAdded += managedResult.addedCount
        firstError = managedResult.errorMessage

        val managedUrls = repository.getPlaylists().mapTo(HashSet()) { it.sourceUrl }
        val legacyOnly = subscriptions.filterNot { it.url in managedUrls }
        val updatedLegacy =
            legacyOnly.map { sub ->
                try {
                    val content = httpFetcher(sub.url, StreamHttpHeaders())
                    val parsedCount = M3uPlaylistParser.parse(content).size
                    totalAdded += importM3uContent(content, MediaCategory.IPTV_STREAMS)
                    sub.copy(lastUpdatedMs = System.currentTimeMillis(), itemCount = parsedCount)
                } catch (error: IOException) {
                    firstError = firstError ?: (error.localizedMessage ?: importFailedMessage)
                    sub
                } catch (error: SecurityException) {
                    firstError = firstError ?: (error.localizedMessage ?: importFailedMessage)
                    sub
                }
            }
        synchronized(catalogLock) {
            if (!isReleased()) {
                subscriptionsMutated = true
                val persisted = catalogStore.saveM3uSubscriptions(updatedLegacy)
                val playlists = repository.getPlaylists()
                uiState.update {
                    it.copy(
                        m3uSubscriptions = mergeSubscriptions(persisted, playlists),
                        playlists = playlists
                    )
                }
            }
        }
        return totalAdded to firstError
    }

    fun ensureLocalCatalogItem(uri: Uri, rawUri: String, title: String): String {
        takePersistablePermissionBestEffort(appContext, uri)
        val resolvedTitle = title.trim().ifEmpty { M3uPlaylistParser.fallbackTitleFromUri(rawUri) }
        return synchronized(catalogLock) {
            val existing = repository.getChannelByUri(rawUri) ?: catalogItems.firstOrNull { it.uri == rawUri }
            if (existing != null) {
                existing.id
            } else {
                val newItem =
                    MediaSourceItem(
                        id = M3uPlaylistParser.stableIdFor(rawUri),
                        title = resolvedTitle,
                        uri = rawUri,
                        category = MediaCategory.LOCAL_MEDIA,
                        groupTitle = ""
                    )
                repository.upsertStandaloneItems(listOf(newItem))
                val updated = catalogStore.saveCatalog(_catalogItems + newItem)
                _catalogItems = updated
                publishRepositorySnapshot(playlistCoordinator.snapshotRefreshingIds())
                newItem.id
            }
        }
    }

    fun toggleFavorite(itemId: String): Boolean {
        if (isReleased() || itemId.isBlank()) return false
        return synchronized(catalogLock) {
            val current = repository.getChannelById(itemId) ?: catalogItems.firstOrNull { it.id == itemId }
            if (current == null) {
                false
            } else {
                val nextCategory =
                    if (current.category == MediaCategory.FAVORITES) {
                        defaultCategoryForUri(current.uri)
                    } else {
                        MediaCategory.FAVORITES
                    }
                val toggled = current.copy(category = nextCategory)
                repository.updateChannelCategory(itemId, nextCategory)
                val idx = _catalogItems.indexOfFirst { it.id == itemId }
                if (idx >= 0) {
                    val mutable = _catalogItems.toMutableList()
                    mutable[idx] = toggled
                    _catalogItems = catalogStore.saveCatalog(mutable)
                }
                val refreshedCatalog =
                    repository.queryVisibleChannels(CatalogQueryFilter(limit = UI_CATALOG_SNAPSHOT_LIMIT))
                uiState.update { state ->
                    state.copy(
                        catalog = refreshedCatalog.ifEmpty { _catalogItems },
                        currentItem = if (state.currentItem?.id == itemId) toggled else state.currentItem,
                        queue = state.queue.map { if (it.id == itemId) toggled else it }
                    )
                }
                true
            }
        }
    }

    fun removeCatalogItem(itemId: String): Boolean {
        val canRemove = !isReleased() && itemId.isNotBlank()
        if (!canRemove) return false
        return synchronized(catalogLock) {
            val removedRepo = repository.removeChannel(itemId)
            val hadInMem = catalogItems.any { it.id == itemId }
            if (!removedRepo && !hadInMem) {
                false
            } else {
                if (hadInMem) {
                    _catalogItems = catalogStore.saveCatalog(_catalogItems.filterNot { it.id == itemId })
                }
                resumeThrottler.onCleared(itemId)
                catalogStore.clearResumePosition(itemId)
                publishRepositorySnapshot(playlistCoordinator.snapshotRefreshingIds())
                true
            }
        }
    }

    fun clearCatalog() {
        synchronized(catalogLock) {
            catalogCleared = true
            _catalogItems = emptyList()
            repository.clearAllChannels()
            catalogStore.clearCatalog()
            uiState.update { it.copy(catalog = emptyList(), totalCatalogCount = 0, visibleGroups = emptyList()) }
        }
    }

    fun getResumePosition(itemId: String): Long {
        val repoPos = repository.getResumePosition(itemId)
        return if (repoPos > 0L) repoPos else catalogStore.getResumePosition(itemId)
    }

    fun persistResumeIfEligible(
        item: MediaSourceItem?,
        positionMs: Long,
        durationMs: Long,
        isLive: Boolean,
        mode: MediaResumeThrottler.PersistMode = MediaResumeThrottler.PersistMode.THROTTLED
    ) {
        val targetItem = item ?: return
        val force = mode != MediaResumeThrottler.PersistMode.THROTTLED
        val op = resumeThrottler.evaluate(targetItem.id, positionMs, durationMs, isLive, force) ?: return
        val persistTask = {
            if (resumeThrottler.isLatest(op)) {
                when (op.action) {
                    MediaResumeThrottler.Action.SAVE -> {
                        repository.saveResumePosition(op.itemId, op.positionMs)
                        catalogStore.saveResumePosition(op.itemId, op.positionMs)
                    }
                    MediaResumeThrottler.Action.CLEAR -> {
                        repository.clearResumePosition(op.itemId)
                        catalogStore.clearResumePosition(op.itemId)
                    }
                }
                resumeThrottler.markCompleted(op)
            }
        }
        if (mode == MediaResumeThrottler.PersistMode.FORCE_SYNC) {
            persistTask()
        } else {
            resumePersistDispatcher(persistTask)
        }
    }

    fun confirmResumeOrClear(itemId: String, pendingPosMs: Long, durationMs: Long, isLive: Boolean): Boolean {
        val eligible =
            !isLive &&
                durationMs > 0L &&
                pendingPosMs > MediaPlayerController.MIN_RESUME_POSITION_MS &&
                pendingPosMs < (durationMs * MediaPlayerController.RESUME_MAX_FRACTION).toLong()
        if (!eligible) {
            resumeThrottler.onCleared(itemId)
            repository.clearResumePosition(itemId)
            catalogStore.clearResumePosition(itemId)
        }
        return eligible
    }

    private fun publishRepositorySnapshot(refreshingIds: Set<String>) {
        synchronized(catalogLock) {
            if (isReleased()) return
            val visibleCatalog = repository.queryVisibleChannels(CatalogQueryFilter(limit = UI_CATALOG_SNAPSHOT_LIMIT))
            val playlists =
                repository.getPlaylists().map { pl ->
                    pl.copy(isRefreshing = pl.id in refreshingIds)
                }
            val totalCount = repository.countVisibleChannels()
            val groups = repository.getVisibleGroupNames()
            val subs = mergeSubscriptions(catalogStore.getM3uSubscriptions(), playlists)
            catalogMutated = true
            catalogCleared = false
            _catalogItems = visibleCatalog
            uiState.update { state ->
                state.copy(
                    catalog = visibleCatalog,
                    playlists = playlists,
                    m3uSubscriptions = subs,
                    isRefreshingPlaylists = refreshingIds.isNotEmpty(),
                    totalCatalogCount = totalCount,
                    visibleGroups = groups
                )
            }
        }
    }

    private fun ensureManagedM3uPlaylistRecord(url: String, itemCount: Int) {
        val existing = repository.getPlaylists().firstOrNull { it.sourceUrl == url }
        if (existing != null) {
            repository.upsertPlaylist(
                existing.copy(itemCount = itemCount, lastUpdatedMs = System.currentTimeMillis(), lastError = null)
            )
        } else {
            val id = M3uPlaylistParser.stableIdFor("playlist:$url")
            repository.upsertPlaylist(
                IptvPlaylist(
                    id = id,
                    name = M3uPlaylistParser.fallbackTitleFromUri(url).ifBlank { "IPTV M3U" },
                    sourceType = PlaylistSourceType.M3U_URL,
                    sourceUrl = url,
                    itemCount = itemCount,
                    lastUpdatedMs = System.currentTimeMillis()
                )
            )
        }
    }

    private fun mergeSubscriptions(
        legacy: List<M3uSubscription>,
        playlists: List<IptvPlaylist>
    ): List<M3uSubscription> {
        val byUrl = LinkedHashMap<String, M3uSubscription>()
        legacy.forEach { byUrl[it.url] = it }
        playlists
            .filter { it.sourceType == PlaylistSourceType.M3U_URL && it.sourceUrl.isNotBlank() }
            .forEach { pl ->
                byUrl[pl.sourceUrl] = M3uSubscription(pl.sourceUrl, pl.lastUpdatedMs, pl.itemCount)
            }
        return byUrl.values.toList()
    }

    private companion object {
        const val UI_CATALOG_SNAPSHOT_LIMIT = 1_000
    }
}

private fun takePersistablePermissionBestEffort(appContext: Context, uri: Uri) {
    if (uri.scheme.equals("content", ignoreCase = true)) {
        try {
            appContext.contentResolver?.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Transient document URIs or providers without persistable grants still play in-session.
        } catch (_: UnsupportedOperationException) {
            // Ignore when provider does not support persistable permissions.
        } catch (_: NullPointerException) {
            // Pure-JVM test contexts without a backing ContentResolver.
        }
    }
}

private fun defaultCategoryForUri(rawUri: String): MediaCategory {
    val lower = rawUri.lowercase()
    return if (lower.startsWith("content:") || lower.startsWith("file:")) {
        MediaCategory.LOCAL_MEDIA
    } else {
        MediaCategory.IPTV_STREAMS
    }
}
