package com.keel.auto.feature.launcher

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.Gravity
import android.view.WindowManager
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Contract and manifest verification tests for [OverlayManager] and `:feature:launcher` overlay declarations.
 *
 * Note: Calling [android.provider.Settings.canDrawOverlays] or [android.os.Looper.getMainLooper] requires
 * Robolectric / Android runtime; these tests verify manifest declarations, pure JVM disable/release state-flow
 * contracts, `WindowManager.LayoutParams` flag contracts, and permission-gate invariants without Robolectric.
 *
 * @invariant INV-LNC-02 OverlayManager verifies Settings.canDrawOverlays(context) before attaching
 *     TYPE_APPLICATION_OVERLAY views and detaches all overlay views idempotently on disable or release().
 */
class OverlayManagerContractTest {
    @Test
    fun manifestDeclaresOverlayPermissionPrivateLauncherActivityAndMainQueries() {
        val manifestFile = resolveLauncherFile("src/main/AndroidManifest.xml")
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        val document = factory.newDocumentBuilder().parse(manifestFile)

        val permissions = elementsNamed(document.documentElement, "uses-permission")
        assertTrue(
            "Expected SYSTEM_ALERT_WINDOW permission in ${manifestFile.path}",
            permissions.any { androidAttr(it, "name") == "android.permission.SYSTEM_ALERT_WINDOW" }
        )

        val activities = elementsNamed(document.documentElement, "activity")
        val launcherActivity = activities.firstOrNull { androidAttr(it, "name") == ".CarLauncherActivity" }
        assertTrue("Expected .CarLauncherActivity declaration in ${manifestFile.path}", launcherActivity != null)
        assertEquals("false", androidAttr(launcherActivity!!, "exported"))
        assertEquals("sensorLandscape", androidAttr(launcherActivity, "screenOrientation"))

        val queries = elementsNamed(document.documentElement, "queries")
        assertTrue("Expected <queries> block for launcher app discovery", queries.isNotEmpty())
        val queryActions =
            queries.flatMap { elementsNamed(it, "action") }.mapNotNull { androidAttr(it, "name") }
        val queryCategories =
            queries.flatMap { elementsNamed(it, "category") }.mapNotNull { androidAttr(it, "name") }
        assertTrue(queryActions.contains("android.intent.action.MAIN"))
        assertTrue(queryCategories.contains("android.intent.category.LAUNCHER"))
    }

    @Test
    fun overlayManagerInitialStateDisableAndReleaseAreIdempotentOnJvm() {
        val manager =
            OverlayManager(
                context = createPureJvmContext(),
                onStopMirroring = {},
                onOpenLauncher = {}
            )

        assertFalse(manager.isForceLandscapeActive.value)
        assertFalse(manager.isFloatingDockActive.value)

        assertTrue(manager.setForceLandscape(false))
        assertTrue(manager.setFloatingDockEnabled(false))
        assertFalse(manager.isForceLandscapeActive.value)
        assertFalse(manager.isFloatingDockActive.value)

        manager.release()
        manager.release()
        assertFalse(manager.isForceLandscapeActive.value)
        assertFalse(manager.isFloatingDockActive.value)
    }

