package com.keel.auto.core.input

/**
 * Thread-safe FIFO gesture queue that serializes dispatched gestures so overlapping
 * `AccessibilityService.dispatchGesture` calls cannot occur and stalled callbacks can be
 * invalidated safely via dispatch generation tokens.
 */
class InputActionQueue(
    private val executor: (gesture: InputGesture, onFinished: () -> Unit) -> Boolean,
    private val maxQueueSize: Int = DEFAULT_MAX_QUEUE_SIZE
) {
    private data class DispatchItem(val gesture: InputGesture, val token: Long)

    private val capacity = maxQueueSize.coerceAtLeast(1)
    private val lock = Any()
    private val pending = ArrayDeque<InputGesture>()
    private var dispatching = false
    private var generation = 0L

    /** Enqueues a gesture for serialized execution or dispatches it immediately when idle. */
    fun enqueue(gesture: InputGesture) {
        val immediate = synchronized(lock) {
            if (dispatching) {
                enqueueLocked(gesture)
                return
            }
            dispatching = true
            DispatchItem(gesture, ++generation)
        }
        dispatchLoop(immediate)
    }

    /** Returns the number of queued gestures waiting behind any currently running gesture. */
    fun pendingCount(): Int = synchronized(lock) { pending.size }

    /** Returns whether a gesture dispatch is currently in flight. */
    fun isDispatching(): Boolean = synchronized(lock) { dispatching }

    /** Drops all queued gestures and invalidates any in-flight completion token. */
    fun clear() {
        synchronized(lock) {
            pending.clear()
            dispatching = false
            generation++
        }
    }

    private fun enqueueLocked(gesture: InputGesture) {
        if (pending.size < capacity) {
            pending.addLast(gesture)
            return
        }
        val oldestContinuousIndex = pending.indexOfFirst {
            it is InputGesture.Swipe || it is InputGesture.Pinch
        }
        if (oldestContinuousIndex >= 0) {
            pending.removeAt(oldestContinuousIndex)
            pending.addLast(gesture)
        }
    }

    private fun dispatchLoop(initial: DispatchItem) {
        var current: DispatchItem? = initial
        while (current != null) {
            val item = current
            var accepted = false
            var threw = true
            try {
                accepted = executor(item.gesture) {
                    onGestureFinished(item.token)
                }
                threw = false
            } finally {
                current = when {
                    threw -> {
                        releaseDispatchIfActive(item.token)
                        null
                    }
                    !accepted -> takeNextOnCompletion(item.token)
                    else -> null
                }
            }
        }
    }

    private fun onGestureFinished(token: Long) {
        val next = takeNextOnCompletion(token) ?: return
        dispatchLoop(next)
    }

    private fun takeNextOnCompletion(token: Long): DispatchItem? = synchronized(lock) {
        if (!dispatching || token != generation) {
            return@synchronized null
        }
        val next = pending.removeFirstOrNull()
        if (next == null) {
            dispatching = false
            generation++
            return@synchronized null
        }
        DispatchItem(next, ++generation)
    }

    private fun releaseDispatchIfActive(token: Long) {
        synchronized(lock) {
            if (dispatching && token == generation) {
                dispatching = false
                generation++
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_QUEUE_SIZE = 32
    }
}

/** Dispatched touch gesture variants handled by [InputActionQueue]. */
sealed interface InputGesture {
    data class Tap(val x: Float, val y: Float, val durationMs: Long = DEFAULT_TAP_DURATION_MS) : InputGesture

    data class LongPress(val x: Float, val y: Float, val durationMs: Long = DEFAULT_LONG_PRESS_DURATION_MS) :
        InputGesture

    data class Swipe(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long = DEFAULT_SWIPE_DURATION_MS
    ) : InputGesture

    data class Pinch(
        val centerX: Float,
        val centerY: Float,
        val zoomIn: Boolean,
        val durationMs: Long = DEFAULT_PINCH_DURATION_MS
    ) : InputGesture

    companion object {
        const val DEFAULT_TAP_DURATION_MS = 50L
        const val FAST_TAP_DURATION_MS = 36L
        const val DEFAULT_LONG_PRESS_DURATION_MS = 600L
        const val DEFAULT_SWIPE_DURATION_MS = 180L
        const val FAST_SWIPE_DURATION_MS = 120L
        const val DEFAULT_PINCH_DURATION_MS = 220L
    }
}
