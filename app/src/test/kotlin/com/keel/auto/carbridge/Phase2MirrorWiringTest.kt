package com.keel.auto.carbridge

import android.content.Context
import android.content.ContextWrapper
import com.keel.auto.MirrorControlStateMapper
import com.keel.auto.MirrorControlUiState
import com.keel.auto.core.carbridge.CarScaleMode
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
import com.keel.auto.core.mirroring.TransformSnapshot
import com.keel.auto.core.mirroring.ViewportRect
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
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
 * JVM unit tests for Phase 2 `:app` car-bridge wiring ([Phase2MirrorSessionController] and
 * [ScreenMirrorCarVideoSource]) against [MirroringRuntime] and [GlMirrorRenderer].
 */
class Phase2MirrorWiringTest {
    private lateinit var testScope: CoroutineScope

    @Before
    fun setUp() {
        MirroringRuntime.resetForTest()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        MirroringRuntime.resetForTest()
    }

    @Test
    fun sessionControllerMapsAllMirroringRuntimeStatesToVideoSourceState() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val controller = Phase2MirrorSessionController(createStubContext(), renderer, testScope)

        assertEquals(VideoSourceState.WaitingPermission, controller.state.value)

        MirroringRuntime.markStarting()
        assertEquals(VideoSourceState.WaitingPermission, controller.state.value)

        MirroringRuntime.markActive(width = 864, height = 1920)
        assertEquals(VideoSourceState.Active, controller.state.value)

        MirroringRuntime.markError("MediaProjection consent denied")
        assertEquals(VideoSourceState.WaitingPermission, controller.state.value)

        MirroringRuntime.markStarting()
        assertEquals(VideoSourceState.WaitingPermission, controller.state.value)

        MirroringRuntime.markActive(width = 1280, height = 720)
        assertEquals(VideoSourceState.Active, controller.state.value)

