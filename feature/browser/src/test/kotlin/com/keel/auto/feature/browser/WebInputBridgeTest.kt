package com.keel.auto.feature.browser

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [WebInputBridge] JS script generation, JSON parsing, and
 * [OffscreenBrowserController] input request lifecycle (`submitInputText`, `dismissInputRequest`).
 *
 * @invariant INV-BRW-03 CarWebPresentation dispatches touch/input safely inside offscreen WebView.
 */
class WebInputBridgeTest {
    @Test
    fun parseInputRequestResultHandlesDirectStringWrappedNullAndMalformedPayloads() {
        assertNull(WebInputBridge.parseInputRequestResult(null, 1L))
        assertNull(WebInputBridge.parseInputRequestResult("", 1L))
        assertNull(WebInputBridge.parseInputRequestResult("null", 1L))
        assertNull(WebInputBridge.parseInputRequestResult("{not-json", 1L))

        val directJson = """{"text":"hello","hint":" Search here ","isPassword":false,"submitOnDone":true}"""
        val direct = WebInputBridge.parseInputRequestResult(directJson, 42L)
        assertNotNull(direct)
        assertEquals(42L, direct!!.requestId)
        assertEquals("hello", direct.initialText)
        assertEquals("Search here", direct.hint)
        assertFalse(direct.isPassword)
        assertTrue(direct.submitOnDone)

        val wrappedJson =
            """"{\"text\":\"secret\",\"hint\":\"Password\",\"isPassword\":true,\"submitOnDone\":false}""""
        val wrapped = WebInputBridge.parseInputRequestResult(wrappedJson, 7L)
        assertNotNull(wrapped)
        assertEquals(7L, wrapped!!.requestId)
        assertEquals("", wrapped.initialText)
        assertEquals("Password", wrapped.hint)
        assertTrue(wrapped.isPassword)
        assertFalse(wrapped.submitOnDone)

        val wrappedPlainJson =
            """"{\"text\":\"draft\",\"hint\":\"Email\",\"isPassword\":false,\"submitOnDone\":false}""""
        val wrappedPlain = WebInputBridge.parseInputRequestResult(wrappedPlainJson, 8L)
        assertNotNull(wrappedPlain)
        assertEquals(8L, wrappedPlain!!.requestId)
        assertEquals("draft", wrappedPlain.initialText)
        assertEquals("Email", wrappedPlain.hint)
        assertFalse(wrappedPlain.isPassword)
    }

