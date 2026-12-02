package com.keel.auto.feature.mediaplayer

import kotlin.math.abs

/**
 * Throttles periodic watch-history resume writes during 1-second playback ticks while supporting
 * immediate forced flushes on pause, stop, track switch, and release, plus monotonic sequence
 * guards against out-of-order background execution.
 */
internal class MediaResumeThrottler(
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val minDeltaMs: Long = DEFAULT_MIN_DELTA_MS,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    enum class Action {
        SAVE,
        CLEAR
    }

    enum class PersistMode {
        THROTTLED,
        FORCE_ASYNC,
        FORCE_SYNC
    }

    data class PendingOp(val itemId: String, val action: Action, val positionMs: Long, val seq: Long)

    private val lock = Any()
    private val latestSeqByItem = HashMap<String, Long>()
    private var nextSeq = 0L
    private var lastSavedItemId: String? = null
    private var lastSavedPositionMs: Long = 0L
    private var lastSavedWallMs: Long = 0L
    private var lastClearedItemId: String? = null
    private var lastCompletedItemId: String? = null
    private var lastCompletedPositionMs: Long = -1L

    /** Evaluates whether a resume store update should be dispatched for [itemId] at [positionMs]. */
    fun evaluate(itemId: String, positionMs: Long, durationMs: Long, isLive: Boolean, force: Boolean): PendingOp? {
        if (itemId.isBlank() || isLive || durationMs <= 0L) {
            return null
        }
        val maxResumeMs = (durationMs * MediaPlayerController.RESUME_MAX_FRACTION).toLong()
        return when {
            positionMs > MediaPlayerController.MIN_RESUME_POSITION_MS && positionMs < maxResumeMs ->
                recordSave(itemId, positionMs, force)
            positionMs >= maxResumeMs ->
                recordClear(itemId, force)
            else -> null
        }
    }

    /** Returns `true` when [op] is still the latest scheduled operation for its item. */
    fun isLatest(op: PendingOp): Boolean = synchronized(lock) {
        latestSeqByItem[op.itemId] == op.seq
    }

    /** Records that [op] has been persisted to [MediaCatalogStore]. */
    fun markCompleted(op: PendingOp) {
        synchronized(lock) {
            if (latestSeqByItem[op.itemId] == op.seq) {
                if (op.action == Action.SAVE) {
                    lastCompletedItemId = op.itemId
                    lastCompletedPositionMs = op.positionMs
                } else {
                    lastCompletedItemId = null
                    lastCompletedPositionMs = -1L
                }
            }
        }
    }

    /** Invalidates any pending save for [itemId] when its resume position is explicitly cleared. */
    fun onCleared(itemId: String) {
        synchronized(lock) {
            latestSeqByItem[itemId] = ++nextSeq
            lastClearedItemId = itemId
            if (lastSavedItemId == itemId) {
                lastSavedItemId = null
                lastSavedPositionMs = 0L
                lastSavedWallMs = 0L
            }
            if (lastCompletedItemId == itemId) {
                lastCompletedItemId = null
                lastCompletedPositionMs = -1L
            }
        }
    }

    private fun recordSave(itemId: String, positionMs: Long, force: Boolean): PendingOp? {
        val currentNowMs = nowMs()
        return synchronized(lock) {
            val itemChanged = lastSavedItemId != itemId
            val alreadyCompleted =
                lastCompletedItemId == itemId && lastCompletedPositionMs == positionMs
            val alreadyScheduledSame = !itemChanged && positionMs == lastSavedPositionMs
            val elapsedOk = currentNowMs - lastSavedWallMs >= intervalMs
            val deltaOk = abs(positionMs - lastSavedPositionMs) >= minDeltaMs
            val skipPeriodic = !force && (alreadyScheduledSame || (!itemChanged && !elapsedOk && !deltaOk))
            val skipForced = force && alreadyCompleted
            if (skipPeriodic || skipForced) {
                return null
            }
            lastSavedItemId = itemId
            lastSavedPositionMs = positionMs
            lastSavedWallMs = currentNowMs
            if (lastClearedItemId == itemId) {
                lastClearedItemId = null
            }
            val seq = ++nextSeq
            latestSeqByItem[itemId] = seq
            PendingOp(itemId, Action.SAVE, positionMs, seq)
        }
    }

    private fun recordClear(itemId: String, force: Boolean): PendingOp? = synchronized(lock) {
        if (!force && lastClearedItemId == itemId) {
            return null
        }
        lastClearedItemId = itemId
        if (lastSavedItemId == itemId) {
            lastSavedItemId = null
            lastSavedPositionMs = 0L
            lastSavedWallMs = 0L
        }
        if (lastCompletedItemId == itemId) {
            lastCompletedItemId = null
            lastCompletedPositionMs = -1L
        }
        val seq = ++nextSeq
        latestSeqByItem[itemId] = seq
        PendingOp(itemId, Action.CLEAR, 0L, seq)
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 15_000L
        const val DEFAULT_MIN_DELTA_MS = 10_000L
    }
}
