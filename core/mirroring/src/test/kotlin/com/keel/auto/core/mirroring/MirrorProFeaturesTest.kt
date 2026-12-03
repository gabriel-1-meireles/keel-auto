package com.keel.auto.core.mirroring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 8 Mirroring Pro config, overscan/crop/rotation geometry,
 * dynamic FPS pacing, tap ripple lifecycle, and MirroringRuntime state hubs.
 *
 * @invariant INV-MIR-01
 * @invariant INV-MIR-03
 */
class MirrorProFeaturesTest {
    @Test
    fun rotationFpsCropAndOverscanConfigsNormalizeAndCycleDeterministically() {
        assertEquals(MirrorRotation.DEG_90, MirrorRotation.DEG_0.next())
        assertEquals(MirrorRotation.DEG_180, MirrorRotation.DEG_90.next())
        assertEquals(MirrorRotation.DEG_270, MirrorRotation.DEG_180.next())
        assertEquals(MirrorRotation.DEG_0, MirrorRotation.DEG_270.next())
        assertTrue(MirrorRotation.DEG_90.swapsAxes())
        assertTrue(MirrorRotation.DEG_270.swapsAxes())
        assertFalse(MirrorRotation.DEG_0.swapsAxes())
        assertEquals(MirrorRotation.DEG_270, MirrorRotation.fromDegrees(-90))
        assertEquals(MirrorRotation.DEG_0, MirrorRotation.fromDegrees(45))

        assertEquals(MirrorFpsCap.FPS_45, MirrorFpsCap.FPS_30.next())
        assertEquals(MirrorFpsCap.FPS_60, MirrorFpsCap.FPS_45.next())
        assertEquals(MirrorFpsCap.FPS_30, MirrorFpsCap.FPS_60.next())
        assertEquals(MirrorFpsCap.FPS_30, MirrorFpsCap.fromFps(30))
        assertEquals(MirrorFpsCap.FPS_60, MirrorFpsCap.fromFps(999))
        assertTrue(MirrorFpsCap.FPS_30.frameIntervalNs > MirrorFpsCap.FPS_60.frameIntervalNs)

        val clampedCrop =
            MirrorCropInsets(
                topFraction = 0.9f,
                bottomFraction = -0.2f,
                leftFraction = Float.NaN
            ).sanitized()
        assertEquals(MirrorCropInsets.MAX_EDGE_CROP, clampedCrop.topFraction, 0.0001f)
        assertEquals(0f, clampedCrop.bottomFraction, 0.0001f)
        assertEquals(0f, clampedCrop.leftFraction, 0.0001f)
        assertFalse(MirrorCropInsets.SYSTEM_BARS.isZero())

        assertEquals(2, MirrorOverscanMargins.nextPercent(0))
        assertEquals(4, MirrorOverscanMargins.nextPercent(2))
        assertEquals(6, MirrorOverscanMargins.nextPercent(4))
        assertEquals(0, MirrorOverscanMargins.nextPercent(6))
        assertEquals(6, MirrorOverscanMargins.fromPercent(6).percent)
    }