    @Test
    fun buildInspectAndApplyScriptsQuoteTextAndClampCoordinatesSafely() {
        val inspectClamped = WebInputBridge.buildInspectInputScript(12345L, Float.NaN, 2.5f)
        assertTrue(inspectClamped.contains("12345, 0.000000, 1.000000"))
        assertTrue(inspectClamped.contains("isEditableEl"))
        assertTrue(inspectClamped.contains("findDeepActive"))

        val applyScript = WebInputBridge.buildApplyTextScript("Olá \"carro\"\nçãõ", true)
        assertTrue(applyScript.contains(""""Olá \"carro\"\nçãõ""""))
        assertTrue(applyScript.contains(", true);"))
        assertTrue(applyScript.contains("HTMLInputElement.prototype"))
        assertTrue(applyScript.contains("requestSubmit"))
    }

    @Test
    fun inspectCachesActiveInputAndApplyScriptSupportsCachedFallbackAndSearchSubmitButton() {
        val inspectScript = WebInputBridge.buildInspectInputScript(5000L, 0.5f, 0.2f)
        assertTrue(inspectScript.contains("__keelActiveInput"))

        val applyScript = WebInputBridge.buildApplyTextScript("youtube music", submit = true)
        assertTrue(applyScript.contains("__keelActiveInput"))
        assertTrue(applyScript.contains("isConnected"))
        assertTrue(applyScript.contains("button[type=\"submit\"]"))
        assertTrue(applyScript.contains("needs_key"))

        assertTrue(WebInputBridge.shouldDispatchNativeEnterKey("\"needs_key\""))
        assertTrue(WebInputBridge.shouldDispatchNativeEnterKey("needs_key"))
        assertFalse(WebInputBridge.shouldDispatchNativeEnterKey("\"submitted\""))
        assertFalse(WebInputBridge.shouldDispatchNativeEnterKey("\"handled\""))
        assertFalse(WebInputBridge.shouldDispatchNativeEnterKey("\"applied\""))
        assertFalse(WebInputBridge.shouldDispatchNativeEnterKey("\"missing\""))
        assertFalse(WebInputBridge.shouldDispatchNativeEnterKey("null"))
        assertFalse(WebInputBridge.shouldDispatchNativeEnterKey(""))
        assertFalse(WebInputBridge.shouldDispatchNativeEnterKey(null))
    }

    @Test
    fun offscreenBrowserControllerClearsActiveInputRequestOnSubmitAndDismiss() {
        val controller = createJvmSafeController()
        val request = BrowserInputRequest(requestId = 99L, initialText = "abc", hint = "Pesquisar")

        setUiState(controller, controller.uiState.value.copy(activeInputRequest = request))
        assertEquals(request, controller.uiState.value.activeInputRequest)

        controller.dismissInputRequest()
        assertNull(controller.uiState.value.activeInputRequest)

        setUiState(controller, controller.uiState.value.copy(activeInputRequest = request))
        controller.submitInputText("nova pesquisa", submit = true)
        assertNull(controller.uiState.value.activeInputRequest)
    }

    @Test
    fun suspendOutputSurfacePreservesActiveInputRequestWhileDetachFromSinkClearsIt() {
        val controller = createJvmSafeController()
        val request = BrowserInputRequest(requestId = 101L, initialText = "keel", hint = "Search")

        setUiState(controller, controller.uiState.value.copy(activeInputRequest = request))
        controller.suspendOutputSurface()
        assertEquals(request, controller.uiState.value.activeInputRequest)

        controller.detachFromSink()
        assertNull(controller.uiState.value.activeInputRequest)
    }

    private fun createJvmSafeController(): OffscreenBrowserController {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafeInstance = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val controller =
            allocateMethod.invoke(unsafeInstance, OffscreenBrowserController::class.java) as OffscreenBrowserController

        val context =
            object : ContextWrapper(null) {
                override fun getApplicationContext(): Context = this
                override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences? = null
                override fun getSystemService(name: String): Any? = null
            }
        val store = BrowserBookmarksStore(context)
        val prefsStore = BrowserPreferencesStore(context)
        val uiStateFlow = MutableStateFlow(BrowserUiState(bookmarks = store.getBookmarks()))

        setField(controller, "appContext", context)
        setField(controller, "displayManager", null)
        setField(controller, "bookmarksStore", store)
        setField(controller, "preferencesStore", prefsStore)
        setField(controller, "lock", Any())
        setField(controller, "bookmarkLock", Any())
        setField(controller, "prefsLock", Any())
        setField(controller, "attachGeneration", AtomicLong(0L))
        setField(controller, "released", AtomicBoolean(false))
        setField(controller, "_uiState", uiStateFlow)
        setField(controller, "uiState", uiStateFlow.asStateFlow())
        setField(controller, "_displayWidth", OffscreenBrowserController.DEFAULT_WIDTH)
        setField(controller, "_displayHeight", OffscreenBrowserController.DEFAULT_HEIGHT)
        setField(controller, "presentation", null)
        return controller
    }

    @Suppress("UNCHECKED_CAST")
    private fun setUiState(controller: OffscreenBrowserController, next: BrowserUiState) {
        val field = OffscreenBrowserController::class.java.getDeclaredField("_uiState")
        field.isAccessible = true
        val flow = field.get(controller) as MutableStateFlow<BrowserUiState>
        flow.update { next }
    }

    private fun setField(target: Any, name: String, value: Any?) {
        val field = target::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(target, value)
    }
}
