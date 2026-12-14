package com.flclash.nativevpn.core

import com.flclash.nativevpn.data.SettingsRepository
import com.flclash.nativevpn.model.AutoPingConfig
import com.flclash.nativevpn.model.CoreEngineMode
import com.flclash.nativevpn.model.PingState
import com.flclash.nativevpn.model.ProxyNode
import com.flclash.nativevpn.vpn.FlClashVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class PingEngine(
    private val apiClient: MihomoApiClient,
    private val processManager: SingBoxManager,
    private val repository: SettingsRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    private val _pingStates = MutableStateFlow<Map<String, PingState>>(emptyMap())
    val pingStates: StateFlow<Map<String, PingState>> = _pingStates.asStateFlow()

    private val _isTesting = MutableStateFlow(false)
    val isTesting: StateFlow<Boolean> = _isTesting.asStateFlow()

    private val _completedCount = MutableStateFlow(0)
    val completedCount: StateFlow<Int> = _completedCount.asStateFlow()

    private val _totalCount = MutableStateFlow(0)
    val totalCount: StateFlow<Int> = _totalCount.asStateFlow()

    private val _finishedVersion = MutableStateFlow(0)
    val finishedVersion: StateFlow<Int> = _finishedVersion.asStateFlow()

    fun testNodesLive(
        nodes: List<ProxyNode>,
        config: AutoPingConfig,
        onComplete: ((Map<String, PingState>) -> Unit)? = null
    ) {
        activeJob?.cancel()
        if (nodes.isEmpty()) {
            onComplete?.invoke(emptyMap())
            return
        }

        activeJob = scope.launch {
            _isTesting.value = true
            _completedCount.value = 0
            var startedTempCore = false
            var uiFlusher: Job? = null

            try {
                val previousStates = _pingStates.value
                val uniqueNodes = orderNodesForSmartQueue(
                    nodes.distinctBy { SingBoxConfigGenerator.resolveExactName(it) },
                    previousStates
                )
                _totalCount.value = uniqueNodes.size

                val liveMap = ConcurrentHashMap<String, PingState>(previousStates)
                for (node in nodes) {
                    liveMap[node.id] = PingState.Testing
                }
                _pingStates.value = HashMap(liveMap)

                // Ensure sing-box core is running for real HTTPS 204 URLTest (headless mode when VPN is off)
                var coreAlive = apiClient.isCoreAlive()
                if (!coreAlive && processManager.isLibboxAvailable()) {
                    val configJson = SingBoxConfigGenerator.generate(
                        allNodes = repository.nodes.value,
                        customGroups = repository.customGroups.value,
                        activeGroupId = repository.activeGroupId.value,
                        routing = repository.routingConfig.value,
                        autoPing = config,
                        repository = repository,
                        includeTun = false
                    )
                    if (processManager.startOrReload(configJson = configJson, vpnService = null)) {
                        startedTempCore = true
                        repeat(15) {
                            if (apiClient.isCoreAlive()) {
                                coreAlive = true
                                return@repeat
                            }
                            delay(150)
                        }
                    }
                }

                val testUrl = config.testUrl.trim().ifBlank { DEFAULT_TEST_URL }.let { if (it == "https://www.gstatic.com/generate_204") DEFAULT_TEST_URL else it }
                val timeoutMs = config.timeoutMs.coerceIn(3000, 8000)
                val allNodesByExactName = repository.nodes.value.groupBy { SingBoxConfigGenerator.resolveExactName(it) }
                val activeGroupId = repository.activeGroupId.value
                val customGroupName = repository.customGroups.value
                    .firstOrNull { it.id == activeGroupId }
                    ?.name?.trim()?.takeIf { it.isNotEmpty() }

                // Fast path: native Go batch delay test ONLY when group size <= 150 (avoids LTE NAT saturation)
                val batchGroupName = when {
                    customGroupName != null && uniqueNodes.size in 4..150 -> customGroupName
                    customGroupName == null && uniqueNodes.size in 4..150 && uniqueNodes.size == allNodesByExactName.size ->
                        SingBoxConfigGenerator.MAIN_GROUP_NAME
                    else -> null
                }
                val batchResults = if (coreAlive && batchGroupName != null) {
                    apiClient.testGroupDelay(batchGroupName, testUrl, timeoutMs)
                } else {
                    null
                }

                if (batchResults != null && batchResults.isNotEmpty()) {
                    for (node in uniqueNodes) {
                        val exactName = SingBoxConfigGenerator.resolveExactName(node)
                        val latency = batchResults[exactName]
                        val state = if (isValidLatency(latency, timeoutMs)) {
                            PingState.Success(latency!!)
                        } else {
                            PingState.Timeout
                        }
                        liveMap[node.id] = state
                        allNodesByExactName[exactName]?.forEach { sibling ->
                            liveMap[sibling.id] = state
                        }
                    }
                } else {
                    // Bounded concurrent per-node checks (24 slots for large lists prevents mobile LTE/NAT saturation)
                    val concurrency = when {
                        !coreAlive -> config.maxConcurrency.coerceIn(8, 24)
                        uniqueNodes.size > 150 -> LTE_SAFE_CONCURRENCY
                        else -> SAFE_FAST_CONCURRENCY
                    }
                    val semaphore = Semaphore(concurrency)
                    val doneCounter = AtomicInteger(0)

                    uiFlusher = launch {
                        while (isActive) {
                            delay(180)
                            _pingStates.value = HashMap(liveMap)
                            _completedCount.value = doneCounter.get()
                        }
                    }

                    val jobs = uniqueNodes.map { node ->
                        async {
                            semaphore.withPermit {
                                val exactName = SingBoxConfigGenerator.resolveExactName(node)
                                var latency = if (coreAlive) {
                                    apiClient.testProxyDelay(exactName, testUrl, timeoutMs)
                                } else {
                                    measureTcpPing(node.server, node.port, timeoutMs)
                                }
                                if (!isValidLatency(latency, timeoutMs) && coreAlive && previousStates[node.id] is PingState.Success) {
                                    latency = apiClient.testProxyDelay(exactName, testUrl, timeoutMs)
                                }
                                val state = if (isValidLatency(latency, timeoutMs)) {
                                    PingState.Success(latency!!)
                                } else {
                                    PingState.Timeout
                                }
                                liveMap[node.id] = state
                                allNodesByExactName[exactName]?.forEach { sibling ->
                                    liveMap[sibling.id] = state
                                }
                                doneCounter.incrementAndGet()
                            }
                        }
                    }
                    jobs.awaitAll()
                    uiFlusher.cancel()
                }

                val finalSnapshot = HashMap(liveMap)
                _pingStates.value = finalSnapshot
                _completedCount.value = uniqueNodes.size
                _finishedVersion.value += 1
                onComplete?.invoke(finalSnapshot)
            } finally {
                uiFlusher?.cancel()
                val vpnState = FlClashVpnService.runtimeState.value
                if (startedTempCore && !vpnState.isConnected && vpnState.engineMode == CoreEngineMode.STOPPED) {
                    processManager.stopAll()
                }
                _isTesting.value = false
            }
        }
    }

    fun testSingleNode(node: ProxyNode, config: AutoPingConfig) {
        scope.launch {
            _pingStates.update { it + (node.id to PingState.Testing) }
            val coreAlive = apiClient.isCoreAlive()
            val testUrl = config.testUrl.trim().ifBlank { DEFAULT_TEST_URL }.let { if (it == "https://www.gstatic.com/generate_204") DEFAULT_TEST_URL else it }
            val timeoutMs = config.timeoutMs.coerceIn(3000, 8000)
            val exactName = SingBoxConfigGenerator.resolveExactName(node)
            val latency = if (coreAlive) {
                apiClient.testProxyDelay(exactName, testUrl, timeoutMs)
            } else {
                measureTcpPing(node.server, node.port, timeoutMs)
            }
            val result = if (isValidLatency(latency, timeoutMs)) PingState.Success(latency!!) else PingState.Timeout
            val siblings = repository.nodes.value.filter { SingBoxConfigGenerator.resolveExactName(it) == exactName }
            _pingStates.update { current ->
                val updated = current.toMutableMap()
                updated[node.id] = result
                siblings.forEach { updated[it.id] = result }
                updated
            }
        }
    }

    fun cancelTest() {
        activeJob?.cancel()
        _isTesting.value = false
    }

    private suspend fun measureTcpPing(host: String, port: Int, timeoutMs: Int): Int? =
        withContext(Dispatchers.IO) {
            runCatching {
                val start = System.currentTimeMillis()
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(host, port), timeoutMs.coerceIn(500, 3500))
                }
                (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
            }.getOrNull()
        }

    companion object {
        const val SAFE_FAST_CONCURRENCY = 64
        const val LTE_SAFE_CONCURRENCY = 8
        const val DEFAULT_TIMEOUT_MS = 5000
        const val DEFAULT_TEST_URL = "http://www.gstatic.com/generate_204"

        fun isValidLatency(latencyMs: Int?, timeoutMs: Int): Boolean =
            latencyMs != null && latencyMs in 1 until timeoutMs

        /**
         * Smart queue order: previously working nodes run first (fastest first) so live results
         * refresh in <1s, while previously timed-out nodes run at the tail.
         */
        fun orderNodesForSmartQueue(
            nodes: List<ProxyNode>,
            previousStates: Map<String, PingState>
        ): List<ProxyNode> {
            if (previousStates.isEmpty()) return nodes
            return nodes.sortedWith(
                compareBy<ProxyNode> { node ->
                    when (previousStates[node.id]) {
                        is PingState.Success -> 0
                        is PingState.Idle, is PingState.Testing, null -> 1
                        is PingState.Timeout -> 2
                    }
                }.thenBy { node ->
                    (previousStates[node.id] as? PingState.Success)?.latencyMs ?: Int.MAX_VALUE
                }
            )
        }

        fun sortNodesByLivePing(
            nodes: List<ProxyNode>,
            pingStates: Map<String, PingState>,
            sortEnabled: Boolean
        ): List<ProxyNode> {
            if (!sortEnabled) return nodes
            return nodes.sortedWith(
                compareBy<ProxyNode> { node ->
                    when (val state = pingStates[node.id]) {
                        is PingState.Success -> 0
                        is PingState.Testing -> 1
                        is PingState.Idle, null -> 2
                        is PingState.Timeout -> 3
                    }
                }.thenBy { node ->
                    when (val state = pingStates[node.id]) {
                        is PingState.Success -> state.latencyMs
                        else -> Int.MAX_VALUE
                    }
                }.thenBy { it.name.lowercase() }
            )
        }
    }
}
