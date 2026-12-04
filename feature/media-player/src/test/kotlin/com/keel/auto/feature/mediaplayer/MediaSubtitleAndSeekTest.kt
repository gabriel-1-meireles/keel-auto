package com.keel.auto.feature.mediaplayer

import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for external subtitle MediaItem attachment and onCues forwarding. */
class MediaSubtitleAndSeekTest {
    @Test
    fun playerListenerForwardsNonBlankCueTextLines() {
        var receivedLines: List<String> = emptyList()
        val listener: Player.Listener =
            MediaPlayerEngine.createPlayerListener(
                onStateSync = {},
                onError = {},
                onVideoSize = {},
                onCues = { lines -> receivedLines = lines }
            )

        val cues =
            listOf(
                Cue.Builder().setText("  Olá mundo  ").build(),
                Cue.Builder().setText("   ").build(),
                Cue.Builder().setText("Segunda linha").build()
            )
        listener.onCues(CueGroup(cues, 0L))
        assertEquals(listOf("Olá mundo", "Segunda linha"), receivedLines)

        listener.onCues(CueGroup(emptyList(), 0L))
        assertTrue(receivedLines.isEmpty())
    }
}
