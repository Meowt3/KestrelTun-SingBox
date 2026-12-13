package com.flclash.nativevpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.SystemClock
import com.flclash.nativevpn.FlClashApp
import com.flclash.nativevpn.MainActivity
import com.flclash.nativevpn.R
import com.flclash.nativevpn.core.SingBoxConfigGenerator
import com.flclash.nativevpn.i18n.stringsFor
import com.flclash.nativevpn.model.CoreEngineMode
import com.flclash.nativevpn.model.PingState
import com.flclash.nativevpn.model.TrafficStats
import com.flclash.nativevpn.model.VpnRuntimeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class FlClashVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val vpnMutex = Mutex()
    private var startJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastTransportType: Int = -1
    private val underlyingTransports = HashMap<Network, Int>()
    @Volatile private var networkLostAtElapsedMs: Long = 0L

    private fun appStrings() = stringsFor((application as FlClashApp).repository.appLanguage.value)

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                serviceScope.launch {
                    vpnMutex.withLock { reloadRunningCore() }
                }
                return START_STICKY
            }
            ACTION_RESCAN -> {
                if (_runtimeState.value.isConnected) {
                    serviceScope.launch { rescanAndSelectFastest() }
                }
                return START_STICKY
            }
            ACTION_RESTORE_NOTIFICATION -> {
                val st = _runtimeState.value
                if (st.isConnected || st.engineMode == CoreEngineMode.STARTING) {
                    val text = if (st.isConnected && !st.activeNodeName.isNullOrBlank()) {
                        "${st.statusMessage} • ${st.activeNodeName}"
                    } else {
                        st.statusMessage
                    }
                    startForegroundWithNotification(text)
                }
                return START_STICKY
            }
            else -> {
                startForegroundWithNotification(appStrings().msgConnectingCore)
                startJob?.cancel()
                startJob = serviceScope.launch {
                    vpnMutex.withLock {
                        startVpn()
                    }
                }
                return START_STICKY
            }
        }
    }

    private fun resolveSplitPackages(): Pair<List<String>, List<String>> {
        val repo = (application as FlClashApp).repository
        val split = repo.splitTunnelConfig.value
        if (!split.enabled || split.selectedPackages.isEmpty()) {
            return emptyList<String>() to listOf(packageName)
        }
        return if (split.bypassSelected) {
            val excluded = (split.selectedPackages + packageName).distinct()
            emptyList<String>() to excluded
        } else {
            val included = split.selectedPackages.filter { it != packageName }.distinct()
            included to emptyList()
        }
    }

    private suspend fun startVpn() {
        val app = application as FlClashApp
        val repo = app.repository
        val pm = app.processManager
        val api = app.apiClient
        val s = stringsFor(repo.appLanguage.value)

        val hasCore = pm.isLibboxAvailable()

        _runtimeState.update {
            it.copy(
                engineMode = CoreEngineMode.STARTING,
                coreBinaryFound = hasCore,
                tunBinaryFound = hasCore,
                statusMessage = s.msgStartingCore
            )
        }

        if (!hasCore) {
            _runtimeState.update {
                it.copy(
                    isConnected = false,
                    engineMode = CoreEngineMode.MISSING_CORE_BINARY,
                    statusMessage = s.msgCoreMissing
                )
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        pm.ensureBundledRulesets()
        val configJson = SingBoxConfigGenerator.generate(
            allNodes = repo.nodes.value,
            customGroups = repo.customGroups.value,
            activeGroupId = repo.activeGroupId.value,
            routing = repo.routingConfig.value,
            autoPing = repo.autoPingConfig.value,
            repository = repo,
            includeTun = true,
            rulesetDir = pm.rulesetDir
        )

        val (includePkgs, excludePkgs) = resolveSplitPackages()
        val started = pm.startOrReload(
            configJson = configJson,
            vpnService = this,
            includePackages = includePkgs,
            excludePackages = excludePkgs
        )

        if (!started) {
            _runtimeState.update {
                it.copy(
                    isConnected = false,
                    engineMode = CoreEngineMode.ERROR,
                    statusMessage = s.msgCoreStartFailed
                )
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        var coreReady = false
        repeat(30) {
            if (api.isCoreAlive()) {
                coreReady = true
                return@repeat
            }
            delay(150)
        }

        if (!coreReady) {
            pm.appendLog("[ERROR] clash-api not responding on 127.0.0.1:${SingBoxConfigGenerator.CONTROLLER_PORT}")
            pm.stopAll()
            _runtimeState.update {
                it.copy(
                    isConnected = false,
                    engineMode = CoreEngineMode.ERROR,
                    statusMessage = s.msgCoreNotReady
                )
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val exactName = SingBoxConfigGenerator.resolveExactNameByIdOrName(
            selectedId = repo.selectedNodeId.value,
            rawName = repo.selectedNodeName.value,
            allNodes = repo.nodes.value
        )
        if (exactName != null) {
            api.selectProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME, exactName)
            api.selectProxy(SingBoxConfigGenerator.GLOBAL_GROUP_NAME, exactName)
            val actual = api.getSelectedProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME)
            pm.appendLog("[PROXY] Active server in sing-box: ${actual ?: exactName}")
        }

        val modeLabel = s.statusConnectedFullTun
        val activeDisplay = repo.selectedNodeName.value ?: exactName ?: "PROXY"
        _runtimeState.update {
            it.copy(
                isConnected = true,
                engineMode = CoreEngineMode.RUNNING_FULL_TUN,
                activeNodeName = activeDisplay,
                statusMessage = modeLabel,
                coreBinaryFound = true,
                tunBinaryFound = true,
                connectedAtElapsedMs = SystemClock.elapsedRealtime()
            )
        }
        updateNotification("$modeLabel • $activeDisplay")

        registerNetworkChangeCallback()
        app.autoTestScheduler.startOrRestart(
            runImmediately = repo.autoPingConfig.value.testImmediatelyOnStart || exactName == null
        )
    }

    private suspend fun reloadRunningCore() {
        val app = application as FlClashApp
        val repo = app.repository
        app.processManager.ensureBundledRulesets()
        val configJson = SingBoxConfigGenerator.generate(
            allNodes = repo.nodes.value,
            customGroups = repo.customGroups.value,
            activeGroupId = repo.activeGroupId.value,
            routing = repo.routingConfig.value,
            autoPing = repo.autoPingConfig.value,
            repository = repo,
            includeTun = true,
            rulesetDir = app.processManager.rulesetDir
        )
        val (includePkgs, excludePkgs) = resolveSplitPackages()
        val ok = app.processManager.startOrReload(
            configJson = configJson,
            vpnService = this,
            includePackages = includePkgs,
            excludePackages = excludePkgs
        )
        if (ok) {
            delay(150)
            val exactName = SingBoxConfigGenerator.resolveExactNameByIdOrName(
                selectedId = repo.selectedNodeId.value,
                rawName = repo.selectedNodeName.value,
                allNodes = repo.nodes.value
            )
            if (exactName != null && app.apiClient.isCoreAlive()) {
                app.apiClient.selectProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME, exactName)
                app.apiClient.selectProxy(SingBoxConfigGenerator.GLOBAL_GROUP_NAME, exactName)
            }
            val actual = app.apiClient.getSelectedProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME)
            app.processManager.appendLog("[CORE] sing-box reloaded (active: ${actual ?: exactName ?: "-"})")
        }
    }

    private fun stopVpn() {
        startJob?.cancel()
        startJob = null
        val app = application as FlClashApp
        unregisterNetworkChangeCallback()
        app.autoTestScheduler.stop()
        app.processManager.stopAll()

        _runtimeState.update {
            it.copy(
                isConnected = false,
                engineMode = CoreEngineMode.STOPPED,
                statusMessage = appStrings().statusDisconnected,
                connectedAtElapsedMs = 0L,
                traffic = TrafficStats()
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        startJob?.cancel()
        unregisterNetworkChangeCallback()
        if (activeInstance === this) activeInstance = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithNotification(text: String) {
        ensureNotificationChannel()
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 0, openIntent, pendingFlags)

        val stopIntent = Intent(this, FlClashVpnService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(this, 1, stopIntent, pendingFlags)

        val rescanIntent = Intent(this, FlClashVpnService::class.java).apply { action = ACTION_RESCAN }
        val rescanPending = PendingIntent.getService(this, 2, rescanIntent, pendingFlags)

        val restoreIntent = Intent(this, FlClashVpnService::class.java).apply { action = ACTION_RESTORE_NOTIFICATION }
        val restorePending = PendingIntent.getService(this, 3, restoreIntent, pendingFlags)

        val s = appStrings()
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("KestrelTun")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setDeleteIntent(restorePending)
            .addAction(Notification.Action.Builder(null, s.rescanAction, rescanPending).build())
            .addAction(Notification.Action.Builder(null, s.disconnectAction, stopPending).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private suspend fun rescanAndSelectFastest() {
        val app = application as FlClashApp
        val repo = app.repository
        val targetNodes = repo.resolveNodesForGroup(repo.activeGroupId.value)
        if (targetNodes.isEmpty() || !app.apiClient.isCoreAlive()) return

        val state = _runtimeState.value
        val s = stringsFor(repo.appLanguage.value)
        updateNotification("${s.proxiesTesting} • ${state.activeNodeName ?: ""}".trimEnd(' ', '•'))

        val deferred = kotlinx.coroutines.CompletableDeferred<Map<String, PingState>>()
        app.pingEngine.testNodesLive(targetNodes, repo.autoPingConfig.value) { results ->
            deferred.complete(results)
        }
        val results = deferred.await()
        val best = targetNodes.mapNotNull { node ->
            val st = results[node.id] as? PingState.Success ?: return@mapNotNull null
            node to st.latencyMs
        }.minWithOrNull(compareBy<Pair<com.flclash.nativevpn.model.ProxyNode, Int>> { it.second }.thenBy { it.first.name.lowercase() })

        if (best != null && _runtimeState.value.isConnected) {
            val (node, ms) = best
            app.autoTestScheduler.notifyManualSelection()
            repo.setSelectedNode(node)
            val exactName = SingBoxConfigGenerator.resolveExactName(node)
            app.apiClient.selectProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME, exactName)
            app.apiClient.selectProxy(SingBoxConfigGenerator.GLOBAL_GROUP_NAME, exactName)
            if (repo.autoPingConfig.value.closeConnectionsOnSwitch) {
                app.apiClient.closeAllConnections()
            }
            app.autoTestScheduler.markSelected(node, ms)
            updateActiveNode(node.name)
            app.processManager.appendLog("[RESCAN] Switched to fastest: ${node.name} (${ms} ms)")
        } else if (_runtimeState.value.isConnected) {
            val cur = _runtimeState.value
            updateNotification("${cur.statusMessage} • ${cur.activeNodeName ?: "PROXY"}")
        }
    }

    private fun registerNetworkChangeCallback() {
        unregisterNetworkChangeCallback()
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val lostDurationMs = synchronized(underlyingTransports) {
                        underlyingTransports.putIfAbsent(network, -1)
                        if (networkLostAtElapsedMs > 0L) {
                            val d = SystemClock.elapsedRealtime() - networkLostAtElapsedMs
                            networkLostAtElapsedMs = 0L
                            d
                        } else {
                            0L
                        }
                    }
                    if (lostDurationMs >= com.flclash.nativevpn.core.AutoTestScheduler.NETWORK_LOSS_MIN_MS &&
                        _runtimeState.value.isConnected
                    ) {
                        val app = application as FlClashApp
                        serviceScope.launch {
                            app.processManager.resetNetwork()
                            if (app.apiClient.isCoreAlive()) {
                                app.apiClient.closeAllConnections()
                                app.processManager.appendLog("[NET] Сеть восстановлена после отвала (${lostDurationMs / 1000}с)")
                            }
                            app.autoTestScheduler.onNetworkRecovered(
                                reason = "восстановление сети",
                                lostDurationMs = lostDurationMs,
                                transportChanged = false
                            )
                        }
                    }
                }

                override fun onLost(network: Network) {
                    val switchedTo = synchronized(underlyingTransports) {
                        underlyingTransports.remove(network)
                        if (underlyingTransports.isEmpty() && networkLostAtElapsedMs == 0L) {
                            networkLostAtElapsedMs = SystemClock.elapsedRealtime()
                            -1
                        } else {
                            val effective = resolveEffectiveTransport(underlyingTransports.values)
                            if (effective != -1 && lastTransportType != -1 && effective != lastTransportType) {
                                lastTransportType = effective
                                effective
                            } else {
                                -1
                            }
                        }
                    }
                    if (switchedTo != -1 && _runtimeState.value.isConnected) {
                        notifyEffectiveTransportSwitch(switchedTo)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val transport = when {
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkCapabilities.TRANSPORT_WIFI
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkCapabilities.TRANSPORT_CELLULAR
                        else -> return
                    }
                    val switchedTo = synchronized(underlyingTransports) {
                        underlyingTransports[network] = transport
                        val effective = resolveEffectiveTransport(underlyingTransports.values)
                        if (effective == -1) {
                            -1
                        } else if (lastTransportType != -1 && effective != lastTransportType) {
                            lastTransportType = effective
                            effective
                        } else {
                            lastTransportType = effective
                            -1
                        }
                    }
                    if (switchedTo != -1 && _runtimeState.value.isConnected) {
                        notifyEffectiveTransportSwitch(switchedTo)
                    }
                }
            }
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        }
    }

    private fun notifyEffectiveTransportSwitch(transport: Int) {
        val app = application as FlClashApp
        serviceScope.launch {
            val label = if (transport == NetworkCapabilities.TRANSPORT_WIFI) "Wi-Fi" else "LTE/5G"
            app.processManager.resetNetwork()
            if (app.apiClient.isCoreAlive()) {
                app.apiClient.closeAllConnections()
                app.processManager.appendLog("[NET] Смена сети -> $label, сброшены зависшие соединения")
            }
            app.autoTestScheduler.onNetworkRecovered(
                reason = "смена сети -> $label",
                lostDurationMs = 0L,
                transportChanged = true
            )
        }
    }

    private fun unregisterNetworkChangeCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        lastTransportType = -1
        synchronized(underlyingTransports) { underlyingTransports.clear() }
        networkLostAtElapsedMs = 0L
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "KestrelTun Service",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)
    }

    companion object {
        fun resolveEffectiveTransport(transports: Collection<Int>): Int = when {
            transports.contains(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkCapabilities.TRANSPORT_WIFI
            transports.contains(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkCapabilities.TRANSPORT_CELLULAR
            else -> -1
        }

        const val ACTION_START = "com.flclash.nativevpn.START"
        const val ACTION_STOP = "com.flclash.nativevpn.STOP"
        const val ACTION_RELOAD = "com.flclash.nativevpn.RELOAD"
        const val ACTION_RESCAN = "com.flclash.nativevpn.RESCAN"
        const val ACTION_RESTORE_NOTIFICATION = "com.flclash.nativevpn.RESTORE_NOTIFICATION"
        private const val CHANNEL_ID = "flclash_vpn_channel"
        private const val NOTIFICATION_ID = 1042

        @Volatile
        private var activeInstance: FlClashVpnService? = null

        private val _runtimeState = MutableStateFlow(VpnRuntimeState())
        val runtimeState: StateFlow<VpnRuntimeState> = _runtimeState.asStateFlow()

        fun updateActiveNode(nodeName: String) {
            _runtimeState.update { it.copy(activeNodeName = nodeName) }
            val svc = activeInstance
            val state = _runtimeState.value
            if (svc != null && state.isConnected) {
                runCatching { svc.updateNotification("${state.statusMessage} • $nodeName") }
            }
        }

        fun updateBinaryAvailability(hasCore: Boolean, hasTun: Boolean) {
            _runtimeState.update {
                it.copy(coreBinaryFound = hasCore, tunBinaryFound = hasTun)
            }
        }
    }
}
