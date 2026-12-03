package com.keel.auto.core.mirroring

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager

/**
 * Owns the VirtualDisplay bound to MediaProjection and keeps its dimensions synchronized
 * with physical display rotation and resolution changes via DisplayManager.DisplayListener.
 */
class VirtualDisplayController(context: Context) {
    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var virtualDisplay: VirtualDisplay? = null
    private var currentCaptureSize: CaptureSize? = null
    private var listenerRegistered = false
    private var outputPaused = false

    private val displayListener =
        object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit

            override fun onDisplayRemoved(displayId: Int) = Unit

            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    handleDefaultDisplayChanged()
                }
            }
        }

    /**
     * Prepares the OES input Surface from MirroringRuntime, creates a VirtualDisplay from
     * [mediaProjection], and begins listening for default display configuration changes.
     */
    fun start(mediaProjection: MediaProjection): CaptureSize? {
        val initialSize = computeCurrentCaptureSize()
        val sink = MirroringRuntime.getInputSink()
        val inputSurface = sink?.prepareInputSurface(initialSize.width, initialSize.height)
        val createdDisplay =
            if (inputSurface != null) {
                mediaProjection.createVirtualDisplay(
                    VIRTUAL_DISPLAY_NAME,
                    initialSize.width,
                    initialSize.height,
                    initialSize.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    inputSurface,
                    null,
                    mainHandler
                )
            } else {
                null
            }

        return if (createdDisplay == null) {
            if (inputSurface != null) {
                sink.clearInputSurface()
            }
            null
        } else {
            synchronized(lock) {
                virtualDisplay?.release()
                virtualDisplay = createdDisplay
                currentCaptureSize = initialSize
                outputPaused = false
                registerDisplayListenerLocked()
            }
            sink?.updateCaptureDimensions(initialSize.width, initialSize.height)
            initialSize
        }
    }

    /** Temporarily detaches the VirtualDisplay surface so another source can own the GL sink. */
    fun pauseOutput() {
        val activeDisplay =
            synchronized(lock) {
                outputPaused = true
                virtualDisplay
            }
        activeDisplay?.surface = null
        MirroringRuntime.getInputSink()?.clearInputSurface()
    }

    /** Re-binds the active VirtualDisplay to a newly prepared input surface when returning to mirroring. */
    fun resumeOutput() {
        val sink = MirroringRuntime.getInputSink()
        val nextSize = computeCurrentCaptureSize()
        val displayToResume =
            synchronized(lock) {
                outputPaused = false
                virtualDisplay?.also {
                    currentCaptureSize = nextSize
                }
            }
        val newSurface =
            if (sink != null && displayToResume != null) {
                sink.prepareInputSurface(nextSize.width, nextSize.height)
            } else {
                null
            }
        if (displayToResume != null && newSurface != null) {
            displayToResume.resize(nextSize.width, nextSize.height, nextSize.densityDpi)
            displayToResume.surface = newSurface
            sink?.updateCaptureDimensions(nextSize.width, nextSize.height)
            MirroringRuntime.markActive(nextSize.width, nextSize.height)
        }
    }

    /** Recalculates capture dimensions (e.g., on quality or thermal change) and hot-resizes if needed. */
    fun refreshCaptureSize() {
        applyResize(computeCurrentCaptureSize())
    }

    /**
     * Handles Android 14+ single-app or captured content dimension changes via VirtualDisplay.resize
     * without recreating MediaProjection, preserving INV-MIR-06 capping and even alignment.
     */
    fun onCapturedContentResize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) {
            return
        }
        val densityDpi =
            synchronized(lock) { currentCaptureSize?.densityDpi }
                ?: readDisplayMetrics(displayManager?.getDisplay(Display.DEFAULT_DISPLAY)).densityDpi
        val sink = MirroringRuntime.getInputSink()
        val targetDimensions = sink?.targetOutputDimensions()
        val quality = sink?.currentRenderQuality() ?: MirrorRenderQuality.BALANCED
        val thermalModerateOrHigher =
            (sink?.isThermalEcoEnabled() ?: true) &&
                MirroringRuntime.thermalLevel.value == MirrorThermalLevel.MODERATE_OR_HIGHER
        val nextSize =
            CaptureDimensions.computeForQuality(
                displayWidth = width,
                displayHeight = height,
                densityDpi = densityDpi,
                targetWidth = targetDimensions?.first ?: 0,
                targetHeight = targetDimensions?.second ?: 0,
                quality = quality,
                thermalSevereOrModerate = thermalModerateOrHigher
            )
        applyResize(nextSize)
    }

    /** Releases VirtualDisplay, unregisters DisplayListener, and clears the OES input Surface. */
    fun release() {
        val displayToRelease: VirtualDisplay?
        synchronized(lock) {
            unregisterDisplayListenerLocked()
            displayToRelease = virtualDisplay
            virtualDisplay = null
            currentCaptureSize = null
            outputPaused = false
        }
        displayToRelease?.release()
        MirroringRuntime.getInputSink()?.clearInputSurface()
    }

    private fun handleDefaultDisplayChanged() {
        applyResize(computeCurrentCaptureSize())
    }

    private fun applyResize(nextSize: CaptureSize) {
        val displayToResize: VirtualDisplay?
        synchronized(lock) {
            val activeDisplay = virtualDisplay
            if (activeDisplay == null || outputPaused || currentCaptureSize == nextSize) {
                displayToResize = null
            } else {
                currentCaptureSize = nextSize
                displayToResize = activeDisplay
            }
        }
        if (displayToResize != null) {
            val sink = MirroringRuntime.getInputSink()
            sink?.updateSourceSize(nextSize.width, nextSize.height)
            sink?.updateCaptureDimensions(nextSize.width, nextSize.height)
            displayToResize.resize(nextSize.width, nextSize.height, nextSize.densityDpi)
            MirroringRuntime.markActive(nextSize.width, nextSize.height)
        }
    }

    private fun computeCurrentCaptureSize(): CaptureSize {
        val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        val metrics = readDisplayMetrics(defaultDisplay)
        val sink = MirroringRuntime.getInputSink()
        val targetDimensions = sink?.targetOutputDimensions()
        val quality = sink?.currentRenderQuality() ?: MirrorRenderQuality.BALANCED
        val thermalModerateOrHigher =
            (sink?.isThermalEcoEnabled() ?: true) &&
                MirroringRuntime.thermalLevel.value == MirrorThermalLevel.MODERATE_OR_HIGHER
        return CaptureDimensions.computeForQuality(
            displayWidth = metrics.widthPixels,
            displayHeight = metrics.heightPixels,
            densityDpi = metrics.densityDpi,
            targetWidth = targetDimensions?.first ?: 0,
            targetHeight = targetDimensions?.second ?: 0,
            quality = quality,
            thermalSevereOrModerate = thermalModerateOrHigher
        )
    }

    private fun readDisplayMetrics(defaultDisplay: Display?): DisplayMetrics {
        val metrics = DisplayMetrics()
        val displayContext = defaultDisplay?.let { appContext.createDisplayContext(it) } ?: appContext
        val displayDpi =
            displayContext.resources.displayMetrics.densityDpi
                .takeIf { it > 0 } ?: CaptureDimensions.DEFAULT_DENSITY_DPI

        val windowBounds =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val displayWindowBounds =
                    displayContext.getSystemService(WindowManager::class.java)?.maximumWindowMetrics?.bounds
                displayWindowBounds?.takeIf { it.width() > 0 && it.height() > 0 }
                    ?: windowManager?.maximumWindowMetrics?.bounds
            } else {
                null
            }

        if (windowBounds != null && windowBounds.width() > 0 && windowBounds.height() > 0) {
            metrics.widthPixels = windowBounds.width()
            metrics.heightPixels = windowBounds.height()
            metrics.densityDpi = displayDpi
        } else if (defaultDisplay != null) {
            @Suppress("DEPRECATION")
            defaultDisplay.getRealMetrics(metrics)
        } else {
            metrics.setTo(appContext.resources.displayMetrics)
        }

        if (metrics.densityDpi <= 0) {
            metrics.densityDpi = displayDpi
        }
        return metrics
    }

    private fun registerDisplayListenerLocked() {
        if (!listenerRegistered && displayManager != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler)
            listenerRegistered = true
        }
    }

    private fun unregisterDisplayListenerLocked() {
        if (listenerRegistered && displayManager != null) {
            displayManager.unregisterDisplayListener(displayListener)
            listenerRegistered = false
        }
    }

    private companion object {
        private const val VIRTUAL_DISPLAY_NAME = "KeelAutoVirtualDisplay"
    }
}
