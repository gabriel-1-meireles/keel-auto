package com.keel.auto.feature.mediaplayer

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import java.io.FileNotFoundException

/**
 * Local-file / VOD playback tuning: larger forward & back buffers for smooth seeking,
 * zero HTTP/cookie/IPTV-header overhead, and `WAKE_MODE_LOCAL` power profile.
 */
@OptIn(UnstableApi::class)
internal object LocalMediaTuning {
    const val MIN_BUFFER_MS = 15_000
    const val MAX_BUFFER_MS = 50_000
    const val BUFFER_FOR_PLAYBACK_MS = 500
    const val BUFFER_FOR_REBUFFER_MS = 1_000
    const val BACK_BUFFER_MS = 10_000

    /** Creates a [DefaultLoadControl] tuned for local files with fast startup and generous seek-back buffer. */
    fun createLocalLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            MIN_BUFFER_MS,
            MAX_BUFFER_MS,
            BUFFER_FOR_PLAYBACK_MS,
            BUFFER_FOR_REBUFFER_MS
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .setBackBuffer(BACK_BUFFER_MS, true)
        .build()

    /** Creates a pure local/SAF [DataSource.Factory] without OkHttp, cookies, or IPTV headers. */
    fun createLocalDataSourceFactory(context: Context): DataSource.Factory = DefaultDataSource.Factory(context)

    /** Creates a [MediaSource.Factory] for local containers (MP4, MKV, MP3, FLAC, WebM, etc.). */
    fun createLocalMediaSourceFactory(
        context: Context,
        dataSourceFactory: DataSource.Factory = createLocalDataSourceFactory(context)
    ): MediaSource.Factory {
        val extractorsFactory = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        return DefaultMediaSourceFactory(context, extractorsFactory).setDataSourceFactory(dataSourceFactory)
    }

    /** Creates a [DefaultRenderersFactory] prioritizing hardware codecs with safe software fallback. */
    fun createRenderersFactory(context: Context, preferSoftwareVideoDecoder: Boolean = false): DefaultRenderersFactory =
        IptvHardwareTuning.createRenderersFactory(context, preferSoftwareVideoDecoder)

    /** Creates a [DefaultTrackSelector] capped to the active car display resolution. */
    fun createTrackSelector(
        context: Context,
        targetWidth: Int = IptvHardwareTuning.MAX_CAP_VIDEO_WIDTH,
        targetHeight: Int = IptvHardwareTuning.MAX_CAP_VIDEO_HEIGHT
    ): DefaultTrackSelector = IptvHardwareTuning.createTrackSelector(context, targetWidth, targetHeight)

    /** Updates [baseParams] with the resolved car-display video resolution ceiling. */
    fun applyVideoOutputConstraints(
        baseParams: TrackSelectionParameters,
        targetWidth: Int,
        targetHeight: Int
    ): TrackSelectionParameters = IptvHardwareTuning.applyVideoOutputConstraints(baseParams, targetWidth, targetHeight)
}

/**
 * Dedicated local-media playback engine backed by Media3 `ExoPlayer`.
 *
 * Isolated from IPTV rules: uses `DefaultDataSource`, `WAKE_MODE_LOCAL`, VOD seek-friendly buffers,
 * never runs live-window / HLS / Xtream retry heuristics, and formats local file/codec diagnostics.
 */
