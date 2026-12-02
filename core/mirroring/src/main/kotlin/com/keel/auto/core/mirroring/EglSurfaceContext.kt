package com.keel.auto.core.mirroring

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.util.Log
import android.view.Surface

@Suppress("TooManyFunctions")
internal interface EglBindings {
    val noDisplay: EGLDisplay
    val noContext: EGLContext
    val noSurface: EGLSurface

    fun isNoDisplay(display: EGLDisplay): Boolean

    fun isNoContext(context: EGLContext): Boolean

    fun isNoSurface(surface: EGLSurface?): Boolean

    fun eglGetDisplay(displayId: Int): EGLDisplay

    fun eglInitialize(display: EGLDisplay, version: IntArray): Boolean

    fun eglChooseConfig(
        display: EGLDisplay,
        attribList: IntArray,
        configs: Array<EGLConfig?>,
        numConfigs: IntArray
    ): Boolean

    fun eglCreateContext(
        display: EGLDisplay,
        config: EGLConfig,
        shareContext: EGLContext,
        attribList: IntArray
    ): EGLContext

    fun eglCreateWindowSurface(display: EGLDisplay, config: EGLConfig, surface: Any, attribList: IntArray): EGLSurface?

    fun eglCreatePbufferSurface(display: EGLDisplay, config: EGLConfig, attribList: IntArray): EGLSurface?

    fun eglMakeCurrent(display: EGLDisplay, draw: EGLSurface, read: EGLSurface, context: EGLContext): Boolean

    fun eglSwapInterval(display: EGLDisplay, interval: Int): Boolean

    fun eglSwapBuffers(display: EGLDisplay, surface: EGLSurface): Boolean

    fun eglDestroySurface(display: EGLDisplay, surface: EGLSurface): Boolean

    fun eglDestroyContext(display: EGLDisplay, context: EGLContext): Boolean

    fun eglTerminate(display: EGLDisplay): Boolean

    fun eglGetError(): Int

    fun logWarning(tag: String, message: String)
}

@Suppress("TooManyFunctions")
private object AndroidEgl14Bindings : EglBindings {
    override val noDisplay: EGLDisplay
        get() = EGL14.EGL_NO_DISPLAY

    override val noContext: EGLContext
        get() = EGL14.EGL_NO_CONTEXT

    override val noSurface: EGLSurface
        get() = EGL14.EGL_NO_SURFACE

    override fun isNoDisplay(display: EGLDisplay): Boolean = display == EGL14.EGL_NO_DISPLAY

    override fun isNoContext(context: EGLContext): Boolean = context == EGL14.EGL_NO_CONTEXT

    override fun isNoSurface(surface: EGLSurface?): Boolean = surface == null || surface == EGL14.EGL_NO_SURFACE

    override fun eglGetDisplay(displayId: Int): EGLDisplay = EGL14.eglGetDisplay(displayId)

    override fun eglInitialize(display: EGLDisplay, version: IntArray): Boolean =
        EGL14.eglInitialize(display, version, 0, version, 1)

    override fun eglChooseConfig(
        display: EGLDisplay,
        attribList: IntArray,
        configs: Array<EGLConfig?>,
        numConfigs: IntArray
    ): Boolean = EGL14.eglChooseConfig(display, attribList, 0, configs, 0, configs.size, numConfigs, 0)

    override fun eglCreateContext(
        display: EGLDisplay,
        config: EGLConfig,
        shareContext: EGLContext,
        attribList: IntArray
    ): EGLContext = EGL14.eglCreateContext(display, config, shareContext, attribList, 0)

    override fun eglCreateWindowSurface(
        display: EGLDisplay,
        config: EGLConfig,
        surface: Any,
        attribList: IntArray
    ): EGLSurface? = EGL14.eglCreateWindowSurface(display, config, surface, attribList, 0)

    override fun eglCreatePbufferSurface(display: EGLDisplay, config: EGLConfig, attribList: IntArray): EGLSurface? =
        EGL14.eglCreatePbufferSurface(display, config, attribList, 0)

    override fun eglMakeCurrent(display: EGLDisplay, draw: EGLSurface, read: EGLSurface, context: EGLContext): Boolean =
        EGL14.eglMakeCurrent(display, draw, read, context)

    override fun eglSwapInterval(display: EGLDisplay, interval: Int): Boolean = EGL14.eglSwapInterval(display, interval)

    override fun eglSwapBuffers(display: EGLDisplay, surface: EGLSurface): Boolean =
        EGL14.eglSwapBuffers(display, surface)

