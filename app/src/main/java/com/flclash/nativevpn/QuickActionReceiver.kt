package com.flclash.nativevpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Headless BroadcastReceiver for toggling VPN without creating any Activity window.
 */
class QuickActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == ACTION_TOGGLE_BROADCAST || action == QuickActionActivity.ACTION_TOGGLE) {
            QuickActionActivity.toggleVpnInBackground(context)
        }
    }

    companion object {
        const val ACTION_TOGGLE_BROADCAST = "com.kestreltun.vpn.action.TOGGLE_BROADCAST"
    }
}
