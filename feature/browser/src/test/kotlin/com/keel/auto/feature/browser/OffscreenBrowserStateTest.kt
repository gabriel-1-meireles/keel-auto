package com.keel.auto.feature.browser

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Contract and state tests for [BrowserUiState], [BrowserBookmarksStore], [CarWebPresentation],
 * and `:feature:browser` manifest/VirtualDisplay isolation invariants.
 *
 * Note: Calling [android.os.Looper.getMainLooper] in [OffscreenBrowserController] requires Robolectric /
 * Android runtime; these tests verify `BrowserUiState`, `BrowserBookmarksStore` pure-JVM fallback/filtering,
 * hardened `WebView` and `MotionEvent` contracts, manifest permissions, and `VirtualDisplay` flags.
 *
 * @invariant INV-BRW-02 OffscreenBrowserController creates a private VirtualDisplay with
 *     mediaProjection = null and VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY | VIRTUAL_DISPLAY_FLAG_PRESENTATION
 *     bound to MirrorInputSurfaceSink.
 * @invariant INV-BRW-03 CarWebPresentation disables file/content access (allowFileAccess = false,
 *     allowContentAccess = false, setSupportMultipleWindows(false)) and dispatches MotionEvent.obtain
 *     taps/swipes directly onto rootView.dispatchTouchEvent(...).
 */
class OffscreenBrowserStateTest {
    @Test
    fun browserUiStateDefaultsProvideSafeHomeUrlAndSanitizedBookmarks() {
        val state = BrowserUiState()
        assertEquals(BrowserUiState.DEFAULT_HOME_URL, state.currentUrl)
        assertEquals("", state.pageTitle)
        assertFalse(state.isLoading)
        assertFalse(state.canGoBack)
        assertNull(state.errorMessage)
        assertFalse(state.isDesktopMode)
        assertTrue(state.isAdBlockEnabled)
        assertEquals(BrowserSearchEngine.GOOGLE, state.searchEngine)
        assertTrue(state.history.isEmpty())
        assertEquals(4, state.bookmarks.size)

        for (bookmark in state.bookmarks) {
            assertTrue(bookmark.id.isNotBlank())
            assertTrue(bookmark.title.isNotBlank())
            assertEquals(bookmark.url, BrowserUrlValidator.sanitizeUrl(bookmark.url))
        }

        val loadingState = state.copy(isLoading = true, canGoBack = true, errorMessage = "Offline")
        assertTrue(loadingState.isLoading)
        assertTrue(loadingState.canGoBack)
        assertEquals("Offline", loadingState.errorMessage)
    }

    @Test
    fun bookmarksStoreFallsBackToDefaultsAndFiltersUnsafeUrlsOnJvm() {
        val store = BrowserBookmarksStore(createPureJvmContext())
        assertEquals(BrowserUiState.DEFAULT_BOOKMARKS, store.getBookmarks())

        val saved =
            store.saveBookmarks(
                listOf(
                    BrowserBookmark("  docs ", " Docs ", "example.org/docs"),
                    BrowserBookmark("xss", "Bad", "javascript:alert(1)"),
                    BrowserBookmark("file", "Local", "file:///etc/passwd"),
                    BrowserBookmark("  ", "BlankId", "https://example.com")
                )
            )
        assertEquals(
            listOf(BrowserBookmark("docs", "Docs", "https://example.org/docs")),
            saved
        )

        val unchanged = store.addBookmark("bad", "Bad", "data:text/html,<script>")
        assertEquals(BrowserUiState.DEFAULT_BOOKMARKS, unchanged)
    }

