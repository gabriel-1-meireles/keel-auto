package com.keel.auto

import com.keel.auto.core.carbridge.CarVideoSourceMode
import com.keel.auto.core.mirroring.MirrorRenderQuality
import com.keel.auto.core.mirroring.MirrorTelemetry
import com.keel.auto.core.mirroring.MirroringSessionState
import com.keel.auto.core.mirroring.ScaleMode
import com.keel.auto.core.mirroring.TransformSnapshot
import kotlin.math.roundToInt

/** Distinct visual states rendered on the phone mirroring control screen. */
sealed interface MirrorControlUiState {
    val scaleMode: ScaleMode
    val accessibilityEnabled: Boolean
    val overlayPermissionGranted: Boolean
    val notificationPermissionGranted: Boolean
    val isForceLandscape: Boolean
    val isFloatingDockEnabled: Boolean
    val activeSourceMode: CarVideoSourceMode
    val cursorModeEnabled: Boolean
    val mediaTitle: String
    val browserUrl: String
    val renderQuality: MirrorRenderQuality
    val browserTextZoom: Int
    val telemetry: MirrorTelemetry
    val autoResumeEnabled: Boolean

    /** Ready to request MediaProjection consent and start mirroring. */
    @Suppress("LongParameterList")
    data class Ready(
        val captureWidth: Int,
        val captureHeight: Int,
        override val scaleMode: ScaleMode,
        override val accessibilityEnabled: Boolean = false,
        override val overlayPermissionGranted: Boolean = false,
        override val notificationPermissionGranted: Boolean = true,
        override val isForceLandscape: Boolean = false,
        override val isFloatingDockEnabled: Boolean = false,
        override val activeSourceMode: CarVideoSourceMode = CarVideoSourceMode.SCREEN_MIRROR,
        override val cursorModeEnabled: Boolean = false,
        override val mediaTitle: String = "",
        override val browserUrl: String = "",
        override val renderQuality: MirrorRenderQuality = MirrorRenderQuality.BALANCED,
        override val browserTextZoom: Int = DEFAULT_TEXT_ZOOM,
        override val telemetry: MirrorTelemetry = MirrorTelemetry(),
        override val autoResumeEnabled: Boolean = false
    ) : MirrorControlUiState

    /** MediaProjection consent or VirtualDisplay startup is in progress. */
    @Suppress("LongParameterList")
    data class Loading(
        override val scaleMode: ScaleMode,
        override val accessibilityEnabled: Boolean = false,
        override val overlayPermissionGranted: Boolean = false,
        override val notificationPermissionGranted: Boolean = true,
        override val isForceLandscape: Boolean = false,
        override val isFloatingDockEnabled: Boolean = false,
        override val activeSourceMode: CarVideoSourceMode = CarVideoSourceMode.SCREEN_MIRROR,
        override val cursorModeEnabled: Boolean = false,
        override val mediaTitle: String = "",
        override val browserUrl: String = "",
        override val renderQuality: MirrorRenderQuality = MirrorRenderQuality.BALANCED,
        override val browserTextZoom: Int = DEFAULT_TEXT_ZOOM,
        override val telemetry: MirrorTelemetry = MirrorTelemetry(),
        override val autoResumeEnabled: Boolean = false
    ) : MirrorControlUiState

    /** Live VirtualDisplay + GL mirror active with capture and car drawn dimensions. */
    @Suppress("LongParameterList")
    data class Active(
        val captureWidth: Int,
        val captureHeight: Int,
        val drawnWidth: Int,
        val drawnHeight: Int,
        override val scaleMode: ScaleMode,
        override val accessibilityEnabled: Boolean = false,
        override val overlayPermissionGranted: Boolean = false,
        override val notificationPermissionGranted: Boolean = true,
        override val isForceLandscape: Boolean = false,
        override val isFloatingDockEnabled: Boolean = false,
        override val activeSourceMode: CarVideoSourceMode = CarVideoSourceMode.SCREEN_MIRROR,
        override val cursorModeEnabled: Boolean = false,
        override val mediaTitle: String = "",
        override val browserUrl: String = "",
        override val renderQuality: MirrorRenderQuality = MirrorRenderQuality.BALANCED,
        override val browserTextZoom: Int = DEFAULT_TEXT_ZOOM,
        override val telemetry: MirrorTelemetry = MirrorTelemetry(),
        override val autoResumeEnabled: Boolean = false
    ) : MirrorControlUiState