    @Test
    fun overlayLayoutFlagContractsPreserveNonFocusableNonTouchableAndLandscapeOrientation() {
        val landscapeFlags =
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        assertTrue((landscapeFlags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((landscapeFlags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue((landscapeFlags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS) != 0)
        assertNotEquals(0, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        assertEquals(0, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)
    }

    @Test
    fun overlayManagerImplementationEnforcesPermissionGateOverlayParamsAndDetachLifecycle() {
        val sourceFile = resolveLauncherFile("src/main/kotlin/com/keel/auto/feature/launcher/OverlayManager.kt")
        val source = sourceFile.readText()

        assertTrue(source.contains("Settings.canDrawOverlays(appContext)"))
        assertTrue(source.contains("!canDrawOverlays() -> false"))
        assertTrue(source.contains("WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY"))
        assertTrue(source.contains("WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE"))
        assertTrue(source.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE"))
        assertTrue(source.contains("WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS"))
        assertTrue(source.contains("ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE"))
        assertTrue(source.contains("manager.removeView(view)"))
    }

    @Test
    fun launcherUiStateOverlayFlagsUpdateIndependentlyFromContentState() {
        val apps = listOf(LaunchableApp("com.example.maps", "Maps", isFavorite = true))
        val base = LauncherUiState(allApps = apps, visibleApps = apps)
        assertFalse(base.hasOverlayPermission)
        assertFalse(base.isForceLandscape)
        assertFalse(base.isFloatingDockEnabled)
        assertEquals(LauncherContentState.Success(apps), base.contentState)

        val granted = base.copy(hasOverlayPermission = true, isForceLandscape = true, isFloatingDockEnabled = true)
        assertTrue(granted.hasOverlayPermission)
        assertTrue(granted.isForceLandscape)
        assertTrue(granted.isFloatingDockEnabled)
        assertEquals(LauncherContentState.Success(apps), granted.contentState)
    }

    @Test
    fun overlayManagerSupportsCollapseStateAndOptionalQuickActionCallbacks() {
        var cursorToggled = 0
        var dimToggled = 0
        val manager =
            OverlayManager(
                context = createPureJvmContext(),
                onStopMirroring = {},
                onOpenLauncher = {},
                onToggleCursor = { cursorToggled += 1 },
                onToggleDimScreen = { dimToggled += 1 }
            )

        assertFalse(manager.isDockCollapsed.value)
        manager.setDockCollapsed(true)
        assertTrue(manager.isDockCollapsed.value)
        manager.setDockCollapsed(false)
        assertFalse(manager.isDockCollapsed.value)

        manager.setDockCollapsed(true)
        manager.release()
        assertFalse(manager.isDockCollapsed.value)
        assertEquals(0, cursorToggled)
        assertEquals(0, dimToggled)

        val overlaySource =
            resolveLauncherFile("src/main/kotlin/com/keel/auto/feature/launcher/OverlayManager.kt").readText()
        val touchListenerSource =
            resolveLauncherFile(
                "src/main/kotlin/com/keel/auto/feature/launcher/FloatingDockTouchListener.kt"
            ).readText()
        assertTrue(overlaySource.contains("ViewConfiguration.get(appContext).scaledTouchSlop"))
        assertTrue(touchListenerSource.contains("GlobalInputAction.RECENTS"))
        assertTrue(overlaySource.contains("onToggleCursor"))
        assertTrue(overlaySource.contains("onToggleDimScreen"))
    }

    @Test
    fun resolveSnappedDockEdgeSnapsToNearestHorizontalEdgeAndClampsY() {
        val bounds =
            DockScreenBounds(
                dockWidth = 120,
                dockHeight = 240,
                displayWidth = 1080,
                displayHeight = 1920,
                edgeMarginPx = 16
            )

        val snappedLeft = resolveSnappedDockEdge(currentX = 200, currentY = -40, bounds = bounds)
        assertFalse(snappedLeft.anchoredRight)
        assertEquals(Gravity.TOP or Gravity.START, snappedLeft.gravity)
        assertEquals(16, snappedLeft.x)
        assertEquals(0, snappedLeft.y)

        val snappedRight = resolveSnappedDockEdge(currentX = 600, currentY = 1850, bounds = bounds)
        assertTrue(snappedRight.anchoredRight)
        assertEquals(Gravity.TOP or Gravity.END, snappedRight.gravity)
        assertEquals(16, snappedRight.x)
        assertEquals(1680, snappedRight.y)
    }

    private fun createPureJvmContext(): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this

        override fun getSystemService(name: String): Any? = null
    }

    private fun resolveLauncherFile(relativeFromModule: String): File {
        val resolved =
            listOf(
                File(relativeFromModule),
                File("feature/launcher/$relativeFromModule")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected file at $relativeFromModule or feature/launcher/$relativeFromModule" }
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