    @Test
    fun carWebPresentationHardenedWebViewAndDirectTouchContractsHold() {
        val source =
            resolveBrowserFile("src/main/kotlin/com/keel/auto/feature/browser/CarWebPresentation.kt").readText()

        assertTrue(source.contains("allowFileAccess = false"))
        assertTrue(source.contains("allowContentAccess = false"))
        assertTrue(source.contains("setSupportMultipleWindows(false)"))
        assertTrue(source.contains("javaScriptCanOpenWindowsAutomatically = false"))
        assertTrue(source.contains("WebSettings.MIXED_CONTENT_NEVER_ALLOW"))
        assertTrue(source.contains("useWideViewPort = true"))
        assertTrue(source.contains("loadWithOverviewMode = true"))
        assertTrue(source.contains("userAgentString"))
        assertTrue(source.contains("DESKTOP_USER_AGENT"))
        assertTrue(source.contains("fun setDesktopMode("))
        assertTrue(source.contains("fun toggleDesktopMode("))
        assertTrue(source.contains("fun setAdBlockEnabled("))
        assertTrue(source.contains("fun toggleAdBlock("))
        assertTrue(source.contains("shouldInterceptRequest("))
        assertTrue(source.contains("BrowserAdBlocker.shouldBlockHost"))
        assertTrue(source.contains("EMPTY_BYTES"))
        assertTrue(source.contains("WebResourceResponse("))
        assertTrue(source.contains("BrowserUrlValidator.sanitizeUrl"))
        assertTrue(source.contains("MotionEvent.obtain"))
        assertTrue(source.contains("target.dispatchTouchEvent(event)"))
        assertTrue(source.contains("onPermissionRequest"))
        assertTrue(source.contains("PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID"))
        assertTrue(source.contains("BrowserProtectedMediaPolicy.shouldGrantProtectedMedia"))
        assertTrue(source.contains("cleanupWebView()"))
    }

    @Test
    fun protectedMediaPolicyGrantsOnlyHttpsProtectedMediaRequests() {
        val drmId = BrowserProtectedMediaPolicy.RESOURCE_PROTECTED_MEDIA_ID
        assertTrue(BrowserProtectedMediaPolicy.shouldGrantProtectedMedia("https://app.plex.tv", arrayOf(drmId)))
        assertTrue(BrowserProtectedMediaPolicy.shouldGrantProtectedMedia("https://open.spotify.com/", arrayOf(drmId)))

        assertFalse(BrowserProtectedMediaPolicy.shouldGrantProtectedMedia("http://example.com", arrayOf(drmId)))
        assertFalse(BrowserProtectedMediaPolicy.shouldGrantProtectedMedia("file:///android_asset", arrayOf(drmId)))
        assertFalse(BrowserProtectedMediaPolicy.shouldGrantProtectedMedia(null, arrayOf(drmId)))
        assertFalse(BrowserProtectedMediaPolicy.shouldGrantProtectedMedia("https://example.com", emptyArray()))
        assertFalse(BrowserProtectedMediaPolicy.shouldGrantProtectedMedia("https://example.com", null))
        assertFalse(
            BrowserProtectedMediaPolicy.shouldGrantProtectedMedia(
                "https://example.com",
                arrayOf(drmId, "android.webkit.resource.VIDEO_CAPTURE")
            )
        )
    }