    /** Mirroring failed with an actionable error message and retry action. */
    @Suppress("LongParameterList")
    data class Error(
        val message: String,
        override val scaleMode: ScaleMode,
        override val accessibilityEnabled: Boolean = false,
        override val overlayPermissionGranted: Boolean = false,
        override val notificationPermissionGranted: Boolean = true,
        override val isForceLandscape: Boolean = false,
        override val isFloatingDockEnabled: Boolean = false,
        override val activeSourceMode: CarVideoSourceMode = CarVideoSourceMode.SCREEN_MIRROR,
        override val cursorModeEnabled: Boolean = false,
        override val mediaTitle: String = "",
        override val browserUrl: String = "",
        override val renderQuality: MirrorRenderQuality = MirrorRenderQuality.BALANCED,
        override val browserTextZoom: Int = DEFAULT_TEXT_ZOOM,
        override val telemetry: MirrorTelemetry = MirrorTelemetry(),
        override val autoResumeEnabled: Boolean = false
    ) : MirrorControlUiState

    companion object {
        const val DEFAULT_TEXT_ZOOM = 100
    }
}

/** Pure JVM mapper turning [MirroringSessionState] and [TransformSnapshot] into [MirrorControlUiState]. */
object MirrorControlStateMapper {
    @Suppress("LongParameterList")
    fun map(
        sessionState: MirroringSessionState,
        snapshot: TransformSnapshot,
        accessibilityEnabled: Boolean = false,
        overlayPermissionGranted: Boolean = false,
        notificationPermissionGranted: Boolean = true,
        isForceLandscape: Boolean = false,
        isFloatingDockEnabled: Boolean = false,
        activeSourceMode: CarVideoSourceMode = CarVideoSourceMode.SCREEN_MIRROR,
        cursorModeEnabled: Boolean = false,
        mediaTitle: String = "",
        browserUrl: String = "",
        renderQuality: MirrorRenderQuality = MirrorRenderQuality.BALANCED,
        browserTextZoom: Int = MirrorControlUiState.DEFAULT_TEXT_ZOOM,
        telemetry: MirrorTelemetry = MirrorTelemetry(),
        autoResumeEnabled: Boolean = false
    ): MirrorControlUiState {
        val common = CommonFields(
            scaleMode = snapshot.scaleMode,
            accessibilityEnabled = accessibilityEnabled,
            overlayPermissionGranted = overlayPermissionGranted,
            notificationPermissionGranted = notificationPermissionGranted,
            isForceLandscape = isForceLandscape,
            isFloatingDockEnabled = isFloatingDockEnabled,
            activeSourceMode = activeSourceMode,
            cursorModeEnabled = cursorModeEnabled,
            mediaTitle = mediaTitle,
            browserUrl = browserUrl,
            renderQuality = renderQuality,
            browserTextZoom = browserTextZoom,
            telemetry = telemetry,
            autoResumeEnabled = autoResumeEnabled
        )
        return when (sessionState) {
            MirroringSessionState.WaitingConsent -> toReady(snapshot, common)
            MirroringSessionState.Starting -> toLoading(common)
            is MirroringSessionState.Active -> toActive(sessionState, snapshot, common)
            is MirroringSessionState.Error -> toError(sessionState.message, common)
        }
    }