    override fun eglDestroySurface(display: EGLDisplay, surface: EGLSurface): Boolean =
        EGL14.eglDestroySurface(display, surface)

    override fun eglDestroyContext(display: EGLDisplay, context: EGLContext): Boolean =
        EGL14.eglDestroyContext(display, context)

    override fun eglTerminate(display: EGLDisplay): Boolean = EGL14.eglTerminate(display)

    override fun eglGetError(): Int = EGL14.eglGetError()

    override fun logWarning(tag: String, message: String) {
        Log.w(tag, message)
    }
}

/**
 * Owns EGL14 display, context, and window surface state exclusively on KeelGLThread.
 */
internal class EglSurfaceContext internal constructor(private val egl: EglBindings = AndroidEgl14Bindings) {
    private var eglDisplay: EGLDisplay = egl.noDisplay
    private var eglContext: EGLContext = egl.noContext
    private var eglConfig: EGLConfig? = null
    private var eglSurface: EGLSurface = egl.noSurface
    private var pbufferSurface: EGLSurface = egl.noSurface
    private var activeSurface: Surface? = null

    fun ensureInitialized(): Boolean {
        if (hasValidContext()) {
            return true
        }
        val display = initializeDisplay()
        val config = if (!egl.isNoDisplay(display)) chooseConfig(display) else null
        val context = if (config != null) createContext(display, config) else egl.noContext
        val ready = !egl.isNoDisplay(display) && config != null && !egl.isNoContext(context)
        if (ready) {
            eglDisplay = display
            eglConfig = config
            eglContext = context
            pbufferSurface = createPbufferSurface(egl, display, config!!)
        } else if (!egl.isNoDisplay(display)) {
            egl.eglTerminate(display)
        }
        return ready
    }

    fun attachWindowSurface(surface: Surface): Boolean {
        destroyWindowSurface()
        val config = if (surface.isValid && ensureInitialized()) eglConfig else null
        val created =
            if (config != null) {
                val surfaceAttribs = intArrayOf(EGL14.EGL_NONE)
                egl.eglCreateWindowSurface(eglDisplay, config, surface, surfaceAttribs)
            } else {
                null
            }
        if (egl.isNoSurface(created)) {
            if (config != null) {
                egl.logWarning(TAG, "eglCreateWindowSurface failed: ${egl.eglGetError()}")
            }
            return false
        }
        eglSurface = created!!
        activeSurface = surface
        val attached = makeCurrent()
        if (!attached) {
            destroyWindowSurface()
        } else if (!egl.eglSwapInterval(eglDisplay, 0)) {
            egl.eglGetError()
        }
        return attached
    }

    fun makeCurrent(): Boolean = hasValidSurface() && egl.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

    /**
     * Makes the EGL context current on the attached window surface if present, or on the 1x1 offscreen
     * pbuffer surface so SurfaceTexture can drain incoming MediaCodec frames while the car surface is detached.
     */
    fun makeCurrentOffscreen(): Boolean = when {
        hasValidSurface() -> makeCurrent()
        ensureInitialized() && !egl.isNoSurface(pbufferSurface) ->
            egl.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
        else -> false
    }

    fun canSwap(): Boolean = activeSurface?.isValid == true && hasValidSurface()

    fun swapBuffers(): Boolean {
        var swapped = false
        if (canSwap()) {
            swapped = egl.eglSwapBuffers(eglDisplay, eglSurface)
            if (!swapped) {
                val error = egl.eglGetError()
                egl.logWarning(TAG, "eglSwapBuffers failed: $error")
                if (error == EGL14.EGL_BAD_SURFACE || error == EGL14.EGL_BAD_NATIVE_WINDOW) {
                    destroyWindowSurface()
                }
            }
        }
        return swapped
    }

    fun destroyWindowSurface() {
        activeSurface = null
        if (!egl.isNoDisplay(eglDisplay)) {
            val switchedToPbuffer =
                !egl.isNoSurface(pbufferSurface) &&
                    !egl.isNoContext(eglContext) &&
                    egl.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
            if (!switchedToPbuffer) {
                if (!egl.isNoSurface(pbufferSurface) && !egl.isNoContext(eglContext)) {
                    egl.logWarning(TAG, "eglMakeCurrent(pbuffer) failed: ${egl.eglGetError()}")
                }
                egl.eglMakeCurrent(
                    eglDisplay,
                    egl.noSurface,
                    egl.noSurface,
                    egl.noContext
                )
            }
            if (!egl.isNoSurface(eglSurface)) {
                egl.eglDestroySurface(eglDisplay, eglSurface)
            }
        }
        eglSurface = egl.noSurface
    }