    @Test
    fun computeTargetViewportHandlesUltrawideNativeEvenAlignmentScalingAndSafeBounds() {
        // Non-positive dimensions fall back to 1280x720 with safe DPI fallback
        assertEquals(BrowserViewport(1280, 720, 160), OffscreenBrowserController.computeTargetViewport(0, 720))
        assertEquals(BrowserViewport(1280, 720, 160), OffscreenBrowserController.computeTargetViewport(1280, 0))
        assertEquals(BrowserViewport(1280, 720, 160), OffscreenBrowserController.computeTargetViewport(-100, 600))
        assertEquals(BrowserViewport(1280, 720, 240), OffscreenBrowserController.computeTargetViewport(800, -1, 240))
        assertEquals(BrowserViewport(1280, 720, 160), OffscreenBrowserController.computeTargetViewport(0, 0, -10))

        // BMW G20 ultrawide preserves native 1816x696 even-aligned 1:1
        assertEquals(
            BrowserViewport(1816, 696, 160),
            OffscreenBrowserController.computeTargetViewport(1816, 696)
        )

        // Odd ultrawide dimensions align down to even
        assertEquals(
            BrowserViewport(1814, 694, 160),
            OffscreenBrowserController.computeTargetViewport(1815, 695)
        )

        // Oversized 3840x1440 (8:3) scales aspect-preservingly within 1920x1080 -> 1920x720
        val scaled = OffscreenBrowserController.computeTargetViewport(3840, 1440, 240)
        assertEquals(BrowserViewport(1920, 720, 240), scaled)
        assertEquals(8 * scaled.height, 3 * scaled.width)

        // Tiny 320x180 clamps cleanly to minimum safe viewport bounds (640x360)
        assertEquals(
            BrowserViewport(640, 360, 160),
            OffscreenBrowserController.computeTargetViewport(320, 180)
        )

        // Opt-in Eco Mode caps large viewports to 1280x720 (even-aligned, aspect-preserving)
        val ecoUltrawide = OffscreenBrowserController.computeTargetViewport(1816, 696, ecoMode = true)
        assertEquals(BrowserViewport(1280, 490, 160), ecoUltrawide)
        assertEquals(
            BrowserViewport(1280, 720, 160),
            OffscreenBrowserController.computeTargetViewport(1920, 1080, ecoMode = true)
        )
        assertEquals(
            BrowserViewport(800, 480, 160),
            OffscreenBrowserController.computeTargetViewport(800, 480, ecoMode = true)
        )
    }

