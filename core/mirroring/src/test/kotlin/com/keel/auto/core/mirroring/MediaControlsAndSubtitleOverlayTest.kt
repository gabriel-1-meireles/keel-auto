package com.keel.auto.core.mirroring

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for Media Player HUD geometry/hit-testing and Subtitle overlay positioning. */
class MediaControlsAndSubtitleOverlayTest {
    private val drawnRect = ViewportRect(0f, 0f, 1280f, 720f)

    @Test
    fun mediaHudHitTestDetectsSeekBarAndAllControlButtons() {
        val state =
            MediaControlsOverlayState(
                visible = true,
                title = "Big Buck Bunny",
                isPlaying = true,
                positionMs = 30_000L,
                durationMs = 120_000L,
                playbackSpeed = 1.0f,
                hasSubtitles = true,
                subtitlesEnabled = false
            )
        val layout = MediaHudGeometry.computeLayout(drawnRect)

        // Tapping above panel returns null (dismisses HUD).
        assertNull(MediaHudGeometry.hitTest(drawnRect, state, 640f, 120f))

        // Tapping middle of seekbar resolves ~0.5 fraction.
        val seekMidX = (layout.seekBarRect.left + layout.seekBarRect.right) * 0.5f
        val seekMidY = (layout.seekBarRect.top + layout.seekBarRect.bottom) * 0.5f
        val seekHit = MediaHudGeometry.hitTest(drawnRect, state, seekMidX, seekMidY)
        assertTrue(seekHit is MediaHudHitResult.SeekToFraction)
        assertEquals(0.5f, (seekHit as MediaHudHitResult.SeekToFraction).fraction01, 0.02f)

        // Tapping each control button resolves the corresponding action.
        assertEquals(MediaHudHitResult.PlayPause, hitCenter(state, layout.playPauseRect))
        assertEquals(MediaHudHitResult.Rewind, hitCenter(state, layout.rewindRect))
        assertEquals(MediaHudHitResult.Forward, hitCenter(state, layout.forwardRect))
        assertEquals(MediaHudHitResult.Subtitles, hitCenter(state, layout.subtitleRect))
        assertEquals(MediaHudHitResult.Speed, hitCenter(state, layout.speedRect))
    }

    @Test
    fun mediaHudFormatsTimestampsAndSpeedCleanly() {
        assertEquals("00:00", MediaHudGeometry.formatTimestamp(0L))
        assertEquals("01:25", MediaHudGeometry.formatTimestamp(85_000L))
        assertEquals("1:02:03", MediaHudGeometry.formatTimestamp(3_723_000L))
        assertEquals("1x", MediaHudGeometry.formatSpeedLabel(1.0f))
        assertEquals("1.25x", MediaHudGeometry.formatSpeedLabel(1.25f))
        assertEquals("1.5x", MediaHudGeometry.formatSpeedLabel(1.5f))
        assertEquals("2x", MediaHudGeometry.formatSpeedLabel(2.0f))
    }

    @Test
    fun subtitleGeometryShiftsAboveMediaHudWhenHudIsVisible() {
        val withoutHud = SubtitleGeometry.computeBannerRect(drawnRect, lineCount = 2, hudVisible = false)
        val withHud = SubtitleGeometry.computeBannerRect(drawnRect, lineCount = 2, hudVisible = true)
        val hudPanel = MediaHudGeometry.computePanelRect(drawnRect)

        assertTrue(withoutHud.bottom <= drawnRect.bottom)
        assertTrue(withHud.bottom < hudPanel.top)
        assertTrue(withHud.top >= drawnRect.top)
        val normalized = SubtitleGeometry.normalizeLines(listOf("  Line 1 \n Line 2 ", "", "Line 3", "Line 4"))
        assertNotNull(normalized)
        assertEquals(listOf("Line 1", "Line 2", "Line 3"), normalized)
    }

    private fun hitCenter(state: MediaControlsOverlayState, rect: ViewportRect): MediaHudHitResult? =
        MediaHudGeometry.hitTest(drawnRect, state, (rect.left + rect.right) * 0.5f, (rect.top + rect.bottom) * 0.5f)
}
