package com.flclash.nativevpn.core

import android.content.Context
import android.net.VpnService
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.SystemProxyStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Single-process sing-box (libbox v1.14.x) lifecycle manager.
 * Replaces external libmihomo.so ProcessBuilder + hev-socks5-tunnel with in-process native TUN.
 */
class SingBoxManager(private val context: Context) {

    @Volatile var onCoreLogLine: ((String) -> Unit)? = null
    @Volatile var onCoreExited: ((Int) -> Unit)? = null

    private val lock = Any()
    private var isSetupDone = false
    private var commandServer: CommandServer? = null
    private var activePlatform: SingBoxPlatformInterface? = null
    private var currentVpnBound: Boolean = false

    private val logBuffer = ArrayDeque<String>(80)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    val workDir: File
        get() = File(context.filesDir, "singbox").apply { mkdirs() }

    val configFile: File
        get() = File(workDir, "config.json")

    private val tempDir: File
        get() = File(context.cacheDir, "singbox_tmp").apply { mkdirs() }

    fun isLibboxAvailable(): Boolean = runCatching {
        Libbox.version()
        true
    }.getOrDefault(false)

    fun getCoreVersion(): String = runCatching {
        Libbox.version()
    }.getOrDefault("unknown")

    fun writeConfig(jsonContent: String): File {
        configFile.writeText(jsonContent, Charsets.UTF_8)
        return configFile
    }

    val rulesetDir: File
        get() = File(workDir, "ruleset").apply { mkdirs() }

    fun ensureBundledRulesets() {
        val targetDir = rulesetDir
        val files = listOf("ads.srs", "ru-domain.srs", "ru-ip.srs")
        for (name in files) {
            val dst = File(targetDir, name)
            if (dst.exists() && dst.length() > 100L) continue
            runCatching {
                context.assets.open("ruleset/$name").use { input ->
                    dst.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    private fun ensureSetup() {
        ensureBundledRulesets()
        if (isSetupDone) return
        val options = SetupOptions().apply {
            basePath = workDir.absolutePath
            workingPath = workDir.absolutePath
            tempPath = tempDir.absolutePath
            fixAndroidStack = true
            logMaxLines = 120
            oomKillerEnabled = true
            oomMemoryLimit = 128L * 1024L * 1024L
        }
        Libbox.setup(options)
        isSetupDone = true
        appendLog("[CORE] libbox initialized (sing-box ${getCoreVersion()})")
    }

    /**
     * Starts or reloads sing-box in-process.
     * Pass [vpnService] for full native TUN mode, or null for headless ping-only mode.
     */
    fun startOrReload(
        configJson: String,
        vpnService: VpnService? = null,
        includePackages: List<String> = emptyList(),
        excludePackages: List<String> = emptyList()
    ): Boolean = synchronized(lock) {
        writeConfig(configJson)
        return@synchronized runCatching {
            ensureSetup()

            val wantVpnBound = vpnService != null
            if (commandServer == null || currentVpnBound != wantVpnBound) {
                closeServerLocked()
                val platform = SingBoxPlatformInterface(
                    context = context,
                    vpnService = vpnService,
                    onLog = { line -> appendLog(line) }
                )
                val handler = object : CommandServerHandler {
                    override fun serviceStop() {
                        appendLog("[CORE] serviceStop requested by libbox")
                    }

                    override fun serviceReload() {
                        appendLog("[CORE] serviceReload requested by libbox")
                    }

                    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus()

                    override fun setSystemProxyEnabled(enabled: Boolean) {}

                    override fun triggerNativeCrash() {}

                    override fun writeDebugMessage(message: String?) {
                        if (!message.isNullOrBlank()) {
                            appendLog("[sing-box] $message")
                            runCatching { onCoreLogLine?.invoke(message) }
                        }
                    }

                    override fun connectSSHAgent(): Int = -1
                }
                val server = Libbox.newCommandServer(handler, platform)
                server.start()
                commandServer = server
                activePlatform = platform
                currentVpnBound = wantVpnBound
            }

            val overrideOptions = OverrideOptions().apply {
                autoRedirect = false
                if (includePackages.isNotEmpty()) {
                    includePackage = SimpleStringIterator(includePackages)
                }
                if (excludePackages.isNotEmpty()) {
                    excludePackage = SimpleStringIterator(excludePackages)
                }
            }

            commandServer!!.startOrReloadService(configJson, overrideOptions)
            val modeLabel = if (wantVpnBound) "Full Native TUN" else "Headless Ping"
            appendLog("[CORE] sing-box started ($modeLabel, clash-api ${SingBoxConfigGenerator.CONTROLLER_PORT})")
            true
        }.onFailure { err ->
            appendLog("[ERROR] sing-box start/reload failed: ${err.message}")
            closeServerLocked()
        }.getOrDefault(false)
    }

    fun resetNetwork() {
        synchronized(lock) {
            runCatching { commandServer?.resetNetwork() }
        }
    }

    fun pause() {
        synchronized(lock) {
            runCatching { commandServer?.pause() }
        }
    }

    fun wake() {
        synchronized(lock) {
            runCatching { commandServer?.wake() }
        }
    }

    fun stopAll() {
        synchronized(lock) {
            closeServerLocked()
            appendLog("[CORE] sing-box core stopped")
        }
    }

    private fun closeServerLocked() {
        runCatching { commandServer?.closeService() }
        runCatching { commandServer?.close() }
        commandServer = null
        runCatching { activePlatform?.closeTun() }
        activePlatform = null
        currentVpnBound = false
    }

    fun appendLog(line: String) {
        synchronized(logBuffer) {
            if (logBuffer.size >= 80) logBuffer.removeFirst()
            logBuffer.addLast(line)
            if (_logs.subscriptionCount.value > 0) {
                _logs.value = logBuffer.toList()
            }
        }
    }

    fun syncLogsToFlow() {
        synchronized(logBuffer) {
            _logs.value = logBuffer.toList()
        }
    }

    fun getLogsSnapshot(): List<String> = synchronized(logBuffer) {
        logBuffer.toList()
    }

    fun clearLogs() {
        synchronized(logBuffer) {
            logBuffer.clear()
            _logs.value = emptyList()
        }
    }
}
