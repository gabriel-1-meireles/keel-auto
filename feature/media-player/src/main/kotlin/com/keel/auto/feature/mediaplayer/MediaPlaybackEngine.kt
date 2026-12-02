package com.keel.auto.feature.mediaplayer

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import java.net.URI
import java.net.URISyntaxException

/** Identifies which dedicated playback engine owns the active media item. */
enum class PlaybackEngineKind {
    IPTV,
    LOCAL_MEDIA
}

/** Immutable player construction parameters shared across playback engines. */
internal data class EnginePlaybackConfig(
    val maxVideoWidth: Int,
    val maxVideoHeight: Int,
    val preferSoftwareVideoDecoder: Boolean
)

/** Engine-determined recovery action for a [PlaybackException]. */
internal sealed class PlaybackErrorRecovery {
    data object SeekToLiveEdge : PlaybackErrorRecovery()

    data class RetryWithMimeOverride(val item: MediaSourceItem, val mimeType: String) : PlaybackErrorRecovery()

    data class RetryWithAlternateItem(val alternateItem: MediaSourceItem) : PlaybackErrorRecovery()

    data object None : PlaybackErrorRecovery()
}

/**
 * Routes a [MediaSourceItem] or URI to either [PlaybackEngineKind.LOCAL_MEDIA] or [PlaybackEngineKind.IPTV].
 *
 * URI scheme takes precedence so favorited local files (`category = FAVORITES`, `uri = content://...`)
 * still run on the local media engine.
 */
internal object PlaybackEngineRouter {
    fun resolveKind(item: MediaSourceItem): PlaybackEngineKind = resolveKindForUri(item.uri, item.category)

    fun resolveKindForUri(rawUri: String, category: MediaCategory = MediaCategory.IPTV_STREAMS): PlaybackEngineKind {
        val scheme = extractScheme(rawUri)
        return when (scheme) {
            "content", "file" -> PlaybackEngineKind.LOCAL_MEDIA
            "http", "https" -> PlaybackEngineKind.IPTV
            else ->
                if (category == MediaCategory.LOCAL_MEDIA) {
                    PlaybackEngineKind.LOCAL_MEDIA
                } else {
                    PlaybackEngineKind.IPTV
                }
        }
    }

    private fun extractScheme(rawUri: String): String? {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return null
        return try {
            URI(trimmed).scheme?.lowercase()
        } catch (_: URISyntaxException) {
            trimmed.substringBefore(':', missingDelimiterValue = "").lowercase().takeIf(String::isNotBlank)
        }
    }
}

/**
 * Isolated playback engine contract behind [MediaPlayerController]'s unified "Mídia" facade.
 *
 * Each implementation owns its own ExoPlayer pipeline, `LoadControl`, `DataSource`, error recovery
 * rules, video-stall watchdog policy, and diagnostic formatting so IPTV and local media can evolve
 * and be tested independently.
 */
internal interface MediaPlaybackEngine {
    val kind: PlaybackEngineKind

    /** Timeout in ms for automatic silent-video-stall SW fallback, or `null` when disabled for this engine. */
    val videoStallFallbackTimeoutMs: Long?

    /** Creates an [ExoPlayer] (or test [Player]) configured specifically for this engine. */
    fun createPlayer(context: Context, config: EnginePlaybackConfig): Player

    /** Converts a domain [MediaSourceItem] into a Media3 [MediaItem] using engine-specific rules. */
    fun toPlayableMediaItem(item: MediaSourceItem): MediaItem

    /** Prepares engine-scoped state (such as HTTP headers or ClearKey DRM) before starting a queue. */
    fun prepareQueue(items: List<MediaSourceItem>, activeItem: MediaSourceItem?)

    /** Updates engine-scoped state when playback transitions to another item in the queue. */
    fun onActiveItemChanged(activeItem: MediaSourceItem?)

    /** Clears per-item error recovery counters for [itemId]. */
    fun resetRecoveryState(itemId: String?)

    /** Decides whether [error] can be recovered automatically for [currentItem]. */
    fun resolveErrorRecovery(error: PlaybackException, currentItem: MediaSourceItem): PlaybackErrorRecovery

    /** Formats a user-facing, secret-redacted diagnostic message for an unrecoverable [error]. */
    fun formatPlaybackError(error: PlaybackException, fallback: String): String

    /** Applies car-viewport video output constraints to [player]. */
    fun applyOutputVideoCap(player: Player, width: Int, height: Int)

    /** Releases any engine-owned non-Player state (such as header/DRM registries and recovery state). */
    fun release()
}
