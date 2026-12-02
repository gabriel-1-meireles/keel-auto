package com.keel.auto.feature.mediaplayer

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Android Auto `MediaLibraryService` exposing grouped `FLAG_BROWSABLE` categories,
 * steering-wheel media controls, and playback resumption via Jetpack Media3 (INV-MP-01, INV-MP-02, INV-MP-04).
 */
class KeelMediaLibraryService : MediaLibraryService() {
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var controller: MediaPlayerController? = null
    private var ownsController = false
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val librarySessionCallback =
        object : MediaLibrarySession.Callback {
            override fun onGetLibraryRoot(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                params: LibraryParams?
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val rootItem =
                    MediaPlayerEngine.toBrowsableMediaItem(
                        mediaId = MediaLibraryCatalog.ROOT_ID,
                        title = getString(R.string.media_library_root_title)
                    )
                return Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))
            }

            @OptIn(UnstableApi::class)
            override fun onGetChildren(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                parentId: String,
                page: Int,
                pageSize: Int,
                params: LibraryParams?
            ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                if (parentId != MediaLibraryCatalog.ROOT_ID && MediaLibraryCatalog.categoryForId(parentId) == null) {
                    val error = LibraryResult.ofError<ImmutableList<MediaItem>>(SessionError.ERROR_BAD_VALUE)
                    return Futures.immediateFuture(error)
                }
                val nodes = MediaLibraryCatalog.childrenOf(parentId, currentCatalogItems())
                val mediaItems = nodes.map(MediaPlayerEngine::toLibraryMediaItem)
                val sliced = sliceForAndroidAutoPagination(mediaItems, page, pageSize)
                return Futures.immediateFuture(LibraryResult.ofItemList(sliced, params))
            }

            @OptIn(UnstableApi::class)
            override fun onGetItem(
                session: MediaLibrarySession,
                browser: MediaSession.ControllerInfo,
                mediaId: String
            ): ListenableFuture<LibraryResult<MediaItem>> {
                val resolved = resolveMediaItemById(mediaId)
                return if (resolved != null) {
                    Futures.immediateFuture(LibraryResult.ofItem(resolved, null))
                } else {
                    Futures.immediateFuture(LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE))
                }
            }

            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>
            ): ListenableFuture<MutableList<MediaItem>> {
                val catalog = currentCatalogItems()
                val resolved =
                    mediaItems
                        .mapNotNull { requested ->
                            val fromCatalog = MediaLibraryCatalog.findItem(requested.mediaId, catalog)
                            when {
                                fromCatalog != null -> MediaPlayerEngine.toPlayableMediaItem(fromCatalog)
                                requested.localConfiguration?.uri?.toString()?.let(
                                    M3uPlaylistParser::isValidMediaUri
                                ) == true -> requested
                                else -> null
                            }
                        }.toMutableList()
                return Futures.immediateFuture(resolved)
            }

            @OptIn(UnstableApi::class)
            override fun onPlaybackResumption(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                val state = this@KeelMediaLibraryService.controller?.uiState?.value
                val queue = state?.queue.orEmpty().filter { M3uPlaylistParser.isValidMediaUri(it.uri) }
                if (queue.isEmpty()) {
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
                    )
                }
                val startIndex =
                    state?.currentItem?.let { current -> queue.indexOfFirst { it.id == current.id } }
                        ?.takeIf { it >= 0 } ?: 0
                val startPositionMs = state?.positionMs?.coerceAtLeast(0L) ?: 0L
                val mediaItems = queue.map(MediaPlayerEngine::toPlayableMediaItem)
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
                )
            }
        }

    override fun onCreate() {
        super.onCreate()
        val provided = (applicationContext as? MediaPlayerControllerProvider)?.provideMediaPlayerController()
        val existing = provided ?: MediaPlayerRuntime.getController()
        val activeController =
            existing ?: MediaPlayerController(applicationContext).also { created ->
                MediaPlayerRuntime.registerController(created)
                ownsController = true
            }
        controller = activeController
        val player = activeController.getOrCreatePlayer()
        mediaLibrarySession = MediaLibrarySession.Builder(this, player, librarySessionCallback).build()
        activeController.setOnPlayerReplacedListener { newPlayer ->
            MediaPlayerEngine.dispatchOnMain(mainHandler) {
                mediaLibrarySession?.setPlayer(newPlayer)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaLibrarySession

    override fun onDestroy() {
        val activeController = controller
        activeController?.setOnPlayerReplacedListener(null)
        mainHandler.removeCallbacksAndMessages(null)
        controller = null
        mediaLibrarySession?.run {
            release()
            mediaLibrarySession = null
        }
        if (ownsController) {
            ownsController = false
            activeController?.release()
        }
        super.onDestroy()
    }

    private fun currentCatalogItems(): List<MediaSourceItem> {
        val activeController = controller ?: return emptyList()
        return activeController.catalogItems.ifEmpty { activeController.uiState.value.queue }
    }

    private fun resolveMediaItemById(mediaId: String): MediaItem? {
        val category = MediaLibraryCatalog.categoryForId(mediaId)
        return when {
            mediaId == MediaLibraryCatalog.ROOT_ID ->
                MediaPlayerEngine.toBrowsableMediaItem(
                    mediaId = MediaLibraryCatalog.ROOT_ID,
                    title = getString(R.string.media_library_root_title)
                )
            category != null ->
                MediaPlayerEngine.toBrowsableMediaItem(
                    mediaId = mediaId,
                    title = MediaLibraryCatalog.categoryTitle(category)
                )
            else ->
                MediaLibraryCatalog
                    .findItem(mediaId, currentCatalogItems())
                    ?.let(MediaPlayerEngine::toPlayableMediaItem)
        }
    }

    private fun sliceForAndroidAutoPagination(
        items: List<MediaItem>,
        page: Int,
        pageSize: Int
    ): ImmutableList<MediaItem> = when {
        items.isEmpty() -> ImmutableList.of()
        page <= 0 && pageSize <= 0 -> ImmutableList.copyOf(items)
        else -> {
            val safePage = page.coerceAtLeast(0).toLong()
            val safeSize = if (pageSize <= 0) items.size.toLong() else pageSize.toLong()
            val fromIndex = safePage * safeSize
            if (fromIndex >= items.size) {
                ImmutableList.of()
            } else {
                val toIndex = minOf(items.size.toLong(), fromIndex + safeSize).toInt()
                ImmutableList.copyOf(items.subList(fromIndex.toInt(), toIndex))
            }
        }
    }
}
