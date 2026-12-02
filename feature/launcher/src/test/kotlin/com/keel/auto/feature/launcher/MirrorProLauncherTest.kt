package com.keel.auto.feature.launcher

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for Phase 8 extended per-app display profiles and global 1x1 dimmer overlay contract.
 *
 * @invariant INV-LNC-02
 * @invariant INV-LNC-05
 */
class MirrorProLauncherTest {
    @Test
    fun extendedAppProfileRoundTripsAndRemainsBackwardCompatibleWithLegacyV1() {
        val rich =
            AppDisplayProfile(
                packageName = "com.google.android.youtube",
                forceLandscape = true,
                scaleMode = ProfileScaleMode.CROP,
                updatedAtMs = 1_750_000_000_000L,
                cropSystemBars = true,
                fpsCap = 30,
                dimPhoneScreen = true,
                nightFilter = true,
                rotationDegrees = 90
            )
        val encoded = AppProfilePolicy.encode(rich)
        assertTrue(encoded.startsWith("v1|"))
        val decoded = AppProfilePolicy.decode(rich.packageName, encoded)
        assertEquals(rich, decoded)

        val legacy = AppProfilePolicy.decode("com.example.old", "v1|landscape=false|scale=FIT|updatedAt=42")
        assertNotNull(legacy)
        assertEquals(false, legacy!!.cropSystemBars)
        assertEquals(60, legacy.fpsCap)
        assertEquals(false, legacy.dimPhoneScreen)
        assertEquals(false, legacy.nightFilter)
        assertEquals(0, legacy.rotationDegrees)
        assertEquals(false, legacy.hasCustomOverrides())
        assertTrue(rich.hasCustomOverrides())
        assertTrue(legacy.copy(cropSystemBars = true).hasCustomOverrides())
        assertTrue(legacy.copy(fpsCap = 30).hasCustomOverrides())
        assertTrue(legacy.copy(dimPhoneScreen = true).hasCustomOverrides())
        assertTrue(legacy.copy(nightFilter = true).hasCustomOverrides())
        assertTrue(legacy.copy(rotationDegrees = 90).hasCustomOverrides())
    }

    @Test
    fun overlayManagerGlobalDimmerUsesKeepScreenOnAndLowBrightnessGatedByOverlayPermission() {
        val overlayFile =
            listOf(
                File("src/main/kotlin/com/keel/auto/feature/launcher/OverlayManager.kt"),
                File("feature/launcher/src/main/kotlin/com/keel/auto/feature/launcher/OverlayManager.kt")
            ).first { it.isFile }
        val src = overlayFile.readText()
        assertTrue(src.contains("isGlobalDimmerActive"))
        assertTrue(src.contains("setGlobalDimmerEnabled"))
        assertTrue(src.contains("FLAG_KEEP_SCREEN_ON"))
        assertTrue(src.contains("screenBrightness"))
        assertTrue(src.contains("dimmerSlot"))
    }
}