    @Test
    fun browserManifestDeclaresInternetOnlyWithoutQueryAllPackages() {
        val manifestFile = resolveBrowserFile("src/main/AndroidManifest.xml")
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val document = factory.newDocumentBuilder().parse(manifestFile)

        val permissions =
            elementsNamed(document.documentElement, "uses-permission")
                .mapNotNull { androidAttr(it, "name") }

        assertTrue(permissions.contains("android.permission.INTERNET"))
        assertFalse(permissions.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertFalse(permissions.contains("android.permission.SYSTEM_ALERT_WINDOW"))
        assertFalse(permissions.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"))
    }

    @Test
    fun virtualDisplayFlagContractsEnforceOwnContentOnlyAndPresentationWithoutMediaProjection() {
        val expectedFlags =
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION

        assertTrue((expectedFlags and DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY) != 0)
        assertTrue((expectedFlags and DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION) != 0)
        assertEquals(1280, OffscreenBrowserController.DEFAULT_WIDTH)
        assertEquals(720, OffscreenBrowserController.DEFAULT_HEIGHT)

        val controllerFile =
            resolveBrowserFile("src/main/kotlin/com/keel/auto/feature/browser/OffscreenBrowserController.kt")
        val controllerSource = controllerFile.readText()
        val importLines = controllerFile.readLines().filter { it.trim().startsWith("import ") }
        assertTrue(controllerSource.contains("DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY"))
        assertTrue(controllerSource.contains("DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION"))
        assertTrue(controllerSource.contains("manager.createVirtualDisplay("))
        assertTrue(controllerSource.contains("fun resizeViewport("))
        assertTrue(controllerSource.contains("updateSourceSize(width, height)"))
        assertTrue(controllerSource.contains(".resize(width, height, densityDpi)"))
        assertTrue(controllerSource.contains("BrowserUrlValidator.sanitizeUrl"))
        assertTrue(importLines.none { it.contains("MediaProjection") })
    }

    @Test
    fun presentationResizesWindowAndLayoutWhenVirtualDisplayViewportChanges() {
        val presentationSource =
            resolveBrowserFile("src/main/kotlin/com/keel/auto/feature/browser/CarWebPresentation.kt").readText()
        assertTrue(presentationSource.contains("fun onViewportResized("))
        assertTrue(presentationSource.contains("window?.setLayout("))
        assertTrue(presentationSource.contains("override fun onDisplayChanged()"))
        val resizeLayoutBlock =
            presentationSource
                .substringAfter("private fun applyWindowViewportSize(")
                .substringBefore("/** Marks the WebView pool")
        assertTrue(resizeLayoutBlock.contains("if (!isShowing) return"))
        assertTrue(resizeLayoutBlock.contains("FrameLayout.LayoutParams(width, height)"))
        assertFalse(resizeLayoutBlock.contains("ViewGroup.LayoutParams(width, height)"))

        val controllerSource =
            resolveBrowserFile("src/main/kotlin/com/keel/auto/feature/browser/OffscreenBrowserController.kt").readText()
        val resizeBlock =
            controllerSource
                .substringAfter("fun resizeViewport(")
                .substringBefore("fun detachFromSink(")
        assertTrue(resizeBlock.contains("onViewportResized(width, height)"))
    }

    @Test
    fun modeSwitchPreservesVirtualDisplayAndRebindsPooledWebViewDisplayContext() {
        val controllerSource =
            resolveBrowserFile("src/main/kotlin/com/keel/auto/feature/browser/OffscreenBrowserController.kt").readText()
        val attachBlock =
            controllerSource
                .substringAfter("fun attachToSink(")
                .substringBefore("fun loadUrl(")
        val detachBlock =
            controllerSource
                .substringAfter("fun detachFromSink(")
                .substringBefore("fun release(")

        val hasRebind =
            attachBlock.contains("rebindExistingVirtualDisplay(") ||
                controllerSource.contains(".setSurface(inputSurface)")
        assertTrue(
            "attachToSink should reuse an existing VirtualDisplay via setSurface(inputSurface) on mode return",
            hasRebind
        )
        assertTrue(
            "detachFromSink(destroyWebViews = false) should suspend VirtualDisplay with setSurface(null)",
            detachBlock.contains(".setSurface(null)")
        )
        assertTrue(
            "detachFromSink(destroyWebViews = false) should pause presentation without tearing down VirtualDisplay",
            detachBlock.contains("pauseForBackground(")
        )

        val presentationSource =
            resolveBrowserFile("src/main/kotlin/com/keel/auto/feature/browser/CarWebPresentation.kt").readText()
        assertTrue(
            "CarWebPresentation should wrap WebView context in MutableContextWrapper so DisplayContext stays current",
            presentationSource.contains("MutableContextWrapper(context)")
        )
        assertTrue(
            "attachOrCreateTabWebView should update MutableContextWrapper.baseContext when reusing a pooled WebView",
            presentationSource.contains("as? MutableContextWrapper)?.baseContext = context")
        )
        assertTrue(
            "CarWebPresentation should expose pauseForBackground for non-destructive mode switches",
            presentationSource.contains("fun pauseForBackground(")
        )
        assertTrue(
            "CarWebPresentation should expose resumeOnSurfaceReattached to resync viewport and force redraw",
            presentationSource.contains("fun resumeOnSurfaceReattached(")
        )
    }

    private fun createPureJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? = null

        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = null
    }

    private fun resolveBrowserFile(relativeFromModule: String): File {
        val resolved =
            listOf(
                File(relativeFromModule),
                File("feature/browser/$relativeFromModule")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected file at $relativeFromModule or feature/browser/$relativeFromModule" }
    }

    private fun elementsNamed(root: Element, tagName: String): List<Element> {
        val nodes = root.getElementsByTagName(tagName)
        return (0 until nodes.length).mapNotNull { index -> nodes.item(index) as? Element }
    }

    private fun androidAttr(element: Element, localName: String): String? = element
        .getAttributeNS("http://schemas.android.com/apk/res/android", localName)
        .takeIf { it.isNotEmpty() }
        ?: element.getAttribute("android:$localName").takeIf { it.isNotEmpty() }
}