internal class LocalMediaPlaybackEngine(
    private val customPlayerFactory: ((Context, EnginePlaybackConfig) -> Player)? = null
) : MediaPlaybackEngine {
    override val kind: PlaybackEngineKind = PlaybackEngineKind.LOCAL_MEDIA

    /** Local files do not trigger automatic live-stream stall rebuilds; user SW-decoder toggle still applies. */
    override val videoStallFallbackTimeoutMs: Long? = null

    @Volatile
    private var appContext: Context? = null

    @OptIn(UnstableApi::class)
    override fun createPlayer(context: Context, config: EnginePlaybackConfig): Player {
        appContext = context.applicationContext ?: context
        customPlayerFactory?.let { return it(context, config) }
        val dataSourceFactory = LocalMediaTuning.createLocalDataSourceFactory(context)
        val mediaSourceFactory = LocalMediaTuning.createLocalMediaSourceFactory(context, dataSourceFactory)
        val renderersFactory = LocalMediaTuning.createRenderersFactory(context, config.preferSoftwareVideoDecoder)
        val trackSelector = LocalMediaTuning.createTrackSelector(context, config.maxVideoWidth, config.maxVideoHeight)
        val loadControl = LocalMediaTuning.createLocalLoadControl()
        return buildConfiguredExoPlayer(
            context = context,
            renderersFactory = renderersFactory,
            trackSelector = trackSelector,
            loadControl = loadControl,
            mediaSourceFactory = mediaSourceFactory,
            wakeMode = C.WAKE_MODE_LOCAL
        )
    }

    override fun toPlayableMediaItem(item: MediaSourceItem): MediaItem {
        val metadata =
            MediaMetadata.Builder()
                .setTitle(item.title)
                .setSubtitle(item.groupTitle.takeIf { it.isNotBlank() })
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
                .build()
        return MediaItem.Builder()
            .setMediaId(MediaLibraryCatalog.itemMediaId(item.id))
            .setUri(item.uri)
            .setMediaMetadata(metadata)
            .build()
    }

    override fun prepareQueue(items: List<MediaSourceItem>, activeItem: MediaSourceItem?) = Unit

    override fun onActiveItemChanged(activeItem: MediaSourceItem?) = Unit

    override fun resetRecoveryState(itemId: String?) = Unit

    override fun resolveErrorRecovery(error: PlaybackException, currentItem: MediaSourceItem): PlaybackErrorRecovery =
        PlaybackErrorRecovery.None

    @OptIn(UnstableApi::class)
    override fun formatPlaybackError(error: PlaybackException, fallback: String): String {
        val rawMessage =
            when {
                hasCause(error, FileNotFoundException::class.java) ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                    resolveMediaString(
                        appContext,
                        R.string.media_error_local_not_found,
                        "Local file not found or moved"
                    )
                hasCause(error, SecurityException::class.java) ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
                    resolveMediaString(
                        appContext,
                        R.string.media_error_local_no_permission,
                        "No permission to read local file"
                    )
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    hasCause(error, UnrecognizedInputFormatException::class.java) ->
                    resolveMediaString(
                        appContext,
                        R.string.media_error_local_unsupported,
                        "Unsupported local file format"
                    )
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ->
                    resolveMediaString(
                        appContext,
                        R.string.media_error_local_decode_failed,
                        "Failed to decode local video"
                    )
                else -> buildLocalFallbackMessage(error, fallback)
            }
        return redactPlaybackErrorMessage(rawMessage)
    }

    override fun applyOutputVideoCap(player: Player, width: Int, height: Int) {
        val baseParams = player.trackSelectionParameters ?: return
        player.trackSelectionParameters =
            LocalMediaTuning.applyVideoOutputConstraints(baseParams, width, height)
    }

    override fun release() = Unit

    private fun <T : Throwable> hasCause(error: Throwable, targetClass: Class<T>): Boolean {
        var cursor: Throwable? = error
        var depth = 0
        while (cursor != null && depth < MAX_CAUSE_DEPTH) {
            if (targetClass.isInstance(cursor)) return true
            cursor = cursor.cause
            depth++
        }
        return false
    }

    private fun buildLocalFallbackMessage(error: PlaybackException, fallback: String): String {
        val causeMsg = error.cause?.localizedMessage?.trim().orEmpty()
        val baseMsg = error.localizedMessage?.trim().orEmpty()
        return when {
            causeMsg.isNotEmpty() -> "${error.errorCodeName}: $causeMsg"
            baseMsg.isNotEmpty() && !baseMsg.equals("Source error", ignoreCase = true) -> baseMsg
            else -> "${error.errorCodeName}: $fallback"
        }
    }

    private companion object {
        const val MAX_CAUSE_DEPTH = 10
    }
}
