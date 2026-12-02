package com.keel.auto.carbridge

import android.content.Context
import android.content.ContextWrapper
import com.keel.auto.MirrorControlStateMapper
import com.keel.auto.MirrorControlUiState
import com.keel.auto.core.carbridge.VideoSourceState
import com.keel.auto.core.input.GlobalInputAction
import com.keel.auto.core.input.InputBridge
import com.keel.auto.core.input.InputRuntime
import com.keel.auto.core.mirroring.GlMirrorRenderer
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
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
 * JVM unit tests for Phase 4 `:app` launcher, force-landscape session controls, and
 * [MirrorControlStateMapper] permission/dock state propagation.
 */
class Phase4LauncherWiringTest {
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
    fun accessibilityCarInputSinkPerformHomeUsesCarLauncherFirstWhenHandled() {
        val bridge = RecordingGlobalActionBridge(globalActionResult = true)
        InputRuntime.registerBridge(bridge)

        var launchCalls = 0
        val disabledActions = mutableListOf<GlobalInputAction>()
        val sink =
            AccessibilityCarInputSink(
                onServiceDisabled = { disabledActions += it },
                onLaunchCarLauncher = {
                    launchCalls++
                    true
                }
            )

        sink.performHome()

        assertEquals(1, launchCalls)
        assertTrue(bridge.globalActions.isEmpty())
        assertTrue(disabledActions.isEmpty())
    }

    @Test
    fun accessibilityCarInputSinkPerformHomeFallsBackToGlobalHomeWhenLauncherReturnsFalse() {
        val bridge = RecordingGlobalActionBridge(globalActionResult = true)
        InputRuntime.registerBridge(bridge)

        var launchCalls = 0
        val disabledActions = mutableListOf<GlobalInputAction>()
        val sink =
            AccessibilityCarInputSink(
                onServiceDisabled = { disabledActions += it },
                onLaunchCarLauncher = {
                    launchCalls++
                    false
                }
            )

        sink.performHome()

        assertEquals(1, launchCalls)
        assertEquals(listOf(GlobalInputAction.HOME), bridge.globalActions)
        assertTrue(disabledActions.isEmpty())

        // Without an active accessibility bridge, fallback still invokes onServiceDisabled(HOME).
        InputRuntime.registerBridge(null)
        sink.performHome()

        assertEquals(2, launchCalls)
        assertEquals(listOf(GlobalInputAction.HOME), disabledActions)
    }

    @Test
    fun phase2MirrorSessionControllerToggleForceLandscapeUpdatesStateAndRequiresOverlayPermissionOnFailure() {
        val togglerCalls = mutableListOf<Boolean>()
        var nextEnableResult = true
        var overlayPermissionCalls = 0
        val controller =
            Phase2MirrorSessionController(
                context = createJvmFakeContext(),
                renderer = createJvmSafeGlMirrorRenderer(),
                scope = testScope,
                forceLandscapeToggler = { enable ->
                    togglerCalls += enable
                    if (enable) nextEnableResult else false
                },
                onOverlayPermissionRequired = { overlayPermissionCalls++ }
            )

        assertFalse(controller.isForceLandscape.value)

        // Enabling succeeds -> updates isForceLandscape to true without requesting overlay permission.
        assertTrue(controller.toggleForceLandscape())
        assertTrue(controller.isForceLandscape.value)
        assertEquals(listOf(true), togglerCalls)
        assertEquals(0, overlayPermissionCalls)

        // Toggling again disables force landscape.
        assertFalse(controller.toggleForceLandscape())
        assertFalse(controller.isForceLandscape.value)
        assertEquals(listOf(true, false), togglerCalls)
        assertEquals(0, overlayPermissionCalls)

        // Enabling returns false -> keeps isForceLandscape false and invokes onOverlayPermissionRequired.
        nextEnableResult = false
        assertFalse(controller.toggleForceLandscape())
        assertFalse(controller.isForceLandscape.value)
        assertEquals(listOf(true, false, true), togglerCalls)
        assertEquals(1, overlayPermissionCalls)
    }

