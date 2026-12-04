package com.keel.auto.feature.mediaplayer

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.TrackSelector
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ConcurrentHashMap

internal data class QueueStartOutcome(val usedSingleFallback: Boolean, val error: RuntimeException? = null)

/** Thread-safe per-URI HTTP header & ClearKey DRM registry consumed by ExoPlayer's factories. */
internal class StreamHeaderRegistry {
    private val headersByUri = ConcurrentHashMap<String, StreamHttpHeaders>()
    private val clearKeyByUri = ConcurrentHashMap<String, String>()

    @Volatile
    private var activeFallbackHeaders: StreamHttpHeaders? = null

    fun registerItems(items: List<MediaSourceItem>, activeItem: MediaSourceItem? = null) {
        items.forEach { item ->
            val headers = buildHeaders(item)
            if (headers.isEmpty()) {
                headersByUri.remove(item.uri)
            } else {
                headersByUri[item.uri] = headers
            }
            val clearKey = item.clearKeyDrm.trim()
            if (clearKey.isEmpty()) {
                clearKeyByUri.remove(item.uri)
            } else {
                clearKeyByUri[item.uri] = clearKey
            }
        }
        setActiveItem(activeItem)
    }

    fun setActiveItem(activeItem: MediaSourceItem?) {
        val active = activeItem?.let(::buildHeaders)
        activeFallbackHeaders = active?.takeUnless(StreamHttpHeaders::isEmpty)
    }

    fun resolveForUri(uri: String): StreamHttpHeaders? = headersByUri[uri] ?: activeFallbackHeaders

    fun resolveCookieScope(): StreamHttpHeaders? =
        activeFallbackHeaders?.takeIf { it.cookie.isNotBlank() && it.cookieDomain.isNotBlank() }

    fun resolveClearKeyForUri(uri: String): String? = clearKeyByUri[uri]

    fun clear() {
        headersByUri.clear()
        clearKeyByUri.clear()
        activeFallbackHeaders = null
    }

    private fun buildHeaders(item: MediaSourceItem): StreamHttpHeaders {
        val sanitizedCookie = sanitizeCookieHeader(item.cookie)
        val hasCookie = sanitizedCookie.isNotEmpty()
        return StreamHttpHeaders(
            userAgent = sanitizeHeaderValue(item.userAgent),
            referer = sanitizeHeaderValue(item.referer),
            origin = sanitizeHeaderValue(item.origin),
            cookie = sanitizedCookie,
            cookieDomain = if (hasCookie) extractHost(item.uri) else "",
            cookieSecureOnly = hasCookie && extractScheme(item.uri) == "https"
        )
    }

    internal companion object {
        internal fun extractHost(rawUri: String): String = try {
            URI(rawUri.trim()).host?.lowercase()?.trim().orEmpty()
        } catch (_: URISyntaxException) {
            ""
        }

        internal fun extractScheme(rawUri: String): String = try {
            URI(rawUri.trim()).scheme?.lowercase()?.trim().orEmpty()
        } catch (_: URISyntaxException) {
            ""
        }

        internal fun isHostAllowedForCookie(requestHost: String?, cookieDomain: String): Boolean {
            val host = requestHost?.lowercase()?.trim().orEmpty()
            val domain = cookieDomain.lowercase().trim().trimStart('.')
            return host.isNotEmpty() && domain.isNotEmpty() && (host == domain || host.endsWith(".$domain"))
        }

        internal fun isRequestAllowedForCookie(
            requestScheme: String?,
            requestHost: String?,
            cookieDomain: String,
            secureOnly: Boolean
        ): Boolean {
            val schemeAllowed = !secureOnly || requestScheme.equals("https", ignoreCase = true)
            return schemeAllowed && isHostAllowedForCookie(requestHost, cookieDomain)
        }

        internal fun sanitizeCookieHeader(raw: String): String =
            raw.filterNot { it == '\r' || it == '\n' || it.isISOControl() }.trim()
    }
}

/**
 * Internal Media3 / ExoPlayer helpers for [MediaPlayerController] and [KeelMediaLibraryService].
 */
internal object MediaPlayerEngine {
    @OptIn(UnstableApi::class)
    fun createExoPlayer(
        context: Context,
        headerRegistry: StreamHeaderRegistry = StreamHeaderRegistry(),
        maxVideoWidth: Int = IptvHardwareTuning.MAX_CAP_VIDEO_WIDTH,
        maxVideoHeight: Int = IptvHardwareTuning.MAX_CAP_VIDEO_HEIGHT,
        preferSoftwareVideoDecoder: Boolean = false
    ): ExoPlayer = IptvPlaybackEngine(headerRegistry).createPlayer(
        context = context,
        config =
        EnginePlaybackConfig(
            maxVideoWidth = maxVideoWidth,
            maxVideoHeight = maxVideoHeight,
            preferSoftwareVideoDecoder = preferSoftwareVideoDecoder
        )
    ) as ExoPlayer