    @Test
    fun visualConfigResolvesNightFilterAndThermalEcoFpsCap() {
        assertEquals(MirrorVisualConfig().viewportMode, MirrorViewportMode.FULL_SCREEN)
        assertEquals(MirrorViewportMode.SAFE_AREA, MirrorViewportMode.FULL_SCREEN.next())
        assertEquals(MirrorViewportMode.FULL_SCREEN, MirrorViewportMode.SAFE_AREA.next())

        val stableTop = ViewportRect(0f, 100f, 1280f, 720f)
        val full = ViewportRect(0f, 0f, 1280f, 720f)
        assertTrue(MenuPillGeometry.isInsetFromSurface(stableTop, 1280, 720))
        assertFalse(MenuPillGeometry.isInsetFromSurface(full, 1280, 720))
        assertTrue(MenuPillGeometry.areHostBarsHidden(1280, 720, full, stableTop))
        assertFalse(MenuPillGeometry.areHostBarsHidden(1280, 720, stableTop, stableTop))
        assertFalse(MenuPillGeometry.areHostBarsHidden(1280, 720, full, full))

        val fullPill = MenuPillGeometry.computeState(1280, 720, MirrorViewportMode.FULL_SCREEN, true, stableTop)
        assertTrue(fullPill.visible)
        assertTrue(fullPill.hitRect.width() > fullPill.pillRect.width())

        val rightMarginStable = ViewportRect(0f, 0f, 1140f, 720f)
        val rightPill =
            MenuPillGeometry.computeState(1280, 720, MirrorViewportMode.SAFE_AREA, true, rightMarginStable)
        assertTrue(rightPill.visible)
        assertTrue(rightPill.pillRect.left >= 1140f)

        val tinyMarginStable = ViewportRect(10f, 10f, 1270f, 710f)
        val noFitPill =
            MenuPillGeometry.computeState(1280, 720, MirrorViewportMode.SAFE_AREA, true, tinyMarginStable)
        assertFalse(noFitPill.visible)

        val base =
            MirrorVisualConfig(
                nightFilterEnabled = true,
                carDarkModeActive = false,
                fpsCap = MirrorFpsCap.FPS_60
            )
        assertEquals(0f, base.effectiveNightFilterStrength(), 0.0001f)
        assertEquals(MirrorFpsCap.FPS_60, base.effectiveFpsCap())

        val nightActive = base.copy(carDarkModeActive = true)
        assertEquals(1f, nightActive.effectiveNightFilterStrength(), 0.0001f)

        val throttled = base.copy(thermalEcoEnabled = true, thermalThrottled = true)
        assertEquals(MirrorFpsCap.FPS_30, throttled.effectiveFpsCap())

        val ecoDisabled = throttled.copy(thermalEcoEnabled = false)
        assertEquals(MirrorFpsCap.FPS_60, ecoDisabled.effectiveFpsCap())

        assertEquals(MirrorBrightnessBoost.NORMAL, MirrorVisualConfig().brightnessBoost)
        assertEquals(MirrorBrightnessBoost.BOOST_20, MirrorBrightnessBoost.NORMAL.next())
        assertEquals(MirrorBrightnessBoost.BOOST_40, MirrorBrightnessBoost.BOOST_20.next())
        assertEquals(MirrorBrightnessBoost.BOOST_60, MirrorBrightnessBoost.BOOST_40.next())
        assertEquals(MirrorBrightnessBoost.NORMAL, MirrorBrightnessBoost.BOOST_60.next())
        assertEquals(MirrorBrightnessBoost.BOOST_40, MirrorBrightnessBoost.fromPercent(40))
        assertEquals(MirrorBrightnessBoost.NORMAL, MirrorBrightnessBoost.fromPercent(999))
        assertTrue(MirrorBrightnessBoost.NORMAL.gammaInv > MirrorBrightnessBoost.BOOST_20.gammaInv)
        assertTrue(MirrorBrightnessBoost.BOOST_20.gammaInv > MirrorBrightnessBoost.BOOST_40.gammaInv)
        assertTrue(MirrorBrightnessBoost.BOOST_40.gammaInv > MirrorBrightnessBoost.BOOST_60.gammaInv)
        assertTrue(MirrorBrightnessBoost.NORMAL.gain < MirrorBrightnessBoost.BOOST_20.gain)
        assertTrue(MirrorBrightnessBoost.BOOST_20.gain < MirrorBrightnessBoost.BOOST_40.gain)
        assertTrue(MirrorBrightnessBoost.BOOST_40.gain < MirrorBrightnessBoost.BOOST_60.gain)
    }