    @Test
    fun phase2MirrorSessionControllerStopSessionResetsForceLandscapeAndInvokesOnMirrorStopped() {
        var mirrorStoppedCalls = 0
        val controller =
            Phase2MirrorSessionController(
                context = createJvmFakeContext(),
                renderer = createJvmSafeGlMirrorRenderer(),
                scope = testScope,
                forceLandscapeToggler = { enable -> enable },
                onMirrorStopped = { mirrorStoppedCalls++ }
            )

        MirroringRuntime.markActive(width = 1080, height = 2400)
        assertEquals(VideoSourceState.Active, controller.state.value)
        assertTrue(controller.toggleForceLandscape())
        assertTrue(controller.isForceLandscape.value)

        controller.stopSession()

        assertFalse(controller.isForceLandscape.value)
        assertEquals(1, mirrorStoppedCalls)
        assertEquals(MirroringSessionState.WaitingConsent, MirroringRuntime.sessionState.value)
        assertEquals(VideoSourceState.WaitingPermission, controller.state.value)
    }

    @Test
    fun mirrorControlStateMapperPropagatesPermissionsForceLandscapeAndFloatingDockAcrossAllStates() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val sessionStates =
            listOf(
                MirroringSessionState.WaitingConsent,
                MirroringSessionState.Starting,
                MirroringSessionState.Active(captureWidth = 1080, captureHeight = 2400),
                MirroringSessionState.Error("Mirroring error")
            )
        val flagMatrix =
            listOf(
                MapperFlagCase(overlay = true, notification = false, forceLandscape = true, floatingDock = true),
                MapperFlagCase(overlay = true, notification = true, forceLandscape = false, floatingDock = false),
                MapperFlagCase(overlay = false, notification = false, forceLandscape = true, floatingDock = false),
                MapperFlagCase(overlay = false, notification = true, forceLandscape = false, floatingDock = true)
            )

        sessionStates.forEach { sessionState ->
            assertMappedFlags(MirrorControlStateMapper.map(sessionState, snapshot), false, true, false, false)
            flagMatrix.forEach { flags ->
                val mapped =
                    MirrorControlStateMapper.map(
                        sessionState = sessionState,
                        snapshot = snapshot,
                        overlayPermissionGranted = flags.overlay,
                        notificationPermissionGranted = flags.notification,
                        isForceLandscape = flags.forceLandscape,
                        isFloatingDockEnabled = flags.floatingDock
                    )
                assertMappedFlags(
                    mapped = mapped,
                    overlay = flags.overlay,
                    notification = flags.notification,
                    forceLandscape = flags.forceLandscape,
                    floatingDock = flags.floatingDock
                )
            }
        }

        assertTrue(MirrorControlStateMapper.map(sessionStates[0], snapshot) is MirrorControlUiState.Ready)
        assertTrue(MirrorControlStateMapper.map(sessionStates[1], snapshot) is MirrorControlUiState.Loading)
        assertTrue(MirrorControlStateMapper.map(sessionStates[2], snapshot) is MirrorControlUiState.Active)
        assertTrue(MirrorControlStateMapper.map(sessionStates[3], snapshot) is MirrorControlUiState.Error)
    }

    private fun assertMappedFlags(
        mapped: MirrorControlUiState,
        overlay: Boolean,
        notification: Boolean,
        forceLandscape: Boolean,
        floatingDock: Boolean
    ) {
        assertEquals(overlay, mapped.overlayPermissionGranted)
        assertEquals(notification, mapped.notificationPermissionGranted)
        assertEquals(forceLandscape, mapped.isForceLandscape)
        assertEquals(floatingDock, mapped.isFloatingDockEnabled)
    }

    private data class MapperFlagCase(
        val overlay: Boolean,
        val notification: Boolean,
        val forceLandscape: Boolean,
        val floatingDock: Boolean
    )

    private class RecordingGlobalActionBridge(private val globalActionResult: Boolean = true) : InputBridge {
        val globalActions = mutableListOf<GlobalInputAction>()

        override fun currentDisplaySize(): Pair<Int, Int>? = null

        override fun dispatchTap(phoneX: Float, phoneY: Float) = Unit

        override fun dispatchSwipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) = Unit

        override fun performGlobalAction(action: GlobalInputAction): Boolean {
            globalActions += action
            return globalActionResult
        }
    }

    private class JvmFakeAppContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    private fun createJvmFakeContext(): Context = allocateWithoutConstructor(JvmFakeAppContext::class.java)

    private fun createJvmSafeGlMirrorRenderer(): GlMirrorRenderer {
        val initialSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val renderer = allocateWithoutConstructor(GlMirrorRenderer::class.java)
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
    private fun <T> allocateWithoutConstructor(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateMethod.invoke(unsafeInstance, clazz) as T
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }
}
