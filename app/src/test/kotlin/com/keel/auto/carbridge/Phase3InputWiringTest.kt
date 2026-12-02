package com.keel.auto.carbridge

import com.keel.auto.MirrorControlStateMapper
import com.keel.auto.MirrorControlUiState
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.input.GlobalInputAction
import com.keel.auto.core.input.InputBridge
import com.keel.auto.core.input.InputGesture
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.input.ScrollAccumulator
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.core.mirroring.ViewportRect
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM unit tests for Phase 3 `:app` input wiring ([AccessibilityCarInputSink],
 * [ScreenMirrorCarVideoSource] touch/scroll forwarding, and [MirrorControlStateMapper]
 * accessibility state propagation).
 */
class Phase3InputWiringTest {
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        InputRuntime.resetForTest()
        MirroringRuntime.resetForTest()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        InputRuntime.resetForTest()
        MirroringRuntime.resetForTest()
    }

    @Test
    fun accessibilityCarInputSinkForwardsBackHomeRecentsWhenBridgeEnabled() {
        val bridge = RecordingInputBridge(globalActionResult = true)
        InputRuntime.registerBridge(bridge)

        val disabledCalls = mutableListOf<GlobalInputAction>()
        val sink = AccessibilityCarInputSink(onServiceDisabled = { disabledCalls += it })

        sink.performBack()
        sink.performHome()
        sink.performRecents()

        assertEquals(
            listOf(GlobalInputAction.BACK, GlobalInputAction.HOME, GlobalInputAction.RECENTS),
            bridge.globalActions
        )
        assertTrue(disabledCalls.isEmpty())
    }

    @Test
    fun accessibilityCarInputSinkInvokesOnServiceDisabledWhenBridgeDisabledOrRejected() {
        val disabledCalls = mutableListOf<GlobalInputAction>()
        val sink = AccessibilityCarInputSink(onServiceDisabled = { disabledCalls += it })

        sink.performBack()
        sink.performHome()
        sink.performRecents()

        assertEquals(
            listOf(GlobalInputAction.BACK, GlobalInputAction.HOME, GlobalInputAction.RECENTS),
            disabledCalls
        )

        val rejectingBridge = RecordingInputBridge(globalActionResult = false)
        InputRuntime.registerBridge(rejectingBridge)
        disabledCalls.clear()

        sink.performBack()
        sink.performHome()
        sink.performRecents()

        assertEquals(
            listOf(GlobalInputAction.BACK, GlobalInputAction.HOME, GlobalInputAction.RECENTS),
            rejectingBridge.globalActions
        )
        assertEquals(
            listOf(GlobalInputAction.BACK, GlobalInputAction.HOME, GlobalInputAction.RECENTS),
            disabledCalls
        )

        // Default sink must safely handle disabled state on JVM without throwing.
        InputRuntime.registerBridge(null)
        val defaultSink = AccessibilityCarInputSink()
        defaultSink.performBack()
        defaultSink.performHome()
        defaultSink.performRecents()
    }

    @Test
    fun screenMirrorCarVideoSourceForwardsTapThroughCoordinateTransformerAndRecordsTapAnchor() {
        // Car surface 1280x720, phone 1080x2400 in FIT -> drawnRect = [478, 0, 802, 720] (width 324, height 720)
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val renderer = createJvmSafeGlMirrorRenderer(snapshot)
        var nowMs = 1_000L
        val tappedPoints = mutableListOf<Pair<Float, Float>>()
        val swipes = mutableListOf<RecordedSwipe>()
        val videoSource =
            ScreenMirrorCarVideoSource(
                renderer = renderer,
                state = MutableStateFlow(VideoSourceState.Active).asStateFlow(),
                scope = testScope,
                scrollAccumulator = ScrollAccumulator(),
                uptimeMsProvider = { nowMs },
                displaySizeProvider = { 1080 to 2400 },
                tapDispatcher = { x, y ->
                    tappedPoints += x to y
                    true
                },
                swipeDispatcher = { sx, sy, ex, ey, d ->
                    swipes += RecordedSwipe(sx, sy, ex, ey, d)
                    true
                }
            )

        // Tap at car (559, 180): u = (559 - 478) / 324 = 0.25 -> phoneX = 270; v = 180 / 720 = 0.25 -> phoneY = 600
        videoSource.onTouchClick(559f, 180f)

        assertEquals(1, tappedPoints.size)
        assertEquals(270f, tappedPoints.single().first, 0.01f)
        assertEquals(600f, tappedPoints.single().second, 0.01f)

        // Subsequent scroll within anchor TTL (1500ms) must anchor at the tapped point (270, 600)
        nowMs = 1_200L
        videoSource.onTouchScroll(dx = 0f, dy = 30f)

        assertEquals(1, swipes.size)
        val swipe = swipes.single()
        assertEquals(270f, swipe.startX, 0.01f)
        assertEquals(600f, swipe.startY, 0.01f)
        assertEquals(270f, swipe.endX, 0.01f)
        // scaleY = 2400 / 720 = 10/3; -30 * 10/3 = -100 -> 600 - 100 = 500
        assertEquals(500f, swipe.endY, 0.01f)
        assertEquals(InputGesture.DEFAULT_SWIPE_DURATION_MS, swipe.durationMs)
    }

    @Test
    fun screenMirrorCarVideoSourceIgnoresLetterboxTapInFitAndDoesNotRecordAnchor() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val renderer = createJvmSafeGlMirrorRenderer(snapshot)
        var nowMs = 2_000L
        val tappedPoints = mutableListOf<Pair<Float, Float>>()
        val swipes = mutableListOf<RecordedSwipe>()
        val videoSource =
            ScreenMirrorCarVideoSource(
                renderer = renderer,
                state = MutableStateFlow(VideoSourceState.Active).asStateFlow(),
                scope = testScope,
                scrollAccumulator = ScrollAccumulator(),
                uptimeMsProvider = { nowMs },
                displaySizeProvider = { 1080 to 2400 },
                tapDispatcher = { x, y ->
                    tappedPoints += x to y
                    true
                },
                swipeDispatcher = { sx, sy, ex, ey, d ->
                    swipes += RecordedSwipe(sx, sy, ex, ey, d)
                    true
                }
            )

        // Left letterbox region (drawnRect starts at 478f) and right letterbox region (ends at 802f)
        videoSource.onTouchClick(100f, 360f)
        videoSource.onTouchClick(1100f, 360f)
        assertTrue(tappedPoints.isEmpty())

        // Scroll must fall back to screen center (540, 1200) since letterbox taps were ignored
        nowMs = 2_100L
        videoSource.onTouchScroll(dx = 0f, dy = 30f)
        assertEquals(1, swipes.size)
        assertEquals(540f, swipes.single().startX, 0.01f)
        assertEquals(1200f, swipes.single().startY, 0.01f)
    }

    @Test
    fun screenMirrorCarVideoSourceBatchesScrollDeltasThroughAccumulatorAndInputRuntime() {
        val bridge = RecordingInputBridge(displaySize = 1080 to 2400)
        InputRuntime.registerBridge(bridge)

        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 540,
                sourceHeight = 1200,
                scaleMode = ScaleMode.FIT
            )
        val renderer = createJvmSafeGlMirrorRenderer(snapshot)
        var nowMs = 5_000L
        val videoSource =
            ScreenMirrorCarVideoSource(
                renderer = renderer,
                state = MutableStateFlow(VideoSourceState.Active).asStateFlow(),
                scope = testScope,
                scrollAccumulator = ScrollAccumulator(),
                uptimeMsProvider = { nowMs }
            )

        // First two small deltas are below displacement threshold (24px) and within window (80ms)
        videoSource.onTouchScroll(dx = 0f, dy = 6f)
        nowMs = 5_030L
        videoSource.onTouchScroll(dx = 0f, dy = 6f)
        assertTrue(bridge.swipes.isEmpty())

        // Third delta arrives after windowMs (80ms) elapses -> emits batched delta (0, 18)
        nowMs = 5_085L
        videoSource.onTouchScroll(dx = 0f, dy = 6f)

        assertEquals(1, bridge.swipes.size)
        val emitted = bridge.swipes.single()
        // Live display size 1080x2400 overrides snapshot's 540x1200; screen center = (540, 1200)
        assertEquals(540f, emitted.startX, 0.01f)
        assertEquals(1200f, emitted.startY, 0.01f)
        assertEquals(540f, emitted.endX, 0.01f)
        // scaleY = 2400 / 720 = 10/3; -18 * 10/3 = -60 -> 1200 - 60 = 1140
        assertEquals(1140f, emitted.endY, 0.01f)
        assertEquals(InputGesture.DEFAULT_SWIPE_DURATION_MS, emitted.durationMs)
    }

    @Test
    fun screenMirrorCarVideoSourceDetachResetsAccumulatorAndIgnoresInvalidGeometry() {
        val zeroSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 0,
                surfaceHeight = 0,
                visibleRect = ViewportRect(0f, 0f, 0f, 0f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val renderer = createJvmSafeGlMirrorRenderer(zeroSnapshot)
        var nowMs = 10_000L
        val tappedPoints = mutableListOf<Pair<Float, Float>>()
        val swipes = mutableListOf<RecordedSwipe>()
        val videoSource =
            ScreenMirrorCarVideoSource(
                renderer = renderer,
                state = MutableStateFlow(VideoSourceState.Active).asStateFlow(),
                scope = testScope,
                scrollAccumulator = ScrollAccumulator(),
                uptimeMsProvider = { nowMs },
                displaySizeProvider = { null },
                tapDispatcher = { x, y ->
                    tappedPoints += x to y
                    true
                },
                swipeDispatcher = { sx, sy, ex, ey, d ->
                    swipes += RecordedSwipe(sx, sy, ex, ey, d)
                    true
                }
            )

        // Invalid drawnRect -> both click and scroll are ignored
        videoSource.onTouchClick(100f, 100f)
        videoSource.onTouchScroll(30f, 0f)
        assertTrue(tappedPoints.isEmpty())
        assertTrue(swipes.isEmpty())

        // Update snapshot to valid geometry and record tap anchor + pending scroll delta
        val validSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FILL
            )
        updateRendererSnapshot(renderer, validSnapshot)
        videoSource.onTouchClick(320f, 180f) // maps to (270, 600) using snapshot fallback size
        assertEquals(1, tappedPoints.size)
        videoSource.onTouchScroll(5f, 0f) // buffered, not emitted yet
        assertTrue(swipes.isEmpty())

        // Detaching surface resets ScrollAccumulator (clears buffered delta & tap anchor)
        videoSource.detachOutputSurface()

        nowMs = 10_100L
        videoSource.onTouchScroll(dx = 0f, dy = 30f)
        assertEquals(1, swipes.size)
        // Must start from center (540, 1200) rather than cleared anchor (270, 600)
        assertEquals(540f, swipes.single().startX, 0.01f)
        assertEquals(1200f, swipes.single().startY, 0.01f)
    }

    @Test
    fun mirrorControlStateMapperPropagatesAccessibilityEnabledAcrossAllFourUiStates() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )

        val states =
            listOf(
                MirroringSessionState.WaitingConsent,
                MirroringSessionState.Starting,
                MirroringSessionState.Active(captureWidth = 1080, captureHeight = 2400),
                MirroringSessionState.Error("Permission denied")
            )

        states.forEach { sessionState ->
            val defaultMapped = MirrorControlStateMapper.map(sessionState, snapshot)
            val disabledMapped = MirrorControlStateMapper.map(sessionState, snapshot, accessibilityEnabled = false)
            val enabledMapped = MirrorControlStateMapper.map(sessionState, snapshot, accessibilityEnabled = true)

            assertFalse("default accessibilityEnabled for $sessionState", defaultMapped.accessibilityEnabled)
            assertFalse("explicit false accessibilityEnabled for $sessionState", disabledMapped.accessibilityEnabled)
            assertTrue("explicit true accessibilityEnabled for $sessionState", enabledMapped.accessibilityEnabled)
        }

        assertTrue(
            MirrorControlStateMapper.map(
                MirroringSessionState.WaitingConsent,
                snapshot,
                accessibilityEnabled = true
            ) is MirrorControlUiState.Ready
        )
        assertTrue(
            MirrorControlStateMapper.map(
                MirroringSessionState.Starting,
                snapshot,
                accessibilityEnabled = true
            ) is MirrorControlUiState.Loading
        )
        assertTrue(
            MirrorControlStateMapper.map(
                MirroringSessionState.Active(1080, 2400),
                snapshot,
                accessibilityEnabled = true
            ) is MirrorControlUiState.Active
        )
        assertTrue(
            MirrorControlStateMapper.map(
                MirroringSessionState.Error("boom"),
                snapshot,
                accessibilityEnabled = true
            ) is MirrorControlUiState.Error
        )
    }

    private data class RecordedSwipe(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long
    )

    private class RecordingInputBridge(
        private val displaySize: Pair<Int, Int>? = null,
        private val globalActionResult: Boolean = true
    ) : InputBridge {
        val taps = mutableListOf<Pair<Float, Float>>()
        val swipes = mutableListOf<RecordedSwipe>()
        val globalActions = mutableListOf<GlobalInputAction>()

        override fun currentDisplaySize(): Pair<Int, Int>? = displaySize

        override fun dispatchTap(phoneX: Float, phoneY: Float) {
            taps += phoneX to phoneY
        }

        override fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
            swipes += RecordedSwipe(startX, startY, endX, endY, durationMs)
        }

        override fun performGlobalAction(action: GlobalInputAction): Boolean {
            globalActions += action
            return globalActionResult
        }
    }

    private fun createJvmSafeGlMirrorRenderer(initialSnapshot: TransformSnapshot): GlMirrorRenderer {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val renderer = allocateMethod.invoke(unsafeInstance, GlMirrorRenderer::class.java) as GlMirrorRenderer

        val scaleFlow = MutableStateFlow(initialSnapshot.scaleMode)
        val snapshotFlow = MutableStateFlow(initialSnapshot)

        setField(renderer, "stateLock", Any())
        setField(renderer, "surfaceLock", Any())
        setField(renderer, "released", AtomicBoolean(true))
        setField(renderer, "surfaceGeneration", AtomicLong(0L))
        setField(renderer, "sourceWidth", initialSnapshot.phoneWidth)
        setField(renderer, "sourceHeight", initialSnapshot.phoneHeight)
        setField(renderer, "visibleRect", initialSnapshot.visibleRect)
        setField(renderer, "currentScaleMode", initialSnapshot.scaleMode)
        setField(renderer, "_scaleMode", scaleFlow)
        setField(renderer, "scaleMode", scaleFlow.asStateFlow())
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())
        return renderer
    }

    @Suppress("UNCHECKED_CAST")
    private fun updateRendererSnapshot(renderer: GlMirrorRenderer, snapshot: TransformSnapshot) {
        val snapshotField = GlMirrorRenderer::class.java.getDeclaredField("_snapshot")
        snapshotField.isAccessible = true
        val flow = snapshotField.get(renderer) as MutableStateFlow<TransformSnapshot>
        flow.value = snapshot
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }
}
