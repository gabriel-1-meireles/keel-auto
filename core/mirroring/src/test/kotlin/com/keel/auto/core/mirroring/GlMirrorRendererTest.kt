package com.keel.auto.core.mirroring

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for [GlMirrorRenderer] render quality switching, virtual cursor overlay
 * clamping/release safety, and [MirrorRenderQuality] defaults.
 *
 * @invariant INV-MIR-01 GlMirrorRenderer maintains MirrorRenderQuality (BALANCED default,
 *     HIGH_SHARPNESS switchable) and virtual cursor overlay clamping safely across
 *     unattached and released states.
 */
class GlMirrorRendererTest {
    @Test
    fun mirrorRenderQualityDefaultsToBalancedAndSwitchesToHighSharpness() {
        assertEquals(
            listOf(MirrorRenderQuality.BALANCED, MirrorRenderQuality.HIGH_SHARPNESS),
            MirrorRenderQuality.entries
        )

        val renderer = createJvmSafeRenderer(released = false)
        assertEquals(MirrorRenderQuality.BALANCED, renderer.renderQuality.value)

        renderer.setRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, renderer.renderQuality.value)
        assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, readField(renderer, "currentRenderQuality"))

        renderer.setRenderQuality(MirrorRenderQuality.BALANCED)
        assertEquals(MirrorRenderQuality.BALANCED, renderer.renderQuality.value)
    }

    @Test
    fun setRenderQualityIsSafeNoOpWhenReleased() {
        val renderer = createJvmSafeRenderer(released = true)
        assertEquals(MirrorRenderQuality.BALANCED, renderer.renderQuality.value)

        renderer.setRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        assertEquals(MirrorRenderQuality.BALANCED, renderer.renderQuality.value)
        assertEquals(MirrorRenderQuality.BALANCED, readField(renderer, "currentRenderQuality"))
    }

    @Test
    fun setCursorOverlayClampsNormalizedCoordinatesAndIsSafeWhenUnattached() {
        val defaultState = CursorOverlayState()
        assertFalse(defaultState.enabled)
        assertEquals(0.5f, defaultState.normX, 0.0001f)
        assertEquals(0.5f, defaultState.normY, 0.0001f)

        val renderer = createJvmSafeRenderer(released = false)

        renderer.setCursorOverlay(enabled = true, normX = -0.35f, normY = 1.75f)
        assertEquals(
            CursorOverlayState(enabled = true, normX = 0f, normY = 1f),
            readField(renderer, "cursorOverlay")
        )

        renderer.setCursorOverlay(enabled = true, normX = Float.NaN, normY = 0.42f)
        assertEquals(
            CursorOverlayState(enabled = true, normX = 0f, normY = 0.42f),
            readField(renderer, "cursorOverlay")
        )

        renderer.setCursorOverlay(enabled = true, normX = 0.25f, normY = Float.NaN)
        assertEquals(
            CursorOverlayState(enabled = true, normX = 0.25f, normY = 0f),
            readField(renderer, "cursorOverlay")
        )

        renderer.setCursorOverlay(enabled = false, normX = 0.8f, normY = 0.6f)
        assertEquals(
            CursorOverlayState(enabled = false, normX = 0.8f, normY = 0.6f),
            readField(renderer, "cursorOverlay")
        )
    }

    @Test
    fun setCursorOverlayIsSafeNoOpWhenReleased() {
        val renderer = createJvmSafeRenderer(released = true)
        val initialCursor = readField<CursorOverlayState>(renderer, "cursorOverlay")
        assertFalse(initialCursor.enabled)

        renderer.setCursorOverlay(enabled = true, normX = 0.9f, normY = 0.1f)
        assertEquals(initialCursor, readField(renderer, "cursorOverlay"))
    }

    @Test
    fun telemetryPublishesCaptureAndVisibleOutputDimensionsSafely() {
        val renderer = createJvmSafeRenderer(released = false)
        assertEquals(MirrorTelemetry(), renderer.telemetry.value)

        renderer.updateCaptureDimensions(864, 1920)
        assertEquals(
            MirrorTelemetry(captureWidth = 864, captureHeight = 1920),
            renderer.telemetry.value
        )

        // Negative dimensions are ignored safely.
        renderer.updateCaptureDimensions(-1, 1080)
        assertEquals(
            MirrorTelemetry(captureWidth = 864, captureHeight = 1920),
            renderer.telemetry.value
        )

        setField(renderer, "surfaceWidth", 1280)
        setField(renderer, "surfaceHeight", 720)
        // Default FULL_SCREEN mode keeps output dimensions at full surface despite bar insets.
        renderer.updateVisibleArea(0, 0, 1200, 680)
        assertEquals(
            MirrorTelemetry(
                captureWidth = 864,
                captureHeight = 1920,
                outputWidth = 1280,
                outputHeight = 720
            ),
            renderer.telemetry.value
        )

        // Switching to SAFE_AREA locks output dimensions to stableArea.
        renderer.setViewportMode(MirrorViewportMode.SAFE_AREA)
        renderer.updateStableArea(0, 0, 1200, 680)
        assertEquals(
            MirrorTelemetry(
                captureWidth = 864,
                captureHeight = 1920,
                outputWidth = 1200,
                outputHeight = 680
            ),
            renderer.telemetry.value
        )
    }

    @Test
    fun updateCaptureDimensionsIsSafeNoOpWhenReleased() {
        val renderer = createJvmSafeRenderer(released = true)
        renderer.updateCaptureDimensions(1280, 720)
        assertEquals(MirrorTelemetry(), renderer.telemetry.value)
    }

    @Test
    fun showOsdAndClearOsdClampProgressAndRespectReleasedState() {
        val renderer = createJvmSafeRenderer(released = false)

        renderer.showOsd(text = "  Track 01  ", progress01 = 1.4f, durationMs = 1500L)
        val shown = readField<OsdOverlayState>(renderer, "osdOverlay")
        assertTrue(shown.visible)
        assertEquals("Track 01", shown.text)
        assertEquals(1f, shown.progress01!!, 0.0001f)
        assertTrue(shown.expiresAtNs > 0L)

        renderer.showOsd(text = "Seek", progress01 = Float.NaN, durationMs = 1000L)
        val nanClamped = readField<OsdOverlayState>(renderer, "osdOverlay")
        assertEquals(0f, nanClamped.progress01!!, 0.0001f)

        renderer.showOsd(text = "Title Only", progress01 = null, durationMs = 1800L)
        val noBar = readField<OsdOverlayState>(renderer, "osdOverlay")
        assertNull(noBar.progress01)
        assertEquals("Title Only", noBar.text)

        renderer.clearOsd()
        assertFalse(readField<OsdOverlayState>(renderer, "osdOverlay").visible)

        // Blank text with null progress or non-positive duration clears instead of showing empty pill.
        renderer.showOsd(text = "   ", progress01 = null, durationMs = 1800L)
        assertFalse(readField<OsdOverlayState>(renderer, "osdOverlay").visible)
        renderer.showOsd(text = "Ignored", progress01 = 0.5f, durationMs = 0L)
        assertFalse(readField<OsdOverlayState>(renderer, "osdOverlay").visible)

        val releasedRenderer = createJvmSafeRenderer(released = true)
        releasedRenderer.showOsd(text = "Released", progress01 = 0.5f, durationMs = 1000L)
        assertFalse(readField<OsdOverlayState>(releasedRenderer, "osdOverlay").visible)
    }

    @Test
    fun startupHydrationSupportsSetScaleModeAndSetRenderQualityWhenUnattached() {
        val renderer = createJvmSafeRenderer(released = false)
        renderer.setRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        renderer.setScaleMode(ScaleMode.FILL)

        assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, renderer.renderQuality.value)
        assertEquals(ScaleMode.FILL, renderer.scaleMode.value)
        assertEquals(ScaleMode.FILL, renderer.snapshot.value.scaleMode)
    }

    @Test
    fun unsafeAllocatedRendererWithoutNewFieldsRemainsCrashFree() {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val renderer = allocateMethod.invoke(unsafeInstance, GlMirrorRenderer::class.java) as GlMirrorRenderer

        val zeroRect = ViewportRect(0f, 0f, 0f, 0f)
        val scaleFlow = MutableStateFlow(ScaleMode.FIT)
        val snapshotFlow =
            MutableStateFlow(
                TransformCalculator.calculateSnapshot(0, 0, zeroRect, 1080, 2400, ScaleMode.FIT)
            )
        setField(renderer, "stateLock", Any())
        setField(renderer, "surfaceLock", Any())
        setField(renderer, "released", AtomicBoolean(false))
        setField(renderer, "surfaceGeneration", AtomicLong(0L))
        setField(renderer, "sourceWidth", 1080)
        setField(renderer, "sourceHeight", 2400)
        setField(renderer, "surfaceWidth", 1280)
        setField(renderer, "surfaceHeight", 720)
        setField(renderer, "visibleRect", zeroRect)
        setField(renderer, "currentScaleMode", ScaleMode.FIT)
        setField(renderer, "_scaleMode", scaleFlow)
        setField(renderer, "scaleMode", scaleFlow.asStateFlow())
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())

        renderer.setScaleMode(ScaleMode.CROP)
        renderer.updateVisibleArea(0, 0, 1280, 720)
        renderer.updateCaptureDimensions(864, 1920)
        renderer.showOsd("Safe", 0.5f, 1000L)
        renderer.clearOsd()
        assertEquals(ScaleMode.CROP, renderer.snapshot.value.scaleMode)
    }

    @Test
    fun framePacingComputesDelayOnlyWhenFrameExistsInsideMinInterval() {
        val t0 = 1_000_000_000L
        val intervalNs = GlMirrorRenderer.MIN_FRAME_INTERVAL_NS

        assertNull(GlMirrorRenderer.computePacingDelayMs(hasFrame = false, lastFrameRenderNs = 0L, nowNs = t0))
        assertNull(GlMirrorRenderer.computePacingDelayMs(false, t0, t0 + 2_000_000L))
        assertNull(GlMirrorRenderer.computePacingDelayMs(true, 0L, t0 + 2_000_000L))

        assertEquals(17L, GlMirrorRenderer.computePacingDelayMs(true, t0, t0))
        assertEquals(7L, GlMirrorRenderer.computePacingDelayMs(true, t0, t0 + 10_000_000L))
        assertEquals(1L, GlMirrorRenderer.computePacingDelayMs(true, t0, t0 + intervalNs - 1L))

        assertNull(GlMirrorRenderer.computePacingDelayMs(true, t0, t0 + intervalNs))
        assertNull(GlMirrorRenderer.computePacingDelayMs(true, t0, t0 - 1_000_000L))
    }

    @Test
    fun privacyCurtainSkipsRedundantSwapsUntilVisualStateChanges() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        val baseKey =
            GlMirrorRenderer.PrivacyCurtainRenderKey(
                surfaceGeneration = 1L,
                snapshot = snapshot,
                osd = OsdOverlayState(),
                menuPill = MenuPillOverlayState()
            )
        // First draw must execute
        assertFalse(GlMirrorRenderer.shouldSkipPrivacyCurtainRedraw(lastKey = null, nextKey = baseKey))
        // Subsequent incoming frames with identical state skip redraw (0 FPS)
        assertTrue(GlMirrorRenderer.shouldSkipPrivacyCurtainRedraw(lastKey = baseKey, nextKey = baseKey.copy()))
        // OSD banner, menu pill, or surface generation change triggers redraw
        assertFalse(
            GlMirrorRenderer.shouldSkipPrivacyCurtainRedraw(
                lastKey = baseKey,
                nextKey = baseKey.copy(osd = OsdOverlayState(visible = true, text = "Eco térmico: 30 FPS"))
            )
        )
        assertFalse(
            GlMirrorRenderer.shouldSkipPrivacyCurtainRedraw(
                lastKey = baseKey,
                nextKey = baseKey.copy(surfaceGeneration = 2L)
            )
        )
    }

    @Test
    fun idleCapturePacingAndTwoTierThermalControlEffectiveFrameInterval() {
        val idleConfig = MirrorVisualConfig(fpsCap = MirrorFpsCap.FPS_60, idleCapturePacing = true)
        // Idle capture throttles mirroring to 15 FPS when not in media playback
        assertEquals(
            GlMirrorRenderer.IDLE_FRAME_INTERVAL_NS,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(idleConfig, mediaPlaybackPacingActive = false)
        )
        // Active media playback preserves 60 FPS even if phone screen is locked
        assertEquals(
            GlMirrorRenderer.MIN_FRAME_INTERVAL_NS,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(idleConfig, mediaPlaybackPacingActive = true)
        )
        // Thermal LIGHT downgrades media playback to 30 FPS
        val thermalLight = idleConfig.copy(thermalLevel = MirrorThermalLevel.LIGHT, thermalEcoEnabled = true)
        assertEquals(
            MirrorFpsCap.FPS_30.frameIntervalNs,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(thermalLight, mediaPlaybackPacingActive = true)
        )

        val renderer = createJvmSafeRenderer(released = false)
        renderer.setRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        renderer.setThermalLevel(MirrorThermalLevel.MODERATE_OR_HIGHER)
        renderer.setIdleCapturePacing(true)
        assertEquals(MirrorRenderQuality.HIGH_SHARPNESS, renderer.currentRenderQuality())
        assertTrue(renderer.isThermalEcoEnabled())
        assertEquals(MirrorThermalLevel.MODERATE_OR_HIGHER, renderer.visualConfig.value.thermalLevel)
        assertTrue(renderer.visualConfig.value.idleCapturePacing)
    }

    @Test
    fun lazyGlThreadRemainsUnstartedAcrossUnattachedControlAndTeardownCalls() {
        val renderer = createJvmSafeRenderer(released = false)
        setField(renderer, "surfaceWidth", 1280)
        setField(renderer, "surfaceHeight", 720)

        renderer.setScaleMode(ScaleMode.FILL)
        renderer.cycleScaleMode()
        renderer.setRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        renderer.setCursorOverlay(enabled = true, normX = 0.25f, normY = 0.75f)
        renderer.updateVisibleArea(0, 0, 1200, 680)
        renderer.updateCaptureDimensions(864, 1920)
        renderer.updateSourceSize(1080, 2400)
        renderer.showOsd(text = "OSD", progress01 = 0.5f, durationMs = 1000L)
        renderer.clearOsd()
        renderer.detachSurface()
        renderer.clearInputSurface()
        renderer.release()

        assertNull(readField<Any?>(renderer, "glThread"))
        assertNull(readField<Any?>(renderer, "glHandler"))
    }

    @Test
    fun detachSurfaceResetsStaleShrunkVisibleAreaToFullSurface() {
        val renderer = createJvmSafeRenderer(released = false)
        setField(renderer, "surfaceWidth", 1920)
        setField(renderer, "surfaceHeight", 720)
        renderer.setViewportMode(MirrorViewportMode.SAFE_AREA)

        renderer.updateStableArea(0, 0, 640, 360)
        assertTrue(readField<Boolean>(renderer, "hasExplicitVisibleArea"))
        assertEquals(ViewportRect(0f, 0f, 640f, 360f), renderer.snapshot.value.visibleRect)

        renderer.detachSurface()

        assertFalse(readField<Boolean>(renderer, "hasExplicitVisibleArea"))
        assertEquals(ViewportRect(0f, 0f, 1920f, 720f), readField<ViewportRect>(renderer, "visibleRect"))
        assertEquals(ViewportRect(0f, 0f, 1920f, 720f), renderer.snapshot.value.visibleRect)
    }

    @Test
    fun fullScreenViewportIgnoresBarTogglesAndShowsMenuPillWithWakeGraceWindow() {
        val renderer = createJvmSafeRenderer(released = false)
        setField(renderer, "surfaceWidth", 1920)
        setField(renderer, "surfaceHeight", 720)
        val fullSurface = ViewportRect(0f, 0f, 1920f, 720f)

        // Initial bars visible: viewport stays full-bleed and Menu pill remains hidden.
        renderer.updateStableArea(0, 108, 1816, 720)
        renderer.updateVisibleArea(0, 108, 1816, 720)
        assertEquals(fullSurface, renderer.snapshot.value.visibleRect)
        assertFalse(readField<MenuPillOverlayState>(renderer, "menuPillOverlay").visible)

        // Android Auto hides hover bars: viewport stays rock-solid and Menu pill appears in top-left.
        renderer.updateVisibleArea(0, 0, 1920, 720)
        assertEquals(fullSurface, renderer.snapshot.value.visibleRect)
        val pill = readField<MenuPillOverlayState>(renderer, "menuPillOverlay")
        assertTrue(pill.visible)
        assertTrue(renderer.isMenuPillTap(40f, 30f))
        assertFalse(renderer.isMenuPillTap(960f, 360f))

        // Bars reappear slightly before onClick arrives: grace window still absorbs the pill tap.
        renderer.updateVisibleArea(0, 108, 1816, 720)
        assertFalse(readField<MenuPillOverlayState>(renderer, "menuPillOverlay").visible)
        val transitionNs = readField<Long>(renderer, "lastBarsHiddenAtNs")
        assertTrue(renderer.isMenuPillTap(40f, 30f, nowNs = transitionNs + 100_000_000L))
        assertFalse(
            renderer.isMenuPillTap(40f, 30f, nowNs = transitionNs + GlMirrorRenderer.MENU_PILL_WAKE_GRACE_NS + 1L)
        )
    }

    @Test
    fun safeAreaModeLocksToStableAreaAbsorbsMarginTapsAndPlacesPillInMargin() {
        val renderer = createJvmSafeRenderer(released = false)
        setField(renderer, "surfaceWidth", 1920)
        setField(renderer, "surfaceHeight", 720)
        renderer.setViewportMode(MirrorViewportMode.SAFE_AREA)

        val stable = ViewportRect(0f, 108f, 1816f, 720f)
        renderer.updateStableArea(0, 108, 1816, 720)
        renderer.updateVisibleArea(0, 108, 1816, 720)
        assertEquals(stable, renderer.snapshot.value.visibleRect)
        assertFalse(readField<MenuPillOverlayState>(renderer, "menuPillOverlay").visible)

        // Auto-hide expands visibleArea to full surface, but SAFE_AREA keeps snapshot locked to stableArea.
        renderer.updateVisibleArea(0, 0, 1920, 720)
        assertEquals(stable, renderer.snapshot.value.visibleRect)
        assertTrue(renderer.isSafeAreaMarginTap(40f, 50f))
        assertTrue(renderer.isSafeAreaMarginTap(1880f, 400f))
        assertFalse(renderer.isSafeAreaMarginTap(900f, 400f))

        val pill = readField<MenuPillOverlayState>(renderer, "menuPillOverlay")
        assertTrue(pill.visible)
        assertTrue(
            "Expected safe-area pill inside top margin, bottom=${pill.pillRect.bottom}",
            pill.pillRect.bottom <= 108f
        )
    }

    @Test
    fun mediaPlaybackPacingUsesNative60FpsUnlessThermalThrottled() {
        val cappedConfig = MirrorVisualConfig(fpsCap = MirrorFpsCap.FPS_30, thermalEcoEnabled = true)
        assertEquals(
            MirrorFpsCap.FPS_30.frameIntervalNs,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(cappedConfig, mediaPlaybackPacingActive = false)
        )
        assertEquals(
            GlMirrorRenderer.MIN_FRAME_INTERVAL_NS,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(cappedConfig, mediaPlaybackPacingActive = true)
        )

        val throttledConfig = cappedConfig.copy(thermalThrottled = true)
        assertEquals(
            MirrorFpsCap.FPS_30.frameIntervalNs,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(throttledConfig, mediaPlaybackPacingActive = true)
        )
    }

    @Test
    fun browserEcoPacingCapsFrameRateTo30FpsWithoutAffectingNativeMediaPlayback() {
        val fullSpeedConfig = MirrorVisualConfig(fpsCap = MirrorFpsCap.FPS_60)
        assertEquals(
            MirrorFpsCap.FPS_60.frameIntervalNs,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(
                config = fullSpeedConfig,
                mediaPlaybackPacingActive = false,
                browserEcoPacingActive = false
            )
        )
        assertEquals(
            MirrorFpsCap.FPS_30.frameIntervalNs,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(
                config = fullSpeedConfig,
                mediaPlaybackPacingActive = false,
                browserEcoPacingActive = true
            )
        )
        assertEquals(
            GlMirrorRenderer.MIN_FRAME_INTERVAL_NS,
            GlMirrorRenderer.resolveEffectiveMinFrameIntervalNs(
                config = fullSpeedConfig,
                mediaPlaybackPacingActive = true,
                browserEcoPacingActive = true
            )
        )

        val renderer = createJvmSafeRenderer(released = false)
        assertFalse(readField<Boolean>(renderer, "browserEcoPacingActive"))
        renderer.setBrowserEcoPacingActive(true)
        assertTrue(readField<Boolean>(renderer, "browserEcoPacingActive"))
        renderer.setBrowserEcoPacingActive(false)
        assertFalse(readField<Boolean>(renderer, "browserEcoPacingActive"))

        val releasedRenderer = createJvmSafeRenderer(released = true)
        releasedRenderer.setBrowserEcoPacingActive(true)
        assertFalse(readField<Boolean>(releasedRenderer, "browserEcoPacingActive"))
    }

    @Test
    fun fullScreenModeRespectsCoolwalkSplitScreenPanelsAndAnchorsMenuPillInsideActiveTile() {
        val renderer = createJvmSafeRenderer(released = false)
        setField(renderer, "surfaceWidth", 1816)
        setField(renderer, "surfaceHeight", 696)
        renderer.updateSourceSize(1280, 720)

        // Left primary Coolwalk split tile (1192px wide; right 624px occupied by companion card).
        renderer.updateStableArea(0, 108, 1088, 696)
        renderer.updateVisibleArea(0, 108, 1088, 696)
        assertEquals(ViewportRect(0f, 0f, 1088f, 696f), renderer.snapshot.value.visibleRect)

        // Hover bars auto-hide: expands to true split-tile width (1192px) without crossing into right card.
        renderer.updateVisibleArea(0, 0, 1192, 696)
        assertEquals(ViewportRect(0f, 0f, 1192f, 696f), renderer.snapshot.value.visibleRect)
        assertTrue(renderer.snapshot.value.drawnRect.right <= 1192f)

        // Hover bars wake again: stays locked to 1192px split tile without jumping back to 1088px.
        renderer.updateVisibleArea(0, 108, 1088, 696)
        assertEquals(ViewportRect(0f, 0f, 1192f, 696f), renderer.snapshot.value.visibleRect)

        // Swap to compact right Coolwalk tile (1204..1816): video and Menu pill move inside the right tile.
        renderer.updateStableArea(1204, 108, 1816, 696)
        renderer.updateVisibleArea(1204, 0, 1816, 696)
        assertEquals(ViewportRect(1204f, 0f, 1816f, 696f), renderer.snapshot.value.visibleRect)
        val rightTilePill = readField<MenuPillOverlayState>(renderer, "menuPillOverlay")
        assertTrue(rightTilePill.visible)
        assertTrue(rightTilePill.pillRect.left >= 1204f)
        assertTrue(rightTilePill.pillRect.right <= 1816f)

        // Expand back to full-screen (small hover-bar insets only): returns to full 1816x696 surface.
        renderer.updateStableArea(0, 108, 1712, 696)
        renderer.updateVisibleArea(0, 108, 1712, 696)
        assertEquals(ViewportRect(0f, 0f, 1816f, 696f), renderer.snapshot.value.visibleRect)
    }

    @Test
    fun updateSourceAspectUpdatesSnapshotAspectAndTelemetrySafelyWithoutInvalidOrReleasedMutation() {
        val renderer = createJvmSafeRenderer(released = false)
        setField(renderer, "surfaceWidth", 1920)
        setField(renderer, "surfaceHeight", 720)
        renderer.updateVisibleArea(0, 0, 1920, 720)

        renderer.updateSourceAspect(1920, 1080)
        assertEquals(1920, renderer.snapshot.value.phoneWidth)
        assertEquals(1080, renderer.snapshot.value.phoneHeight)
        assertEquals(ViewportRect(320f, 0f, 1600f, 720f), renderer.snapshot.value.drawnRect)
        assertEquals(1920, renderer.telemetry.value.captureWidth)
        assertEquals(1080, renderer.telemetry.value.captureHeight)

        // Zero or negative aspect dimensions are safely ignored without altering snapshot.
        renderer.updateSourceAspect(0, 1080)
        renderer.updateSourceAspect(1080, -1)
        assertEquals(1920, renderer.snapshot.value.phoneWidth)
        assertEquals(1080, renderer.snapshot.value.phoneHeight)

        // Released renderer ignores updateSourceAspect without mutating snapshot or telemetry.
        val releasedRenderer = createJvmSafeRenderer(released = true)
        val initialSnapshot = releasedRenderer.snapshot.value
        releasedRenderer.updateSourceAspect(1280, 720)
        assertEquals(initialSnapshot, releasedRenderer.snapshot.value)
        assertEquals(MirrorTelemetry(), releasedRenderer.telemetry.value)

        // Guard against SurfaceTexture.setDefaultBufferSize inside updateSourceAspect on active MediaCodec input.
        val rendererSource = resolveMirroringMainFile("GlMirrorRenderer.kt").readText()
        val aspectBlock =
            rendererSource
                .substringAfter("override fun updateSourceAspect(")
                .substringBefore("override fun clearInputSurface()")
        assertFalse(
            "updateSourceAspect must never call setDefaultBufferSize on an active MediaCodec SurfaceTexture",
            aspectBlock.contains("setDefaultBufferSize(")
        )
    }

    @Test
    fun eglSurfaceContextUsesPbufferOffscreenAndFallsBackToNoSurfaceBeforeDestroy() {
        val fakeEgl = FakeEglBindings()
        val eglSurfaceContext = EglSurfaceContext(fakeEgl)

        assertTrue(eglSurfaceContext.ensureInitialized())
        assertTrue(
            "ensureInitialized must request EGL_PBUFFER_BIT for offscreen SurfaceTexture draining",
            fakeEgl.chosenConfigAttribs.any { attribs ->
                val idx = attribs.indexOf(EGL14.EGL_SURFACE_TYPE)
                idx >= 0 && (attribs[idx + 1] and EGL14.EGL_PBUFFER_BIT) != 0
            }
        )
        assertTrue(eglSurfaceContext.makeCurrentOffscreen())
        assertEquals(listOf("makeCurrent:pbuffer"), fakeEgl.makeCurrentCalls)

        // When pbuffer makeCurrent succeeds, destroyWindowSurface switches to pbuffer before destroying window surface.
        fakeEgl.calls.clear()
        setField(eglSurfaceContext, "eglSurface", fakeEgl.windowSurface)
        eglSurfaceContext.destroyWindowSurface()
        assertEquals(
            listOf("makeCurrent:pbuffer", "destroySurface:window"),
            fakeEgl.calls
        )

        // When pbuffer makeCurrent fails, destroyWindowSurface must explicitly bind EGL_NO_SURFACE before destroy.
        fakeEgl.calls.clear()
        fakeEgl.pbufferMakeCurrentResult = false
        setField(eglSurfaceContext, "eglSurface", fakeEgl.windowSurface)
        eglSurfaceContext.destroyWindowSurface()
        assertEquals(
            listOf("makeCurrent:pbuffer", "makeCurrent:no_surface", "destroySurface:window"),
            fakeEgl.calls
        )
    }

    private inner class FakeEglBindings : EglBindings {
        override val noDisplay: EGLDisplay = allocateWithoutConstructor(EGLDisplay::class.java)
        override val noContext: EGLContext = allocateWithoutConstructor(EGLContext::class.java)
        override val noSurface: EGLSurface = allocateWithoutConstructor(EGLSurface::class.java)

        override fun isNoDisplay(display: EGLDisplay): Boolean = display === noDisplay

        override fun isNoContext(context: EGLContext): Boolean = context === noContext

        override fun isNoSurface(surface: EGLSurface?): Boolean = surface == null || surface === noSurface
        val display: EGLDisplay = allocateWithoutConstructor(EGLDisplay::class.java)
        val config: EGLConfig = allocateWithoutConstructor(EGLConfig::class.java)
        val context: EGLContext = allocateWithoutConstructor(EGLContext::class.java)
        val pbufferSurface: EGLSurface = allocateWithoutConstructor(EGLSurface::class.java)
        val windowSurface: EGLSurface = allocateWithoutConstructor(EGLSurface::class.java)
        val chosenConfigAttribs = mutableListOf<IntArray>()
        val calls = mutableListOf<String>()
        val makeCurrentCalls = mutableListOf<String>()
        var pbufferMakeCurrentResult = true

        override fun eglGetDisplay(displayId: Int): EGLDisplay = display

        override fun eglInitialize(display: EGLDisplay, version: IntArray): Boolean = true

        override fun eglChooseConfig(
            display: EGLDisplay,
            attribList: IntArray,
            configs: Array<EGLConfig?>,
            numConfigs: IntArray
        ): Boolean {
            chosenConfigAttribs += attribList
            configs[0] = config
            numConfigs[0] = 1
            return true
        }

        override fun eglCreateContext(
            display: EGLDisplay,
            config: EGLConfig,
            shareContext: EGLContext,
            attribList: IntArray
        ): EGLContext = context

        override fun eglCreateWindowSurface(
            display: EGLDisplay,
            config: EGLConfig,
            surface: Any,
            attribList: IntArray
        ): EGLSurface = windowSurface

        override fun eglCreatePbufferSurface(display: EGLDisplay, config: EGLConfig, attribList: IntArray): EGLSurface =
            pbufferSurface

        override fun eglMakeCurrent(
            display: EGLDisplay,
            draw: EGLSurface,
            read: EGLSurface,
            context: EGLContext
        ): Boolean = when {
            draw === pbufferSurface -> {
                calls += "makeCurrent:pbuffer"
                makeCurrentCalls += "makeCurrent:pbuffer"
                pbufferMakeCurrentResult
            }
            draw === noSurface && context === noContext -> {
                calls += "makeCurrent:no_surface"
                makeCurrentCalls += "makeCurrent:no_surface"
                true
            }
            else -> {
                calls += "makeCurrent:window"
                makeCurrentCalls += "makeCurrent:window"
                true
            }
        }

        override fun eglSwapInterval(display: EGLDisplay, interval: Int): Boolean = true

        override fun eglSwapBuffers(display: EGLDisplay, surface: EGLSurface): Boolean = true

        override fun eglDestroySurface(display: EGLDisplay, surface: EGLSurface): Boolean {
            calls += if (surface === windowSurface) "destroySurface:window" else "destroySurface:pbuffer"
            return true
        }

        override fun eglDestroyContext(display: EGLDisplay, context: EGLContext): Boolean = true

        override fun eglTerminate(display: EGLDisplay): Boolean = true

        override fun eglGetError(): Int = EGL14.EGL_SUCCESS

        override fun logWarning(tag: String, message: String) = Unit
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

    private fun resolveMirroringMainFile(fileName: String): File {
        val relative = "com/keel/auto/core/mirroring/$fileName"
        val resolved =
            listOf(
                File("src/main/kotlin/$relative"),
                File("core/mirroring/src/main/kotlin/$relative")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected :core:mirroring source file $fileName" }
    }

    private fun createJvmSafeRenderer(released: Boolean): GlMirrorRenderer {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val renderer = allocateMethod.invoke(unsafeInstance, GlMirrorRenderer::class.java) as GlMirrorRenderer

        val zeroRect = ViewportRect(0f, 0f, 0f, 0f)
        val scaleFlow = MutableStateFlow(ScaleMode.FIT)
        val qualityFlow = MutableStateFlow(MirrorRenderQuality.BALANCED)
        val visualFlow = MutableStateFlow(MirrorVisualConfig())
        val telemetryFlow = MutableStateFlow(MirrorTelemetry())
        val snapshotFlow =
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
        setField(renderer, "released", AtomicBoolean(released))
        setField(renderer, "surfaceGeneration", AtomicLong(0L))
        setField(renderer, "pendingFrames", AtomicInteger(0))
        setField(renderer, "renderScheduled", AtomicBoolean(false))
        setField(renderer, "sourceWidth", 1080)
        setField(renderer, "sourceHeight", 2400)
        setField(renderer, "visibleRect", zeroRect)
        setField(renderer, "currentScaleMode", ScaleMode.FIT)
        setField(renderer, "currentRenderQuality", MirrorRenderQuality.BALANCED)
        setField(renderer, "currentVisualConfig", MirrorVisualConfig())
        setField(renderer, "cursorOverlay", CursorOverlayState())
        setField(renderer, "osdOverlay", OsdOverlayState())
        setField(renderer, "menuPillOverlay", MenuPillOverlayState())
        setField(renderer, "attachedSurface", null)
        setField(renderer, "_scaleMode", scaleFlow)
        setField(renderer, "scaleMode", scaleFlow.asStateFlow())
        setField(renderer, "_renderQuality", qualityFlow)
        setField(renderer, "renderQuality", qualityFlow.asStateFlow())
        setField(renderer, "_visualConfig", visualFlow)
        setField(renderer, "visualConfig", visualFlow.asStateFlow())
        setField(renderer, "telemetryTracker", MirrorTelemetryTracker())
        setField(renderer, "_telemetry", telemetryFlow)
        setField(renderer, "telemetry", telemetryFlow.asStateFlow())
        setField(renderer, "_snapshot", snapshotFlow)
        setField(renderer, "snapshot", snapshotFlow.asStateFlow())
        return renderer
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readField(target: Any, name: String): T {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }
}
