package com.flclash.nativevpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.flclash.nativevpn.i18n.AppLanguage
import com.flclash.nativevpn.model.CoreEngineMode
import com.flclash.nativevpn.vpn.FlClashVpnService

/**
 * Transparent, pass-through Activity modeled after FlClashX QuickActionActivity.
 * Launched via dynamic shortcuts carrying FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK
 * so One UI / Samsung Modes & Routines runs it in a transient transparent overlay task
 * without minimizing the active foreground app or switching to the launcher.
 */
class QuickActionActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var holdStartElapsedMs = 0L
    private var holdingForStart = false

    private val pollFinishRunnable = object : Runnable {
        override fun run() {
            if (isFinishing || isDestroyed) return
            val elapsed = SystemClock.elapsedRealtime() - holdStartElapsedMs
            val state = FlClashVpnService.runtimeState.value
            val stillStarting = holdingForStart &&
                !state.isConnected &&
                (state.engineMode == CoreEngineMode.STARTING || elapsed < MIN_START_HOLD_MS) &&
                elapsed < MAX_START_HOLD_MS

            if (stillStarting) {
                mainHandler.postDelayed(this, HOLD_POLL_MS)
            } else {
                finishWithoutAnimation()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 12+ passes touches through another app's window only if it is fully transparent.
        window.attributes = window.attributes.apply { alpha = 0f }
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        if (savedInstanceState == null) {
            handleIntent(intent)
        }
        scheduleFinish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        scheduleFinish()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(pollFinishRunnable)
        super.onDestroy()
    }

    private fun handleIntent(intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            ACTION_START, "${packageName}.action.START" -> {
                runCatching { ShortcutManagerCompat.reportShortcutUsed(this, SHORTCUT_ID_START) }
                holdingForStart = startVpnInBackground(this)
            }
            ACTION_STOP, "${packageName}.action.STOP" -> {
                runCatching { ShortcutManagerCompat.reportShortcutUsed(this, SHORTCUT_ID_STOP) }
                holdingForStart = false
                stopVpnInBackground(this)
            }
            ACTION_TOGGLE, "${packageName}.action.TOGGLE" -> {
                runCatching { ShortcutManagerCompat.reportShortcutUsed(this, SHORTCUT_ID_TOGGLE) }
                holdingForStart = toggleVpnInBackground(this)
            }
        }
    }

    private fun scheduleFinish() {
        mainHandler.removeCallbacks(pollFinishRunnable)
        holdStartElapsedMs = SystemClock.elapsedRealtime()
        val initialDelay = if (holdingForStart) HOLD_POLL_MS else STOP_HOLD_MS
        mainHandler.postDelayed(pollFinishRunnable, initialDelay)
    }

    private fun finishWithoutAnimation() {
        if (isFinishing || isDestroyed) return
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val SHORTCUT_ID_START = "start_vpn"
        const val SHORTCUT_ID_STOP = "stop_vpn"
        const val SHORTCUT_ID_TOGGLE = "toggle_vpn"

        const val ACTION_START = "com.kestreltun.vpn.action.START"
        const val ACTION_STOP = "com.kestreltun.vpn.action.STOP"
        const val ACTION_TOGGLE = "com.kestreltun.vpn.action.TOGGLE"

        private const val HOLD_POLL_MS = 100L
        private const val STOP_HOLD_MS = 150L
        private const val MIN_START_HOLD_MS = 250L
        private const val MAX_START_HOLD_MS = 15_000L

        /**
         * Registers dynamic launcher / Samsung Modes & Routines shortcuts with
         * FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_MULTIPLE_TASK (matching FlClashX).
         */
        fun registerDynamicShortcuts(context: Context, languageCode: String? = null) {
            runCatching {
                val appContext = context.applicationContext
                val lang = AppLanguage.fromCode(languageCode ?: AppLanguage.systemDefault().code)
                val (startLabel, stopLabel, toggleLabel) = when (lang) {
                    AppLanguage.RU -> Triple("Включить VPN", "Выключить VPN", "Переключить VPN")
                    AppLanguage.ZH -> Triple("开启 VPN", "关闭 VPN", "切换 VPN")
                    AppLanguage.ES -> Triple("Activar VPN", "Desactivar VPN", "Alternar VPN")
                    AppLanguage.DE -> Triple("VPN starten", "VPN stoppen", "VPN umschalten")
                    AppLanguage.TR -> Triple("VPN Başlat", "VPN Durdur", "VPN Aç/Kapat")
                    AppLanguage.EN -> Triple("Start VPN", "Stop VPN", "Toggle VPN")
                }

                val entries = listOf(
                    ShortcutSpec(SHORTCUT_ID_START, ACTION_START, startLabel, R.drawable.ic_shortcut_start),
                    ShortcutSpec(SHORTCUT_ID_STOP, ACTION_STOP, stopLabel, R.drawable.ic_shortcut_stop),
                    ShortcutSpec(SHORTCUT_ID_TOGGLE, ACTION_TOGGLE, toggleLabel, R.drawable.ic_shortcut_toggle)
                )

                val shortcuts = entries.mapIndexed { rank, spec ->
                    val intent = Intent(appContext, QuickActionActivity::class.java).apply {
                        action = spec.action
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    }
                    ShortcutInfoCompat.Builder(appContext, spec.id)
                        .setShortLabel(spec.label)
                        .setLongLabel(spec.label)
                        .setIcon(IconCompat.createWithResource(appContext, spec.iconRes))
                        .setIntent(intent)
                        .setRank(rank)
                        .build()
                }

                ShortcutManagerCompat.setDynamicShortcuts(appContext, shortcuts)
            }
        }

        /** Returns true if a foreground VPN service start was initiated. */
        fun startVpnInBackground(context: Context): Boolean {
            val prepareIntent = VpnService.prepare(context)
            if (prepareIntent != null) {
                val mainIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.startActivity(mainIntent)
                return false
            } else {
                val startIntent = Intent(context, FlClashVpnService::class.java).apply {
                    action = FlClashVpnService.ACTION_START
                }
                context.startForegroundService(startIntent)
                return true
            }
        }

        fun stopVpnInBackground(context: Context) {
            val stopIntent = Intent(context, FlClashVpnService::class.java).apply {
                action = FlClashVpnService.ACTION_STOP
            }
            runCatching { context.startService(stopIntent) }
        }

        /** Returns true if toggling triggered a VPN start, false if it stopped. */
        fun toggleVpnInBackground(context: Context): Boolean {
            val state = FlClashVpnService.runtimeState.value
            val isRunningOrStarting = state.isConnected || state.engineMode == CoreEngineMode.STARTING
            return if (isRunningOrStarting) {
                stopVpnInBackground(context)
                false
            } else {
                startVpnInBackground(context)
            }
        }

        private data class ShortcutSpec(
            val id: String,
            val action: String,
            val label: String,
            val iconRes: Int
        )
    }
}
