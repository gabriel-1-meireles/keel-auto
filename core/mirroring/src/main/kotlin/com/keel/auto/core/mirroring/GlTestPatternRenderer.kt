package com.keel.auto.core.mirroring

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Dedicated KeelGLThread OpenGL ES 2.0 test-pattern renderer for Phase 1 Android Auto bring-up.
 * Owns all EGL14 and GLES20 state on a single HandlerThread and publishes immutable TransformSnapshots.
 */
class GlTestPatternRenderer(
    private val sourceWidth: Int = DEFAULT_SOURCE_WIDTH,
    private val sourceHeight: Int = DEFAULT_SOURCE_HEIGHT
) {
    private val stateLock = Any()
    private val surfaceLock = Any()
    private val pulseLock = Any()

    private val released = AtomicBoolean(false)
    private val surfaceGeneration = AtomicLong(0L)

    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var visibleRect = ViewportRect(0f, 0f, 0f, 0f)
    private var hasExplicitVisibleArea = false
    private var currentScaleMode = ScaleMode.FIT
    private var attachedSurface: Surface? = null

    private var lastPulseX = 0f
    private var lastPulseY = 0f
    private var lastPulseTimeMs = 0L

    private val _scaleMode = MutableStateFlow(ScaleMode.FIT)
    val scaleMode: StateFlow<ScaleMode> = _scaleMode.asStateFlow()

    private val _snapshot =
        MutableStateFlow(
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 0,
                surfaceHeight = 0,
                visibleRect = visibleRect,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                scaleMode = ScaleMode.FIT
            )
        )
    val snapshot: StateFlow<TransformSnapshot> = _snapshot.asStateFlow()

    private val eglContext = EglSurfaceContext()
    private val glProgram = TestPatternGlProgram()

    private val glThread = HandlerThread(GL_THREAD_NAME).apply { start() }
    private val glHandler = Handler(glThread.looper)

    private val frameRunnable =
        Runnable {
            val generation = surfaceGeneration.get()
            if (renderFrame(generation)) {
                scheduleNextFrame()
            }
        }

    /** Attaches a new car [surface] of [width]x[height] and starts rendering on KeelGLThread. */
    fun attachSurface(surface: Surface, width: Int, height: Int) {
        val validDimensions = width > 0 && height > 0
        if (released.get() || !validDimensions || !surface.isValid) {
            return
        }
        synchronized(stateLock) {
            val dimensionsChanged = surfaceWidth > 0 && (surfaceWidth != width || surfaceHeight != height)
            surfaceWidth = width
            surfaceHeight = height
            val fullSurface = ViewportRect(0f, 0f, width.toFloat(), height.toFloat())
            visibleRect =
                if (!hasExplicitVisibleArea || dimensionsChanged) {
                    hasExplicitVisibleArea = false
                    fullSurface
                } else {
                    TransformCalculator.clampVisibleRect(visibleRect, width, height) ?: fullSurface
                }
            publishSnapshotLocked()
        }
        val generation =
            synchronized(surfaceLock) {
                attachedSurface = surface
                surfaceGeneration.incrementAndGet()
            }
        glHandler.removeCallbacks(frameRunnable)
        if (!released.get() && glThread.isAlive) {
            glHandler.post { attachOnGlThread(surface, generation) }
        }
    }

    /** Updates the unobscured car surface area reported by SurfaceCallback.onVisibleAreaChanged. */
    fun updateVisibleArea(left: Int, top: Int, right: Int, bottom: Int) {
        if (released.get()) {
            return
        }
        synchronized(stateLock) {
            val rawRect = ViewportRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())
            val clamped = TransformCalculator.clampVisibleRect(rawRect, surfaceWidth, surfaceHeight) ?: return
            visibleRect = clamped
            hasExplicitVisibleArea = true
            publishSnapshotLocked()
        }
        triggerImmediateRender()
    }

    /** Applies [mode] and recomputes the published [TransformSnapshot]. */
    fun setScaleMode(mode: ScaleMode) {
        if (released.get()) {
            return
        }
        synchronized(stateLock) {
            currentScaleMode = mode
            _scaleMode.value = mode
            publishSnapshotLocked()
        }
        triggerImmediateRender()
    }

    /** Cycles through [ScaleMode.FIT], [ScaleMode.FILL], and [ScaleMode.CROP]. */
    fun cycleScaleMode(): ScaleMode {
        val nextMode =
            synchronized(stateLock) {
                val entries = ScaleMode.entries
                val next = entries[(currentScaleMode.ordinal + 1) % entries.size]
                currentScaleMode = next
                _scaleMode.value = next
                publishSnapshotLocked()
                next
            }
        triggerImmediateRender()
        return nextMode
    }

    /** Triggers a short visual pulse marker on the grid at ([carX], [carY]) in car pixels. */
    fun onInteractionPulse(carX: Float, carY: Float) {
        if (released.get()) {
            return
        }
        synchronized(pulseLock) {
            lastPulseX = carX
            lastPulseY = carY
            lastPulseTimeMs = SystemClock.uptimeMillis()
        }
        triggerImmediateRender()
    }

    /** Detaches the current car surface and synchronously releases its EGLSurface on KeelGLThread. */
    fun detachSurface() {
        val generation =
            synchronized(surfaceLock) {
                attachedSurface = null
                surfaceGeneration.incrementAndGet()
            }
        glHandler.removeCallbacks(frameRunnable)
        if (Thread.currentThread() === glThread) {
            eglContext.destroyWindowSurface()
        } else if (glThread.isAlive && !released.get()) {
            runOnGlSync {
                if (surfaceGeneration.get() == generation) {
                    eglContext.destroyWindowSurface()
                }
            }
        }
    }

    /** Permanently stops KeelGLThread and releases all EGL and GLES20 resources. */
    fun release() {
        if (!released.compareAndSet(false, true)) {
            return
        }
        synchronized(surfaceLock) {
            attachedSurface = null
            surfaceGeneration.incrementAndGet()
        }
        glHandler.removeCallbacksAndMessages(null)
        if (Thread.currentThread() === glThread) {
            glProgram.release()
            eglContext.release()
            glThread.quitSafely()
        } else if (glThread.isAlive) {
            runOnGlSync {
                glProgram.release()
                eglContext.release()
            }
            glThread.quitSafely()
        }
    }

    private fun attachOnGlThread(surface: Surface, generation: Long) {
        val stillCurrent = !released.get() && surfaceGeneration.get() == generation && surface.isValid
        if (stillCurrent && eglContext.attachWindowSurface(surface)) {
            glProgram.ensureInitialized()
            if (renderFrame(generation)) {
                scheduleNextFrame()
            }
        }
    }

    private fun triggerImmediateRender() {
        if (!released.get() && glThread.isAlive) {
            val generation = surfaceGeneration.get()
            glHandler.post {
                if (!released.get() && surfaceGeneration.get() == generation) {
                    glHandler.removeCallbacks(frameRunnable)
                    if (renderFrame(generation)) {
                        scheduleNextFrame()
                    }
                }
            }
        }
    }

    private fun scheduleNextFrame() {
        if (!released.get() && glThread.isAlive) {
            glHandler.removeCallbacks(frameRunnable)
            glHandler.postDelayed(frameRunnable, FRAME_INTERVAL_MS)
        }
    }

    private fun renderFrame(expectedGeneration: Long): Boolean {
        val surface =
            if (released.get() || surfaceGeneration.get() != expectedGeneration) {
                null
            } else {
                synchronized(surfaceLock) {
                    if (surfaceGeneration.get() == expectedGeneration) attachedSurface else null
                }
            }
        val currentSnapshot = synchronized(stateLock) { _snapshot.value }
        val surfaceReady = surface != null && surface.isValid && eglContext.canSwap()
        val viewportReady = currentSnapshot.carSurfaceWidth > 0 && currentSnapshot.carSurfaceHeight > 0

        var swapped = false
        if (surfaceReady && viewportReady && eglContext.makeCurrent()) {
            val nowMs = SystemClock.uptimeMillis()
            val phase = (nowMs % SWEEP_PERIOD_MS).toFloat() / SWEEP_PERIOD_MS.toFloat()
            glProgram.drawFrame(currentSnapshot, phase, activePulse(nowMs))
            val stillValid = !released.get() && surfaceGeneration.get() == expectedGeneration
            if (stillValid && surface?.isValid == true) {
                swapped = eglContext.swapBuffers()
            }
        }
        return swapped
    }

    private fun activePulse(nowMs: Long): InteractionPulse? = synchronized(pulseLock) {
        val elapsed = nowMs - lastPulseTimeMs
        if (lastPulseTimeMs <= 0L || elapsed !in 0L until PULSE_DURATION_MS) {
            null
        } else {
            InteractionPulse(
                x = lastPulseX,
                y = lastPulseY,
                ageFraction = elapsed.toFloat() / PULSE_DURATION_MS.toFloat()
            )
        }
    }

    private fun publishSnapshotLocked() {
        _snapshot.value =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = surfaceWidth,
                surfaceHeight = surfaceHeight,
                visibleRect = visibleRect,
                sourceWidth = sourceWidth,
                sourceHeight = sourceHeight,
                scaleMode = currentScaleMode
            )
    }

    private fun runOnGlSync(block: () -> Unit) {
        val latch = CountDownLatch(1)
        val posted =
            glHandler.post {
                try {
                    block()
                } finally {
                    latch.countDown()
                }
            }
        if (posted) {
            latch.await(DETACH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private companion object {
        private const val GL_THREAD_NAME = "KeelGLThread"
        private const val DEFAULT_SOURCE_WIDTH = 1080
        private const val DEFAULT_SOURCE_HEIGHT = 2400
        private const val FRAME_INTERVAL_MS = 33L
        private const val SWEEP_PERIOD_MS = 2400L
        private const val PULSE_DURATION_MS = 800L
        private const val DETACH_TIMEOUT_MS = 500L
    }
}
