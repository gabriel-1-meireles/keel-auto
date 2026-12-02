package com.keel.auto

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppModuleBoundaryTest {
    @Test
    fun appPackageMatchesExpectedNamespace() {
        assertEquals("com.keel.auto", KeelAutoApplication::class.java.packageName)
    }

    @Test
    fun keelAutoApplicationExposesPhase6PlusControlSeams() {
        val declaredNames = KeelAutoApplication::class.java.methods.map { it.name }.toSet()
        val expected = listOf(
            "getAutoResumeEnabled",
            "setAutoResumeEnabled",
            "getAutoResumeTargetMode",
            "getMirrorTelemetry",
            "cycleMediaPlaybackSpeed",
            "selectMediaAudioTrack",
            "selectMediaSubtitleTrack",
            "refreshMediaSubscriptions",
            "toggleBrowserDesktopMode",
            "toggleBrowserAdBlock",
            "setBrowserSearchEngine",
            "clearBrowserHistory"
        )
        expected.forEach { name ->
            assertTrue("Missing KeelAutoApplication seam: $name", name in declaredNames)
        }
    }

    @Test
    fun appUiFilesAvoidRawHexColorsAndKeepOnePrimaryButtonPerTab() {
        val appKotlinRoot = listOf(File("app/src/main/kotlin"), File("src/main/kotlin")).first { it.isDirectory }
        val hexRegex = Regex("#[0-9a-fA-F]{6,8}")
        appKotlinRoot.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            val content = file.readText()
            assertFalse("Raw hex color found in ${file.name}", hexRegex.containsMatchIn(content))
        }
        val tabFiles =
            listOf("DashboardTabSection.kt", "MirrorTabSection.kt", "MediaTabSection.kt", "BrowserTabSection.kt")
        tabFiles.forEach { fileName ->
            val file = File(appKotlinRoot, "com/keel/auto/$fileName")
            val primaryButtons = Regex("""\bButton\s*\(""").findAll(file.readText()).count()
            assertTrue("Expected at most 1 primary Button in $fileName, found $primaryButtons", primaryButtons <= 1)
        }
    }
}
