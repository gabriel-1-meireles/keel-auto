package com.keel.auto.feature.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for browser external subtitle detection, deduplication, and sniffer script coverage. */
class BrowserSubtitleDetectionTest {
    @Test
    fun detectsWebVttAndSrtSubtitlesAndRejectsUnsafeSchemes() {
        assertTrue(BrowserSubtitleDetector.hasCandidateHint("https://cdn.example.com/subs/movie_pt.vtt?token=1"))
        assertTrue(BrowserSubtitleDetector.hasCandidateHint("https://cdn.example.com/subs/movie_en.srt"))
        assertFalse(BrowserSubtitleDetector.hasCandidateHint("https://cdn.example.com/video/seg_01.ts"))

        val vtt =
            BrowserSubtitleDetector.detect(
                rawUrl = "https://cdn.example.com/subs/movie_pt.vtt",
                language = "pt",
                label = "Português",
                isDefault = true
            )
        assertNotNull(vtt)
        assertEquals("text/vtt", vtt?.mimeType)
        assertEquals("pt", vtt?.language)
        assertEquals("Português", vtt?.label)
        assertTrue(vtt?.isDefault == true)

        val srt = BrowserSubtitleDetector.detect(rawUrl = "https://cdn.example.com/subs/en.srt")
        assertNotNull(srt)
        assertEquals("application/x-subrip", srt?.mimeType)
        assertEquals("en", srt?.label)

        assertNull(BrowserSubtitleDetector.detect("file:///sdcard/sub.vtt"))
        assertNull(BrowserSubtitleDetector.detect("javascript:alert(1)"))
    }

    @Test
    fun mergesSubtitlesWithoutDuplicatesAndUpgradesBlankMetadata() {
        val bare = BrowserDetectedSubtitle(url = "https://cdn.example.com/pt.vtt", mimeType = "text/vtt")
        val enriched =
            BrowserDetectedSubtitle(
                url = "https://cdn.example.com/pt.vtt",
                mimeType = "text/vtt",
                language = "pt",
                label = "Português",
                isDefault = true
            )
        val step1 = BrowserSubtitleDetector.merge(emptyList(), bare)
        val step2 = BrowserSubtitleDetector.merge(step1, enriched)
        assertEquals(1, step2.size)
        assertEquals("Português", step2.first().label)
        assertEquals("pt", step2.first().language)
        assertTrue(step2.first().isDefault)
    }

    @Test
    fun snifferScriptHooksTracksAndWebVttContent() {
        val script = WebStreamSnifferBridge.INSTALL_SNIFFER_JS
        assertTrue(script.contains("onSubtitleDetected"))
        assertTrue(script.contains("WEBVTT"))
        assertTrue(script.contains("querySelectorAll('track')"))
    }
}
