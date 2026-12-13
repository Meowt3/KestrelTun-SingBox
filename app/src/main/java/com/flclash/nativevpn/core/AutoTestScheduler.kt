package com.flclash.nativevpn.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.PowerManager
import com.flclash.nativevpn.data.SettingsRepository
import com.flclash.nativevpn.i18n.stringsFor
import com.flclash.nativevpn.model.PingState
import com.flclash.nativevpn.model.ProxyNode
import com.flclash.nativevpn.vpn.FlClashVpnService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class AutoTestScheduler(
    private val context: Context,
    private val repository: SettingsRepository,
    private val pingEngine: PingEngine,
    private val apiClient: MihomoApiClient,
    private val onAutoSelected: (ProxyNode, Int) -> Unit,
    private val onStatusLog: (String) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private var watchdogJob: Job? = null
    private var networkRecoveryJob: Job? = null
    private val recoveryMutex = Mutex()
    private val manualSelectionVersion = AtomicInteger(0)

    private val proxyErrorTimestamps = ArrayDeque<Long>()
    private val failedNodeCooldownUntilMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastEmergencyScanMillis: Long = 0L

    @Volatile
    private var lastNodeSwitchMillis: Long = 0L

    @Volatile
    private var lastHealthyCheckMillis: Long = 0L

    @Volatile
    private var lastNoNetLogMillis: Long = 0L

    private val _lastAutoRunMillis = MutableStateFlow(0L)
    val lastAutoRunMillis: StateFlow<Long> = _lastAutoRunMillis.asStateFlow()

    private val _lastStatusText = MutableStateFlow(stringsFor(repository.appLanguage.value).autoStatusIdle)
    val lastStatusText: StateFlow<String> = _lastStatusText.asStateFlow()

    private fun s() = stringsFor(repository.appLanguage.value)

    fun notifyManualSelection() {
        manualSelectionVersion.incrementAndGet()
        markNodeSwitched()
    }

    private fun markNodeSwitched() {
        lastNodeSwitchMillis = System.currentTimeMillis()
        clearProxyErrors()
    }

    private fun clearProxyErrors() {
        synchronized(proxyErrorTimestamps) {
            proxyErrorTimestamps.clear()
        }
    }

    /**
     * Zero-traffic reactive drop detector fed directly by mihomo stdout lines.
     * Detects bursts of real PROXY dial errors (>= 3 within 15s) even when RU Bypass (DIRECT)
     * keeps OS TrafficStats RX counters non-zero, and even when screen is off.
     */
    fun onCoreLogLine(line: String) {
        if (!isProxyDialError(line)) return
        val cfg = repository.autoPingConfig.value
        if (!cfg.autoRecoverOnDrop) return
        if (!FlClashVpnService.runtimeState.value.isConnected) return
        if (pingEngine.isTesting.value) return
        if (!repository.isGroupAuto(repository.activeGroupId.value)) return

        val nowMs = System.currentTimeMillis()
        if (isWithinSwitchGracePeriod(lastNodeSwitchMillis, nowMs)) return
        if (isRecoveryCooldownActive(lastEmergencyScanMillis, nowMs)) return
        if (isHealthyCheckCooldownActive(lastHealthyCheckMillis, nowMs)) return

        val triggered = synchronized(proxyErrorTimestamps) {
            recordErrorBurst(proxyErrorTimestamps, nowMs)
        }
        if (triggered) {
            scope.launch {
                verifyAndRecoverIfNodeDead(
                    reason = "core proxy errors",
                    requiredStrikes = CORE_ERROR_STRIKES,
                    bypassCooldown = false
                )
            }
        }
    }

    fun startOrRestart(runImmediately: Boolean = false) {
        loopJob?.cancel()
        watchdogJob?.cancel()
        networkRecoveryJob?.cancel()

        val activeGroupId = repository.activeGroupId.value
        val isAutoGroup = repository.isGroupAuto(activeGroupId)
        if (!isAutoGroup) {
            _lastStatusText.value = s().autoStatusManual
            return
        }

        loopJob = scope.launch {
            var cycleCounter = 0
            if (runImmediately) {
                runBatterySmartCycle(forceFullScan = true)
            }
            while (isActive) {
                val currentGroupId = repository.activeGroupId.value
                if (!repository.isGroupAuto(currentGroupId)) break

                val currentCfg = repository.autoPingConfig.value
                val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isBatterySaver = powerManager?.isPowerSaveMode == true

                val baseMinutes = repository.getGroupAutoIntervalMinutes(currentGroupId).coerceAtLeast(1)
                val effectiveMinutes = if (currentCfg.respectBatterySaver && isBatterySaver) {
                    baseMinutes * 2
                } else {
                    baseMinutes
                }

                delay(effectiveMinutes * 60_000L)
                if (!repository.isGroupAuto(repository.activeGroupId.value)) break

                val isScreenOn = isScreenInteractive()
                if (currentCfg.pauseWhenScreenOff && !isScreenOn) {
                    _lastStatusText.value = s().autoStatusPausedScreenOff
                    continue
                }

                cycleCounter += 1
                runBatterySmartCycle(forceFullScan = (cycleCounter % 3 == 0))
            }
        }

        startSmartWatchdog()
    }

    /**
     * Passive zero-traffic stall detector:
     * Reads OS TrafficStats counters every 12s while screen is ON.
     * - Idle (tx == 0, rx == 0) or screen OFF -> sleeps, zero radio wakeups.
     * - Downloading (rx >= 1 KB) -> tunnel alive, skips ping completely.
     * - Stalled (tx >= 2 KB, rx < 1 KB) -> runs 3-strike confirmation on current node before triggering recovery.
     */
    private fun startSmartWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            var prevTx = safeTotalTxBytes()
            var prevRx = safeTotalRxBytes()

            while (isActive) {
                delay(WATCHDOG_POLL_INTERVAL_MS)
                val currentGroupId = repository.activeGroupId.value
                if (!repository.isGroupAuto(currentGroupId)) break

                val nowTx = safeTotalTxBytes()
                val nowRx = safeTotalRxBytes()
                val deltaTx = if (prevTx >= 0L && nowTx >= prevTx) nowTx - prevTx else 0L
                val deltaRx = if (prevRx >= 0L && nowRx >= prevRx) nowRx - prevRx else 0L
                prevTx = nowTx
                prevRx = nowRx

                val cfg = repository.autoPingConfig.value
                if (!cfg.autoRecoverOnDrop) continue
                if (!FlClashVpnService.runtimeState.value.isConnected) continue
                if (pingEngine.isTesting.value) continue
                if (!isScreenInteractive()) continue

                if (isTrafficStalled(deltaTx, deltaRx)) {
                    verifyAndRecoverIfNodeDead(
                        reason = "зависание трафика",
                        requiredStrikes = CONFIRM_STRIKES_REQUIRED,
                        bypassCooldown = false
                    )
                }
            }
        }
    }

    /**
     * Triggered by FlClashVpnService ConnectivityManager callback on transport switch (Wi-Fi <-> LTE)
     * or real network recovery after an outage >= 5s (micro-drops < 5s are ignored).
     */
    fun onNetworkRecovered(
        reason: String,
        lostDurationMs: Long,
        transportChanged: Boolean
    ) {
        val cfg = repository.autoPingConfig.value
        if (!cfg.autoRecoverOnDrop) return
        if (!repository.isGroupAuto(repository.activeGroupId.value)) return
        if (!shouldTriggerNetworkRecovery(lostDurationMs, transportChanged)) return

        networkRecoveryJob?.cancel()
        networkRecoveryJob = scope.launch {
            delay(NETWORK_RECOVER_DEBOUNCE_MS)
            if (!FlClashVpnService.runtimeState.value.isConnected) return@launch
            if (!repository.isGroupAuto(repository.activeGroupId.value)) return@launch
            if (!apiClient.isCoreAlive()) return@launch

            // Real network restoration can bypass previous outage cooldown
            val bypass = lostDurationMs >= NETWORK_LOSS_MIN_MS
            verifyAndRecoverIfNodeDead(
                reason = reason,
                requiredStrikes = NETWORK_SWITCH_STRIKES,
                bypassCooldown = bypass
            )
        }
    }

    private suspend fun verifyAndRecoverIfNodeDead(
        reason: String,
        requiredStrikes: Int,
        bypassCooldown: Boolean
    ) {
        recoveryMutex.withLock {
            val nowMs = System.currentTimeMillis()
            if (!bypassCooldown && isRecoveryCooldownActive(lastEmergencyScanMillis, nowMs)) return
            if (!bypassCooldown && isHealthyCheckCooldownActive(lastHealthyCheckMillis, nowMs)) return
            if (pingEngine.isTesting.value) return
            if (!FlClashVpnService.runtimeState.value.isConnected) return

            val targetGroupId = repository.activeGroupId.value
            if (!repository.isGroupAuto(targetGroupId)) return
            val targetNodes = repository.resolveNodesForGroup(targetGroupId)
            if (targetNodes.isEmpty()) return
            if (!apiClient.isCoreAlive()) return

            // Do not waste scans when device physically has no mobile/Wi-Fi network
            if (!hasUnderlyingInternet()) {
                if (nowMs - lastNoNetLogMillis >= 60_000L) {
                    lastNoNetLogMillis = nowMs
                    onStatusLog("[AUTO] Проверка пропущена ($reason): нет базовой сети (Wi-Fi/LTE)")
                }
                return
            }

            val startManualVer = manualSelectionVersion.get()
            val cfg = repository.autoPingConfig.value
            val currentId = repository.selectedNodeId.value
            val currentName = repository.selectedNodeName.value
            val currentNode = targetNodes.firstOrNull { it.id == currentId }
                ?: targetNodes.firstOrNull { it.name == currentName }

            if (currentNode != null) {
                val exactName = SingBoxConfigGenerator.resolveExactName(currentNode)
                var failures = 0
                for (attempt in 1..requiredStrikes) {
                    if (shouldAbortRecovery(startManualVer)) return
                    if (pingEngine.isTesting.value) return
                    if (!hasUnderlyingInternet()) return

                    val delayMs = apiClient.testProxyDelay(exactName, cfg.testUrl.trim().ifBlank { PingEngine.DEFAULT_TEST_URL }.let { if (it == "https://www.gstatic.com/generate_204") PingEngine.DEFAULT_TEST_URL else it }, cfg.timeoutMs)
                    if (PingEngine.isValidLatency(delayMs, cfg.timeoutMs)) {
                        // Node responded -> was only a micro-glitch or single bad host, enter short healthy cooldown
                        lastHealthyCheckMillis = System.currentTimeMillis()
                        clearProxyErrors()
                        return
                    }
                    failures += 1
                    if (attempt < requiredStrikes) {
                        delay(CONFIRM_RETRY_DELAY_MS)
                    }
                }
                if (failures < requiredStrikes) return
                failedNodeCooldownUntilMs[currentNode.id] = System.currentTimeMillis() + FAILED_NODE_COOLDOWN_MS
            }

            // Confirmed dead while underlying network is validated -> run verified recovery with top-3 fallback & bounded rescans
            lastEmergencyScanMillis = System.currentTimeMillis()
            onStatusLog("[AUTO] Node drop confirmed ($reason, $requiredStrikes/$requiredStrikes) — starting recovery")
            runVerifiedRecoveryLoop(startManualVer)
        }
    }

    /**
     * Two-stage verified recovery:
     * 1) Runs full group scan, then pre-verifies top-3 non-penalized candidates BEFORE switching
     *    live VPN traffic (zero dead-node settle delay).
     * 2) Only if none of top-3 responds (or 0 alive), checks underlying Wi-Fi/mobile network and retries
     *    up to MAX_RECOVERY_RESCANS (2) with backoff (10s -> 25s), then enters 2-minute cooldown.
     */
    private suspend fun runVerifiedRecoveryLoop(startManualVer: Int) {
        val totalAttempts = 1 + MAX_RECOVERY_RESCANS
        for (attempt in 0 until totalAttempts) {
            if (shouldAbortRecovery(startManualVer)) return
            if (!hasUnderlyingInternet()) {
                _lastStatusText.value = s().autoStatusNoBaseNet
                onStatusLog("[AUTO] Recovery stopped: no mobile/Wi-Fi network")
                return
            }

            val targetGroupId = repository.activeGroupId.value
            val targetNodes = repository.resolveNodesForGroup(targetGroupId)
            if (targetNodes.isEmpty()) return
            val cfg = repository.autoPingConfig.value

            val label = if (attempt == 0) {
                s().autoStatusRecovering
            } else {
                String.format(s().autoStatusRetry, attempt, MAX_RECOVERY_RESCANS)
            }
            _lastStatusText.value = label
            _lastAutoRunMillis.value = System.currentTimeMillis()

            val results = runFullScanAndAwait(targetNodes, cfg)
            if (shouldAbortRecovery(startManualVer)) return

            val ranked = rankAliveNodes(targetNodes, results, System.currentTimeMillis())
            if (ranked.isEmpty()) {
                lastEmergencyScanMillis = System.currentTimeMillis()
                _lastStatusText.value = s().autoStatusNoWorking
                onStatusLog("[AUTO] No servers responded — cooldown ${RECOVERY_COOLDOWN_MS / 1000}s")
                return
            }
            val candidates = ranked.take(POST_VERIFY_TOP_CANDIDATES)

            for ((idx, pair) in candidates.withIndex()) {
                val (candidate, _) = pair
                if (shouldAbortRecovery(startManualVer)) return
                if (!hasUnderlyingInternet()) return

                // Pre-verify candidate latency BEFORE switching live VPN traffic
                val exactName = SingBoxConfigGenerator.resolveExactName(candidate)
                val verifiedMs = apiClient.testProxyDelay(exactName, cfg.testUrl.trim().ifBlank { PingEngine.DEFAULT_TEST_URL }.let { if (it == "https://www.gstatic.com/generate_204") PingEngine.DEFAULT_TEST_URL else it }, cfg.timeoutMs)
                if (PingEngine.isValidLatency(verifiedMs, cfg.timeoutMs)) {
                    val ms = verifiedMs!!
                    failedNodeCooldownUntilMs.remove(candidate.id)
                    applySelectionAndWait(candidate, ms)
                    _lastStatusText.value = "${candidate.name} ($ms ${s().unitMs})"
                    onStatusLog("[AUTO] Recovered: ${candidate.name} (${verifiedMs} ms, candidate #${idx + 1})")
                    return
                } else {
                    failedNodeCooldownUntilMs[candidate.id] = System.currentTimeMillis() + FAILED_NODE_COOLDOWN_MS
                    onStatusLog("[AUTO] Candidate #${idx + 1} (${candidate.name}) failed pre-verification")
                }
            }

            if (attempt < MAX_RECOVERY_RESCANS) {
                if (!hasUnderlyingInternet()) {
                    _lastStatusText.value = s().autoStatusNoBaseNet
                    return
                }
                val backoffMs = backoffDelayForRetry(attempt)
                _lastStatusText.value = "${backoffMs / 1000}s..."
                onStatusLog("[AUTO] Top-${candidates.size} failed — retrying in ${backoffMs / 1000}s")
                delay(backoffMs)
            }
        }

        lastEmergencyScanMillis = System.currentTimeMillis()
        _lastStatusText.value = s().autoStatusNoWorking
        onStatusLog("[AUTO] Recovery attempts exhausted — cooldown ${RECOVERY_COOLDOWN_MS / 1000}s")
    }

    private suspend fun runFullScanAndAwait(
        nodes: List<ProxyNode>,
        cfg: com.flclash.nativevpn.model.AutoPingConfig
    ): Map<String, PingState> {
        val deferred = CompletableDeferred<Map<String, PingState>>()
        pingEngine.testNodesLive(nodes, cfg) { results ->
            deferred.complete(results)
        }
        return deferred.await()
    }

    private fun shouldAbortRecovery(startManualVer: Int): Boolean {
        if (!FlClashVpnService.runtimeState.value.isConnected) return true
        if (!repository.isGroupAuto(repository.activeGroupId.value)) return true
        if (manualSelectionVersion.get() != startManualVer) return true
        val cfg = repository.autoPingConfig.value
        if (!cfg.autoRecoverOnDrop) return true
        return false
    }

    private fun isScreenInteractive(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        return pm?.isInteractive != false
    }

    private fun hasUnderlyingInternet(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            if (networks.isEmpty()) return false
            networks.any { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@any false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrDefault(true)
    }

    private fun safeTotalTxBytes(): Long = runCatching {
        val v = TrafficStats.getTotalTxBytes()
        if (v == TrafficStats.UNSUPPORTED.toLong()) -1L else v
    }.getOrDefault(-1L)

    private fun safeTotalRxBytes(): Long = runCatching {
        val v = TrafficStats.getTotalRxBytes()
        if (v == TrafficStats.UNSUPPORTED.toLong()) -1L else v
    }.getOrDefault(-1L)

    fun markSelected(node: ProxyNode, latencyMs: Int) {
        _lastStatusText.value = "${node.name} ($latencyMs ${s().unitMs})"
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        clearProxyErrors()
        _lastStatusText.value = s().autoStatusStopped
    }

    private suspend fun runBatterySmartCycle(forceFullScan: Boolean) {
        val cfg = repository.autoPingConfig.value
        val targetGroupId = repository.activeGroupId.value
        if (!repository.isGroupAuto(targetGroupId)) return

        val targetNodes = repository.resolveNodesForGroup(targetGroupId)
        if (targetNodes.isEmpty()) return

        _lastAutoRunMillis.value = System.currentTimeMillis()

        if (cfg.smartCheckCurrentFirst && !forceFullScan) {
            val currentId = repository.selectedNodeId.value
            val currentName = repository.selectedNodeName.value
            val currentNode = targetNodes.firstOrNull { it.id == currentId }
                ?: targetNodes.firstOrNull { it.name == currentName }
            if (currentNode != null && apiClient.isCoreAlive()) {
                val delayMs = apiClient.testProxyDelay(
                    SingBoxConfigGenerator.resolveExactName(currentNode),
                    cfg.testUrl.trim().ifBlank { PingEngine.DEFAULT_TEST_URL }.let { if (it == "https://www.gstatic.com/generate_204") PingEngine.DEFAULT_TEST_URL else it },
                    cfg.timeoutMs
                )
                if (delayMs != null && delayMs in 1..cfg.goodLatencyThresholdMs) {
                    _lastStatusText.value = String.format(s().autoStatusOk, currentNode.name, delayMs)
                    onStatusLog("[AUTO] Current node ${currentNode.name} healthy (${delayMs} ms)")
                    return
                }
            }
        }

        _lastStatusText.value = String.format(s().autoStatusTesting, targetNodes.size)
        pingEngine.testNodesLive(targetNodes, cfg) { results ->
            selectBestNode(targetNodes, results, if (forceFullScan) 0 else cfg.toleranceMs)
        }
    }

    fun selectFastestFromCurrentResults(): Pair<ProxyNode, Int>? {
        val targetGroupId = repository.activeGroupId.value
        val activeNodes = repository.resolveNodesForGroup(targetGroupId)
        val results = pingEngine.pingStates.value
        val best = rankAliveNodes(activeNodes, results, System.currentTimeMillis()).firstOrNull() ?: return null

        applySelection(best.first, best.second)
        return best
    }

    private fun rankAliveNodes(
        nodes: List<ProxyNode>,
        results: Map<String, PingState>,
        nowMs: Long = System.currentTimeMillis()
    ): List<Pair<ProxyNode, Int>> = nodes.mapNotNull { node ->
        val state = results[node.id] as? PingState.Success ?: return@mapNotNull null
        node to state.latencyMs
    }.sortedWith(
        compareBy<Pair<ProxyNode, Int>> { (node, _) ->
            val cooldownUntil = failedNodeCooldownUntilMs[node.id] ?: 0L
            if (cooldownUntil > nowMs) 1 else 0
        }.thenBy { it.second }.thenBy { it.first.name.lowercase() }
    )

    private fun selectBestNode(
        nodes: List<ProxyNode>,
        results: Map<String, PingState>,
        toleranceMs: Int
    ) {
        val ranked = rankAliveNodes(nodes, results, System.currentTimeMillis())
        val best = ranked.firstOrNull() ?: run {
            _lastStatusText.value = s().autoStatusNoWorking
            return
        }
        val currentId = repository.selectedNodeId.value
        val currentName = repository.selectedNodeName.value
        val currentNode = nodes.firstOrNull { it.id == currentId }
            ?: nodes.firstOrNull { it.name == currentName }
        val currentLatency = currentNode?.let { (results[it.id] as? PingState.Success)?.latencyMs }

        if (shouldSwitchWithTolerance(currentNode?.id, currentLatency, best.first.id, best.second, toleranceMs)) {
            applySelection(best.first, best.second)
            _lastStatusText.value = "${best.first.name} (${best.second} ${s().unitMs})"
        } else if (currentNode != null && currentLatency != null) {
            _lastStatusText.value = "${currentNode.name} ($currentLatency ${s().unitMs})"
        } else {
            _lastStatusText.value = "${best.first.name} (${best.second} ${s().unitMs})"
        }
    }

    private suspend fun applySelectionAndWait(node: ProxyNode, latencyMs: Int) {
        markNodeSwitched()
        repository.setSelectedNode(node)
        if (apiClient.isCoreAlive()) {
            val exactName = SingBoxConfigGenerator.resolveExactName(node)
            val ok = apiClient.selectProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME, exactName)
            apiClient.selectProxy("GLOBAL", exactName)
            if (repository.autoPingConfig.value.closeConnectionsOnSwitch) {
                apiClient.closeAllConnections()
            }
            val actual = apiClient.getSelectedProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME)
            onStatusLog("[AUTO] Selected node: $exactName (ok=$ok, core=${actual ?: "-"})")
        }
        onAutoSelected(node, latencyMs)
    }

    private fun applySelection(node: ProxyNode, latencyMs: Int) {
        markNodeSwitched()
        repository.setSelectedNode(node)
        scope.launch {
            if (apiClient.isCoreAlive()) {
                val exactName = SingBoxConfigGenerator.resolveExactName(node)
                val ok = apiClient.selectProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME, exactName)
                apiClient.selectProxy("GLOBAL", exactName)
                if (repository.autoPingConfig.value.closeConnectionsOnSwitch) {
                    apiClient.closeAllConnections()
                }
                val actual = apiClient.getSelectedProxy(SingBoxConfigGenerator.MAIN_GROUP_NAME)
                onStatusLog("[AUTO] Selected node: $exactName (ok=$ok, core=${actual ?: "-"})")
            }
        }
        onAutoSelected(node, latencyMs)
    }

    companion object {
        const val WATCHDOG_POLL_INTERVAL_MS = 12_000L
        const val STALL_MIN_TX_BYTES = 2_048L
        const val STALL_MAX_RX_BYTES = 1_024L
        const val CONFIRM_STRIKES_REQUIRED = 3
        const val CORE_ERROR_STRIKES = 2
        const val NETWORK_SWITCH_STRIKES = 2
        const val CONFIRM_RETRY_DELAY_MS = 3_500L
        const val POST_VERIFY_SETTLE_MS = 1_500L
        const val POST_VERIFY_TOP_CANDIDATES = 3
        const val MAX_RECOVERY_RESCANS = 2
        const val RECOVERY_COOLDOWN_MS = 120_000L
        const val HEALTHY_CHECK_COOLDOWN_MS = 45_000L
        const val FAILED_NODE_COOLDOWN_MS = 600_000L
        const val NODE_SWITCH_GRACE_MS = 6_000L
        const val PROXY_ERROR_WINDOW_MS = 15_000L
        const val PROXY_ERROR_BURST_COUNT = 3
        const val NETWORK_LOSS_MIN_MS = 5_000L
        const val NETWORK_RECOVER_DEBOUNCE_MS = 3_000L

        fun shouldSwitchWithTolerance(
            currentNodeId: String?,
            currentLatencyMs: Int?,
            bestNodeId: String,
            bestLatencyMs: Int,
            toleranceMs: Int
        ): Boolean {
            if (currentNodeId == null || currentLatencyMs == null) return true
            if (currentNodeId == bestNodeId) return false
            return (currentLatencyMs - bestLatencyMs) > toleranceMs.coerceAtLeast(0)
        }

        private val RECOVERY_BACKOFF_MS = longArrayOf(10_000L, 25_000L)
        private val REAL_DIAL_ERROR_MARKERS = listOf(
            "connect error",
            "i/o timeout",
            "context deadline exceeded",
            "connection reset",
            "eof",
            "no route to host",
            "network is unreachable",
            "broken pipe"
        )

        fun backoffDelayForRetry(retryIndex: Int): Long =
            RECOVERY_BACKOFF_MS[retryIndex.coerceIn(0, RECOVERY_BACKOFF_MS.lastIndex)]

        fun isTrafficStalled(deltaTxBytes: Long, deltaRxBytes: Long): Boolean =
            deltaTxBytes >= STALL_MIN_TX_BYTES && deltaRxBytes < STALL_MAX_RX_BYTES

        fun shouldTriggerNetworkRecovery(lostDurationMs: Long, transportChanged: Boolean): Boolean =
            transportChanged || lostDurationMs >= NETWORK_LOSS_MIN_MS

        fun isRecoveryCooldownActive(lastRecoveryMs: Long, nowMs: Long): Boolean =
            lastRecoveryMs > 0L && (nowMs - lastRecoveryMs) in 0L until RECOVERY_COOLDOWN_MS

        fun isHealthyCheckCooldownActive(lastHealthyMs: Long, nowMs: Long): Boolean =
            lastHealthyMs > 0L && (nowMs - lastHealthyMs) in 0L until HEALTHY_CHECK_COOLDOWN_MS

        fun isWithinSwitchGracePeriod(lastSwitchMs: Long, nowMs: Long): Boolean =
            lastSwitchMs > 0L && (nowMs - lastSwitchMs) in 0L until NODE_SWITCH_GRACE_MS

        fun isProxyDialError(line: String): Boolean {
            val lower = line.lowercase()
            if (lower.contains("dial direct") || lower.contains("outbound/direct")) return false
            if (lower.contains("context canceled") || lower.contains("closed network connection")) return false
            val isMihomoProxyErr = line.contains("dial PROXY") && line.contains("error:")
            val isSingBoxProxyErr = (lower.contains("outbound/") || lower.contains("connection to ")) &&
                (lower.contains("error") || lower.contains("failed"))
            if (!isMihomoProxyErr && !isSingBoxProxyErr) return false
            return REAL_DIAL_ERROR_MARKERS.any { lower.contains(it) }
        }

        fun recordErrorBurst(timestamps: ArrayDeque<Long>, nowMs: Long): Boolean {
            while (timestamps.isNotEmpty() && nowMs - timestamps.first() > PROXY_ERROR_WINDOW_MS) {
                timestamps.removeFirst()
            }
            timestamps.addLast(nowMs)
            return if (timestamps.size >= PROXY_ERROR_BURST_COUNT) {
                timestamps.clear()
                true
            } else {
                false
            }
        }
    }
}
