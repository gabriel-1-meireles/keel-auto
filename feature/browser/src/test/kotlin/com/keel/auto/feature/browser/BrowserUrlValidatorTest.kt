package com.keel.auto.feature.browser

import java.io.File
import java.net.URLDecoder
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [BrowserUrlValidator] URL sanitization and `:feature:browser` module boundaries.
 *
 * @invariant INV-BRW-01 BrowserUrlValidator permits only http:// and https:// URLs (auto-prefixing
 *     https:// for bare hostnames) and rejects javascript:, file://, content://, and data: schemes.
 * @invariant INV-BRW-04 :feature:browser never imports :core:car-bridge, MediaProjection,
 *     or AccessibilityService.
 */
class BrowserUrlValidatorTest {
    @Test
    fun sanitizeUrlAllowsHttpAndHttpsAndNormalizesSchemeCasing() {
        assertEquals("https://www.google.com", BrowserUrlValidator.sanitizeUrl("https://www.google.com"))
        assertEquals(
            "http://example.org:8080/watch?v=1#top",
            BrowserUrlValidator.sanitizeUrl("  HTTP://example.org:8080/watch?v=1#top  ")
        )
        assertEquals(
            "https://sub.domain.co.uk/path",
            BrowserUrlValidator.sanitizeUrl("HTTPS://sub.domain.co.uk/path")
        )
        assertEquals("http://localhost:3000/status", BrowserUrlValidator.sanitizeUrl("http://localhost:3000/status"))
        assertEquals("http://192.168.0.10/admin", BrowserUrlValidator.sanitizeUrl("http://192.168.0.10/admin"))
    }

    @Test
    fun sanitizeUrlAutoPrefixesHttpsForValidBareHostsAndPorts() {
        assertEquals("https://example.com", BrowserUrlValidator.sanitizeUrl("example.com"))
        assertEquals("https://m.youtube.com/feed", BrowserUrlValidator.sanitizeUrl("m.youtube.com/feed"))
        assertEquals("https://localhost:8443/app", BrowserUrlValidator.sanitizeUrl("localhost:8443/app"))
        assertEquals("https://10.0.2.2:8000", BrowserUrlValidator.sanitizeUrl("10.0.2.2:8000"))
    }

    @Test
    fun sanitizeUrlRejectsDangerousSchemesMalformedUrlsAndControlCharacters() {
        val rejected =
            listOf(
                "",
                "   ",
                "javascript:alert(1)",
                "JAVASCRIPT:document.cookie",
                "javascript://comment%0aalert(1)",
                "file:///etc/passwd",
                "FILE://localhost/sdcard/index.html",
                "content://com.android.contacts/data/1",
                "data:text/html,<script>alert(1)</script>",
                "DATA:text/plain;base64,SGVsbG8=",
                "about:blank",
                "ABOUT:config",
                "vbscript:msgbox(1)",
                "blob:https://example.com/uuid",
                "mailto:user@example.com",
                "tel:+15551234567",
                "ftp://files.example.com/archive.zip",
                "ws://socket.example.com",
                "wss://socket.example.com",
                "https://",
                "http:///path",
                "https://example.com/with space",
                "https://example.com/\nheader",
                "https://example.com:0",
                "https://example.com:70000",
                "intranet",
                "example.123"
            )

        for (candidate in rejected) {
            assertNull(
                "Expected null for unsafe/malformed URL '$candidate'",
                BrowserUrlValidator.sanitizeUrl(candidate)
            )
        }
    }

    @Test
    fun resolveUrlOrSearchResolvesValidUrlsAndDomainsViaSanitizeUrl() {
        val inputs =
            listOf(
                "youtube.com",
                "https://example.org/a",
                "  HTTP://example.org:8080/watch?v=1  ",
                "m.youtube.com/feed",
                "localhost:8443/app",
                "192.168.0.10/admin"
            )
        for (input in inputs) {
            assertEquals(
                "Expected resolveUrlOrSearch('$input') to match sanitizeUrl",
                BrowserUrlValidator.sanitizeUrl(input),
                BrowserUrlValidator.resolveUrlOrSearch(input)
            )
        }
    }

