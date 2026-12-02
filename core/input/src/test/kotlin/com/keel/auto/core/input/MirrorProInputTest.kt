package com.keel.auto.core.input

import com.keel.auto.core.mirroring.MirrorCropInsets
import com.keel.auto.core.mirroring.MirrorRotation
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformCalculator
import com.keel.auto.core.mirroring.ViewportRect
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 8 inverse crop/rotation coordinate mapping, fling velocity mapping,
 * protected DRM package detection, and accessibility text injection bridge.
 *
 * @invariant INV-INP-01
 * @invariant INV-INP-04
 */
class MirrorProInputTest {
    @Test
    fun carToPhoneInvertsCropInsetsAndGlRotationAccurately() {
        val visible = ViewportRect(0f, 0f, 1000f, 500f)
        val cropped =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1000,
                surfaceHeight = 500,
                visibleRect = visible,
                sourceWidth = 1000,
                sourceHeight = 1000,
                scaleMode = ScaleMode.FIT,
                cropInsets = MirrorCropInsets(topFraction = 0.10f, bottomFraction = 0.10f)
            )
        val topLeft = CoordinateTransformer.carToPhone(cropped.drawnRect.left, cropped.drawnRect.top, cropped)
        val bottomRight = CoordinateTransformer.carToPhone(cropped.drawnRect.right, cropped.drawnRect.bottom, cropped)
        assertNotNull(topLeft)
        assertNotNull(bottomRight)
        assertEquals(100f, topLeft!!.y, 1.5f)
        assertEquals(900f, bottomRight!!.y, 1.5f)
        assertNull(CoordinateTransformer.carToPhone(0f, 0f, cropped))

        val rotated90 =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1000,
                surfaceHeight = 500,
                visibleRect = visible,
                sourceWidth = 1000,
                sourceHeight = 2000,
                scaleMode = ScaleMode.FIT,
                rotation = MirrorRotation.DEG_90
            )
        // Top-right of 90deg clockwise rotated view corresponds to bottom-right of original unrotated source (u=1, v=1 -> wait: rawU=1, rawV=0 -> unrotU=0, unrotV=0)
        val mappedCorner =
            CoordinateTransformer.carToPhone(
                rotated90.drawnRect.right,
                rotated90.drawnRect.top,
                rotated90
            )
        assertNotNull(mappedCorner)
        assertEquals(0f, mappedCorner!!.x, 2f)
        assertEquals(0f, mappedCorner.y, 2f)
    }

    @Test
    fun mapFlingVelocityRejectsNoiseAndClampsFastMomentumSwipes() {
        val snapshot =
            TransformCalculator.calculateSnapshot(
                surfaceWidth = 1280,
                surfaceHeight = 720,
                visibleRect = ViewportRect(0f, 0f, 1280f, 720f),
                sourceWidth = 1080,
                sourceHeight = 2400,
                scaleMode = ScaleMode.FIT
            )
        assertNull(CoordinateTransformer.mapFlingVelocity(50f, 40f, snapshot, 1080, 2400))

        val fastFling = CoordinateTransformer.mapFlingVelocity(0f, -2400f, snapshot, 1080, 2400)
        assertNotNull(fastFling)
        assertTrue(fastFling!!.segment.endY < fastFling.segment.startY)
        assertTrue(fastFling.segment.endY >= CoordinateTransformer.DEFAULT_EDGE_MARGIN_PX)
        assertEquals(CoordinateTransformer.MIN_FLING_DURATION_MS, fastFling.durationMs)

        val gentleFling = CoordinateTransformer.mapFlingVelocity(0f, 400f, snapshot, 1080, 2400)
        assertNotNull(gentleFling)
        assertTrue(gentleFling!!.durationMs > fastFling.durationMs)
        assertTrue(gentleFling.durationMs <= CoordinateTransformer.MAX_FLING_DURATION_MS)
    }

    @Test
    fun protectedAppDetectionAndInputRuntimeTextInjectionWorkCleanly() {
        assertTrue(AccessibilityServiceSupport.isKnownProtectedApp("com.netflix.mediaclient"))
        assertTrue(AccessibilityServiceSupport.isKnownProtectedApp("com.disney.disneyplus"))
        assertFalse(AccessibilityServiceSupport.isKnownProtectedApp("com.spotify.music"))
        assertFalse(AccessibilityServiceSupport.isKnownProtectedApp(null))

        InputRuntime.resetForTest()
        try {
            assertFalse(InputRuntime.injectTextIntoFocusedField("hello"))
            val injected = mutableListOf<String>()
            InputRuntime.registerBridge(
                object : InputBridge {
                    override fun currentDisplaySize(): Pair<Int, Int> = 1080 to 2400
                    override fun dispatchTap(phoneX: Float, phoneY: Float) = Unit
                    override fun dispatchSwipe(
                        startX: Float,
                        startY: Float,
                        endX: Float,
                        endY: Float,
                        durationMs: Long
                    ) = Unit
                    override fun performGlobalAction(action: GlobalInputAction): Boolean = true
                    override fun injectText(text: String): Boolean {
                        injected += text
                        return true
                    }
                }
            )
            assertTrue(InputRuntime.injectTextIntoFocusedField("Lisboa"))
            assertEquals(listOf("Lisboa"), injected)
            InputRuntime.updateProtectedContentActive(true)
            assertTrue(InputRuntime.isProtectedContentActive.value)
        } finally {
            InputRuntime.resetForTest()
        }

        val xmlFile =
            listOf(
                File("src/main/res/xml/keel_accessibility_service.xml"),
                File("core/input/src/main/res/xml/keel_accessibility_service.xml")
            ).first { it.isFile }
        assertTrue(xmlFile.readText().contains("""android:canRetrieveWindowContent="true""""))
    }
}