        MirroringRuntime.markWaitingConsent()
        assertEquals(VideoSourceState.WaitingPermission, controller.state.value)
    }

    @Test
    fun stopSessionInvokesMirroringRuntimeRequestStopAndDetachesSurface() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val controller = Phase2MirrorSessionController(createStubContext(), renderer, testScope)
        var stopHandlerCalls = 0

        MirroringRuntime.markActive(width = 1080, height = 2400)
        assertEquals(VideoSourceState.Active, controller.state.value)

        MirroringRuntime.registerStopHandler { stopHandlerCalls += 1 }
        val generationBeforeRegisteredStop = readSurfaceGeneration(renderer)
        controller.stopSession()

        assertEquals(1, stopHandlerCalls)
        assertEquals(generationBeforeRegisteredStop + 1L, readSurfaceGeneration(renderer))
        assertEquals(VideoSourceState.Active, controller.state.value)

        MirroringRuntime.registerStopHandler(null)
        val generationBeforeFallbackStop = readSurfaceGeneration(renderer)
        controller.stopSession()

        assertEquals(1, stopHandlerCalls)
        assertEquals(generationBeforeFallbackStop + 1L, readSurfaceGeneration(renderer))
        assertEquals(VideoSourceState.WaitingPermission, controller.state.value)
    }

    @Test
    fun toggleForceLandscapeAlternatesBooleanStateFlow() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val controller = Phase2MirrorSessionController(createStubContext(), renderer, testScope)

        assertFalse(controller.isForceLandscape.value)

        assertTrue(controller.toggleForceLandscape())
        assertTrue(controller.isForceLandscape.value)

        assertFalse(controller.toggleForceLandscape())
        assertFalse(controller.isForceLandscape.value)

        assertTrue(controller.toggleForceLandscape())
        assertTrue(controller.isForceLandscape.value)
    }

    @Test
    fun screenMirrorCarVideoSourceExposesContractAndCyclesScaleModes() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val controller = Phase2MirrorSessionController(createStubContext(), renderer, testScope)
        val videoSource = ScreenMirrorCarVideoSource(renderer, controller.state, testScope)

        assertEquals("phase2-screen-mirror", videoSource.id)
        assertEquals(VideoSourceState.WaitingPermission, videoSource.state.value)
        assertEquals(CarScaleMode.FIT, videoSource.scaleMode.value)

        MirroringRuntime.markActive(width = 1080, height = 2400)
        assertEquals(VideoSourceState.Active, videoSource.state.value)

        assertEquals(CarScaleMode.FILL, videoSource.cycleScaleMode())
        assertEquals(CarScaleMode.FILL, videoSource.scaleMode.value)
        assertEquals(ScaleMode.FILL, renderer.scaleMode.value)
        assertEquals(ScaleMode.FILL, renderer.snapshot.value.scaleMode)

        assertEquals(CarScaleMode.CROP, videoSource.cycleScaleMode())
        assertEquals(CarScaleMode.CROP, videoSource.scaleMode.value)
        assertEquals(ScaleMode.CROP, renderer.scaleMode.value)
        assertEquals(ScaleMode.CROP, renderer.snapshot.value.scaleMode)

        assertEquals(CarScaleMode.FIT, videoSource.cycleScaleMode())
        assertEquals(CarScaleMode.FIT, videoSource.scaleMode.value)
        assertEquals(ScaleMode.FIT, renderer.scaleMode.value)
        assertEquals(ScaleMode.FIT, renderer.snapshot.value.scaleMode)

        videoSource.updateVisibleArea(0, 0, 1280, 720)
        videoSource.updateStableArea(20, 20, 1260, 700)
        videoSource.onTouchClick(640f, 360f)
        videoSource.onTouchScroll(16f, -12f)
        videoSource.detachOutputSurface()
        assertEquals(1L, readSurfaceGeneration(renderer))
    }

    @Test
    fun scaleModeAndCarScaleModeMaintainOneToOneSymmetry() {
        assertEquals(ScaleMode.entries.size, CarScaleMode.entries.size)
        assertEquals(
            listOf("FIT", "FILL", "CROP"),
            ScaleMode.entries.map { it.name }
        )
        assertEquals(
            ScaleMode.entries.map { it.name },
            CarScaleMode.entries.map { it.name }
        )
        assertEquals(
            ScaleMode.entries.map { it.ordinal },
            CarScaleMode.entries.map { it.ordinal }
        )
    }

    @Test
    fun seededPropertyTransitionsKeepControllerAndVideoSourceConsistent() {
        val renderer = createJvmSafeGlMirrorRenderer()
        val controller = Phase2MirrorSessionController(createStubContext(), renderer, testScope)
        val videoSource = ScreenMirrorCarVideoSource(renderer, controller.state, testScope)
        val rng = Random(20261116)

        var expectedVideoState: VideoSourceState = VideoSourceState.WaitingPermission
        var expectedLandscape = false
        var expectedScaleOrdinal = 0
        var expectedDetachCount = 0L

        repeat(120) { step ->
            when (rng.nextInt(7)) {
                0 -> {
                    MirroringRuntime.markWaitingConsent()
                    expectedVideoState = VideoSourceState.WaitingPermission
                }
                1 -> {
                    MirroringRuntime.markStarting()
                    expectedVideoState = VideoSourceState.WaitingPermission
                }
                2 -> {
                    MirroringRuntime.markActive(1080, 2400)
                    expectedVideoState = VideoSourceState.Active
                }
                3 -> {
                    MirroringRuntime.markError("err-$step")
                    expectedVideoState = VideoSourceState.WaitingPermission
                }
                4 -> {
                    controller.stopSession()
                    expectedVideoState = VideoSourceState.WaitingPermission
                    expectedDetachCount += 1L
                }
                5 -> {
                    expectedLandscape = !expectedLandscape
                    assertEquals("step=$step", expectedLandscape, controller.toggleForceLandscape())
                }
                else -> {
                    expectedScaleOrdinal = (expectedScaleOrdinal + 1) % CarScaleMode.entries.size
                    val expectedMode = CarScaleMode.entries[expectedScaleOrdinal]
                    assertEquals("step=$step", expectedMode, videoSource.cycleScaleMode())
                }
            }
            assertEquals("step=$step", expectedVideoState, controller.state.value)
            assertEquals("step=$step", expectedVideoState, videoSource.state.value)
            assertEquals("step=$step", expectedLandscape, controller.isForceLandscape.value)
            assertEquals("step=$step", CarScaleMode.entries[expectedScaleOrdinal], videoSource.scaleMode.value)
            assertEquals("step=$step", expectedDetachCount, readSurfaceGeneration(renderer))
        }
    }

    @Test
    fun mirrorControlStateMapperMapsAllFourSessionStates() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )

        val ready = MirrorControlStateMapper.map(MirroringSessionState.WaitingConsent, snapshot)
        assertEquals(
            MirrorControlUiState.Ready(captureWidth = 1080, captureHeight = 2400, scaleMode = ScaleMode.FIT),
            ready
        )

        val loading = MirrorControlStateMapper.map(MirroringSessionState.Starting, snapshot)
        assertEquals(MirrorControlUiState.Loading(scaleMode = ScaleMode.FIT), loading)

        val active =
            MirrorControlStateMapper.map(
                MirroringSessionState.Active(captureWidth = 864, captureHeight = 1920),
                snapshot
            )
        assertEquals(
            MirrorControlUiState.Active(
                captureWidth = 864,
                captureHeight = 1920,
                drawnWidth = 324,
                drawnHeight = 720,
                scaleMode = ScaleMode.FIT
            ),
            active
        )

        val error =
            MirrorControlStateMapper.map(
                MirroringSessionState.Error("Consentimento negado"),
                snapshot
            )
        assertEquals(
            MirrorControlUiState.Error(message = "Consentimento negado", scaleMode = ScaleMode.FIT),
            error
        )
    }

    @Test
    fun mirrorControlStateMapperClampsNegativeDrawnBoundsAndPreservesScaleModes() {
        val invertedSnapshot =
            TransformSnapshot(
                carSurfaceWidth = 800,
                carSurfaceHeight = 480,
                visibleRect = ViewportRect(0f, 0f, 800f, 480f),
                drawnRect = ViewportRect(100f, 100f, 50f, 40f),
                phoneWidth = 1080,
                phoneHeight = 2400,
                scaleMode = ScaleMode.CROP
            )
        val clampedActive =
            MirrorControlStateMapper.map(
                MirroringSessionState.Active(captureWidth = 1080, captureHeight = 1920),
                invertedSnapshot
            )
        assertEquals(
            MirrorControlUiState.Active(
                captureWidth = 1080,
                captureHeight = 1920,
                drawnWidth = 0,
                drawnHeight = 0,
                scaleMode = ScaleMode.CROP
            ),
            clampedActive
        )

        ScaleMode.entries.forEach { mode ->
            val modeSnapshot = invertedSnapshot.copy(
                drawnRect = ViewportRect(10.2f, 20.6f, 210.7f, 120.4f),
                scaleMode = mode
            )
            assertEquals(
                mode,
                MirrorControlStateMapper.map(MirroringSessionState.WaitingConsent, modeSnapshot).scaleMode
            )
            assertEquals(
                mode,
                MirrorControlStateMapper.map(MirroringSessionState.Starting, modeSnapshot).scaleMode
            )
            val active =
                MirrorControlStateMapper.map(
                    MirroringSessionState.Active(1280, 720),
                    modeSnapshot
                ) as MirrorControlUiState.Active
            assertEquals(201, active.drawnWidth)
            assertEquals(100, active.drawnHeight)
            assertEquals(mode, active.scaleMode)
            assertEquals(
                mode,
                MirrorControlStateMapper.map(MirroringSessionState.Error("falha"), modeSnapshot).scaleMode
            )
        }
    }

    private fun createStubContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private fun createJvmSafeGlMirrorRenderer(): GlMirrorRenderer {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val renderer = allocateMethod.invoke(unsafeInstance, GlMirrorRenderer::class.java) as GlMirrorRenderer

        val zeroRect = ViewportRect(0f, 0f, 0f, 0f)
        val scaleFlow = MutableStateFlow(ScaleMode.FIT)
        val snapshotFlow: MutableStateFlow<TransformSnapshot> =
            MutableStateFlow(
                TransformCalculator.calculateSnapshot(
                    surfaceWidth = 0,
                    surfaceHeight = 0,
                    visibleRect = zeroRect,
                    sourceWidth = 1080,
                    sourceHeight = 2400,
                    scaleMode = ScaleMode.FIT
                )
            )

        setField(renderer, "stateLock", Any())
        setField(renderer, "surfaceLock", Any())
        setField(renderer, "released", AtomicBoolean(true))
        setField(renderer, "surfaceGeneration", AtomicLong(0L))
        setField(renderer, "sourceWidth", 1080)
        setField(renderer, "sourceHeight", 2400)
        setField(renderer, "visibleRect", zeroRect)
        setField(renderer, "currentScaleMode", ScaleMode.FIT)
        setField(renderer, "_scaleMode", scaleFlow)
        setField(renderer, "scaleMode", scaleFlow.asStateFlow())
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())
        return renderer
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    private fun readSurfaceGeneration(renderer: GlMirrorRenderer): Long {
        val field = GlMirrorRenderer::class.java.getDeclaredField("surfaceGeneration")
        field.isAccessible = true
        return (field.get(renderer) as AtomicLong).get()
    }
}
