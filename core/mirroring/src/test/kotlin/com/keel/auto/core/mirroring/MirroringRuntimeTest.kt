package com.keel.auto.core.mirroring

import android.view.Surface
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for [MirroringRuntime] session state lifecycle, sink management, and stop handling.
 *
 * @invariant INV-MIR-04 MirroringRuntime tracks foreground-service capture lifecycle transitions cleanly.
 * @invariant INV-MIR-05 Single-use MediaProjection teardown returns session state to WaitingConsent
 *     and clears stale callbacks and input sinks deterministically.
 */
class MirroringRuntimeTest {
    private class FakeMirrorInputSurfaceSink : MirrorInputSurfaceSink {
        val preparedSizes = mutableListOf<Pair<Int, Int>>()
        val updatedSourceSizes = mutableListOf<Pair<Int, Int>>()
        var clearCalls = 0

        override fun prepareInputSurface(width: Int, height: Int): Surface? {
            preparedSizes += width to height
            return null
        }

        override fun updateSourceSize(width: Int, height: Int) {
            updatedSourceSizes += width to height
        }

        override fun clearInputSurface() {
            clearCalls += 1
        }
    }

    @Before
    fun setUp() {
        MirroringRuntime.resetForTest()
    }

    @After
    fun tearDown() {
        MirroringRuntime.resetForTest()
    }

    @Test
    fun initialAndResetStateIsWaitingConsentWithNullSink() {
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
        assertNull(MirroringRuntime.getInputSink())
        assertEquals(
            MirroringSessionState.WaitingConsent,
            runBlocking { MirroringRuntime.sessionState.first() }
        )
    }

    @Test
    fun sessionTransitionsWaitingConsentStartingActiveAndBackToWaitingConsent() {
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)

        MirroringRuntime.markStarting()
        assertEquals(MirroringSessionState.Starting, MirroringRuntime.sessionState.value)

        MirroringRuntime.markActive(width = 864, height = 1920)
        assertEquals(MirroringSessionState.Active(864, 1920), MirroringRuntime.sessionState.value)

        MirroringRuntime.markActive(width = 1920, height = 864)
        assertEquals(MirroringSessionState.Active(1920, 864), MirroringRuntime.sessionState.value)

