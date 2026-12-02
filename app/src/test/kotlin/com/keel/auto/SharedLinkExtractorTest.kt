package com.keel.auto

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [SharedLinkExtractor] share-to-car URL parsing and manifest intent filters.
 *
 * @invariant INV-BRW-01 Only sanitized http:// and https:// URLs are accepted from incoming intents.
 */
class SharedLinkExtractorTest {
    @Test
    fun extractFromIntentDataAcceptsActionViewAndFreeFormActionSendHttpLinks() {
        assertEquals(
            "https://youtu.be/dQw4w9WgXcQ",
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.SEND",
                dataUri = null,
                sharedText = "Vê este vídeo no carro: https://youtu.be/dQw4w9WgXcQ!"
            )
        )
        assertEquals(
            "https://app.plex.tv/desktop",
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.VIEW",
                dataUri = "https://app.plex.tv/desktop",
                sharedText = null
            )
        )
        assertEquals(
            "http://192.168.1.10:8123/lovelace",
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.SEND",
                dataUri = null,
                sharedText = "Home Assistant http://192.168.1.10:8123/lovelace."
            )
        )
    }

    @Test
    fun extractFromIntentDataRejectsUnsafeSchemesPlainWordsAndUnrelatedActions() {
        assertNull(
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.VIEW",
                dataUri = "javascript:alert(1)",
                sharedText = null
            )
        )
        assertNull(
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.SEND",
                dataUri = null,
                sharedText = "file:///etc/passwd"
            )
        )
        assertNull(
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.SEND",
                dataUri = null,
                sharedText = "content://contacts/1"
            )
        )
        assertNull(
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.SEND",
                dataUri = null,
                sharedText = "apenas texto sem link"
            )
        )
        assertNull(
            SharedLinkExtractor.extractFromIntentData(
                action = "android.intent.action.MAIN",
                dataUri = "https://example.com",
                sharedText = "https://example.com"
            )
        )
    }

    @Test
    fun appManifestDeclaresShareAndViewIntentFiltersWithSingleTopLaunchMode() {
        val manifest =
            listOf(
                File("src/main/AndroidManifest.xml"),
                File("app/src/main/AndroidManifest.xml")
            ).first { it.isFile }.readText()
        assertTrue(manifest.contains("android:launchMode=\"singleTop\""))
        assertTrue(manifest.contains("android.intent.action.SEND"))
        assertTrue(manifest.contains("text/plain"))
        assertTrue(manifest.contains("android.intent.action.VIEW"))
        assertTrue(manifest.contains("android:scheme=\"https\""))
    }
}
