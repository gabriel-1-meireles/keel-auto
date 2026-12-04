package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import com.keel.auto.core.mirroring.MirrorInputSurfaceSink
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Coordinates Jetpack Media3 `ExoPlayer` playback, `StateFlow<MediaPlayerUiState>` updates,
 * Room-backed IPTV playlist/catalog management, per-stream HTTP headers, speed/track selection,
 * and video output surface attachment to [MirrorInputSurfaceSink] without `MediaProjection`
 * or `AccessibilityService` (INV-MP-02, INV-MP-03, INV-MP-04).
 */
@Suppress("LargeClass", "TooManyFunctions")
class MediaPlayerController(
    context: Context,
    private val playerFactory: ((Context) -> Player)? = null,
    private val mainDispatcher: ((() -> Unit) -> Unit)? = null,
    httpTextFetcher: ((String) -> String)? = null,
    private val watchdogScheduler: ((Long, () -> Unit) -> (() -> Unit)?)? = null
) {
    private val appContext: Context = context.applicationContext ?: context
    internal var iptvEngine: IptvPlaybackEngine = IptvPlaybackEngine()
    internal var localEngine: LocalMediaPlaybackEngine = LocalMediaPlaybackEngine()
    private var currentEngineKind: PlaybackEngineKind = PlaybackEngineKind.IPTV
    private val mainHandlerLazy = lazy { Handler(Looper.getMainLooper()) }
    private val mainHandler: Handler by mainHandlerLazy
    private val lock = Any()
    private val ioExecutorLazy = lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "keel-media-io").apply { isDaemon = true }
        }
    }
    private val ioExecutor by ioExecutorLazy

    private val _uiState = MutableStateFlow(MediaPlayerUiState())
    val uiState: StateFlow<MediaPlayerUiState> = _uiState.asStateFlow()

    private val catalogCoordinator =
        MediaCatalogCoordinator(
            appContext = appContext,
            catalogStore = MediaCatalogStore(appContext),
            repository = MediaCatalogRepository.create(appContext),
            uiState = _uiState,
            httpFetcher =
            if (httpTextFetcher != null) {
                { url, _ -> httpTextFetcher(url) }
            } else {
                { url, headers -> IptvHttpFetcher.fetchHttpText(url = url, headers = headers) }
            },
            useStreamingM3uFetch = httpTextFetcher == null,
            isReleased = { released },
            resumePersistDispatcher = ::dispatchResumePersistence
        )

    private val _activeSubtitleLines = MutableStateFlow<List<String>>(emptyList())
    val activeSubtitleLines: StateFlow<List<String>> = _activeSubtitleLines.asStateFlow()

    var catalogItems: List<MediaSourceItem>
        get() = catalogCoordinator.catalogItems
        set(value) {
            catalogCoordinator.catalogItems = value
        }

    private var player: Player? = null
    private var playerListener: Player.Listener? = null

    @Volatile
    private var attachedSink: MirrorInputSurfaceSink? = null
    private var attachedSurface: Surface? = null
    private var sinkGeneration: Long = 0L

    @Volatile
    private var targetVideoWidth: Int = IptvHardwareTuning.MAX_CAP_VIDEO_WIDTH

    @Volatile
    private var targetVideoHeight: Int = IptvHardwareTuning.MAX_CAP_VIDEO_HEIGHT

    @Volatile
    private var released = false

    @Volatile
    private var latestTracks: Tracks? = null

    @Volatile
    private var pendingResumeItemId: String? = null

    @Volatile
    private var pendingResumePositionMs: Long = 0L

    @Volatile
    private var isCurrentItemLive: Boolean = false

    @Volatile
    private var hasSelectedVideoTrack: Boolean = false

    @Volatile
    private var hasRenderedVideoFrame: Boolean = false

    @Volatile
    internal var preferSoftwareVideoDecoder: Boolean = false

    @Volatile
    private var userPreferSoftwareVideoDecoder: Boolean = false

    @Volatile
    private var softwareFallbackSticky: Boolean = false

    @Volatile
    private var lastStalledItemUri: String? = null

    @Volatile
    private var softwareFallbackAttemptedForItem: Boolean = false

    private val videoStallWatchdogToken = AtomicLong(0L)
    private val videoStallWatchdogArmed = AtomicBoolean(false)
    private val watchdogLock = Any()
    private var activeWatchdogCancel: (() -> Unit)? = null

    @Volatile
    private var playerReplacedListener: ((Player) -> Unit)? = null
    private var pendingPlayerReplacementNotify = false

    @Volatile
    internal var mediaItemMapper: ((MediaSourceItem) -> MediaItem)? = null

    /** Returns the [PlaybackEngineKind] currently owning playback (`IPTV` or `LOCAL_MEDIA`). */
    val activeEngineKind: PlaybackEngineKind
        get() = synchronized(lock) { currentEngineKind }

    private val positionTickerRunnable =
        object : Runnable {
            override fun run() {
                val activePlayer = synchronized(lock) { if (released) null else player } ?: return
                val status =
                    MediaPlayerEngine.mapPlaybackStatus(
                        activePlayer.playbackState,
                        activePlayer.isPlaying,
                        activePlayer.playWhenReady
                    )
                if (status != MediaPlayerStatus.PLAYING || _uiState.value.status != MediaPlayerStatus.PLAYING) {
                    return
                }
                val duration = activePlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                val position = activePlayer.currentPosition.coerceAtLeast(0L)
                catalogCoordinator.persistResumeIfEligible(
                    _uiState.value.currentItem,
                    position,
                    duration,
                    activePlayer.isCurrentMediaItemLive
                )
                _uiState.update { it.copy(positionMs = position, durationMs = duration) }
                if (mainDispatcher == null && !released) {
                    mainHandler.postDelayed(this, POSITION_TICK_INTERVAL_MS)
                }
            }
        }

    init {
        if (mainDispatcher != null) {
            catalogCoordinator.hydrateFromStore()
        } else {
            submitIoTask(onRejected = {}) {
                catalogCoordinator.hydrateFromStore()
                catalogCoordinator.refreshAllPlaylists(onlyDue = true)
            }
        }
    }

    /** Registers or clears a callback notified on the main thread when ExoPlayer is replaced internally. */
    fun setOnPlayerReplacedListener(listener: ((Player) -> Unit)?) {
        playerReplacedListener = listener
    }

    /** Prepares an input `Surface` on [sink] and binds ExoPlayer video output to it (INV-MP-03). */
    fun attachToSink(
        sink: MirrorInputSurfaceSink,
        width: Int = DEFAULT_SURFACE_WIDTH,
        height: Int = DEFAULT_SURFACE_HEIGHT
    ): Boolean {
        val outputHint = sink.targetOutputDimensions()
        val cap =
            IptvHardwareTuning.resolveVideoResolutionCap(
                targetWidth = outputHint?.first ?: width,
                targetHeight = outputHint?.second ?: height
            )
        val surface = if (released || width <= 0 || height <= 0) null else detachAndPrepareSurface(sink, width, height)
        var attachGen = 0L
        var activePlayer: Player? = null
        val attached =
            if (surface == null) {
                false
            } else {
                synchronized(lock) {
                    if (released) {
                        false
                    } else {
                        attachGen = ++sinkGeneration
                        attachedSink = sink
                        attachedSurface = surface
                        targetVideoWidth = cap.maxWidth
                        targetVideoHeight = cap.maxHeight
                        activePlayer = player
                        true
                    }
                }
            }
        if (surface != null && !attached) {
            sink.clearInputSurface()
        } else if (attached) {
            activePlayer?.let { targetPlayer ->
                dispatchToMain {
                    if (synchronized(lock) { !released && sinkGeneration == attachGen }) {
                        applyVideoCapToPlayer(targetPlayer, cap.maxWidth, cap.maxHeight)
                        targetPlayer.setVideoSurface(surface)
                        scheduleVideoStallWatchdogIfNeeded()
                    }
                }
            }
        }
        return attached
    }

    /** Updates adaptive video resolution constraints to match the active car display viewport. */
    fun updateOutputViewport(width: Int, height: Int) {
        if (released || width <= 0 || height <= 0) {
            return
        }
        val cap = IptvHardwareTuning.resolveVideoResolutionCap(width, height)
        val activePlayer =
            synchronized(lock) {
                val changed = targetVideoWidth != cap.maxWidth || targetVideoHeight != cap.maxHeight
                if (released || !changed) {
                    null
                } else {
                    targetVideoWidth = cap.maxWidth
                    targetVideoHeight = cap.maxHeight
                    player
                }
            }
        activePlayer?.let { targetPlayer ->
            dispatchToMain {
                if (!released) {
                    applyVideoCapToPlayer(targetPlayer, cap.maxWidth, cap.maxHeight)
                }
            }
        }
    }

    /** Detaches ExoPlayer video output from the active [MirrorInputSurfaceSink] and clears its surface. */
    fun detachFromSink() {
        cancelVideoStallWatchdog()
        val sink: MirrorInputSurfaceSink?
        val activePlayer: Player?
        synchronized(lock) {
            sinkGeneration++
            sink = attachedSink
            activePlayer = player
            attachedSink = null
            attachedSurface = null
        }
        if (activePlayer != null) {
            dispatchToMain { activePlayer.setVideoSurface(null) }
        }
        sink?.clearInputSurface()
    }

    /** Validates [uri] against `http`/`https`/`content`/`file` (INV-MP-01) and starts playback. */
    @Suppress("LongParameterList")
    fun playUri(
        uri: String,
        title: String = "",
        userAgent: String = "",
        referer: String = "",
        origin: String = "",
        cookie: String = "",
        mimeType: String = "",
        externalSubtitles: List<MediaSubtitleSource> = emptyList()
    ): Boolean {
        val (cleanUri, pipeHeaders) = M3uPlaylistParser.splitPipeHeaders(uri.trim())
        return if (!M3uPlaylistParser.isValidMediaUri(cleanUri)) {
            _uiState.update { it.copy(status = MediaPlayerStatus.ERROR, errorMessage = INVALID_URI_ERROR) }
            false
        } else {
            val validSubtitles =
                externalSubtitles.filter { M3uPlaylistParser.isValidMediaUri(it.uri) && it.mimeType.isNotBlank() }
            val item =
                MediaSourceItem(
                    id = M3uPlaylistParser.stableIdFor(cleanUri),
                    title = title.ifBlank { cleanUri },
                    uri = cleanUri,
                    userAgent = sanitizeHeaderValue(userAgent).ifBlank { pipeHeaders.userAgent },
                    referer = sanitizeHeaderValue(referer).ifBlank { pipeHeaders.referer },
                    origin = sanitizeHeaderValue(origin).ifBlank { pipeHeaders.origin },
                    cookie = StreamHeaderRegistry.sanitizeCookieHeader(cookie),
                    mimeType = sanitizeHeaderValue(mimeType),
                    externalSubtitles = validSubtitles
                )
            setQueueAndPlay(listOf(item), startIndex = 0)
        }
    }

    /** Replaces the active queue with scheme-validated [items] and starts playback at [startIndex]. */
    fun setQueueAndPlay(items: List<MediaSourceItem>, startIndex: Int = 0): Boolean {
        val validItems = if (released) emptyList() else items.filter { M3uPlaylistParser.isValidMediaUri(it.uri) }
        if (released || validItems.isEmpty()) {
            if (!released) {
                handleEmptyQueue(items.isNotEmpty())
            }
            return false
        }
        persistCurrentStateResume()
        val safeIndex = startIndex.coerceIn(0, validItems.lastIndex)
        val targetItem = validItems[safeIndex]
        val targetEngine = switchEngineIfNeeded(PlaybackEngineRouter.resolveKind(targetItem))
        targetEngine.prepareQueue(validItems, activeItem = targetItem)
        val savedResumeMs = catalogCoordinator.getResumePosition(targetItem.id)
        val startPositionMs = if (savedResumeMs > MIN_RESUME_POSITION_MS) savedResumeMs else 0L
        val playerStartPositionMs = if (startPositionMs > 0L) startPositionMs else C.TIME_UNSET
        pendingResumeItemId = if (startPositionMs > 0L) targetItem.id else null
        pendingResumePositionMs = startPositionMs
        resetVideoStallTracking(nextItemUri = targetItem.uri)
        latestTracks = null
        _activeSubtitleLines.value = emptyList()
        if (catalogItems.isEmpty()) {
            catalogItems = validItems
        }
        _uiState.update { state ->
            state.copy(
                status = MediaPlayerStatus.BUFFERING,
                currentItem = targetItem,
                queue = validItems,
                positionMs = startPositionMs,
                durationMs = 0L,
                errorMessage = null,
                catalog = catalogItems,
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
                activeEngine = targetEngine.kind
            )
        }
        dispatchQueuePlayback(validItems, safeIndex, playerStartPositionMs)
        return true
    }

    /** Creates and syncs a managed IPTV playlist (M3U URL, Xtream Codes, or raw M3U text) off the main thread. */
    fun createPlaylist(request: PlaylistCreateRequest, onComplete: (PlaylistOperationResult) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(PlaylistOperationResult()) }
            return
        }
        val onReject = { dispatchToMain { onComplete(PlaylistOperationResult(errorMessage = IMPORT_FAILED_ERROR)) } }
        submitIoTask(onRejected = onReject) {
            val result = catalogCoordinator.createAndSyncPlaylist(request)
            dispatchToMain { onComplete(result) }
        }
    }

    /** Imports a local SAF M3U file as a managed IPTV playlist off the main thread (up to 50 MB). */
    fun importLocalPlaylist(
        name: String,
        uri: Uri,
        userAgent: String = "",
        referer: String = "",
        onComplete: (PlaylistOperationResult) -> Unit = {}
    ) {
        if (released) {
            dispatchToMain { onComplete(PlaylistOperationResult()) }
            return
        }
        val onReject = { dispatchToMain { onComplete(PlaylistOperationResult(errorMessage = IMPORT_FAILED_ERROR)) } }
        submitIoTask(onRejected = onReject) {
            val result = catalogCoordinator.importLocalFilePlaylist(name, uri, userAgent, referer)
            dispatchToMain { onComplete(result) }
        }
    }

    /** Updates an existing managed IPTV playlist's name, URL, credentials, headers, or auto-refresh interval. */
    fun updatePlaylist(request: PlaylistUpdateRequest, onComplete: (PlaylistOperationResult) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(PlaylistOperationResult()) }
            return
        }
        val onReject = { dispatchToMain { onComplete(PlaylistOperationResult(errorMessage = IMPORT_FAILED_ERROR)) } }
        submitIoTask(onRejected = onReject) {
            val result = catalogCoordinator.updatePlaylist(request)
            dispatchToMain { onComplete(result) }
        }
    }

    /** Enables or disables a managed playlist without deleting it, updating visible channels immediately. */
    fun setPlaylistEnabled(playlistId: String, enabled: Boolean, onComplete: (Boolean) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(false) }
            return
        }
        if (mainDispatcher != null) {
            onComplete(catalogCoordinator.setPlaylistEnabled(playlistId, enabled))
        } else {
            submitIoTask(onRejected = { dispatchToMain { onComplete(false) } }) {
                val ok = catalogCoordinator.setPlaylistEnabled(playlistId, enabled)
                dispatchToMain { onComplete(ok) }
            }
        }
    }

    /** Persists hidden group names for [playlistId] so those groups are filtered on phone and Android Auto. */
    fun setPlaylistHiddenGroups(playlistId: String, hiddenGroups: Set<String>, onComplete: (Boolean) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(false) }
            return
        }
        if (mainDispatcher != null) {
            onComplete(catalogCoordinator.setPlaylistHiddenGroups(playlistId, hiddenGroups))
        } else {
            submitIoTask(onRejected = { dispatchToMain { onComplete(false) } }) {
                val ok = catalogCoordinator.setPlaylistHiddenGroups(playlistId, hiddenGroups)
                dispatchToMain { onComplete(ok) }
            }
        }
    }

    /** Deletes a managed playlist and all channels belonging to it. */
    fun deletePlaylist(playlistId: String, onComplete: (Boolean) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(false) }
            return
        }
        if (mainDispatcher != null) {
            onComplete(catalogCoordinator.deletePlaylist(playlistId))
        } else {
            submitIoTask(onRejected = { dispatchToMain { onComplete(false) } }) {
                val ok = catalogCoordinator.deletePlaylist(playlistId)
                dispatchToMain { onComplete(ok) }
            }
        }
    }

    /** Refreshes a single managed playlist off the main thread, preserving favorites on matching channels. */
    fun refreshPlaylist(playlistId: String, onComplete: (PlaylistOperationResult) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(PlaylistOperationResult()) }
            return
        }
        val onReject = { dispatchToMain { onComplete(PlaylistOperationResult(errorMessage = IMPORT_FAILED_ERROR)) } }
        submitIoTask(onRejected = onReject) {
            val result = catalogCoordinator.refreshPlaylist(playlistId)
            dispatchToMain { onComplete(result) }
        }
    }

    /** Refreshes all enabled remote playlists off the main thread. */
    fun refreshAllPlaylists(onlyDue: Boolean = false, onComplete: (PlaylistOperationResult) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(PlaylistOperationResult()) }
            return
        }
        val onReject = { dispatchToMain { onComplete(PlaylistOperationResult(errorMessage = IMPORT_FAILED_ERROR)) } }
        submitIoTask(onRejected = onReject) {
            val result = catalogCoordinator.refreshAllPlaylists(onlyDue = onlyDue)
            dispatchToMain { onComplete(result) }
        }
    }

    /** Loads per-group channel counts and hidden flags for [playlistId] off the main thread. */
    fun loadPlaylistGroups(playlistId: String, onResult: (List<PlaylistGroupCount>) -> Unit) {
        if (released) {
            dispatchToMain { onResult(emptyList()) }
            return
        }
        if (mainDispatcher != null) {
            onResult(catalogCoordinator.getPlaylistGroups(playlistId))
        } else {
            submitIoTask(onRejected = { dispatchToMain { onResult(emptyList()) } }) {
                val groups = catalogCoordinator.getPlaylistGroups(playlistId)
                dispatchToMain { onResult(groups) }
            }
        }
    }

    /** Executes an indexed Room/repository query over visible channels matching [filter]. */
    fun queryCatalog(filter: CatalogQueryFilter): List<MediaSourceItem> =
        if (released) emptyList() else catalogCoordinator.queryCatalog(filter)

    /** Asynchronously executes an indexed catalog query off the main thread for responsive phone search. */
    fun queryCatalogAsync(filter: CatalogQueryFilter, onResult: (List<MediaSourceItem>) -> Unit) {
        if (released) {
            dispatchToMain { onResult(emptyList()) }
            return
        }
        if (mainDispatcher != null) {
            onResult(catalogCoordinator.queryCatalog(filter))
        } else {
            submitIoTask(onRejected = { dispatchToMain { onResult(emptyList()) } }) {
                val results = catalogCoordinator.queryCatalog(filter)
                dispatchToMain { onResult(results) }
            }
        }
    }

    /** Parses [content] with [M3uPlaylistParser], merges unique URIs into the catalog, and persists it. */
    fun importM3uContent(content: String, category: MediaCategory = MediaCategory.IPTV_STREAMS): Int =
        catalogCoordinator.importM3uContent(content, category)

    /** Reads an M3U playlist from [uri] off the main thread (50 MB cap) and imports new entries. */
    fun importM3uFromContentUri(uri: Uri, onComplete: (Int) -> Unit = {}) {
        if (released) {
            dispatchToMain { onComplete(0) }
            return
        }
        submitIoTask(onRejected = { dispatchToMain { onComplete(0) } }) {
            val count = catalogCoordinator.readM3uFromContentUri(uri)
            dispatchToMain { onComplete(count) }
        }
    }

    /**
     * Validates an `http`/`https` [url], fetches the M3U off the main thread (50 MB cap),
     * imports new entries, and persists the subscription URL for future refreshes.
     */
    fun importM3uFromUrl(url: String, onComplete: (Int, String?) -> Unit = { _, _ -> }) {
        val trimmed = url.trim()
        if (released || !MediaCatalogCodec.isHttpSubscriptionUrl(trimmed)) {
            val error = if (released) null else INVALID_URI_ERROR
            dispatchToMain { onComplete(0, error) }
            return
        }
        submitIoTask(onRejected = { dispatchToMain { onComplete(0, IMPORT_FAILED_ERROR) } }) {
            val result = catalogCoordinator.fetchAndImportM3uUrl(trimmed, IMPORT_FAILED_ERROR)
            dispatchToMain { onComplete(result.first, result.second) }
        }
    }

    /** Refreshes all persisted HTTP(S) M3U subscriptions and managed remote playlists off the main thread. */
    fun refreshM3uSubscriptions(onComplete: (Int, String?) -> Unit = { _, _ -> }) {
        val subscriptions = if (released) emptyList() else catalogCoordinator.snapshotSubscriptions()
        val hasManagedRemote =
            !released &&
                _uiState.value.playlists.any {
                    it.enabled &&
                        (
                            it.sourceType == PlaylistSourceType.M3U_URL ||
                                it.sourceType == PlaylistSourceType.XTREAM_CODES
                            )
                }
        if (released || (subscriptions.isEmpty() && !hasManagedRemote)) {
            dispatchToMain { onComplete(0, null) }
            return
        }
        submitIoTask(onRejected = { dispatchToMain { onComplete(0, IMPORT_FAILED_ERROR) } }) {
            val result = catalogCoordinator.refreshSubscriptions(subscriptions, IMPORT_FAILED_ERROR)
            dispatchToMain { onComplete(result.first, result.second) }
        }
    }

    /**
     * Takes persistable read permission best-effort for `content://`, validates [uri],
     * stores it under [MediaCategory.LOCAL_MEDIA], and starts playback.
     */
    fun addLocalMediaUri(uri: Uri, title: String = ""): Boolean {
        val rawUri = uri.toString().trim()
        return when {
            released -> false
            !M3uPlaylistParser.isValidMediaUri(rawUri) -> {
                _uiState.update { it.copy(status = MediaPlayerStatus.ERROR, errorMessage = INVALID_URI_ERROR) }
                false
            }
            else -> selectItem(catalogCoordinator.ensureLocalCatalogItem(uri, rawUri, title))
        }
    }

    /** Toggles [itemId] between [MediaCategory.FAVORITES] and its source category, persisting the catalog. */
    fun toggleFavorite(itemId: String): Boolean = catalogCoordinator.toggleFavorite(itemId)

    /** Removes [itemId] from the persisted catalog and clears its resume position. */
    fun removeCatalogItem(itemId: String): Boolean = catalogCoordinator.removeCatalogItem(itemId)

    /** Clears all catalog entries from memory, Room/store, and [uiState]. */
    fun clearCatalog() {
        catalogCoordinator.clearCatalog()
    }

    /** Toggles between playing and paused states. */
    fun togglePlayPause() {
        if (_uiState.value.status == MediaPlayerStatus.PLAYING) {
            pause()
        } else {
            resume()
        }
    }

    /** Pauses active playback without releasing the player or sink. */
    fun pause() {
        stopPositionTicker()
        cancelVideoStallWatchdog()
        persistCurrentStateResume()
        val activePlayer = synchronized(lock) { player } ?: return
        dispatchToMain { activePlayer.pause() }
        val status = _uiState.value.status
        if (status == MediaPlayerStatus.PLAYING || status == MediaPlayerStatus.BUFFERING) {
            _uiState.update { it.copy(status = MediaPlayerStatus.PAUSED) }
        }
    }

    /** Resumes playback, re-preparing the current queue if the player is idle. */
    fun resume() {
        val activePlayer = synchronized(lock) { player } ?: return
        dispatchToMain {
            if (activePlayer.playbackState == Player.STATE_IDLE && activePlayer.mediaItemCount > 0) {
                activePlayer.prepare()
            }
            activePlayer.play()
        }
    }

    /** Stops playback and transitions [uiState] to [MediaPlayerStatus.IDLE]. */
    fun stop() {
        stopPositionTicker()
        resetVideoStallTracking()
        persistCurrentStateResume()
        synchronized(lock) { engineForKind(currentEngineKind) }.resetRecoveryState(null)
        val activePlayer = synchronized(lock) { player }
        if (activePlayer != null) {
            dispatchToMain { activePlayer.stop() }
        }
        _activeSubtitleLines.value = emptyList()
        _uiState.update { it.copy(status = MediaPlayerStatus.IDLE, positionMs = 0L, errorMessage = null) }
    }

    /** Advances to the next item in the queue when available. */
    fun next() {
        val activePlayer = synchronized(lock) { player } ?: return
        dispatchToMain {
            if (activePlayer.hasNextMediaItem()) {
                activePlayer.seekToNextMediaItem()
            }
        }
    }

    /** Moves to the previous item in the queue when available. */
    fun previous() {
        val activePlayer = synchronized(lock) { player } ?: return
        dispatchToMain {
            if (activePlayer.hasPreviousMediaItem()) {
                activePlayer.seekToPreviousMediaItem()
            }
        }
    }

    /** Sets playback speed clamped to `[0.5f, 2.0f]` and applies it to ExoPlayer. */
    fun setPlaybackSpeed(speed: Float) {
        if (released) return
        val clamped = (if (speed.isNaN()) 1.0f else speed).coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
        _uiState.update { it.copy(playbackSpeed = clamped) }
        val activePlayer = synchronized(lock) { player } ?: return
        dispatchToMain { activePlayer.setPlaybackSpeed(clamped) }
    }

    /** Cycles through `1.0x`, `1.25x`, `1.5x`, `2.0x` playback speeds and returns the applied speed. */
    fun cyclePlaybackSpeed(): Float {
        if (released) return _uiState.value.playbackSpeed
        val current = _uiState.value.playbackSpeed
        val next =
            PLAYBACK_SPEED_PRESETS.firstOrNull { it > current + SPEED_EPSILON }
                ?: PLAYBACK_SPEED_PRESETS.first()
        setPlaybackSpeed(next)
        return next
    }

    /**
     * Enables or disables compatibility software video decoding (such as `c2.android.avc.decoder`)
     * to bypass hardware MediaCodec macroblocking/interlacing defects, rebuilding any active player live.
     */
    fun setPreferSoftwareVideoDecoder(enabled: Boolean) {
        if (released) return
        val staleBundle =
            synchronized(lock) {
                val effectiveChanged = preferSoftwareVideoDecoder != enabled
                userPreferSoftwareVideoDecoder = enabled
                preferSoftwareVideoDecoder = enabled
                if (!enabled) {
                    softwareFallbackSticky = false
                    softwareFallbackAttemptedForItem = false
                    lastStalledItemUri = null
                }
                if (effectiveChanged && player != null) {
                    val stale = player
                    val staleListener = playerListener
                    player = null
                    playerListener = null
                    stale to staleListener
                } else {
                    null
                }
            }
        _uiState.update { it.copy(preferSoftwareVideoDecoder = enabled) }
        if (staleBundle != null) {
            dispatchToMain { rebuildPlayerAfterDecoderChangeOnMain(staleBundle) }
        }
    }

    /** Selects the audio track matching [trackId] using Media3 `TrackSelectionOverride`. */
    fun selectAudioTrack(trackId: String): Boolean {
        val activePlayer = if (released || trackId.isBlank()) null else synchronized(lock) { player }
        val tracks = activePlayer?.let { latestTracks ?: it.currentTracks }
        val target = MediaTrackSelector.findTrackTarget(tracks, C.TRACK_TYPE_AUDIO, trackId)
        val selected = activePlayer != null && target != null
        if (selected) {
            dispatchToMain { MediaTrackSelector.applyAudioSelection(activePlayer, target) }
            _uiState.update { state ->
                state.copy(audioTracks = MediaTrackSelector.updateSelectedFlags(state.audioTracks, target.id))
            }
        }
        return selected
    }

    /** Selects the subtitle track matching [trackId], or disables text tracks when `null`. */
    fun selectSubtitleTrack(trackId: String?): Boolean {
        val activePlayer = if (released) null else synchronized(lock) { player }
        var selected = false
        if (activePlayer != null) {
            if (trackId.isNullOrBlank()) {
                dispatchToMain { MediaTrackSelector.applySubtitleSelection(activePlayer, null) }
                _activeSubtitleLines.value = emptyList()
                _uiState.update { state ->
                    state.copy(subtitleTracks = MediaTrackSelector.updateSelectedFlags(state.subtitleTracks, null))
                }
                selected = true
            } else {
                val tracks = latestTracks ?: activePlayer.currentTracks
                val target = MediaTrackSelector.findTrackTarget(tracks, C.TRACK_TYPE_TEXT, trackId)
                if (target != null) {
                    dispatchToMain { MediaTrackSelector.applySubtitleSelection(activePlayer, target) }
                    _uiState.update { state ->
                        state.copy(
                            subtitleTracks = MediaTrackSelector.updateSelectedFlags(state.subtitleTracks, target.id)
                        )
                    }
                    selected = true
                }
            }
        }
        return selected
    }

    /** Returns valid visible catalog items falling back to the active queue when catalogItems is empty. */
    fun availableCatalogItems(): List<MediaSourceItem> {
        val validCatalog = catalogItems.filter { M3uPlaylistParser.isValidMediaUri(it.uri) }
        return validCatalog.ifEmpty {
            _uiState.value.queue.filter { M3uPlaylistParser.isValidMediaUri(it.uri) }
        }
    }

    /** Returns distinct non-blank IPTV group names from [availableCatalogItems]. */
    fun iptvGroupNames(): List<String> =
        MediaLibraryCatalog.groupNames(availableCatalogItems(), MediaCategory.IPTV_STREAMS)

    /** Returns valid items from [availableCatalogItems] matching [category]. */
    fun itemsByCategory(category: MediaCategory): List<MediaSourceItem> =
        MediaLibraryCatalog.itemsByCategory(availableCatalogItems(), category)

    /** Returns valid items from [availableCatalogItems] matching [groupTitle] and optional [category]. */
    fun itemsByGroup(groupTitle: String, category: MediaCategory? = null): List<MediaSourceItem> =
        MediaLibraryCatalog.itemsByGroup(availableCatalogItems(), groupTitle, category)

    /** Performs a case-insensitive search over visible catalog items (indexed in Room when available). */
    fun searchCatalog(query: String): List<MediaSourceItem> {
        val repoMatches = catalogCoordinator.queryCatalog(CatalogQueryFilter(searchQuery = query, limit = 500))
        return if (repoMatches.isNotEmpty()) {
            repoMatches
        } else {
            MediaLibraryCatalog.searchCatalog(availableCatalogItems(), query)
        }
    }

    /** Returns the persisted resume position in milliseconds for [itemId], or `0L` if none. */
    fun getResumePosition(itemId: String): Long = catalogCoordinator.getResumePosition(itemId)

    /** Returns `true` when [uri] is a valid playable media URI (stripping optional pipe headers). */
    fun isValidPlayableUri(uri: String): Boolean {
        val (cleanUri, _) = M3uPlaylistParser.splitPipeHeaders(uri.trim())
        return !released && M3uPlaylistParser.isValidMediaUri(cleanUri)
    }

    /** Returns `true` when [itemId] resolves to a valid playable item in catalog or Room persistence. */
    fun hasPlayableItem(itemId: String): Boolean {
        val valid = !released && itemId.isNotBlank()
        return valid &&
            (
                availableCatalogItems().any { it.id == itemId } ||
                    catalogCoordinator.getChannelById(itemId)?.let { M3uPlaylistParser.isValidMediaUri(it.uri) } == true
                )
    }

    /** Selects and starts playback for [itemId] (from visible catalog or Room lookup), returning `true` when started. */
    fun selectItem(itemId: String): Boolean {
        if (released || itemId.isBlank()) return false
        val items = availableCatalogItems()
        val index = items.indexOfFirst { it.id == itemId }
        return if (index >= 0) {
            if (catalogItems.isEmpty()) catalogItems = items
            val (windowItems, windowIndex) = boundedQueueWindow(items, index)
            setQueueAndPlay(windowItems, startIndex = windowIndex)
        } else {
            selectFromRepository(itemId)
        }
    }

    private fun selectFromRepository(itemId: String): Boolean {
        val dbItem = catalogCoordinator.getChannelById(itemId)
            ?.takeIf { M3uPlaylistParser.isValidMediaUri(it.uri) }
            ?: return false
        val siblingQueue =
            if (dbItem.groupTitle.isNotBlank()) {
                catalogCoordinator.queryCatalog(
                    CatalogQueryFilter(
                        playlistId = dbItem.playlistId,
                        groupTitle = dbItem.groupTitle,
                        limit = MAX_ACTIVE_QUEUE_SIZE
                    )
                ).ifEmpty { listOf(dbItem) }
            } else {
                listOf(dbItem)
            }
        val normalizedQueue =
            if (siblingQueue.any { it.id == dbItem.id }) {
                siblingQueue
            } else {
                listOf(dbItem) + siblingQueue.take(MAX_ACTIVE_QUEUE_SIZE - 1)
            }
        val targetIndex = normalizedQueue.indexOfFirst { it.id == dbItem.id }.coerceAtLeast(0)
        return setQueueAndPlay(normalizedQueue, startIndex = targetIndex)
    }

    private fun boundedQueueWindow(items: List<MediaSourceItem>, targetIndex: Int): Pair<List<MediaSourceItem>, Int> {
        if (items.size <= MAX_ACTIVE_QUEUE_SIZE) {
            return items to targetIndex
        }
        val halfWindow = MAX_ACTIVE_QUEUE_SIZE / 2
        val maxStart = (items.size - MAX_ACTIVE_QUEUE_SIZE).coerceAtLeast(0)
        val start = (targetIndex - halfWindow).coerceIn(0, maxStart)
        val end = (start + MAX_ACTIVE_QUEUE_SIZE).coerceAtMost(items.size)
        return items.subList(start, end) to (targetIndex - start)
    }

    /** Seeks forward or backward by [deltaMs], clamped within `[0, duration]`. */
    fun seekBy(deltaMs: Long) {
        val activePlayer = synchronized(lock) { player } ?: return
        dispatchToMain {
            val duration = activePlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: Long.MAX_VALUE
            val target = (activePlayer.currentPosition + deltaMs).coerceIn(0L, duration)
            activePlayer.seekTo(target)
            _uiState.update { it.copy(positionMs = target) }
        }
    }

    /** Seeks directly to an absolute [positionMs], clamped within `[0, duration]`. */
    fun seekTo(positionMs: Long) {
        val activePlayer = synchronized(lock) { player } ?: return
        dispatchToMain {
            val duration = activePlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: Long.MAX_VALUE
            val target = positionMs.coerceIn(0L, duration)
            activePlayer.seekTo(target)
            _uiState.update { it.copy(positionMs = target) }
        }
    }

    /** Cycles through available subtitle tracks (`Track 1 -> Track 2 -> Off -> Track 1`), returning the newly selected track or `null` when turned off. */
    fun cycleSubtitleTrack(): MediaTrackOption? {
        val tracks = _uiState.value.subtitleTracks
        if (tracks.isEmpty()) {
            return null
        }
        val currentIdx = tracks.indexOfFirst { it.selected }
        val nextTrack =
            when {
                currentIdx < 0 -> tracks.first()
                currentIdx + 1 < tracks.size -> tracks[currentIdx + 1]
                else -> null
            }
        selectSubtitleTrack(nextTrack?.id)
        return nextTrack
    }

    /** Idempotently detaches video output, stops background tasks, releases ExoPlayer, and resets [uiState]. */
    fun release() {
        stopPositionTicker()
        cancelVideoStallWatchdog()
        persistCurrentStateResume(synchronous = true)
        _activeSubtitleLines.value = emptyList()
        val activePlayer: Player?
        val listener: Player.Listener?
        val sink: MirrorInputSurfaceSink?
        synchronized(lock) {
            released = true
            sinkGeneration++
            activePlayer = player
            listener = playerListener
            sink = attachedSink
            player = null
            playerListener = null
            playerReplacedListener = null
            pendingPlayerReplacementNotify = false
            attachedSink = null
            attachedSurface = null
            latestTracks = null
            pendingResumeItemId = null
            pendingResumePositionMs = 0L
            hasSelectedVideoTrack = false
            hasRenderedVideoFrame = false
            softwareFallbackAttemptedForItem = false
            softwareFallbackSticky = false
            preferSoftwareVideoDecoder = false
            userPreferSoftwareVideoDecoder = false
            lastStalledItemUri = null
        }
        iptvEngine.release()
        localEngine.release()
        if (ioExecutorLazy.isInitialized()) {
            ioExecutor.shutdownNow()
        }
        if (MediaPlayerRuntime.getController() === this) {
            MediaPlayerRuntime.registerController(null)
        }
        sink?.clearInputSurface()
        if (activePlayer != null) {
            dispatchToMain {
                activePlayer.setVideoSurface(null)
                listener?.let(activePlayer::removeListener)
                activePlayer.release()
            }
        }
        _uiState.value = MediaPlayerUiState()
    }

    internal fun getOrCreatePlayer(): Player {
        var notifyNewPlayer: Player? = null
        val resolved =
            synchronized(lock) {
                player?.let { return@synchronized it }
                val created = createConfiguredPlayerLocked()
                if (pendingPlayerReplacementNotify) {
                    pendingPlayerReplacementNotify = false
                    notifyNewPlayer = created
                }
                created
            }
        notifyNewPlayer?.let(::notifyPlayerReplaced)
        return resolved
    }

    private fun getOrCreatePlayerIfActive(): Player? {
        var notifyNewPlayer: Player? = null
        val resolved =
            synchronized(lock) {
                if (released) {
                    null
                } else {
                    player ?: createConfiguredPlayerLocked().also { created ->
                        if (pendingPlayerReplacementNotify) {
                            pendingPlayerReplacementNotify = false
                            notifyNewPlayer = created
                        }
                    }
                }
            }
        notifyNewPlayer?.let(::notifyPlayerReplaced)
        return resolved
    }

    private fun engineForKind(kind: PlaybackEngineKind): MediaPlaybackEngine = when (kind) {
        PlaybackEngineKind.IPTV -> iptvEngine
        PlaybackEngineKind.LOCAL_MEDIA -> localEngine
    }

    private fun switchEngineIfNeeded(targetKind: PlaybackEngineKind): MediaPlaybackEngine {
        val targetEngine = engineForKind(targetKind)
        val staleBundle: Pair<Player?, Player.Listener?>? =
            synchronized(lock) {
                val changed = currentEngineKind != targetKind
                currentEngineKind = targetKind
                if (changed && player != null) {
                    val stale = player
                    val staleListener = playerListener
                    player = null
                    playerListener = null
                    pendingPlayerReplacementNotify = true
                    stale to staleListener
                } else {
                    null
                }
            }
        if (staleBundle != null) {
            dispatchToMain { releaseStalePlayerBundle(staleBundle) }
        }
        return targetEngine
    }

    private fun mapPlayableMediaItem(item: MediaSourceItem): MediaItem {
        val customMapper = mediaItemMapper
        return customMapper?.invoke(item)
            ?: synchronized(lock) { engineForKind(currentEngineKind) }.toPlayableMediaItem(item)
    }

    private fun createConfiguredPlayerLocked(): Player {
        val engine = engineForKind(currentEngineKind)
        val config =
            EnginePlaybackConfig(
                maxVideoWidth = targetVideoWidth,
                maxVideoHeight = targetVideoHeight,
                preferSoftwareVideoDecoder = preferSoftwareVideoDecoder
            )
        val created = playerFactory?.invoke(appContext) ?: engine.createPlayer(appContext, config)
        val listener =
            MediaPlayerEngine.createPlayerListener(
                onStateSync = ::syncPlayerState,
                onError = ::handlePlayerError,
                onVideoSize = { size ->
                    if (size.width > 0 && size.height > 0) {
                        attachedSink?.updateSourceAspect(size.width, size.height)
                    }
                },
                onTracks = ::handleTracksChanged,
                onRenderedFirstFrame = ::handleRenderedFirstFrame,
                onCues = { lines -> _activeSubtitleLines.value = lines }
            )
        created.addListener(listener)
        val configuredSpeed = _uiState.value.playbackSpeed
        if (configuredSpeed != 1.0f) {
            created.setPlaybackSpeed(configuredSpeed)
        }
        engine.applyOutputVideoCap(created, targetVideoWidth, targetVideoHeight)
        attachedSurface?.let(created::setVideoSurface)
        player = created
        playerListener = listener
        return created
    }

    private fun notifyPlayerReplaced(newPlayer: Player) {
        dispatchToMain {
            if (!released) {
                playerReplacedListener?.invoke(newPlayer)
            }
        }
    }

    private fun applyVideoCapToPlayer(targetPlayer: Player, width: Int, height: Int) {
        synchronized(lock) { engineForKind(currentEngineKind) }.applyOutputVideoCap(targetPlayer, width, height)
    }

    internal fun resolveHeadersForUri(uri: String): StreamHttpHeaders? = iptvEngine.resolveHeadersForUri(uri)

    private fun detachAndPrepareSurface(sink: MirrorInputSurfaceSink, width: Int, height: Int): Surface? {
        detachFromSink()
        return sink.prepareInputSurface(width, height)
    }

    private fun dispatchQueuePlayback(validItems: List<MediaSourceItem>, safeIndex: Int, startPositionMs: Long) {
        dispatchToMain {
            val activePlayer = getOrCreatePlayerIfActive() ?: return@dispatchToMain
            val mediaItems = validItems.map(::mapPlayableMediaItem)
            val outcome =
                MediaPlayerEngine.startQueueWithFallback(activePlayer, mediaItems, safeIndex, startPositionMs)
            applyQueueStartOutcome(outcome, validItems[safeIndex])
        }
    }

    private fun applyQueueStartOutcome(outcome: QueueStartOutcome, fallbackItem: MediaSourceItem) {
        if (released) return
        if (outcome.usedSingleFallback) {
            _uiState.update { state -> state.copy(queue = listOf(fallbackItem)) }
        } else if (outcome.error != null) {
            stopPositionTicker()
            val rawMessage = outcome.error.localizedMessage?.takeIf(String::isNotBlank) ?: PLAYBACK_ERROR
            _uiState.update { state ->
                state.copy(
                    status = MediaPlayerStatus.ERROR,
                    errorMessage = redactPlaybackErrorMessage(rawMessage)
                )
            }
        }
    }

    private fun syncPlayerState(activePlayer: Player) {
        if (released) return
        val status =
            MediaPlayerEngine.mapPlaybackStatus(
                activePlayer.playbackState,
                activePlayer.isPlaying,
                activePlayer.playWhenReady
            )
        val current = _uiState.value
        val nextItem = current.queue.getOrNull(activePlayer.currentMediaItemIndex) ?: current.currentItem
        val duration = activePlayer.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val position = activePlayer.currentPosition.coerceAtLeast(0L)
        if (handleQueueItemTransition(current, nextItem)) return
        isCurrentItemLive = activePlayer.isCurrentMediaItemLive
        val effectivePosition = validatePendingResumeOnReady(activePlayer, nextItem, duration, position)
        if (activePlayer.playbackState == Player.STATE_READY || activePlayer.playbackState == Player.STATE_ENDED) {
            catalogCoordinator.persistResumeIfEligible(
                nextItem,
                effectivePosition,
                duration,
                activePlayer.isCurrentMediaItemLive,
                mode = MediaResumeThrottler.PersistMode.FORCE_ASYNC
            )
        }
        if (!released) {
            _uiState.update {
                it.copy(
                    status = status,
                    currentItem = nextItem,
                    positionMs = effectivePosition,
                    durationMs = duration,
                    errorMessage = null
                )
            }
            updateTickersForPlaybackStatus(status)
        }
    }

    private fun handleQueueItemTransition(current: MediaPlayerUiState, nextItem: MediaSourceItem?): Boolean {
        val previousItem = current.currentItem
        val transitioned = previousItem != null && nextItem != null && previousItem.id != nextItem.id
        if (!transitioned) return false
        val nextKind = PlaybackEngineRouter.resolveKind(nextItem!!)
        val currentEngine = synchronized(lock) { engineForKind(currentEngineKind) }
        return if (nextKind != currentEngine.kind) {
            val targetIdx = current.queue.indexOfFirst { it.id == nextItem.id }.coerceAtLeast(0)
            setQueueAndPlay(current.queue, startIndex = targetIdx)
            true
        } else {
            currentEngine.onActiveItemChanged(nextItem)
            resetVideoStallTracking()
            catalogCoordinator.persistResumeIfEligible(
                previousItem!!,
                current.positionMs,
                current.durationMs,
                isLive = isCurrentItemLive,
                mode = MediaResumeThrottler.PersistMode.FORCE_ASYNC
            )
            false
        }
    }

    private fun updateTickersForPlaybackStatus(status: MediaPlayerStatus) {
        if (status == MediaPlayerStatus.PLAYING) {
            startPositionTicker()
            scheduleVideoStallWatchdogIfNeeded()
        } else {
            stopPositionTicker()
            if (status == MediaPlayerStatus.BUFFERING) {
                scheduleVideoStallWatchdogIfNeeded()
            } else {
                cancelVideoStallWatchdog()
            }
        }
    }

    private fun validatePendingResumeOnReady(
        activePlayer: Player,
        nextItem: MediaSourceItem?,
        durationMs: Long,
        reportedPositionMs: Long
    ): Long {
        val targetId = pendingResumeItemId
        val shouldCheck =
            targetId != null && nextItem?.id == targetId && activePlayer.playbackState == Player.STATE_READY
        var effectivePosition = reportedPositionMs
        if (shouldCheck) {
            val pendingPos = pendingResumePositionMs
            pendingResumeItemId = null
            pendingResumePositionMs = 0L
            val eligible =
                catalogCoordinator.confirmResumeOrClear(
                    itemId = targetId,
                    pendingPosMs = pendingPos,
                    durationMs = durationMs,
                    isLive = activePlayer.isCurrentMediaItemLive
                )
            if (!eligible) {
                activePlayer.seekTo(0L)
                effectivePosition = 0L
            }
        }
        return effectivePosition
    }

    private fun handleTracksChanged(tracks: Tracks) {
        if (released) return
        latestTracks = tracks
        hasSelectedVideoTrack = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
        if (hasSelectedVideoTrack) {
            scheduleVideoStallWatchdogIfNeeded()
        }
        val extracted = MediaTrackSelector.extractTracks(tracks)
        if (released) return
        _uiState.update { state ->
            state.copy(
                audioTracks = extracted.audio,
                subtitleTracks = extracted.subtitles
            )
        }
    }

    private fun handleRenderedFirstFrame() {
        hasRenderedVideoFrame = true
        cancelVideoStallWatchdog()
    }

    private fun resetVideoStallTracking(nextItemUri: String? = null) {
        hasSelectedVideoTrack = false
        hasRenderedVideoFrame = false
        softwareFallbackAttemptedForItem = false
        cancelVideoStallWatchdog()
        val shouldRestoreHw =
            !userPreferSoftwareVideoDecoder &&
                preferSoftwareVideoDecoder &&
                !softwareFallbackSticky &&
                nextItemUri != null &&
                nextItemUri != lastStalledItemUri
        if (shouldRestoreHw) {
            preferSoftwareVideoDecoder = false
            lastStalledItemUri = null
            releasePlayerForHardwareRestore()
        }
    }

    private fun releasePlayerForHardwareRestore() {
        val stalePlayer: Player?
        val staleListener: Player.Listener?
        synchronized(lock) {
            stalePlayer = player
            staleListener = playerListener
            if (stalePlayer != null) {
                pendingPlayerReplacementNotify = true
            }
            player = null
            playerListener = null
        }
        if (stalePlayer != null) {
            dispatchToMain {
                stalePlayer.setVideoSurface(null)
                staleListener?.let(stalePlayer::removeListener)
                stalePlayer.release()
            }
        }
    }

    private fun canScheduleWatchdog(): Boolean {
        val hasScheduler = watchdogScheduler != null
        val canUseMainHandler =
            !hasScheduler &&
                mainDispatcher == null &&
                playerFactory == null &&
                Looper.getMainLooper() != null
        val supportsWatchdog =
            synchronized(lock) { engineForKind(currentEngineKind).videoStallFallbackTimeoutMs != null }
        return supportsWatchdog &&
            (hasScheduler || canUseMainHandler) &&
            !released &&
            !preferSoftwareVideoDecoder &&
            !softwareFallbackAttemptedForItem &&
            hasSelectedVideoTrack &&
            !hasRenderedVideoFrame &&
            synchronized(lock) { attachedSurface != null }
    }

    private fun createWatchdogTimeoutCallback(token: Long): () -> Unit = {
        val shouldRecover =
            synchronized(watchdogLock) {
                val valid =
                    videoStallWatchdogToken.get() == token &&
                        videoStallWatchdogArmed.compareAndSet(true, false)
                if (valid) {
                    activeWatchdogCancel = null
                }
                valid
            }
        if (shouldRecover) {
            recoverFromSilentVideoStallOnMain()
        }
    }

    private fun scheduleVideoStallWatchdogIfNeeded() {
        val timeoutMs = synchronized(lock) { engineForKind(currentEngineKind).videoStallFallbackTimeoutMs } ?: return
        val scheduler = watchdogScheduler
        var scheduledToken = 0L
        var scheduledCallback: (() -> Unit)? = null
        synchronized(watchdogLock) {
            if (canScheduleWatchdog() && videoStallWatchdogArmed.compareAndSet(false, true)) {
                val token = videoStallWatchdogToken.incrementAndGet()
                val callback = createWatchdogTimeoutCallback(token)
                if (scheduler == null) {
                    mainHandler.removeCallbacksAndMessages(VIDEO_STALL_WATCHDOG_TOKEN)
                    mainHandler.postDelayed(
                        { callback() },
                        VIDEO_STALL_WATCHDOG_TOKEN,
                        timeoutMs
                    )
                } else {
                    scheduledToken = token
                    scheduledCallback = callback
                }
            }
        }
        val callback = scheduledCallback
        if (scheduler != null && callback != null) {
            val cancelHandle = scheduler.invoke(timeoutMs, callback)
            val staleCancel =
                synchronized(watchdogLock) {
                    when {
                        videoStallWatchdogToken.get() != scheduledToken -> cancelHandle
                        videoStallWatchdogArmed.get() -> {
                            activeWatchdogCancel = cancelHandle
                            null
                        }
                        else -> null
                    }
                }
            staleCancel?.invoke()
        }
    }

    private fun cancelVideoStallWatchdog() {
        val cancelHandle =
            synchronized(watchdogLock) {
                videoStallWatchdogToken.incrementAndGet()
                videoStallWatchdogArmed.set(false)
                val handle = activeWatchdogCancel
                activeWatchdogCancel = null
                if (watchdogScheduler == null && mainDispatcher == null && mainHandlerLazy.isInitialized()) {
                    mainHandler.removeCallbacksAndMessages(VIDEO_STALL_WATCHDOG_TOKEN)
                }
                handle
            }
        cancelHandle?.invoke()
    }

    private fun canAttemptSilentVideoRecovery(state: MediaPlayerUiState): Boolean {
        val activeStatus = state.status == MediaPlayerStatus.PLAYING || state.status == MediaPlayerStatus.BUFFERING
        return !released &&
            activeStatus &&
            hasSelectedVideoTrack &&
            !hasRenderedVideoFrame &&
            !preferSoftwareVideoDecoder &&
            !softwareFallbackAttemptedForItem &&
            state.currentItem != null
    }

    private fun prepareStallPlayerTeardown(
        state: MediaPlayerUiState,
        currentItem: MediaSourceItem
    ): Pair<Player?, Player.Listener?>? = synchronized(lock) {
        if (released || attachedSurface == null) {
            null
        } else {
            softwareFallbackAttemptedForItem = true
            preferSoftwareVideoDecoder = true
            if (state.status == MediaPlayerStatus.PLAYING) {
                softwareFallbackSticky = true
                lastStalledItemUri = null
            } else {
                lastStalledItemUri = currentItem.uri
            }
            val stale = player
            val staleListener = playerListener
            player = null
            playerListener = null
            stale to staleListener
        }
    }

    private fun recoverFromSilentVideoStallOnMain() {
        val state = _uiState.value
        val currentItem = state.currentItem
        val oldBundle =
            if (canAttemptSilentVideoRecovery(state) && currentItem != null) {
                prepareStallPlayerTeardown(state, currentItem)
            } else {
                null
            } ?: return
        releaseStalePlayerBundle(oldBundle)
        val rebuiltPlayer =
            synchronized(lock) {
                if (released || attachedSurface == null) {
                    null
                } else {
                    pendingPlayerReplacementNotify = false
                    player ?: createConfiguredPlayerLocked()
                }
            }
        if (rebuiltPlayer != null && currentItem != null) {
            notifyPlayerReplaced(rebuiltPlayer)
            restartQueueAfterRebuild(rebuiltPlayer, state, currentItem)
        }
    }

    private fun rebuildPlayerAfterDecoderChangeOnMain(staleBundle: Pair<Player?, Player.Listener?>) {
        cancelVideoStallWatchdog()
        releaseStalePlayerBundle(staleBundle)
        val state = _uiState.value
        val currentItem = state.currentItem
        val rebuiltPlayer =
            synchronized(lock) {
                if (released || (attachedSurface == null && currentItem == null)) {
                    null
                } else {
                    pendingPlayerReplacementNotify = false
                    player ?: createConfiguredPlayerLocked()
                }
            } ?: return
        notifyPlayerReplaced(rebuiltPlayer)
        if (currentItem != null) {
            restartQueueAfterRebuild(rebuiltPlayer, state, currentItem)
        }
    }

    private fun releaseStalePlayerBundle(staleBundle: Pair<Player?, Player.Listener?>) {
        staleBundle.first?.let { stale ->
            stale.setVideoSurface(null)
            staleBundle.second?.let(stale::removeListener)
            stale.release()
        }
    }

    private fun restartQueueAfterRebuild(
        rebuiltPlayer: Player,
        state: MediaPlayerUiState,
        currentItem: MediaSourceItem
    ) {
        hasSelectedVideoTrack = false
        hasRenderedVideoFrame = false
        val activeQueue = state.queue.ifEmpty { listOf(currentItem) }
        val startIndex = activeQueue.indexOfFirst { it.id == currentItem.id }.coerceAtLeast(0)
        val resumePos = if (isCurrentItemLive || state.positionMs <= 0L) C.TIME_UNSET else state.positionMs
        val outcome =
            MediaPlayerEngine.startQueueWithFallback(
                rebuiltPlayer,
                activeQueue.map(::mapPlayableMediaItem),
                startIndex,
                resumePos
            )
        applyQueueStartOutcome(outcome, activeQueue[startIndex])
    }

    private fun handlePlayerError(error: PlaybackException) {
        if (released || tryRecoverPlaybackError(error)) {
            return
        }
        stopPositionTicker()
        if (released) return
        val engine = synchronized(lock) { engineForKind(currentEngineKind) }
        _uiState.update {
            it.copy(
                status = MediaPlayerStatus.ERROR,
                errorMessage = engine.formatPlaybackError(error, PLAYBACK_ERROR)
            )
        }
    }

    private fun tryRecoverPlaybackError(error: PlaybackException): Boolean {
        val (activePlayer, engine) =
            synchronized(lock) {
                val active = engineForKind(currentEngineKind)
                if (released) null to active else player to active
            }
        val currentItem = _uiState.value.currentItem
        return if (activePlayer == null || currentItem == null) {
            false
        } else {
            when (val recovery = engine.resolveErrorRecovery(error, currentItem)) {
                PlaybackErrorRecovery.SeekToLiveEdge -> applyLiveWindowRecovery(activePlayer)
                is PlaybackErrorRecovery.RetryWithMimeOverride ->
                    applyMimeOverrideRecovery(activePlayer, recovery.item, recovery.mimeType)
                is PlaybackErrorRecovery.RetryWithAlternateItem ->
                    applyAlternateItemRecovery(activePlayer, recovery.alternateItem)
                PlaybackErrorRecovery.None -> false
            }
        }
    }

    private fun applyLiveWindowRecovery(activePlayer: Player): Boolean {
        activePlayer.seekToDefaultPosition()
        activePlayer.prepare()
        activePlayer.play()
        _uiState.update { it.copy(status = MediaPlayerStatus.BUFFERING, errorMessage = null) }
        return true
    }

    private fun applyMimeOverrideRecovery(activePlayer: Player, item: MediaSourceItem, mimeType: String): Boolean {
        val previousState = _uiState.value
        val overridden = mapPlayableMediaItem(item).buildUpon().setMimeType(mimeType).build()
        _uiState.update {
            it.copy(
                status = MediaPlayerStatus.BUFFERING,
                currentItem = item,
                queue = listOf(item),
                errorMessage = null
            )
        }
        val outcome = MediaPlayerEngine.startQueueWithFallback(activePlayer, listOf(overridden), 0, C.TIME_UNSET)
        val recovered = outcome.error == null
        if (!recovered) {
            _uiState.value = previousState
        }
        return recovered
    }

    private fun applyAlternateItemRecovery(activePlayer: Player, alternateItem: MediaSourceItem): Boolean {
        val previousState = _uiState.value
        _uiState.update {
            it.copy(
                status = MediaPlayerStatus.BUFFERING,
                currentItem = alternateItem,
                queue = listOf(alternateItem),
                errorMessage = null
            )
        }
        val alternateMediaItem = mapPlayableMediaItem(alternateItem)
        val outcome =
            MediaPlayerEngine.startQueueWithFallback(activePlayer, listOf(alternateMediaItem), 0, C.TIME_UNSET)
        val recovered = outcome.error == null
        if (!recovered) {
            _uiState.value = previousState
        }
        return recovered
    }

    private fun handleEmptyQueue(hadItems: Boolean) {
        stopPositionTicker()
        pendingResumeItemId = null
        pendingResumePositionMs = 0L
        latestTracks = null
        _uiState.update {
            it.copy(
                status = if (hadItems) MediaPlayerStatus.ERROR else MediaPlayerStatus.IDLE,
                currentItem = null,
                queue = emptyList(),
                positionMs = 0L,
                durationMs = 0L,
                errorMessage = if (hadItems) INVALID_URI_ERROR else null,
                audioTracks = emptyList(),
                subtitleTracks = emptyList()
            )
        }
    }

    private fun persistCurrentStateResume(synchronous: Boolean = false) {
        val snapshot = _uiState.value
        val mode =
            if (synchronous) {
                MediaResumeThrottler.PersistMode.FORCE_SYNC
            } else {
                MediaResumeThrottler.PersistMode.FORCE_ASYNC
            }
        catalogCoordinator.persistResumeIfEligible(
            snapshot.currentItem,
            snapshot.positionMs,
            snapshot.durationMs,
            isLive = isCurrentItemLive,
            mode = mode
        )
    }

    private fun dispatchResumePersistence(task: () -> Unit) {
        if (mainDispatcher != null) {
            task()
        } else if (!released) {
            submitIoTask(onRejected = {}, task = task)
        }
    }

    private fun dispatchToMain(action: () -> Unit) {
        val dispatch = mainDispatcher ?: { block -> MediaPlayerEngine.dispatchOnMain(mainHandler, block) }
        dispatch(action)
    }

    private fun submitIoTask(onRejected: () -> Unit, task: () -> Unit) {
        try {
            ioExecutor.execute(task)
        } catch (_: RejectedExecutionException) {
            onRejected()
        }
    }

    private fun startPositionTicker() {
        if (mainDispatcher != null || released) return
        if (Looper.getMainLooper() != null) {
            mainHandler.removeCallbacks(positionTickerRunnable)
            mainHandler.postDelayed(positionTickerRunnable, POSITION_TICK_INTERVAL_MS)
        }
    }

    private fun stopPositionTicker() {
        if (mainDispatcher != null || !mainHandlerLazy.isInitialized()) return
        mainHandler.removeCallbacks(positionTickerRunnable)
    }

    companion object {
        const val DEFAULT_SURFACE_WIDTH = 1280
        const val DEFAULT_SURFACE_HEIGHT = 720
        const val MAX_ACTIVE_QUEUE_SIZE = 50
        const val MIN_PLAYBACK_SPEED = 0.5f
        const val MAX_PLAYBACK_SPEED = 2.0f
        const val MIN_RESUME_POSITION_MS = 5_000L
        const val RESUME_MAX_FRACTION = 0.95
        val PLAYBACK_SPEED_PRESETS = listOf(1.0f, 1.25f, 1.5f, 2.0f)
        private const val SPEED_EPSILON = 0.01f
        private const val POSITION_TICK_INTERVAL_MS = 1_000L
        private val VIDEO_STALL_WATCHDOG_TOKEN = Any()
        private const val INVALID_URI_ERROR = "URI de mídia inválida ou não suportada"
        private const val PLAYBACK_ERROR = "Falha na reprodução de mídia"
        private const val IMPORT_FAILED_ERROR = "Falha ao importar playlist M3U"
    }
}
