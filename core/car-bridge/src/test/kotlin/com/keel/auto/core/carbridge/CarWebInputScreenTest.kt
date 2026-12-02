package com.keel.auto.core.carbridge

import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract tests for [CarWebInputScreen], [CarBrowserInputRequest], and car-bridge
 * accessibility-missing feedback contracts.
 *
 * @invariant INV-CB-01 :core:car-bridge stays decoupled from :feature:browser and :core:input.
 */
class CarWebInputScreenTest {
    @Test
    fun carBrowserInputRequestDefaultsAndControllerCallbacksAreConsistent() {
        val request = CarBrowserInputRequest(requestId = 10L, initialText = "query", hint = "Search")
        assertEquals(10L, request.requestId)
        assertEquals("query", request.initialText)
        assertEquals("Search", request.hint)
        assertFalse(request.isPassword)
        assertTrue(request.submitOnDone)

        val state = CarBrowserState(activeInputRequest = request)
        assertEquals(request, state.activeInputRequest)

        val controller = RecordingInputBrowserController(state)
        controller.submitInputText("updated", submit = false)
        assertEquals(listOf("updated" to false), controller.submittedTexts)
        assertNull(controller.state.value.activeInputRequest)

        controller.setRequest(request)
        controller.dismissInputRequest()
        assertEquals(1, controller.dismissCount)
        assertNull(controller.state.value.activeInputRequest)
    }

    @Test
    fun carWebInputScreenUsesSearchTemplateWithKeyboardShownAndStringResourcesExist() {
        assertTrue(R.string.car_browser_input_hint != 0)
        assertTrue(R.string.car_browser_input_hint_password != 0)
        assertTrue(R.string.car_browser_input_submit_title != 0)
        assertTrue(R.string.car_browser_input_apply_title != 0)
        assertTrue(R.string.car_browser_input_clear_title != 0)
        assertTrue(R.string.car_accessibility_required != 0)

        val screenFile =
            listOf(
                File("src/main/kotlin/com/keel/auto/core/carbridge/CarWebInputScreen.kt"),
                File("core/car-bridge/src/main/kotlin/com/keel/auto/core/carbridge/CarWebInputScreen.kt")
            ).firstOrNull { it.isFile }
        assertNotNull(screenFile)
        val source = screenFile!!.readText()
        assertTrue(source.contains("SearchTemplate"))
        assertTrue(source.contains("setShowKeyboardByDefault(true)"))
        assertTrue(source.contains("setInitialSearchText"))
        assertTrue(source.contains("submitInputText"))
        assertTrue(source.contains("dismissInputRequest"))
    }

    @Test
    fun carBridgeDependenciesAcceptOptionalAccessibilityStateFlow() {
        val base = NoOpCarBridgeDependencies.create()
        assertNull(base.accessibilityEnabled)

        val a11yFlow = MutableStateFlow(false)
        val withA11y = base.copy(accessibilityEnabled = a11yFlow.asStateFlow())
        assertEquals(false, withA11y.accessibilityEnabled?.value)
        a11yFlow.value = true
        assertEquals(true, withA11y.accessibilityEnabled?.value)
    }

    @Test
    fun carWebInputScreenGuardsDoublePopAndMirrorScreenIgnoresObscuredVisibleArea() {
        val inputSource = resolveCarBridgeSource("CarWebInputScreen.kt").readText()
        val submitBlock = inputSource.substringAfter("private fun submitAndPop(")
        assertTrue(
            "submitAndPop must guard screenManager.pop() with screenManager.top === this to avoid double-pop",
            submitBlock.contains("screenManager.top === this")
        )

        val mirrorSource = resolveCarBridgeSource("MirrorNavigationScreen.kt").readText()
        val visibleAreaBlock =
            mirrorSource
                .substringAfter("override fun onVisibleAreaChanged(")
                .substringBefore("override fun onStableAreaChanged(")
        assertTrue(
            "onVisibleAreaChanged must ignore area shrink callbacks while MirrorNavigationScreen is obscured",
            visibleAreaBlock.contains("isTopScreenForSurface()")
        )
        assertTrue(mirrorSource.contains("override fun onStop("))

        val preconditionSource = resolveCarBridgeSource("PreconditionScreen.kt").readText()
        val selectModeBlock =
            preconditionSource
                .substringAfter("private fun selectHubMode(")
                .substringBefore("private fun buildResumeAction(")
        assertTrue(
            "PreconditionScreen must push MirrorNavigationScreen when root and mode is already active",
            selectModeBlock.contains("MirrorNavigationScreen(carContext, dependencies)")
        )

        val searchSource = resolveCarBridgeSource("CarBrowserSearchScreen.kt").readText()
        assertTrue(
            "CarBrowserSearchScreen must return directly to MirrorNavigationScreen when launched from Sites menu",
            searchSource.contains("screenManager.top !is MirrorNavigationScreen")
        )
    }

    private fun resolveCarBridgeSource(fileName: String): File {
        val relative = "com/keel/auto/core/carbridge/$fileName"
        val resolved =
            listOf(
                File("src/main/kotlin/$relative"),
                File("core/car-bridge/src/main/kotlin/$relative")
            ).firstOrNull { it.isFile }
        return checkNotNull(resolved) { "Expected :core:car-bridge source file $fileName" }
    }

    private class RecordingInputBrowserController(initialState: CarBrowserState) : CarBrowserController {
        private val mutableState = MutableStateFlow(initialState)
        override val state: StateFlow<CarBrowserState> = mutableState.asStateFlow()

        val submittedTexts = mutableListOf<Pair<String, Boolean>>()
        var dismissCount: Int = 0

        fun setRequest(request: CarBrowserInputRequest?) {
            mutableState.value = mutableState.value.copy(activeInputRequest = request)
        }

        override fun goBack() = Unit
        override fun reload() = Unit
        override fun loadUrlOrSearch(queryOrUrl: String): Boolean = true
        override fun selectBookmark(bookmarkId: String): Boolean = true

        override fun submitInputText(text: String, submit: Boolean) {
            submittedTexts.add(text to submit)
            mutableState.value = mutableState.value.copy(activeInputRequest = null)
        }

        override fun dismissInputRequest() {
            dismissCount += 1
            mutableState.value = mutableState.value.copy(activeInputRequest = null)
        }
    }
}