    @Test
    fun transformCalculatorAppliesOverscanCropAndRotationToDrawnRect() {
        val visible = ViewportRect(0f, 0f, 1200f, 600f)
        val portraitSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1200,
                surfaceHeight = 600,
                visibleRect = visible,
                sourceWidth = 1000,
                sourceHeight = 2000,
                scaleMode = ScaleMode.FIT,
                rotation = MirrorRotation.DEG_0
            )
        val rotatedSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1200,
                surfaceHeight = 600,
                visibleRect = visible,
                sourceWidth = 1000,
                sourceHeight = 2000,
                scaleMode = ScaleMode.FIT,
                rotation = MirrorRotation.DEG_90
            )
        assertTrue(rotatedSnapshot.drawnRect.width() > portraitSnapshot.drawnRect.width())
        assertEquals(90, rotatedSnapshot.rotationDegrees)

        val overscanSnapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1200,
                surfaceHeight = 600,
                visibleRect = visible,
                sourceWidth = 1200,
                sourceHeight = 600,
                scaleMode = ScaleMode.FIT,
                overscan = MirrorOverscanMargins.fromPercent(5),
                cropInsets = MirrorCropInsets.SYSTEM_BARS
            )
        assertEquals(60f, overscanSnapshot.visibleRect.left, 0.5f)
        assertEquals(1140f, overscanSnapshot.visibleRect.right, 0.5f)
        assertEquals(30f, overscanSnapshot.visibleRect.top, 0.5f)
        assertEquals(570f, overscanSnapshot.visibleRect.bottom, 0.5f)
        assertEquals(MirrorCropInsets.SYSTEM_BAR_TOP_CROP, overscanSnapshot.cropTopFraction, 0.0001f)
    }

    @Test
    fun tapRippleProgressAndDynamicFramePacingBehaveDeterministically() {
        val ripple =
            TapRippleState(
                active = true,
                normX = 0.5f,
                normY = 0.5f,
                startedAtNs = 1_000_000L,
                durationNs = 200_000_000L
            )
        assertEquals(0.5f, ripple.progress(101_000_000L)!!, 0.001f)
        assertNull(ripple.progress(201_000_000L))
        assertNull(ripple.progress(500_000L))

        val delay30 =
            GlMirrorRenderer.computePacingDelayMs(
                hasFrame = true,
                lastFrameRenderNs = 100_000_000L,
                nowNs = 110_000_000L,
                minFrameIntervalNs = MirrorFpsCap.FPS_30.frameIntervalNs
            )
        assertTrue(delay30 != null && delay30 in 23L..25L)
        assertNull(
            GlMirrorRenderer.computePacingDelayMs(
                hasFrame = true,
                lastFrameRenderNs = 100_000_000L,
                nowNs = 140_000_000L,
                minFrameIntervalNs = MirrorFpsCap.FPS_30.frameIntervalNs
            )
        )
    }

    @Test
    fun mirroringRuntimeTracksPrivacyCaptureModeThermalLockAndDimmerHandler() {
        MirroringRuntime.resetForTest()
        try {
            MirroringRuntime.setPreferredCaptureMode(MirrorCaptureMode.SINGLE_APP)
            assertEquals(MirrorCaptureMode.SINGLE_APP, MirroringRuntime.preferredCaptureMode.value)

            assertTrue(MirroringRuntime.togglePrivacyCurtain())
            assertTrue(MirroringRuntime.privacyCurtainActive.value)
            assertFalse(MirroringRuntime.togglePrivacyCurtain())

            MirroringRuntime.setCapturedContentVisible(false)
            assertFalse(MirroringRuntime.capturedContentVisible.value)
            MirroringRuntime.setThermalThrottled(true)
            assertTrue(MirroringRuntime.thermalThrottled.value)
            MirroringRuntime.setDeviceLocked(true)
            assertTrue(MirroringRuntime.deviceLocked.value)

            var dimmerCalls = 0
            MirroringRuntime.registerDimmerToggleHandler { dimmerCalls += 1 }
            MirroringRuntime.requestDimmerToggle()
            assertEquals(1, dimmerCalls)

            MirroringRuntime.markWaitingConsent()
            assertFalse(MirroringRuntime.privacyCurtainActive.value)
            assertTrue(MirroringRuntime.capturedContentVisible.value)
            assertFalse(MirroringRuntime.thermalThrottled.value)
            assertEquals(MirrorThermalLevel.NONE, MirroringRuntime.thermalLevel.value)
            assertFalse(MirroringRuntime.deviceLocked.value)

            var refreshCalls = 0
            MirroringRuntime.captureBinding =
                MirrorCaptureBinding(onPause = {}, onResume = {}, onRefreshCaptureSize = { refreshCalls += 1 })
            MirroringRuntime.setThermalLevel(MirrorThermalLevel.LIGHT)
            assertEquals(MirrorThermalLevel.LIGHT, MirroringRuntime.thermalLevel.value)
            assertTrue(MirroringRuntime.thermalThrottled.value)
            MirroringRuntime.requestCaptureSizeRefresh()
            assertEquals(1, refreshCalls)
        } finally {
            MirroringRuntime.resetForTest()
        }
    }

    @Test
    fun twoTierThermalEcoDowngradesFpsQualityAndAmbientPillarboxProgressively() {
        val base =
            MirrorVisualConfig(
                fpsCap = MirrorFpsCap.FPS_60,
                ambientPillarboxEnabled = true,
                thermalEcoEnabled = true
            )

        // NONE: full speed, requested quality, ambient pillarbox enabled
        assertEquals(MirrorThermalLevel.NONE, base.effectiveThermalLevel())
        assertEquals(MirrorFpsCap.FPS_60, base.effectiveFpsCap())
        assertEquals(
            MirrorRenderQuality.HIGH_SHARPNESS,
            base.effectiveRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        )
        assertTrue(base.effectiveAmbientPillarboxEnabled())

        // LIGHT: 30 FPS + downgrade HIGH_SHARPNESS -> BALANCED, keeps ambient pillarbox
        val light = base.copy(thermalLevel = MirrorThermalLevel.LIGHT)
        assertEquals(MirrorThermalLevel.LIGHT, light.effectiveThermalLevel())
        assertEquals(MirrorFpsCap.FPS_30, light.effectiveFpsCap())
        assertEquals(
            MirrorRenderQuality.BALANCED,
            light.effectiveRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        )
        assertTrue(light.effectiveAmbientPillarboxEnabled())

        // MODERATE_OR_HIGHER: 30 FPS + BALANCED + disables ambient pillarbox
        val moderate = base.copy(thermalLevel = MirrorThermalLevel.MODERATE_OR_HIGHER)
        assertEquals(MirrorThermalLevel.MODERATE_OR_HIGHER, moderate.effectiveThermalLevel())
        assertEquals(MirrorFpsCap.FPS_30, moderate.effectiveFpsCap())
        assertEquals(
            MirrorRenderQuality.BALANCED,
            moderate.effectiveRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        )
        assertFalse(moderate.effectiveAmbientPillarboxEnabled())

        // thermalEcoEnabled = false disables all thermal downgrades
        val ecoOff = moderate.copy(thermalEcoEnabled = false)
        assertEquals(MirrorThermalLevel.NONE, ecoOff.effectiveThermalLevel())
        assertEquals(MirrorFpsCap.FPS_60, ecoOff.effectiveFpsCap())
        assertEquals(
            MirrorRenderQuality.HIGH_SHARPNESS,
            ecoOff.effectiveRenderQuality(MirrorRenderQuality.HIGH_SHARPNESS)
        )
        assertTrue(ecoOff.effectiveAmbientPillarboxEnabled())
    }
}