    fun release() {
        destroyWindowSurface()
        if (!egl.isNoDisplay(eglDisplay)) {
            egl.eglMakeCurrent(
                eglDisplay,
                egl.noSurface,
                egl.noSurface,
                egl.noContext
            )
            if (!egl.isNoSurface(pbufferSurface)) {
                egl.eglDestroySurface(eglDisplay, pbufferSurface)
            }
            if (!egl.isNoContext(eglContext)) {
                egl.eglDestroyContext(eglDisplay, eglContext)
            }
            egl.eglTerminate(eglDisplay)
        }
        pbufferSurface = egl.noSurface
        eglContext = egl.noContext
        eglConfig = null
        eglDisplay = egl.noDisplay
    }

    private fun hasValidContext(): Boolean = !egl.isNoDisplay(eglDisplay) && !egl.isNoContext(eglContext)

    private fun hasValidSurface(): Boolean = hasValidContext() && !egl.isNoSurface(eglSurface)

    private fun initializeDisplay(): EGLDisplay {
        val display = egl.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (egl.isNoDisplay(display)) {
            egl.logWarning(TAG, "eglGetDisplay failed: ${egl.eglGetError()}")
            return egl.noDisplay
        }
        val version = IntArray(2)
        val ok = egl.eglInitialize(display, version)
        if (!ok) {
            egl.logWarning(TAG, "eglInitialize failed: ${egl.eglGetError()}")
        }
        return if (ok) display else egl.noDisplay
    }

    private fun chooseConfig(display: EGLDisplay): EGLConfig? {
        val candidates =
            listOf(
                buildConfigAttribs(includeRecordable = true, includePbuffer = true),
                buildConfigAttribs(includeRecordable = false, includePbuffer = true),
                buildConfigAttribs(includeRecordable = true, includePbuffer = false),
                buildConfigAttribs(includeRecordable = false, includePbuffer = false)
            )
        val matched = candidates.firstNotNullOfOrNull { attribs -> chooseConfigWithAttribs(display, attribs) }
        if (matched == null) {
            egl.logWarning(TAG, "eglChooseConfig failed: ${egl.eglGetError()}")
        }
        return matched
    }

    private fun chooseConfigWithAttribs(display: EGLDisplay, attribList: IntArray): EGLConfig? {
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val ok = egl.eglChooseConfig(display, attribList, configs, numConfigs)
        return if (ok && numConfigs[0] > 0) configs[0] else null
    }

    private fun createContext(display: EGLDisplay, config: EGLConfig): EGLContext {
        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, GLES_VERSION, EGL14.EGL_NONE)
        return egl.eglCreateContext(display, config, egl.noContext, contextAttribs)
    }

    private companion object {
        private const val TAG = "EglSurfaceContext"
        private const val GLES_VERSION = 2
    }
}

private const val COLOR_CHANNEL_BITS = 8
private const val EGL_RECORDABLE_ANDROID = 0x3142

private fun buildConfigAttribs(includeRecordable: Boolean, includePbuffer: Boolean): IntArray {
    val surfaceType =
        if (includePbuffer) {
            EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT
        } else {
            EGL14.EGL_WINDOW_BIT
        }
    val base =
        intArrayOf(
            EGL14.EGL_RED_SIZE,
            COLOR_CHANNEL_BITS,
            EGL14.EGL_GREEN_SIZE,
            COLOR_CHANNEL_BITS,
            EGL14.EGL_BLUE_SIZE,
            COLOR_CHANNEL_BITS,
            EGL14.EGL_ALPHA_SIZE,
            COLOR_CHANNEL_BITS,
            EGL14.EGL_RENDERABLE_TYPE,
            EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE,
            surfaceType
        )
    return if (includeRecordable) {
        base + intArrayOf(EGL_RECORDABLE_ANDROID, EGL14.EGL_TRUE, EGL14.EGL_NONE)
    } else {
        base + intArrayOf(EGL14.EGL_NONE)
    }
}

private fun createPbufferSurface(egl: EglBindings, display: EGLDisplay, config: EGLConfig): EGLSurface {
    val attribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
    val surface = egl.eglCreatePbufferSurface(display, config, attribs)
    return if (egl.isNoSurface(surface)) {
        egl.eglGetError()
        egl.noSurface
    } else {
        surface!!
    }
}
