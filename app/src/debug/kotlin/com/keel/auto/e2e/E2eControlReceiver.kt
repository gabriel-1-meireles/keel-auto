package com.keel.auto.e2e

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.keel.auto.KeelAutoApplication
import com.keel.auto.carbridge.CompositeCarVideoSource
import com.keel.auto.core.carbridge.CarScaleMode
import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.feature.mediaplayer.MediaPlayerStatus
import org.json.JSONObject

/**
 * Debug-only BroadcastReceiver providing structured JSON observability and deterministic control
 * for automated E2E tests (Emulator + Android Auto DHU). Never packaged into release builds.
 */
class E2eControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_E2E) {
            return
        }
        val app = context.applicationContext as? KeelAutoApplication ?: return
        val cmd = intent.getStringExtra(EXTRA_CMD).orEmpty().uppercase()
        val reqId = intent.getStringExtra(EXTRA_REQ_ID).orEmpty()

        val result = JSONObject()
        result.put("reqId", reqId)
        result.put("cmd", cmd)

        try {
            val handled = dispatchCommand(app, cmd, intent, result)
            result.put("ok", handled)
            result.put("state", buildStateSnapshot(app))
        } catch (t: Throwable) {
            result.put("ok", false)
            result.put("error", t.message ?: t::class.java.simpleName)
        }

        Log.i(TAG, result.toString())
    }

    @Suppress("CyclomaticComplexMethod")
    private fun dispatchCommand(app: KeelAutoApplication, cmd: String, intent: Intent, result: JSONObject): Boolean =
        when (cmd) {
            "STATUS" -> true
            "SELECT_MODE" -> {
                val modeName = intent.getStringExtra("mode").orEmpty().uppercase()
                val mode = CarVideoSourceMode.entries.firstOrNull { it.name == modeName }
                if (mode != null) {
                    app.selectSourceMode(mode)
                    true
                } else {
                    result.put("error", "Unknown mode: $modeName")
                    false
                }
            }
            "LOAD_URL" -> {
                val url = intent.getStringExtra("url").orEmpty()
                app.loadBrowserUrl(url)
            }
            "ADD_BOOKMARK" -> app.addCurrentBrowserBookmark()
            "TOGGLE_DESKTOP_MODE" -> {
                app.toggleBrowserDesktopMode()
                true
            }
            "TOGGLE_BROWSER_ECO" -> {
                val enabled = app.toggleBrowserEcoMode()
                result.put("ecoMode", enabled)
                true
            }
            "OPEN_DETECTED_STREAM" -> app.openDetectedBrowserStreamInMediaPlayer()
            "ENTER_VIDEO_FULLSCREEN" -> {
                app.enterBrowserVideoFullscreen()
                true
            }
            "IMPORT_M3U" -> {
                val url = intent.getStringExtra("url").orEmpty()
                if (url.isBlank()) {
                    false
                } else {
                    app.importM3uFromUrl(url) { count, err ->
                        val asyncJson = JSONObject()
                        asyncJson.put("event", "IMPORT_M3U_DONE")
                        asyncJson.put("reqId", intent.getStringExtra(EXTRA_REQ_ID).orEmpty())
                        asyncJson.put("count", count)
                        asyncJson.put("error", err ?: JSONObject.NULL)
                        Log.i(TAG, asyncJson.toString())
                    }
                    true
                }
            }
            "PLAY_MEDIA" -> {
                val url = intent.getStringExtra("url").orEmpty()
                val title = intent.getStringExtra("title").orEmpty()
                app.playMediaUri(url, title)
            }
            "CYCLE_SPEED" -> {
                val speed = app.cycleMediaPlaybackSpeed()
                result.put("playbackSpeed", speed.toDouble())
                true
            }
            "START_MIRROR" -> {
                app.startMirroring()
                true
            }
            "STOP_MIRROR" -> {
                app.stopMirroring()
                true
            }
            "SET_SCALE_MODE" -> {
                val scaleName = intent.getStringExtra("scale").orEmpty().uppercase()
                val scale = CarScaleMode.entries.firstOrNull { it.name == scaleName }
                val source = app.provideCarBridgeDependencies().videoSource as? CompositeCarVideoSource
                if (scale != null && source != null) {
                    source.setScaleMode(scale)
                    true
                } else {
                    result.put("error", "Unable to set scale mode: $scaleName")
                    false
                }
            }
            else -> {
                result.put("error", "Unknown command: $cmd")
                false
            }
        }

    private fun buildStateSnapshot(app: KeelAutoApplication): JSONObject {
        val mirrorState = app.mirroringSessionState.value
        val mirrorStateName = when (mirrorState) {
            is MirroringSessionState.WaitingConsent -> "WaitingConsent"
            is MirroringSessionState.Starting -> "Starting"
            is MirroringSessionState.Active -> "Active"
            is MirroringSessionState.Error -> "Error:${mirrorState.message}"
        }
        val transform = app.transformSnapshot.value
        val telemetry = app.mirrorTelemetry.value
        val browser = app.browserState.value
        val media = app.mediaPlayerState.value

        return JSONObject().apply {
            put("activeSourceMode", app.activeSourceMode.value.name)
            put("videoSourceState", app.videoSourceState.value::class.simpleName ?: "Unknown")
            put("mirroringSessionState", mirrorStateName)
            put("scaleMode", app.scaleMode.value.name)
            put("accessibilityEnabled", app.accessibilityEnabled.value)
            put(
                "transformSnapshot",
                JSONObject().apply {
                    put("carSurfaceWidth", transform.carSurfaceWidth)
                    put("carSurfaceHeight", transform.carSurfaceHeight)
                    put("phoneWidth", transform.phoneWidth)
                    put("phoneHeight", transform.phoneHeight)
                    put("scaleMode", transform.scaleMode.name)
                    put(
                        "drawnRect",
                        JSONObject().apply {
                            put("left", transform.drawnRect.left.toDouble())
                            put("top", transform.drawnRect.top.toDouble())
                            put("right", transform.drawnRect.right.toDouble())
                            put("bottom", transform.drawnRect.bottom.toDouble())
                        }
                    )
                }
            )
            put(
                "mirrorTelemetry",
                JSONObject().apply {
                    put("actualFps", telemetry.actualFps.toDouble())
                    put("droppedFrames", telemetry.droppedFrames)
                    put("captureWidth", telemetry.captureWidth)
                    put("captureHeight", telemetry.captureHeight)
                    put("outputWidth", telemetry.outputWidth)
                    put("outputHeight", telemetry.outputHeight)
                }
            )
            put(
                "browser",
                JSONObject().apply {
                    val controller = app.provideBrowserController()
                    val detected = browser.detectedStream
                    put("currentUrl", browser.currentUrl)
                    put("pageTitle", browser.pageTitle)
                    put("isLoading", browser.isLoading)
                    put("tabCount", browser.tabs.size)
                    put("desktopMode", browser.isDesktopMode)
                    put("ecoMode", browser.isEcoModeEnabled)
                    put("displayWidth", controller.displayWidth)
                    put("displayHeight", controller.displayHeight)
                    put("detectedStreamUrl", detected?.url ?: JSONObject.NULL)
                    val hasHeaders =
                        detected != null &&
                            (
                                detected.referer.isNotBlank() ||
                                    detected.userAgent.isNotBlank() ||
                                    detected.origin.isNotBlank() ||
                                    detected.cookie.isNotBlank()
                                )
                    put("detectedStreamHasHeaders", hasHeaders)
                    put("bookmarkCount", browser.bookmarks.size)
                    put("errorMessage", browser.errorMessage ?: JSONObject.NULL)
                }
            )
            put(
                "media",
                JSONObject().apply {
                    put("status", media.status.name)
                    put("isPlaying", media.status == MediaPlayerStatus.PLAYING)
                    put("title", media.currentItem?.title.orEmpty())
                    put("uri", media.currentItem?.uri.orEmpty())
                    put("playbackSpeed", media.playbackSpeed.toDouble())
                    put("catalogCount", media.catalog.size)
                    put("totalCatalogCount", media.totalCatalogCount)
                    put("positionMs", media.positionMs)
                    put("durationMs", media.durationMs)
                    put("errorMessage", media.errorMessage ?: JSONObject.NULL)
                }
            )
        }
    }

    companion object {
        const val TAG = "KeelE2e"
        const val ACTION_E2E = "com.keel.auto.e2e.ACTION"
        const val EXTRA_CMD = "cmd"
        const val EXTRA_REQ_ID = "req_id"
    }
}
