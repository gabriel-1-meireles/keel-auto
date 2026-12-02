package com.keel.auto.feature.mediaplayer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * Dedicated IPTV playback engine backed by Media3 `ExoPlayer`.
 *
 * Owns live-zapping `LoadControl`, HTTP/2 pooled `OkHttpDataSource` with session cookies,
 * per-stream HTTP headers and ClearKey DRM (`StreamHeaderRegistry`), MPEG-TS/HLS/DASH extractors,
 * automatic live-window / MIME / Xtream `.m3u8` <-> `.ts` error recovery, and silent-video-stall
 * watchdog timeout.
 */
internal class IptvPlaybackEngine(
    internal val headerRegistry: StreamHeaderRegistry = StreamHeaderRegistry(),
    private val customPlayerFactory: ((Context, EnginePlaybackConfig) -> Player)? = null
) : MediaPlaybackEngine {
    override val kind: PlaybackEngineKind = PlaybackEngineKind.IPTV
    override val videoStallFallbackTimeoutMs: Long = IPTV_VIDEO_STALL_TIMEOUT_MS

    private val recoveryLock = Any()

    @Volatile
    private var appContext: Context? = null
    private var recoveryItemId: String? = null
    private val retriedMimeOverrides = HashSet<String>()
    private var retriedAlternateUri = false
    private var behindLiveWindowRetries = 0

    @OptIn(UnstableApi::class)
    override fun createPlayer(context: Context, config: EnginePlaybackConfig): Player {
        appContext = context.applicationContext ?: context
        customPlayerFactory?.let { return it(context, config) }
        val dataSourceFactory = MediaPlayerEngine.createHeaderAwareDataSourceFactory(context, headerRegistry)
        val mediaSourceFactory =
            IptvPlaybackSupport.createMediaSourceFactory(context, dataSourceFactory, headerRegistry)
        val renderersFactory =
            IptvHardwareTuning.createRenderersFactory(context, config.preferSoftwareVideoDecoder)
        val trackSelector =
            IptvHardwareTuning.createTrackSelector(context, config.maxVideoWidth, config.maxVideoHeight)
        val loadControl = IptvHardwareTuning.createIptvLoadControl()
        return buildConfiguredExoPlayer(
            context = context,
            renderersFactory = renderersFactory,
            trackSelector = trackSelector,
            loadControl = loadControl,
            mediaSourceFactory = mediaSourceFactory,
            wakeMode = C.WAKE_MODE_NETWORK
        )
    }

    override fun toPlayableMediaItem(item: MediaSourceItem): MediaItem = MediaPlayerEngine.toPlayableMediaItem(item)

    override fun prepareQueue(items: List<MediaSourceItem>, activeItem: MediaSourceItem?) {
        IptvHardwareTuning.evictIdleConnections()
        headerRegistry.registerItems(items, activeItem = activeItem)
        resetRecoveryState(activeItem?.id)
    }

    override fun onActiveItemChanged(activeItem: MediaSourceItem?) {
        IptvHardwareTuning.evictIdleConnections()
        headerRegistry.setActiveItem(activeItem)
        resetRecoveryState(activeItem?.id)
    }

    override fun resetRecoveryState(itemId: String?) {
        synchronized(recoveryLock) {
            recoveryItemId = itemId
            retriedMimeOverrides.clear()
            retriedAlternateUri = false
            behindLiveWindowRetries = 0
        }
    }

    override fun resolveErrorRecovery(error: PlaybackException, currentItem: MediaSourceItem): PlaybackErrorRecovery =
        when {
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW ->
                if (consumeLiveWindowRetry(currentItem.id)) {
                    PlaybackErrorRecovery.SeekToLiveEdge
                } else {
                    PlaybackErrorRecovery.None
                }
            IptvPlaybackSupport.isUnrecognizedContainerError(error) ->
                consumeMimeOverride(currentItem, MimeTypes.APPLICATION_M3U8)
                    ?: consumeXtreamAlternate(currentItem)
                    ?: PlaybackErrorRecovery.None
            IptvPlaybackSupport.isManifestParseError(error) ->
                consumeMimeOverride(currentItem, MimeTypes.VIDEO_MP2T)
                    ?: consumeXtreamAlternate(currentItem)
                    ?: PlaybackErrorRecovery.None
            IptvPlaybackSupport.shouldRetryXtreamAlternate(error) ->
                consumeXtreamAlternate(currentItem) ?: PlaybackErrorRecovery.None
            else -> PlaybackErrorRecovery.None
        }

    override fun formatPlaybackError(error: PlaybackException, fallback: String): String =
        IptvPlaybackSupport.formatPlaybackError(error, fallback, appContext)

    override fun applyOutputVideoCap(player: Player, width: Int, height: Int) {
        val baseParams = player.trackSelectionParameters ?: return
        player.trackSelectionParameters =
            IptvHardwareTuning.applyVideoOutputConstraints(baseParams, width, height)
    }

    override fun release() {
        IptvHardwareTuning.evictIdleConnections()
        headerRegistry.clear()
        resetRecoveryState(null)
    }

    fun resolveHeadersForUri(uri: String): StreamHttpHeaders? = headerRegistry.resolveForUri(uri)

    private fun consumeLiveWindowRetry(itemId: String): Boolean = synchronized(recoveryLock) {
        ensureRecoveryTrackingLocked(itemId)
        if (behindLiveWindowRetries >= MAX_LIVE_WINDOW_RETRIES) {
            false
        } else {
            behindLiveWindowRetries++
            true
        }
    }

    private fun consumeMimeOverride(item: MediaSourceItem, mimeType: String): PlaybackErrorRecovery? {
        val allowed =
            synchronized(recoveryLock) {
                ensureRecoveryTrackingLocked(item.id)
                retriedMimeOverrides.add(mimeType)
            }
        if (!allowed) return null
        headerRegistry.registerItems(listOf(item), activeItem = item)
        return PlaybackErrorRecovery.RetryWithMimeOverride(item, mimeType)
    }

    private fun consumeXtreamAlternate(item: MediaSourceItem): PlaybackErrorRecovery? {
        val alternateUri = IptvPlaybackSupport.resolveXtreamAlternateUri(item.uri)
        val allowed =
            alternateUri != null &&
                synchronized(recoveryLock) {
                    ensureRecoveryTrackingLocked(item.id)
                    if (retriedAlternateUri) {
                        false
                    } else {
                        retriedAlternateUri = true
                        true
                    }
                }
        return if (!allowed) {
            null
        } else {
            IptvHardwareTuning.evictIdleConnections()
            val alternateItem = item.copy(uri = alternateUri.orEmpty())
            headerRegistry.registerItems(listOf(alternateItem), activeItem = alternateItem)
            PlaybackErrorRecovery.RetryWithAlternateItem(alternateItem)
        }
    }

    private fun ensureRecoveryTrackingLocked(itemId: String) {
        if (recoveryItemId != itemId) {
            recoveryItemId = itemId
            retriedMimeOverrides.clear()
            retriedAlternateUri = false
            behindLiveWindowRetries = 0
        }
    }

    companion object {
        const val IPTV_VIDEO_STALL_TIMEOUT_MS = 5_000L
        const val MAX_LIVE_WINDOW_RETRIES = 2
    }
}