        MirroringRuntime.markWaitingConsent()
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
    }

    @Test
    fun errorStateStoresMessageAndRecoversToWaitingConsentOrStarting() {
        MirroringRuntime.markStarting()
        MirroringRuntime.markError("Projection permission denied")
        assertEquals(
            MirroringSessionState.Error("Projection permission denied"),
            MirroringRuntime.sessionState.value
        )

        MirroringRuntime.markWaitingConsent()
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)

        MirroringRuntime.markError("VirtualDisplay disconnected")
        assertEquals(
            MirroringSessionState.Error("VirtualDisplay disconnected"),
            MirroringRuntime.sessionState.value
        )

        MirroringRuntime.markStarting()
        MirroringRuntime.markActive(1280, 720)
        assertEquals(MirroringSessionState.Active(1280, 720), MirroringRuntime.sessionState.value)
    }

    @Test
    fun requestStopInvokesRegisteredStopHandlerAndAllowsReplacement() {
        var firstHandlerCalls = 0
        var secondHandlerCalls = 0

        MirroringRuntime.markActive(864, 1920)
        MirroringRuntime.registerStopHandler { firstHandlerCalls += 1 }
        MirroringRuntime.requestStop()

        assertEquals(1, firstHandlerCalls)
        assertEquals(MirroringSessionState.Active(864, 1920), MirroringRuntime.sessionState.value)

        MirroringRuntime.registerStopHandler {
            secondHandlerCalls += 1
            MirroringRuntime.markWaitingConsent()
        }
        MirroringRuntime.requestStop()

        assertEquals(1, firstHandlerCalls)
        assertEquals(1, secondHandlerCalls)
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
    }

    @Test
    fun requestStopFallsBackToWaitingConsentWhenNoHandlerIsRegistered() {
        MirroringRuntime.markActive(1080, 1920)
        MirroringRuntime.requestStop()
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)

        MirroringRuntime.markError("Transient error")
        MirroringRuntime.requestStop()
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)

        var staleHandlerCalls = 0
        MirroringRuntime.registerStopHandler { staleHandlerCalls += 1 }
        MirroringRuntime.registerStopHandler(null)
        MirroringRuntime.markStarting()
        MirroringRuntime.requestStop()

        assertEquals(0, staleHandlerCalls)
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
    }

    @Test
    fun sinkRegistrationReplacementAndUnregistrationManageActiveSink() {
        val firstSink = FakeMirrorInputSurfaceSink()
        val secondSink = FakeMirrorInputSurfaceSink()

        MirroringRuntime.registerInputSink(firstSink)
        assertSame(firstSink, MirroringRuntime.getInputSink())

        val registered = MirroringRuntime.getInputSink()
        assertTrue(registered === firstSink)
        assertNull(registered?.prepareInputSurface(864, 1920))
        registered?.updateSourceSize(1080, 2400)
        registered?.clearInputSurface()

        assertEquals(listOf(864 to 1920), firstSink.preparedSizes)
        assertEquals(listOf(1080 to 2400), firstSink.updatedSourceSizes)
        assertEquals(1, firstSink.clearCalls)

        MirroringRuntime.registerInputSink(secondSink)
        assertSame(secondSink, MirroringRuntime.getInputSink())

        MirroringRuntime.registerInputSink(null)
        assertNull(MirroringRuntime.getInputSink())
    }

    @Test
    fun resetForTestClearsSessionStateSinkAndStopHandler() {
        val sink = FakeMirrorInputSurfaceSink()
        var stopHandlerInvoked = false

        MirroringRuntime.markActive(1440, 2560)
        MirroringRuntime.registerInputSink(sink)
        MirroringRuntime.registerStopHandler { stopHandlerInvoked = true }

        MirroringRuntime.resetForTest()

        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
        assertNull(MirroringRuntime.getInputSink())

        MirroringRuntime.requestStop()
        assertFalse(stopHandlerInvoked)
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
    }

    @Test
    fun targetOutputDimensionsDefaultsToNullAndReturnsOverriddenDimensions() {
        val defaultSink = FakeMirrorInputSurfaceSink()
        assertNull(defaultSink.targetOutputDimensions())

        MirroringRuntime.registerInputSink(defaultSink)
        assertNull(MirroringRuntime.getInputSink()?.targetOutputDimensions())

        var configuredTarget: Pair<Int, Int>? = 1816 to 696
        val overriddenSink =
            object : MirrorInputSurfaceSink {
                override fun prepareInputSurface(width: Int, height: Int): Surface? = null

                override fun updateSourceSize(width: Int, height: Int) = Unit

                override fun clearInputSurface() = Unit

                override fun targetOutputDimensions(): Pair<Int, Int>? = configuredTarget
            }

        MirroringRuntime.registerInputSink(overriddenSink)
        assertEquals(1816 to 696, MirroringRuntime.getInputSink()?.targetOutputDimensions())

        configuredTarget = null
        assertNull(MirroringRuntime.getInputSink()?.targetOutputDimensions())
    }

    @Test
    fun updateCaptureDimensionsDefaultsToNoOpAndForwardsWhenOverridden() {
        val defaultSink = FakeMirrorInputSurfaceSink()
        defaultSink.updateCaptureDimensions(864, 1920)

        var recordedCapture: Pair<Int, Int>? = null
        val overriddenSink =
            object : MirrorInputSurfaceSink {
                override fun prepareInputSurface(width: Int, height: Int): Surface? = null

                override fun updateSourceSize(width: Int, height: Int) = Unit

                override fun clearInputSurface() = Unit

                override fun updateCaptureDimensions(width: Int, height: Int) {
                    recordedCapture = width to height
                }
            }

        MirroringRuntime.registerInputSink(overriddenSink)
        MirroringRuntime.getInputSink()?.updateCaptureDimensions(1080, 2400)
        assertEquals(1080 to 2400, recordedCapture)
    }

    @Test
    fun captureBindingInvokesPauseAndResumeAndResetsCleanly() {
        var pauseCalls = 0
        var resumeCalls = 0

        MirroringRuntime.captureBinding =
            MirrorCaptureBinding(
                onPause = { pauseCalls += 1 },
                onResume = { resumeCalls += 1 }
            )

        MirroringRuntime.setCapturePaused(true)
        MirroringRuntime.setCapturePaused(false)
        assertEquals(1, pauseCalls)
        assertEquals(1, resumeCalls)

        MirroringRuntime.captureBinding = null
        MirroringRuntime.setCapturePaused(true)
        MirroringRuntime.setCapturePaused(false)
        assertEquals(1, pauseCalls)
        assertEquals(1, resumeCalls)

        MirroringRuntime.captureBinding =
            MirrorCaptureBinding(
                onPause = { pauseCalls += 1 },
                onResume = { resumeCalls += 1 }
            )
        MirroringRuntime.resetForTest()
        MirroringRuntime.setCapturePaused(true)
        MirroringRuntime.setCapturePaused(false)
        assertEquals(1, pauseCalls)
        assertEquals(1, resumeCalls)
    }

    @Test
    fun capturePausedTransitionsAcrossPauseResumeMarkWaitingConsentAndReset() {
        assertFalse(MirroringRuntime.capturePaused.value)

        // Without captureBinding, setCapturePaused is a no-op on capturePaused.
        MirroringRuntime.setCapturePaused(true)
        assertFalse(MirroringRuntime.capturePaused.value)

        var pauseCalls = 0
        var resumeCalls = 0
        MirroringRuntime.captureBinding =
            MirrorCaptureBinding(
                onPause = { pauseCalls += 1 },
                onResume = { resumeCalls += 1 }
            )

        MirroringRuntime.setCapturePaused(true)
        assertTrue(MirroringRuntime.capturePaused.value)
        assertEquals(1, pauseCalls)

        MirroringRuntime.setCapturePaused(false)
        assertFalse(MirroringRuntime.capturePaused.value)
        assertEquals(1, resumeCalls)

        // markWaitingConsent resets capturePaused back to false.
        MirroringRuntime.markActive(1080, 2400)
        MirroringRuntime.setCapturePaused(true)
        assertTrue(MirroringRuntime.capturePaused.value)
        MirroringRuntime.markWaitingConsent()
        assertFalse(MirroringRuntime.capturePaused.value)

        // resetForTest clears captureBinding and resets capturePaused to false.
        MirroringRuntime.setCapturePaused(true)
        assertTrue(MirroringRuntime.capturePaused.value)
        MirroringRuntime.resetForTest()
        assertFalse(MirroringRuntime.capturePaused.value)
        assertNull(MirroringRuntime.captureBinding)
    }
}