    @Test
    fun resolveUrlOrSearchEncodesPlainSearchPhrasesToGoogleSearch() {
        val phrases =
            listOf(
                "tempo em lisboa",
                "fermata android auto",
                "  kotlin & android auto 100%  "
            )
        val searchPrefix = "https://www.google.com/search?q="

        for (rawPhrase in phrases) {
            val resolved = BrowserUrlValidator.resolveUrlOrSearch(rawPhrase)
            assertNotNull("Expected Google search URL for '$rawPhrase'", resolved)
            val url = resolved!!
            assertTrue("Expected search prefix for '$url'", url.startsWith(searchPrefix))
            assertEquals(
                "Resolved search URL must itself pass sanitizeUrl",
                url,
                BrowserUrlValidator.sanitizeUrl(url)
            )
            val encodedQuery = url.removePrefix(searchPrefix)
            assertFalse(
                "Query must not contain raw whitespace: '$encodedQuery'",
                encodedQuery.any { it.isWhitespace() }
            )
            assertEquals(rawPhrase.trim(), URLDecoder.decode(encodedQuery, "UTF-8"))
        }

        val rng = Random(20261116)
        val words = listOf("tempo", "lisboa", "fermata", "auto", "mapa", "musica", "video", "radio", "news")
        repeat(100) { step ->
            val phrase = "${words[rng.nextInt(words.size)]} ${words[rng.nextInt(words.size)]} $step"
            val resolved = BrowserUrlValidator.resolveUrlOrSearch(phrase)
            assertNotNull("step=$step", resolved)
            val url = resolved!!
            assertTrue("step=$step url=$url", url.startsWith(searchPrefix))
            assertEquals("step=$step", phrase, URLDecoder.decode(url.removePrefix(searchPrefix), "UTF-8"))
        }
    }

    @Test
    fun resolveUrlOrSearchRejectsDangerousSchemesAndBlankInputs() {
        val rejected =
            listOf(
                "",
                "   ",
                "\t\n",
                "javascript:alert(1)",
                "JAVASCRIPT:document.cookie",
                "file:///etc/passwd",
                "FILE://localhost/sdcard/index.html",
                "data:text/html,<script>alert(1)</script>",
                "content://com.android.contacts/data/1",
                "about:blank",
                "vbscript:msgbox(1)",
                "ftp://files.example.com/archive.zip"
            )
        for (candidate in rejected) {
            assertNull(
                "Expected null for blocked/blank input '$candidate'",
                BrowserUrlValidator.resolveUrlOrSearch(candidate)
            )
        }
    }

    @Test
    fun resolveUrlOrSearchSupportsConfigurableSearchEnginesWhilePreservingUrlValidation() {
        val query = "keel android auto"
        assertEquals(
            "https://www.google.com/search?q=keel+android+auto",
            BrowserUrlValidator.resolveUrlOrSearch(query, BrowserSearchEngine.GOOGLE)
        )
        assertEquals(
            "https://duckduckgo.com/?q=keel+android+auto",
            BrowserUrlValidator.resolveUrlOrSearch(query, BrowserSearchEngine.DUCKDUCKGO)
        )
        assertEquals(
            "https://www.bing.com/search?q=keel+android+auto",
            BrowserUrlValidator.resolveUrlOrSearch(query, BrowserSearchEngine.BING)
        )

        for (engine in BrowserSearchEngine.entries) {
            assertEquals("https://example.org", BrowserUrlValidator.resolveUrlOrSearch("example.org", engine))
            assertNull(BrowserUrlValidator.resolveUrlOrSearch("javascript:alert(1)", engine))
        }
    }

    @Test
    fun browserMainSourcesNeverImportCarBridgeMediaProjectionOrAccessibilityService() {
        val mainDir =
            listOf(
                File("src/main/kotlin"),
                File("feature/browser/src/main/kotlin")
            ).firstOrNull { it.isDirectory }
        checkNotNull(mainDir) { "Expected :feature:browser main source directory to exist" }

        val ktFiles = mainDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("Expected Kotlin source files in $mainDir", ktFiles.isNotEmpty())

        val forbiddenTokens =
            listOf(
                "com.keel.auto.core.carbridge",
                "android.media.projection",
                "MediaProjection",
                "AccessibilityService"
            )
        for (file in ktFiles) {
            val importLines = file.readLines().filter { it.trim().startsWith("import ") }
            for (line in importLines) {
                for (token in forbiddenTokens) {
                    assertFalse("Forbidden import in ${file.name}: $line", line.contains(token))
                }
            }
        }

        val gradleFile =
            listOf(
                File("build.gradle.kts"),
                File("feature/browser/build.gradle.kts")
            ).firstOrNull { it.isFile }
        checkNotNull(gradleFile) { "Expected :feature:browser build.gradle.kts to exist" }
        assertFalse(gradleFile.readText().contains(":core:car-bridge"))
    }
}