    @OptIn(UnstableApi::class)
    internal fun createHeaderAwareDataSourceFactory(
        context: Context,
        headerRegistry: StreamHeaderRegistry
    ): DataSource.Factory {
        IptvPlaybackSupport.ensureCookieHandler()
        // Use HTTP/2 connection-pooled OkHttp with no hardcoded userAgent so ResolvingDataSource headers win.
        val httpFactory =
            IptvHardwareTuning.createHttpDataSourceFactory(
                connectTimeoutMs = HTTP_CONNECT_TIMEOUT_MS.toLong(),
                readTimeoutMs = HTTP_READ_TIMEOUT_MS.toLong(),
                redirectCookieGuard = RedirectCookieScrubInterceptor(headerRegistry)
            )
        val defaultFactory = DefaultDataSource.Factory(context, httpFactory)
        val routingFactory = IptvPlaybackSupport.createSchemeRoutingFactory(httpFactory, defaultFactory)
        return ResolvingDataSource.Factory(routingFactory) { dataSpec ->
            applyRequestHeaders(dataSpec, headerRegistry)
        }
    }

    @OptIn(UnstableApi::class)
    internal fun applyRequestHeaders(dataSpec: DataSpec, headerRegistry: StreamHeaderRegistry): DataSpec {
        val scheme = dataSpec.uri.scheme?.lowercase()
        return if (scheme != "http" && scheme != "https") {
            dataSpec
        } else {
            val headers = headerRegistry.resolveForUri(dataSpec.uri.toString())
            val requestHeaders = LinkedHashMap<String, String>(dataSpec.httpRequestHeaders)
            val resolvedUa = headers?.userAgent?.takeIf(String::isNotBlank)
                ?: IptvPlaybackSupport.DEFAULT_PLAYER_USER_AGENT
            requestHeaders["User-Agent"] = resolvedUa
            val referer = headers?.referer?.trim().orEmpty()
            if (referer.isNotEmpty()) {
                requestHeaders["Referer"] = referer
            }
            val origin = headers?.origin?.trim().orEmpty()
            if (origin.isNotEmpty()) {
                requestHeaders["Origin"] = origin
            }
            val cookie = headers?.cookie?.trim().orEmpty()
            val requestHost = dataSpec.uri.host?.takeIf { it.isNotBlank() }
                ?: StreamHeaderRegistry.extractHost(dataSpec.uri.toString())
            if (cookie.isNotEmpty() &&
                StreamHeaderRegistry.isRequestAllowedForCookie(
                    requestScheme = scheme,
                    requestHost = requestHost,
                    cookieDomain = headers?.cookieDomain.orEmpty(),
                    secureOnly = headers?.cookieSecureOnly == true
                )
            ) {
                requestHeaders["Cookie"] = cookie
            }
            dataSpec.buildUpon().setHttpRequestHeaders(requestHeaders).build()
        }
    }

    fun toPlayableMediaItem(item: MediaSourceItem): MediaItem {
        val metadata =
            MediaMetadata.Builder()
                .setTitle(item.title)
                .setSubtitle(item.groupTitle.takeIf { it.isNotBlank() })
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                .build()
        val builder =
            MediaItem.Builder()
                .setMediaId(MediaLibraryCatalog.itemMediaId(item.id))
                .setUri(item.uri)
                .setMediaMetadata(metadata)
        val resolvedMime =
            item.mimeType.takeIf { it.isNotBlank() && it != "video/*" } ?: IptvPlaybackSupport.inferMimeType(item.uri)
        resolvedMime?.let(builder::setMimeType)
        val subtitleConfigs = buildSubtitleConfigurations(item.externalSubtitles)
        if (subtitleConfigs.isNotEmpty()) {
            builder.setSubtitleConfigurations(subtitleConfigs)
        }
        return builder.build()
    }

    fun toBrowsableMediaItem(mediaId: String, title: String): MediaItem {
        val metadata =
            MediaMetadata.Builder()
                .setTitle(title)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .build()
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(metadata)
            .build()
    }

