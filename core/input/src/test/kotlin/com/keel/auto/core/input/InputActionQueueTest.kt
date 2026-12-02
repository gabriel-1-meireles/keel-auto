package com.keel.auto.core.input

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [InputActionQueue] FIFO gesture serialization and [InputRuntime] bridge lifecycle.
 *
 * @invariant INV-INP-03 InputActionQueue serializes Tap and Swipe gestures so concurrent
 *     AccessibilityService.dispatchGesture calls never overlap or deadlock if a callback stalls.
 * @invariant INV-INP-04 :core:input never depends on :core:car-bridge; MirrorAccessibilityService
 *     publishes connection status and executes dispatchGesture / performGlobalAction via InputRuntime.
 */
class InputActionQueueTest {
    private class RecordingBridge : InputBridge {
        var displaySize: Pair<Int, Int>? = 1080 to 2400
        val taps = mutableListOf<Pair<Float, Float>>()
        val swipes = mutableListOf<InputGesture.Swipe>()
        val pinches = mutableListOf<InputGesture.Pinch>()
        val globalActions = mutableListOf<GlobalInputAction>()
        var globalActionResult: Boolean = true

        override fun currentDisplaySize(): Pair<Int, Int>? = displaySize

        override fun dispatchTap(phoneX: Float, phoneY: Float) {
            taps += phoneX to phoneY
        }

        override fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
            swipes += InputGesture.Swipe(startX, startY, endX, endY, durationMs)
        }

        override fun dispatchPinchZoom(centerX: Float, centerY: Float, zoomIn: Boolean, durationMs: Long) {
            pinches += InputGesture.Pinch(centerX, centerY, zoomIn, durationMs)
        }

