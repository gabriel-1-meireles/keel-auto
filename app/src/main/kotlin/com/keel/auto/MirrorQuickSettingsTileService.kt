package com.keel.auto

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.keel.auto.core.mirroring.MirroringConsentLauncher
import com.keel.auto.core.mirroring.MirroringRuntime
import com.keel.auto.core.mirroring.MirroringSessionState

/**
 * Android Quick Settings tile allowing one-tap start/stop of Keel Auto phone mirroring
 * directly from the system notification shade.
 */
class MirrorQuickSettingsTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        refreshTileState(MirroringRuntime.sessionState.value)
    }

    override fun onClick() {
        super.onClick()
        val app = application as? KeelAutoApplication
        when (MirroringRuntime.sessionState.value) {
            is MirroringSessionState.Active -> {
                if (app != null) {
                    app.stopMirroring()
                } else {
                    MirroringRuntime.requestStop()
                }
            }
            MirroringSessionState.Starting -> Unit
            MirroringSessionState.WaitingConsent,
            is MirroringSessionState.Error -> {
                if (app != null) {
                    app.startMirroring()
                } else {
                    MirroringConsentLauncher.launchOrNotify(this)
                }
            }
        }
        refreshTileState(MirroringRuntime.sessionState.value)
    }

    private fun refreshTileState(sessionState: MirroringSessionState) {
        val tile = qsTile ?: return
        tile.label = getString(R.string.qs_tile_mirror_label)
        tile.state = resolveTileState(sessionState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(resolveTileSubtitleRes(sessionState))
        }
        tile.updateTile()
    }

    internal companion object {
        fun resolveTileState(sessionState: MirroringSessionState): Int = when (sessionState) {
            is MirroringSessionState.Active -> Tile.STATE_ACTIVE
            MirroringSessionState.Starting -> Tile.STATE_UNAVAILABLE
            MirroringSessionState.WaitingConsent,
            is MirroringSessionState.Error -> Tile.STATE_INACTIVE
        }

        fun resolveTileSubtitleRes(sessionState: MirroringSessionState): Int = when (sessionState) {
            is MirroringSessionState.Active -> R.string.qs_tile_mirror_active
            MirroringSessionState.Starting -> R.string.qs_tile_mirror_starting
            MirroringSessionState.WaitingConsent,
            is MirroringSessionState.Error -> R.string.qs_tile_mirror_inactive
        }
    }
}
