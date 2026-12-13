package com.flclash.nativevpn.vpn

import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.flclash.nativevpn.FlClashApp
import com.flclash.nativevpn.MainActivity
import com.flclash.nativevpn.i18n.stringsFor
import com.flclash.nativevpn.model.CoreEngineMode

class FlClashTileService : TileService() {

    private fun appStrings() = stringsFor((application as FlClashApp).repository.appLanguage.value)

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val s = appStrings()
        val state = FlClashVpnService.runtimeState.value
        val isRunningOrStarting = state.isConnected || state.engineMode == CoreEngineMode.STARTING
        if (isRunningOrStarting) {
            val stopIntent = Intent(this, FlClashVpnService::class.java).apply {
                action = FlClashVpnService.ACTION_STOP
            }
            startService(stopIntent)
            updateTileState(Tile.STATE_INACTIVE, "KestrelTun")
        } else {
            val prepareIntent = VpnService.prepare(this)
            if (prepareIntent != null) {
                val activityIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivityAndCollapse(activityIntent)
            } else {
                val startIntent = Intent(this, FlClashVpnService::class.java).apply {
                    action = FlClashVpnService.ACTION_START
                }
                startForegroundService(startIntent)
                updateTileState(Tile.STATE_ACTIVE, s.tileConnected)
            }
        }
    }

    private fun refreshTile() {
        val s = appStrings()
        val runtime = FlClashVpnService.runtimeState.value
        val isActive = runtime.isConnected || runtime.engineMode == CoreEngineMode.STARTING
        val state = if (isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        val subtitle = if (isActive) runtime.activeNodeName ?: s.tileActive else s.tileDisconnected
        updateTileState(state, subtitle)
    }

    private fun updateTileState(state: Int, label: String) {
        qsTile?.let { tile ->
            tile.state = state
            tile.label = label
            tile.updateTile()
        }
    }
}