    fun toLibraryMediaItem(node: MediaBrowseNode): MediaItem = if (node.isBrowsable || node.item == null) {
        toBrowsableMediaItem(node.mediaId, node.title)
    } else {
        toPlayableMediaItem(node.item)
    }

    fun mapPlaybackStatus(playbackState: Int, isPlaying: Boolean, playWhenReady: Boolean): MediaPlayerStatus =
        when (playbackState) {
            Player.STATE_BUFFERING -> MediaPlayerStatus.BUFFERING
            Player.STATE_READY ->
                if (isPlaying || playWhenReady) MediaPlayerStatus.PLAYING else MediaPlayerStatus.PAUSED
            Player.STATE_IDLE, Player.STATE_ENDED -> MediaPlayerStatus.IDLE
            else -> MediaPlayerStatus.IDLE
        }

    @Suppress("LongParameterList")
    fun createPlayerListener(
        onStateSync: (Player) -> Unit,
        onError: (PlaybackException) -> Unit,
        onVideoSize: (VideoSize) -> Unit,
        onTracks: (Tracks) -> Unit = {},
        onRenderedFirstFrame: () -> Unit = {},
        onCues: (List<String>) -> Unit = {}
    ): Player.Listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player.playerError == null) onStateSync(player)
        }

        override fun onPlayerError(error: PlaybackException) {
            onError(error)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            onVideoSize(videoSize)
        }

        override fun onTracksChanged(tracks: Tracks) {
            onTracks(tracks)
        }

        override fun onRenderedFirstFrame() {
            onRenderedFirstFrame()
        }

        override fun onCues(cueGroup: CueGroup) {
            val lines = cueGroup.cues.mapNotNull { cue -> cue.text?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            onCues(lines)
        }
    }

    fun dispatchOnMain(handler: Handler, action: () -> Unit) {
        if (Looper.myLooper() == handler.looper) action() else handler.post(action)
    }

    fun startQueueWithFallback(
        activePlayer: Player,
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long
    ): QueueStartOutcome {
        val queueError = applyMediaItemsAndPlay(activePlayer, mediaItems, startIndex, startPositionMs)
        return when {
            queueError == null -> QueueStartOutcome(usedSingleFallback = false)
            mediaItems.size <= 1 -> QueueStartOutcome(usedSingleFallback = false, error = queueError)
            else -> {
                val singleItem = listOf(mediaItems[startIndex])
                val singleError = applyMediaItemsAndPlay(activePlayer, singleItem, 0, startPositionMs)
                QueueStartOutcome(usedSingleFallback = singleError == null, error = singleError)
            }
        }
    }

    private const val HTTP_CONNECT_TIMEOUT_MS = 15_000
    private const val HTTP_READ_TIMEOUT_MS = 30_000
}

@OptIn(UnstableApi::class)
@Suppress("LongParameterList")
internal fun buildConfiguredExoPlayer(
    context: Context,
    renderersFactory: RenderersFactory,
    trackSelector: TrackSelector,
    loadControl: LoadControl,
    mediaSourceFactory: MediaSource.Factory,
    wakeMode: Int
): ExoPlayer {
    val audioAttributes =
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
    return ExoPlayer.Builder(context, renderersFactory)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setMediaSourceFactory(mediaSourceFactory)
        .setAudioAttributes(audioAttributes, true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(wakeMode)
        .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
        .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
        .build()
}

private fun buildSubtitleConfigurations(sources: List<MediaSubtitleSource>): List<MediaItem.SubtitleConfiguration> =
    sources
        .filter { M3uPlaylistParser.isValidMediaUri(it.uri) && it.mimeType.isNotBlank() }
        .mapIndexed { index, sub ->
            val subBuilder =
                MediaItem.SubtitleConfiguration
                    .Builder(Uri.parse(sub.uri))
                    .setMimeType(sub.mimeType)
                    .setSelectionFlags(if (sub.isDefault || index == 0) C.SELECTION_FLAG_DEFAULT else 0)
            sub.language.takeIf { it.isNotBlank() }?.let(subBuilder::setLanguage)
            sub.label.takeIf { it.isNotBlank() }?.let(subBuilder::setLabel)
            subBuilder.build()
        }

@Suppress("TooGenericExceptionCaught")
private fun applyMediaItemsAndPlay(
    activePlayer: Player,
    mediaItems: List<MediaItem>,
    startIndex: Int,
    startPositionMs: Long
): RuntimeException? = try {
    activePlayer.setMediaItems(mediaItems, startIndex, startPositionMs)
    activePlayer.prepare()
    activePlayer.play()
    null
} catch (error: RuntimeException) {
    error
}
