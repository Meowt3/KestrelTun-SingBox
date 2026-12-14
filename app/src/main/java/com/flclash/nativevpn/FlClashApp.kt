package com.flclash.nativevpn

import android.app.Application
import com.flclash.nativevpn.core.AutoTestScheduler
import com.flclash.nativevpn.core.MihomoApiClient
import com.flclash.nativevpn.core.PingEngine
import com.flclash.nativevpn.core.SingBoxManager
import com.flclash.nativevpn.data.SettingsRepository
import com.flclash.nativevpn.vpn.FlClashVpnService

class FlClashApp : Application() {

    lateinit var repository: SettingsRepository
        private set

    lateinit var processManager: SingBoxManager
        private set

    lateinit var apiClient: MihomoApiClient
        private set

    lateinit var pingEngine: PingEngine
        private set

    lateinit var autoTestScheduler: AutoTestScheduler
        private set

    override fun onCreate() {
        super.onCreate()
        repository = SettingsRepository(this)
        QuickActionActivity.registerDynamicShortcuts(this, repository.appLanguage.value)
        processManager = SingBoxManager(this)
        apiClient = MihomoApiClient()
        pingEngine = PingEngine(apiClient, processManager, repository)
        autoTestScheduler = AutoTestScheduler(
            context = this,
            repository = repository,
            pingEngine = pingEngine,
            apiClient = apiClient,
            onAutoSelected = { node, latencyMs ->
                FlClashVpnService.updateActiveNode(node.name)
                processManager.resetNetwork()
                processManager.appendLog("[AUTO] Selected fastest server: ${node.name} (${latencyMs} ms)")
            },
            onStatusLog = { line ->
                processManager.appendLog(line)
            }
        )
        processManager.onCoreLogLine = { line ->
            autoTestScheduler.onCoreLogLine(line)
        }
        processManager.onCoreExited = { exitCode ->
            if (FlClashVpnService.runtimeState.value.isConnected) {
                processManager.appendLog("[CORE] sing-box exited unexpectedly (code=$exitCode), restarting...")
                val restartIntent = android.content.Intent(this, FlClashVpnService::class.java).apply {
                    action = FlClashVpnService.ACTION_START
                }
                runCatching { startForegroundService(restartIntent) }
            }
        }

        val hasLibbox = processManager.isLibboxAvailable()
        FlClashVpnService.updateBinaryAvailability(
            hasCore = hasLibbox,
            hasTun = hasLibbox
        )
    }
}