        override fun performGlobalAction(action: GlobalInputAction): Boolean {
            globalActions += action
            return globalActionResult
        }
    }

    @Before
    fun setUp() {
        InputRuntime.resetForTest()
    }

    @After
    fun tearDown() {
        InputRuntime.resetForTest()
    }

    @Test
    fun strictFifoSerializationWaitsForOnFinishedBeforeDispatchingNext() {
        val dispatched = mutableListOf<InputGesture>()
        val callbacks = ArrayDeque<() -> Unit>()
        val queue = InputActionQueue(executor = { gesture, onFinished ->
            dispatched += gesture
            callbacks.addLast(onFinished)
            true
        })

        val tap1 = InputGesture.Tap(100f, 200f)
        val swipe2 = InputGesture.Swipe(100f, 200f, 300f, 400f)
        val tap3 = InputGesture.Tap(500f, 600f)

        queue.enqueue(tap1)
        assertTrue(queue.isDispatching())
        assertEquals(0, queue.pendingCount())
        assertEquals(listOf(tap1), dispatched)

        queue.enqueue(swipe2)
        queue.enqueue(tap3)
        assertEquals(2, queue.pendingCount())
        assertEquals(listOf(tap1), dispatched)

        callbacks.removeFirst().invoke()
        assertTrue(queue.isDispatching())
        assertEquals(1, queue.pendingCount())
        assertEquals(listOf(tap1, swipe2), dispatched)

        callbacks.removeFirst().invoke()
        assertTrue(queue.isDispatching())
        assertEquals(0, queue.pendingCount())
        assertEquals(listOf(tap1, swipe2, tap3), dispatched)

        callbacks.removeFirst().invoke()
        assertFalse(queue.isDispatching())
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun duplicateAndStaleOnFinishedCallbacksDoNotCorruptOrSkipQueuedGestures() {
        val dispatched = mutableListOf<InputGesture>()
        val callbacks = ArrayDeque<() -> Unit>()
        val queue = InputActionQueue(executor = { gesture, onFinished ->
            dispatched += gesture
            callbacks.addLast(onFinished)
            true
        })

        val tap1 = InputGesture.Tap(10f, 10f)
        val tap2 = InputGesture.Tap(20f, 20f)
        val tap3 = InputGesture.Tap(30f, 30f)

        queue.enqueue(tap1)
        queue.enqueue(tap2)
        queue.enqueue(tap3)

        val finish1 = callbacks.removeFirst()
        finish1()
        finish1()
        assertEquals(listOf(tap1, tap2), dispatched)
        assertEquals(1, queue.pendingCount())
        assertTrue(queue.isDispatching())

        val finish2 = callbacks.removeFirst()
        queue.clear()
        assertFalse(queue.isDispatching())
        assertEquals(0, queue.pendingCount())

        val tap4 = InputGesture.Tap(40f, 40f)
        queue.enqueue(tap4)
        finish2()
        assertTrue(queue.isDispatching())
        assertEquals(listOf(tap1, tap2, tap4), dispatched)

        callbacks.removeFirst().invoke()
        assertFalse(queue.isDispatching())
    }

    @Test
    fun executorReturningFalseAdvancesCleanlyAndClearsIsDispatching() {
        val dispatched = mutableListOf<InputGesture>()
        var failNext = true
        lateinit var queue: InputActionQueue
        val tap1 = InputGesture.Tap(1f, 1f)
        val tap2 = InputGesture.Tap(2f, 2f)
        val tap3 = InputGesture.Tap(3f, 3f)

        var finishSecond: (() -> Unit)? = null
        queue = InputActionQueue(executor = { gesture, onFinished ->
            dispatched += gesture
            if (gesture == tap1 && failNext) {
                failNext = false
                queue.enqueue(tap2)
                queue.enqueue(tap3)
                false
            } else if (gesture == tap2) {
                finishSecond = onFinished
                true
            } else {
                false
            }
        })

        queue.enqueue(tap1)
        assertEquals(listOf(tap1, tap2), dispatched)
        assertTrue(queue.isDispatching())
        assertEquals(1, queue.pendingCount())

        finishSecond!!.invoke()
        assertEquals(listOf(tap1, tap2, tap3), dispatched)
        assertFalse(queue.isDispatching())
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun queueCap32DropsOldestPendingSwipeWhilePreservingTaps() {
        val dispatched = mutableListOf<InputGesture>()
        val callbacks = ArrayDeque<() -> Unit>()
        val queue = InputActionQueue(executor = { gesture, onFinished ->
            dispatched += gesture
            callbacks.addLast(onFinished)
            true
        })

        val running = InputGesture.Tap(0f, 0f)
        queue.enqueue(running)

        val preservedTaps = (1..10).map { InputGesture.Tap(it.toFloat(), it.toFloat()) }
        val swipes = (1..22).map { InputGesture.Swipe(0f, 0f, it.toFloat(), it.toFloat()) }
        preservedTaps.forEach(queue::enqueue)
        swipes.forEach(queue::enqueue)
        assertEquals(InputActionQueue.DEFAULT_MAX_QUEUE_SIZE, queue.pendingCount())

        val overflowTap = InputGesture.Tap(999f, 999f)
        queue.enqueue(overflowTap)
        assertEquals(InputActionQueue.DEFAULT_MAX_QUEUE_SIZE, queue.pendingCount())

        val overflowSwipe = InputGesture.Swipe(10f, 10f, 888f, 888f)
        queue.enqueue(overflowSwipe)
        assertEquals(InputActionQueue.DEFAULT_MAX_QUEUE_SIZE, queue.pendingCount())

        while (callbacks.isNotEmpty()) {
            callbacks.removeFirst().invoke()
        }
        assertFalse(queue.isDispatching())
        assertEquals(1 + 32, dispatched.size)
        assertTrue(dispatched.containsAll(preservedTaps))
        assertTrue(dispatched.contains(overflowTap))
        assertTrue(dispatched.contains(overflowSwipe))
        assertFalse(dispatched.contains(swipes[0]))
        assertFalse(dispatched.contains(swipes[1]))
        assertTrue(dispatched.contains(swipes[2]))
    }

    @Test
    fun queueCap32PreservesExistingTapsWhenQueueContainsOnlyTaps() {
        val tapOnlyCallbacks = ArrayDeque<() -> Unit>()
        val tapOnlyDispatched = mutableListOf<InputGesture>()
        val tapOnlyQueue = InputActionQueue(executor = { gesture, onFinished ->
            tapOnlyDispatched += gesture
            tapOnlyCallbacks.addLast(onFinished)
            true
        })
        tapOnlyQueue.enqueue(InputGesture.Tap(0f, 0f))
        val thirtyTwoTaps = (1..32).map { InputGesture.Tap(it.toFloat(), 0f) }
        thirtyTwoTaps.forEach(tapOnlyQueue::enqueue)
        tapOnlyQueue.enqueue(InputGesture.Tap(999f, 0f))
        assertEquals(InputActionQueue.DEFAULT_MAX_QUEUE_SIZE, tapOnlyQueue.pendingCount())

        while (tapOnlyCallbacks.isNotEmpty()) {
            tapOnlyCallbacks.removeFirst().invoke()
        }
        assertEquals(33, tapOnlyDispatched.size)
        assertFalse(tapOnlyDispatched.contains(InputGesture.Tap(999f, 0f)))
    }

    @Test
    fun inputRuntimeManagesBridgeLifecycleDispatchAndReset() {
        assertFalse(InputRuntime.isEnabled.value)
        assertNull(InputRuntime.currentDisplaySize())
        assertFalse(InputRuntime.dispatchTap(10f, 20f))
        assertFalse(InputRuntime.dispatchSwipe(1f, 2f, 3f, 4f, 180L))
        assertFalse(InputRuntime.performGlobalAction(GlobalInputAction.BACK))

        val bridge = RecordingBridge()
        InputRuntime.registerBridge(bridge)

        assertTrue(InputRuntime.isEnabled.value)
        assertEquals(1080 to 2400, InputRuntime.currentDisplaySize())
        assertTrue(InputRuntime.dispatchTap(120f, 340f))
        assertTrue(InputRuntime.dispatchSwipe(10f, 20f, 30f, 40f, 220L))
        assertTrue(InputRuntime.performGlobalAction(GlobalInputAction.BACK))
        bridge.globalActionResult = false
        assertFalse(InputRuntime.performGlobalAction(GlobalInputAction.HOME))
        bridge.globalActionResult = true
        assertTrue(InputRuntime.performGlobalAction(GlobalInputAction.RECENTS))

        assertEquals(listOf(120f to 340f), bridge.taps)
        assertEquals(listOf(InputGesture.Swipe(10f, 20f, 30f, 40f, 220L)), bridge.swipes)
        assertEquals(
            listOf(GlobalInputAction.BACK, GlobalInputAction.HOME, GlobalInputAction.RECENTS),
            bridge.globalActions
        )

        InputRuntime.registerBridge(null)
        assertFalse(InputRuntime.isEnabled.value)
        assertNull(InputRuntime.currentDisplaySize())
        assertFalse(InputRuntime.dispatchTap(1f, 1f))

        InputRuntime.registerBridge(bridge)
        assertTrue(InputRuntime.isEnabled.value)
        InputRuntime.resetForTest()
        assertFalse(InputRuntime.isEnabled.value)
        assertNull(InputRuntime.currentDisplaySize())
        assertFalse(InputRuntime.performGlobalAction(GlobalInputAction.BACK))
    }

    @Test
    fun fastTapAndSwipeDurationsEnqueueAndDispatchWhileDefaultsRemainIntact() {
        assertEquals(50L, InputGesture.DEFAULT_TAP_DURATION_MS)
        assertEquals(36L, InputGesture.FAST_TAP_DURATION_MS)
        assertEquals(600L, InputGesture.DEFAULT_LONG_PRESS_DURATION_MS)
        assertEquals(180L, InputGesture.DEFAULT_SWIPE_DURATION_MS)
        assertEquals(120L, InputGesture.FAST_SWIPE_DURATION_MS)

        val defaultTap = InputGesture.Tap(10f, 20f)
        val defaultSwipe = InputGesture.Swipe(10f, 20f, 30f, 40f)
        assertEquals(50L, defaultTap.durationMs)
        assertEquals(180L, defaultSwipe.durationMs)

        val dispatched = mutableListOf<InputGesture>()
        val callbacks = ArrayDeque<() -> Unit>()
        val queue = InputActionQueue(executor = { gesture, onFinished ->
            dispatched += gesture
            callbacks.addLast(onFinished)
            true
        })

        val fastTap = InputGesture.Tap(100f, 200f, durationMs = InputGesture.FAST_TAP_DURATION_MS)
        val fastSwipe = InputGesture.Swipe(100f, 200f, 300f, 400f, durationMs = InputGesture.FAST_SWIPE_DURATION_MS)

        queue.enqueue(fastTap)
        queue.enqueue(fastSwipe)
        assertTrue(queue.isDispatching())
        assertEquals(1, queue.pendingCount())
        assertEquals(listOf<InputGesture>(fastTap), dispatched)

        callbacks.removeFirst().invoke()
        assertTrue(queue.isDispatching())
        assertEquals(0, queue.pendingCount())
        assertEquals(listOf<InputGesture>(fastTap, fastSwipe), dispatched)
        assertEquals(36L, (dispatched[0] as InputGesture.Tap).durationMs)
        assertEquals(120L, (dispatched[1] as InputGesture.Swipe).durationMs)

        callbacks.removeFirst().invoke()
        assertFalse(queue.isDispatching())
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun pinchGesturesSerializeInFifoOrderAndEvictOnFullQueue() {
        val dispatched = mutableListOf<InputGesture>()
        val callbacks = ArrayDeque<() -> Unit>()
        val queue = InputActionQueue(executor = { gesture, onFinished ->
            dispatched += gesture
            callbacks.addLast(onFinished)
            true
        })

        val pinchIn = InputGesture.Pinch(540f, 1200f, zoomIn = true)
        assertEquals(InputGesture.DEFAULT_PINCH_DURATION_MS, pinchIn.durationMs)
        val pinchOut = InputGesture.Pinch(540f, 1200f, zoomIn = false, durationMs = 300L)

        queue.enqueue(pinchIn)
        queue.enqueue(pinchOut)
        assertEquals(listOf<InputGesture>(pinchIn), dispatched)
        assertEquals(1, queue.pendingCount())

        callbacks.removeFirst().invoke()
        assertEquals(listOf<InputGesture>(pinchIn, pinchOut), dispatched)
        callbacks.removeFirst().invoke()
        assertFalse(queue.isDispatching())

        // Fill queue with 1 running tap + 32 pinches, then verify overflow tap evicts oldest pinch
        queue.enqueue(InputGesture.Tap(0f, 0f))
        val pinches = (1..32).map { InputGesture.Pinch(it.toFloat(), 100f, zoomIn = true) }
        pinches.forEach(queue::enqueue)
        val priorityTap = InputGesture.Tap(777f, 888f)
        queue.enqueue(priorityTap)
        while (callbacks.isNotEmpty()) {
            callbacks.removeFirst().invoke()
        }
        assertFalse(dispatched.contains(pinches.first()))
        assertTrue(dispatched.contains(priorityTap))
    }

    @Test
    fun inputRuntimeTracksForegroundPackageDispatchesPinchZoomAndNotifications() {
        assertNull(InputRuntime.foregroundPackage.value)
        assertFalse(InputRuntime.dispatchPinchZoom(540f, 1200f, zoomIn = true))
        assertFalse(InputRuntime.performGlobalAction(GlobalInputAction.NOTIFICATIONS))

        val bridge = RecordingBridge()
        InputRuntime.registerBridge(bridge)

        InputRuntime.updateForegroundPackage("  com.spotify.music  ")
        assertEquals("com.spotify.music", InputRuntime.foregroundPackage.value)
        InputRuntime.updateForegroundPackage("   ")
        assertNull(InputRuntime.foregroundPackage.value)
        InputRuntime.updateForegroundPackage("com.google.android.apps.maps")
        assertEquals("com.google.android.apps.maps", InputRuntime.foregroundPackage.value)

        assertTrue(InputRuntime.dispatchPinchZoom(540f, 1200f, zoomIn = true, durationMs = 260L))
        assertTrue(InputRuntime.dispatchPinchZoom(300f, 400f, zoomIn = false))
        assertTrue(InputRuntime.performGlobalAction(GlobalInputAction.NOTIFICATIONS))

        assertEquals(
            listOf(
                InputGesture.Pinch(540f, 1200f, zoomIn = true, durationMs = 260L),
                InputGesture.Pinch(300f, 400f, zoomIn = false, durationMs = InputGesture.DEFAULT_PINCH_DURATION_MS)
            ),
            bridge.pinches
        )
        assertEquals(listOf(GlobalInputAction.NOTIFICATIONS), bridge.globalActions)

        InputRuntime.registerBridge(null)
        assertNull(InputRuntime.foregroundPackage.value)

        InputRuntime.updateForegroundPackage("com.example.app")
        assertEquals("com.example.app", InputRuntime.foregroundPackage.value)
        InputRuntime.resetForTest()
        assertNull(InputRuntime.foregroundPackage.value)
    }
}