    private fun toReady(snapshot: TransformSnapshot, c: CommonFields) = MirrorControlUiState.Ready(
        captureWidth = snapshot.phoneWidth, captureHeight = snapshot.phoneHeight, scaleMode = c.scaleMode,
        accessibilityEnabled = c.accessibilityEnabled, overlayPermissionGranted = c.overlayPermissionGranted,
        notificationPermissionGranted = c.notificationPermissionGranted, isForceLandscape = c.isForceLandscape,
        isFloatingDockEnabled = c.isFloatingDockEnabled, activeSourceMode = c.activeSourceMode,
        cursorModeEnabled = c.cursorModeEnabled, mediaTitle = c.mediaTitle, browserUrl = c.browserUrl,
        renderQuality = c.renderQuality, browserTextZoom = c.browserTextZoom,
        telemetry = c.telemetry, autoResumeEnabled = c.autoResumeEnabled
    )

    private fun toLoading(c: CommonFields) = MirrorControlUiState.Loading(
        scaleMode = c.scaleMode, accessibilityEnabled = c.accessibilityEnabled,
        overlayPermissionGranted = c.overlayPermissionGranted,
        notificationPermissionGranted = c.notificationPermissionGranted, isForceLandscape = c.isForceLandscape,
        isFloatingDockEnabled = c.isFloatingDockEnabled, activeSourceMode = c.activeSourceMode,
        cursorModeEnabled = c.cursorModeEnabled, mediaTitle = c.mediaTitle, browserUrl = c.browserUrl,
        renderQuality = c.renderQuality, browserTextZoom = c.browserTextZoom,
        telemetry = c.telemetry, autoResumeEnabled = c.autoResumeEnabled
    )

    private fun toActive(s: MirroringSessionState.Active, snap: TransformSnapshot, c: CommonFields) =
        MirrorControlUiState.Active(
            captureWidth = s.captureWidth, captureHeight = s.captureHeight,
            drawnWidth = snap.drawnRect.width().roundToInt().coerceAtLeast(0),
            drawnHeight = snap.drawnRect.height().roundToInt().coerceAtLeast(0),
            scaleMode = c.scaleMode, accessibilityEnabled = c.accessibilityEnabled,
            overlayPermissionGranted = c.overlayPermissionGranted,
            notificationPermissionGranted = c.notificationPermissionGranted, isForceLandscape = c.isForceLandscape,
            isFloatingDockEnabled = c.isFloatingDockEnabled, activeSourceMode = c.activeSourceMode,
            cursorModeEnabled = c.cursorModeEnabled, mediaTitle = c.mediaTitle, browserUrl = c.browserUrl,
            renderQuality = c.renderQuality, browserTextZoom = c.browserTextZoom,
            telemetry = c.telemetry, autoResumeEnabled = c.autoResumeEnabled
        )

    private fun toError(message: String, c: CommonFields) = MirrorControlUiState.Error(
        message = message, scaleMode = c.scaleMode, accessibilityEnabled = c.accessibilityEnabled,
        overlayPermissionGranted = c.overlayPermissionGranted,
        notificationPermissionGranted = c.notificationPermissionGranted, isForceLandscape = c.isForceLandscape,
        isFloatingDockEnabled = c.isFloatingDockEnabled, activeSourceMode = c.activeSourceMode,
        cursorModeEnabled = c.cursorModeEnabled, mediaTitle = c.mediaTitle, browserUrl = c.browserUrl,
        renderQuality = c.renderQuality, browserTextZoom = c.browserTextZoom,
        telemetry = c.telemetry, autoResumeEnabled = c.autoResumeEnabled
    )

    private data class CommonFields(
        val scaleMode: ScaleMode,
        val accessibilityEnabled: Boolean,
        val overlayPermissionGranted: Boolean,
        val notificationPermissionGranted: Boolean,
        val isForceLandscape: Boolean,
        val isFloatingDockEnabled: Boolean,
        val activeSourceMode: CarVideoSourceMode,
        val cursorModeEnabled: Boolean,
        val mediaTitle: String,
        val browserUrl: String,
        val renderQuality: MirrorRenderQuality,
        val browserTextZoom: Int,
        val telemetry: MirrorTelemetry,
        val autoResumeEnabled: Boolean
    )
}
