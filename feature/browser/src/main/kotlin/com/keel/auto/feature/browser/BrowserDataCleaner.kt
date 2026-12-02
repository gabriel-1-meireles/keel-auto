package com.keel.auto.feature.browser

import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage

/** Granular browsing data targets supported by [BrowserDataCleaner]. */
enum class BrowserClearTarget {
    CACHE,
    COOKIES,
    SITE_STORAGE,
    HISTORY,
    ALL
}

/** Safe wrapper around Android WebView cookie/storage clearing APIs that degrades cleanly on JVM tests. */
internal object BrowserDataCleaner {
    private const val TAG = "BrowserDataCleaner"

    fun clearCookies() {
        runSafely("clear cookies") {
            val manager = CookieManager.getInstance()
            manager.removeAllCookies(null)
            manager.flush()
        }
    }

    fun clearSiteStorage() {
        runSafely("clear web storage") {
            WebStorage.getInstance().deleteAllData()
        }
    }

    // Android unit-test stub jars throw bare RuntimeException("Method ... not mocked.") for WebView/Log singletons.
    @Suppress("TooGenericExceptionCaught")
    private inline fun runSafely(action: String, block: () -> Unit) {
        try {
            block()
        } catch (error: RuntimeException) {
            logSafely("Unable to $action in current runtime", error)
        } catch (error: UnsatisfiedLinkError) {
            logSafely("Unable to $action in current runtime", error)
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun logSafely(message: String, error: Throwable) {
        try {
            Log.w(TAG, message, error)
        } catch (_: RuntimeException) {
            // Pure-JVM unit tests run against unmocked android.util.Log stubs.
        }
    }
}
