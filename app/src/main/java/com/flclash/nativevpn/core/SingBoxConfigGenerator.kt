package com.flclash.nativevpn.core

import com.flclash.nativevpn.data.SettingsRepository
import com.flclash.nativevpn.data.SubscriptionParser
import com.flclash.nativevpn.model.AutoPingConfig
import com.flclash.nativevpn.model.CustomProxyGroup
import com.flclash.nativevpn.model.GeminiBypassMode
import com.flclash.nativevpn.model.ProxyNode
import com.flclash.nativevpn.model.RoutingConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.net.URI

object SingBoxConfigGenerator {

    const val MIXED_PORT = 17890
    const val CONTROLLER_HOST = "127.0.0.1"
    const val CONTROLLER_PORT = 19090
    const val MAIN_GROUP_NAME = "PROXY"
    const val GLOBAL_GROUP_NAME = "GLOBAL"
    const val AUTO_GROUP_NAME = "AUTO-FASTEST"
    const val GEMINI_GROUP_NAME = "GEMINI"
    const val DIRECT_TAG = "DIRECT"

    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val GEMINI_DOMAINS = listOf(
        "gemini.google.com",
        "generativelanguage.googleapis.com",
        "aistudio.google.com",
        "makersuite.google.com",
        "alkalimakersuite-pa.clients6.google.com",
        "geller-pa.googleapis.com",
        "proactivebackend-pa.googleapis.com",
        "assistant-s3-pa.googleapis.com",
        "bard.google.com",
        "deepmind.com",
        "deepmind.google",
        "notebooklm.google.com",
        "notebooklm.google",
        "aisandbox-pa.googleapis.com",
        "robinfrontend-pa.googleapis.com",
        "waa-pa.googleapis.com",
        "ai.google.dev",
        "signaler-pa.clients6.google.com",
        "clients6.google.com",
        "ogs.google.com"
    )

    private val BUILTIN_AD_DOMAINS = listOf(
        "adservice.google.com",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "pagead2.googlesyndication.com",
        "an.yandex.ru",
        "mc.yandex.ru",
        "appmetrica.yandex.ru",
        "ads.vk.com",
        "top-fwz1.mail.ru",
        "ad.mail.ru",
        "ads.tiktok.com",
        "analytics.tiktok.com",
        "graph.instagram.com"
    )

    private val BUILTIN_RU_SUFFIXES = listOf(
        "ru",
        "su",
        "xn--p1ai",
        "gosuslugi.ru",
        "sberbank.ru",
        "tbank.ru",
        "vk.com",
        "vk.me",
        "yandex.ru",
        "ya.ru",
        "ozon.ru",
        "wildberries.ru",
        "avito.ru",
        "kinopoisk.ru",
        "2gis.ru",
        "mail.ru",
        "dzen.ru",
        "rutube.ru"
    )

    private val RESERVED_TAGS = setOf(
        MAIN_GROUP_NAME,
        GLOBAL_GROUP_NAME,
        GEMINI_GROUP_NAME,
        DIRECT_TAG,
        "direct",
        "block",
        "dns-out"
    )

    @Volatile
    private var lastIdToExactName: Map<String, String> = emptyMap()

    fun resolveExactName(node: ProxyNode): String =
        lastIdToExactName[node.id] ?: sanitizeName(node.name, node.server, node.port)

    fun resolveExactNameByIdOrName(
        selectedId: String?,
        rawName: String?,
        allNodes: List<ProxyNode>
    ): String? {
        if (!selectedId.isNullOrBlank()) {
            lastIdToExactName[selectedId]?.let { return it }
            allNodes.firstOrNull { it.id == selectedId }?.let { return resolveExactName(it) }
        }
        if (!rawName.isNullOrBlank()) {
            allNodes.firstOrNull { it.name == rawName }?.let { return resolveExactName(it) }
            return rawName.replace("\r", " ").replace("\n", " ").replace("\t", " ").replace("\"", "'").trim()
        }
        return null
    }

    private fun sanitizeName(name: String, server: String, port: Int): String =
        name.replace("\r", " ")
            .replace("\n", " ")
            .replace("\t", " ")
            .replace("\"", "'")
            .trim()
            .ifBlank { "$server:$port" }

    private data class ConvertedNode(
        val tag: String,
        val jsonObject: JsonObject,
        val isEndpoint: Boolean
    )

    private fun normalizeNodes(nodes: List<ProxyNode>): Pair<List<ConvertedNode>, Map<String, String>> {
        val yaml = SubscriptionParser.createStringPreservingYaml()
        val seenNames = HashSet<String>(RESERVED_TAGS)
        val result = ArrayList<ConvertedNode>(nodes.size)
        val idToExactName = HashMap<String, String>(nodes.size)

        for (node in nodes) {
            var candidate = sanitizeName(node.name, node.server, node.port)
            if (candidate in seenNames) {
                var idx = 2
                while ("$candidate #$idx" in seenNames) idx++
                candidate = "$candidate #$idx"
            }

            val converted = convertNode(node, candidate, yaml) ?: continue
            seenNames.add(candidate)
            result.add(converted)
            idToExactName[node.id] = candidate
        }
        val validTags = result.mapTo(HashSet(result.size + 1)) { it.tag }.apply { add(DIRECT_TAG) }
        val sanitizedResult = result.map { node ->
            val rawDetour = (node.jsonObject["detour"] as? JsonPrimitive)?.content?.trim()
            if (rawDetour.isNullOrEmpty()) {
                node
            } else {
                val resolvedDetour = when {
                    rawDetour in validTags -> rawDetour
                    sanitizeName(rawDetour, "", 0) in validTags -> sanitizeName(rawDetour, "", 0)
                    else -> null
                }
                if (resolvedDetour == rawDetour) {
                    node
                } else {
                    val updated = buildJsonObject {
                        for ((k, v) in node.jsonObject) {
                            if (k == "detour") {
                                if (resolvedDetour != null) put("detour", resolvedDetour)
                            } else {
                                put(k, v)
                            }
                        }
                    }
                    node.copy(jsonObject = updated)
                }
            }
        }
        return sanitizedResult to idToExactName
    }

    fun generate(
        allNodes: List<ProxyNode>,
        customGroups: List<CustomProxyGroup>,
        activeGroupId: String,
        routing: RoutingConfig,
        autoPing: AutoPingConfig,
        repository: SettingsRepository,
        includeTun: Boolean = true,
        rulesetDir: File? = null
    ): String {
        val (convertedNodes, idToExactName) = normalizeNodes(allNodes)
        lastIdToExactName = idToExactName

        val allExactNames = convertedNodes.map { it.tag }
        val validNamesSet = allExactNames.toHashSet()

        val savedExact = resolveExactNameByIdOrName(
            selectedId = repository.selectedNodeId.value,
            rawName = repository.selectedNodeName.value,
            allNodes = allNodes
        )?.takeIf { it in validNamesSet }

        val validCustomGroups = customGroups.mapNotNull { group ->
            val names = repository.resolveNodesForCustomGroup(group, allNodes)
                .mapNotNull { idToExactName[it.id] }
                .filter { it in validNamesSet }
            if (names.isEmpty()) null else group.name.trim() to names
        }.filter {
            it.first.isNotEmpty() &&
                it.first !in validNamesSet &&
                it.first !in RESERVED_TAGS
        }

        val config = buildSingBoxConfigJson(
            convertedNodes = convertedNodes,
            allExactNames = allExactNames,
            savedExact = savedExact,
            validCustomGroups = validCustomGroups,
            routing = routing,
            includeTun = includeTun,
            rulesetDir = rulesetDir
        )
        return prettyJson.encodeToString(JsonObject.serializer(), config)
    }

    /**
     * Pure testable config builder (no Android Context / SettingsRepository dependency).
     */
    fun generateFromNodes(
        allNodes: List<ProxyNode>,
        routing: RoutingConfig,
        selectedExactName: String? = null,
        includeTun: Boolean = true
    ): String {
        val (convertedNodes, idToExactName) = normalizeNodes(allNodes)
        lastIdToExactName = idToExactName
        val allExactNames = convertedNodes.map { it.tag }
        val saved = selectedExactName?.takeIf { it in allExactNames }
        val config = buildSingBoxConfigJson(
            convertedNodes = convertedNodes,
            allExactNames = allExactNames,
            savedExact = saved,
            validCustomGroups = emptyList(),
            routing = routing,
            includeTun = includeTun
        )
        return prettyJson.encodeToString(JsonObject.serializer(), config)
    }

    private fun buildSingBoxConfigJson(
        convertedNodes: List<ConvertedNode>,
        allExactNames: List<String>,
        savedExact: String?,
        validCustomGroups: List<Pair<String, List<String>>>,
        routing: RoutingConfig,
        includeTun: Boolean,
        rulesetDir: File? = null
    ): JsonObject {
        val directDns = routing.directDns.ifBlank { "77.88.8.8" }
        val remoteDns = routing.remoteDns.ifBlank { "https://1.1.1.1/dns-query" }
        val customGeminiDns = routing.geminiCustomDns.ifBlank { "https://dns.comss.one/dns-query" }

        val proxyOutbounds = convertedNodes.filter { !it.isEndpoint }
        val endpoints = convertedNodes.filter { it.isEndpoint }

        val orderedMainList = buildList {
            if (savedExact != null) add(savedExact)
            for (name in allExactNames) {
                if (name != savedExact) add(name)
            }
            add(DIRECT_TAG)
        }

        return buildJsonObject {
            putJsonObject("log") {
                put("level", "warn")
                put("timestamp", true)
            }

            // sing-box 1.12+ / 1.14+ typed DNS configuration using Android LocalDNSTransport
            val useLocalForDirect = directDns == "77.88.8.8" || directDns == "udp://77.88.8.8" || directDns.equals("local", ignoreCase = true)
            val directDnsTag = if (useLocalForDirect) "dns-local" else "dns-direct"
            val effectiveRemoteDns = if (remoteDns.equals("https://1.1.1.1/dns-query", ignoreCase = true)) {
                "tcp://1.1.1.1"
            } else {
                remoteDns
            }
            putJsonObject("dns") {
                putJsonArray("servers") {
                    add(buildJsonObject {
                        put("tag", "dns-local")
                        put("type", "local")
                    })
                    add(buildDnsServerJson("dns-remote", effectiveRemoteDns, detour = MAIN_GROUP_NAME))
                    if (!useLocalForDirect) {
                        add(buildDnsServerJson("dns-direct", directDns, detour = null))
                    }
                    if (routing.geminiBypassEnabled && routing.geminiBypassMode == GeminiBypassMode.CUSTOM_DNS) {
                        add(buildDnsServerJson("dns-gemini", customGeminiDns, detour = null))
                    }
                }
                putJsonArray("rules") {
                    if (routing.geminiBypassEnabled && routing.geminiBypassMode == GeminiBypassMode.CUSTOM_DNS) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                GEMINI_DOMAINS.forEach { add(JsonPrimitive(it)) }
                            }
                            put("server", "dns-gemini")
                        })
                    }
                    val hasAdsRuleSet = includeTun && routing.useRuleProviders && routing.adBlockEnabled &&
                        (rulesetDir == null || File(rulesetDir, "ads.srs").let { it.exists() && it.length() > 100L })
                    if (hasAdsRuleSet) {
                        add(buildJsonObject {
                            putJsonArray("rule_set") { add(JsonPrimitive("ads")) }
                            put("action", "reject")
                        })
                    }
                    val hasRuDomainRuleSet = includeTun && routing.useRuleProviders && routing.ruBypassEnabled &&
                        (rulesetDir == null || File(rulesetDir, "ru-domain.srs").let { it.exists() && it.length() > 100L })
                    if (routing.ruBypassEnabled) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                add(JsonPrimitive("ru"))
                                add(JsonPrimitive("su"))
                                add(JsonPrimitive("xn--p1ai"))
                            }
                            put("server", directDnsTag)
                        })
                        if (hasRuDomainRuleSet) {
                            add(buildJsonObject {
                                putJsonArray("rule_set") { add(JsonPrimitive("ru-domain")) }
                                put("server", directDnsTag)
                            })
                        }
                    }
                }
                put("final", "dns-remote")
                put("strategy", "ipv4_only")
                put("optimistic", true)
            }

            putJsonArray("inbounds") {
                if (includeTun) {
                    add(buildJsonObject {
                        put("type", "tun")
                        put("tag", "tun-in")
                        putJsonArray("address") {
                            add(JsonPrimitive("172.19.0.1/30"))
                        }
                        put("mtu", 1400)
                        put("auto_route", true)
                        put("strict_route", false)
                        put("stack", "gvisor")
                    })
                }
                add(buildJsonObject {
                    put("type", "mixed")
                    put("tag", "mixed-in")
                    put("listen", if (routing.allowLan) "0.0.0.0" else "127.0.0.1")
                    put("listen_port", MIXED_PORT)
                })
            }

            if (endpoints.isNotEmpty()) {
                putJsonArray("endpoints") {
                    for (ep in endpoints) add(ep.jsonObject)
                }
            }

            putJsonArray("outbounds") {
                // Primary selector group (PROXY)
                add(buildJsonObject {
                    put("type", "selector")
                    put("tag", MAIN_GROUP_NAME)
                    putJsonArray("outbounds") {
                        orderedMainList.forEach { add(JsonPrimitive(it)) }
                    }
                    put("default", savedExact ?: orderedMainList.first())
                })

                // GLOBAL selector group for clash_mode=global
                add(buildJsonObject {
                    put("type", "selector")
                    put("tag", GLOBAL_GROUP_NAME)
                    putJsonArray("outbounds") {
                        orderedMainList.forEach { add(JsonPrimitive(it)) }
                    }
                    put("default", savedExact ?: orderedMainList.first())
                })

                // Custom user proxy groups
                for ((groupName, groupNodeNames) in validCustomGroups) {
                    add(buildJsonObject {
                        put("type", "selector")
                        put("tag", groupName)
                        putJsonArray("outbounds") {
                            groupNodeNames.forEach { add(JsonPrimitive(it)) }
                        }
                    })
                }

                // Gemini selector group
                if (routing.geminiBypassEnabled) {
                    add(buildJsonObject {
                        put("type", "selector")
                        put("tag", GEMINI_GROUP_NAME)
                        putJsonArray("outbounds") {
                            if (routing.geminiBypassMode == GeminiBypassMode.CUSTOM_DNS) {
                                add(JsonPrimitive(DIRECT_TAG))
                                add(JsonPrimitive(MAIN_GROUP_NAME))
                            } else {
                                add(JsonPrimitive(MAIN_GROUP_NAME))
                                add(JsonPrimitive(DIRECT_TAG))
                            }
                        }
                    })
                }

                // All individual proxy outbounds
                for (ob in proxyOutbounds) {
                    add(ob.jsonObject)
                }

                // Direct outbound
                add(buildJsonObject {
                    put("type", "direct")
                    put("tag", DIRECT_TAG)
                })
            }

            putJsonObject("route") {
                put("auto_detect_interface", true)
                put("default_domain_resolver", "dns-local")
                put("final", MAIN_GROUP_NAME)

                putJsonArray("rules") {
                    // 1. Sniff & hijack DNS (sing-box 1.11+ rule actions)
                    add(buildJsonObject { put("action", "sniff"); put("timeout", "150ms") })
                    add(buildJsonObject {
                        put("protocol", "dns")
                        put("action", "hijack-dns")
                    })

                    // 2. Private IPs always DIRECT
                    add(buildJsonObject {
                        put("ip_is_private", true)
                        put("outbound", DIRECT_TAG)
                    })

                    // 3. Clash outbound mode overrides (RULE / GLOBAL / DIRECT)
                    add(buildJsonObject {
                        put("clash_mode", "direct")
                        put("outbound", DIRECT_TAG)
                    })
                    add(buildJsonObject {
                        put("clash_mode", "global")
                        put("outbound", GLOBAL_GROUP_NAME)
                    })

                    // 4. User custom domain overrides (highest priority)
                    val proxyDomains = routing.customProxyDomains.mapNotNull { cleanDomain(it) }
                    if (proxyDomains.isNotEmpty()) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                proxyDomains.forEach { add(JsonPrimitive(it)) }
                            }
                            put("outbound", MAIN_GROUP_NAME)
                        })
                    }
                    val directDomains = routing.customDirectDomains.mapNotNull { cleanDomain(it) }
                    if (directDomains.isNotEmpty()) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                directDomains.forEach { add(JsonPrimitive(it)) }
                            }
                            put("outbound", DIRECT_TAG)
                        })
                    }

                    // 5. Block QUIC (UDP:443) only for Gemini/Google domains so games using UDP:443 stay untouched
                    if (routing.geminiBypassEnabled) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                GEMINI_DOMAINS.forEach { add(JsonPrimitive(it)) }
                            }
                            put("network", "udp")
                            put("port", 443)
                            put("action", "reject")
                        })
                    }

                    // 6. Gemini bypass BEFORE AdBlock so ads ruleset never blocks waa-pa / signaler-pa
                    if (routing.geminiBypassEnabled) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                GEMINI_DOMAINS.forEach { add(JsonPrimitive(it)) }
                            }
                            put("outbound", GEMINI_GROUP_NAME)
                        })
                    }

                    val localAds = rulesetDir?.let { File(it, "ads.srs") }?.takeIf { it.exists() && it.length() > 100L }
                    val localRuDomain = rulesetDir?.let { File(it, "ru-domain.srs") }?.takeIf { it.exists() && it.length() > 100L }
                    val localRuIp = rulesetDir?.let { File(it, "ru-ip.srs") }?.takeIf { it.exists() && it.length() > 100L }
                    val useAdsRs = includeTun && routing.useRuleProviders && routing.adBlockEnabled && (rulesetDir == null || localAds != null)
                    val useRuDomainRs = includeTun && routing.useRuleProviders && routing.ruBypassEnabled && (rulesetDir == null || localRuDomain != null)
                    val useRuIpRs = includeTun && routing.useRuleProviders && routing.ruBypassEnabled && (rulesetDir == null || localRuIp != null)

                    // 7. AdBlock
                    if (routing.adBlockEnabled) {
                        if (useAdsRs) {
                            add(buildJsonObject {
                                putJsonArray("rule_set") { add(JsonPrimitive("ads")) }
                                put("action", "reject")
                            })
                        }
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                BUILTIN_AD_DOMAINS.forEach { add(JsonPrimitive(it)) }
                            }
                            put("action", "reject")
                        })
                    }

                    // 8. RU Bypass
                    if (routing.ruBypassEnabled) {
                        add(buildJsonObject {
                            putJsonArray("domain_suffix") {
                                BUILTIN_RU_SUFFIXES.forEach { add(JsonPrimitive(it)) }
                            }
                            put("outbound", DIRECT_TAG)
                        })
                        if (useRuDomainRs || useRuIpRs) {
                            add(buildJsonObject {
                                putJsonArray("rule_set") {
                                    if (useRuDomainRs) add(JsonPrimitive("ru-domain"))
                                    if (useRuIpRs) add(JsonPrimitive("ru-ip"))
                                }
                                put("outbound", DIRECT_TAG)
                            })
                        }
                    }
                }

                val localAds = rulesetDir?.let { File(it, "ads.srs") }?.takeIf { it.exists() && it.length() > 100L }
                val localRuDomain = rulesetDir?.let { File(it, "ru-domain.srs") }?.takeIf { it.exists() && it.length() > 100L }
                val localRuIp = rulesetDir?.let { File(it, "ru-ip.srs") }?.takeIf { it.exists() && it.length() > 100L }
                val useAdsRs = includeTun && routing.useRuleProviders && routing.adBlockEnabled && (rulesetDir == null || localAds != null)
                val useRuDomainRs = includeTun && routing.useRuleProviders && routing.ruBypassEnabled && (rulesetDir == null || localRuDomain != null)
                val useRuIpRs = includeTun && routing.useRuleProviders && routing.ruBypassEnabled && (rulesetDir == null || localRuIp != null)

                if (useAdsRs || useRuDomainRs || useRuIpRs) {
                    putJsonArray("rule_set") {
                        if (useAdsRs) {
                            add(buildRuleSetEntry("ads", localAds, "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-category-ads-all.srs"))
                        }
                        if (useRuDomainRs) {
                            add(buildRuleSetEntry("ru-domain", localRuDomain, "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-category-ru.srs"))
                        }
                        if (useRuIpRs) {
                            add(buildRuleSetEntry("ru-ip", localRuIp, "https://raw.githubusercontent.com/SagerNet/sing-geoip/rule-set/geoip-ru.srs"))
                        }
                    }
                }
            }

            putJsonObject("experimental") {
                putJsonObject("clash_api") {
                    put("external_controller", "$CONTROLLER_HOST:$CONTROLLER_PORT")
                    put("default_mode", routing.outboundMode.name.lowercase())
                }
                putJsonObject("cache_file") {
                    put("enabled", true)
                }
            }
        }
    }

    private fun buildRuleSetEntry(tag: String, localFile: File?, remoteUrl: String): JsonObject =
        buildJsonObject {
            put("tag", tag)
            put("format", "binary")
            if (localFile != null) {
                put("type", "local")
                put("path", localFile.absolutePath)
            } else {
                put("type", "remote")
                put("url", remoteUrl)
                put("download_detour", DIRECT_TAG)
                put("update_interval", "1d")
            }
        }

    private fun buildDnsServerJson(tag: String, rawAddr: String, detour: String?): JsonObject {
        val trimmed = rawAddr.trim()
        return buildJsonObject {
            put("tag", tag)
            when {
                trimmed.startsWith("https://", ignoreCase = true) -> {
                    val uri = runCatching { URI(trimmed) }.getOrNull()
                    val host = uri?.host?.ifBlank { "1.1.1.1" } ?: "1.1.1.1"
                    val port = uri?.port?.takeIf { it > 0 }
                    val path = uri?.rawPath?.ifBlank { "/dns-query" } ?: "/dns-query"
                    put("type", "https")
                    put("server", host)
                    if (port != null && port != 443) put("server_port", port)
                    put("path", path)
                    if (!isIpLiteral(host)) {
                        put("domain_resolver", "dns-local")
                    }
                }
                trimmed.startsWith("tls://", ignoreCase = true) -> {
                    val uri = runCatching { URI(trimmed) }.getOrNull()
                    val host = uri?.host?.ifBlank { "1.1.1.1" } ?: "1.1.1.1"
                    val port = uri?.port?.takeIf { it > 0 }
                    put("type", "tls")
                    put("server", host)
                    if (port != null && port != 853) put("server_port", port)
                    if (!isIpLiteral(host)) {
                        put("domain_resolver", "dns-local")
                    }
                }
                trimmed.startsWith("quic://", ignoreCase = true) -> {
                    val uri = runCatching { URI(trimmed) }.getOrNull()
                    val host = uri?.host?.ifBlank { "dns.adguard-dns.com" } ?: "dns.adguard-dns.com"
                    put("type", "quic")
                    put("server", host)
                    if (!isIpLiteral(host)) {
                        put("domain_resolver", "dns-local")
                    }
                }
                trimmed.startsWith("tcp://", ignoreCase = true) -> {
                    val clean = trimmed.removePrefix("tcp://")
                    val host = clean.substringBefore(":").ifBlank { "1.1.1.1" }
                    val port = clean.substringAfter(":", "").toIntOrNull()
                    put("type", "tcp")
                    put("server", host)
                    if (port != null && port != 53) put("server_port", port)
                }
                else -> {
                    val clean = trimmed.removePrefix("udp://")
                    val host = clean.substringBefore(":").ifBlank { "77.88.8.8" }
                    val port = clean.substringAfter(":", "").toIntOrNull()
                    put("type", "udp")
                    put("server", host)
                    if (port != null && port != 53) put("server_port", port)
                }
            }
            if (!detour.isNullOrBlank()) {
                put("detour", detour)
            }
        }
    }

    private fun isIpLiteral(host: String): Boolean {
        if (host.contains(":")) return true
        val parts = host.split(".")
        return parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
    }

    private fun cleanDomain(raw: String): String? =
        raw.trim()
            .lowercase()
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore("/")
            .takeIf { it.isNotBlank() }

    @Suppress("UNCHECKED_CAST")
    private fun convertNode(node: ProxyNode, exactTag: String, yaml: Yaml): ConvertedNode? {
        val raw = node.rawYaml.trim()
        // 1. Check if rawYaml is already a native sing-box JSON outbound/endpoint
        if (raw.startsWith("{") && raw.contains("\"type\"")) {
            val parsedJson = runCatching { prettyJson.parseToJsonElement(raw).jsonObject }.getOrNull()
            if (parsedJson != null && parsedJson["server_port"] != null || parsedJson?.get("peers") != null) {
                val type = parsedJson["type"]?.jsonPrimitive?.content?.lowercase().orEmpty()
                if (type.isNotEmpty() && type != "ssr") {
                    val patched = buildJsonObject {
                        for ((k, v) in parsedJson) {
                            if (k != "tag") put(k, v)
                        }
                        put("tag", exactTag)
                    }
                    return ConvertedNode(
                        tag = exactTag,
                        jsonObject = patched,
                        isEndpoint = type == "wireguard"
                    )
                }
            }
        }

        // 2. Parse Clash YAML map and convert to sing-box v1.14 JSON
        val map = runCatching { yaml.load<Any>(raw) as? Map<String, Any?> }.getOrNull() ?: return null
        val type = map["type"]?.toString()?.trim()?.lowercase() ?: node.type.lowercase()
        val server = map["server"]?.toString()?.trim()?.ifBlank { node.server } ?: node.server
        val port = map["port"]?.toString()?.toIntOrNull() ?: node.port
        if (server.isBlank() || port <= 0) return null

        return when (type) {
            "vless" -> convertVless(exactTag, server, port, map)
            "vmess" -> convertVmess(exactTag, server, port, map)
            "trojan" -> convertTrojan(exactTag, server, port, map)
            "ss", "shadowsocks" -> convertShadowsocks(exactTag, server, port, map)
            "hysteria" -> convertHysteria1(exactTag, server, port, map)
            "hysteria2", "hy2" -> convertHysteria2(exactTag, server, port, map)
            "tuic" -> convertTuic(exactTag, server, port, map)
            "wireguard", "wg" -> convertWireGuardEndpoint(exactTag, server, port, map)
            "socks5", "socks" -> convertSocks(exactTag, server, port, map)
            "http" -> convertHttp(exactTag, server, port, map)
            else -> null // e.g. unsupported legacy SSR
        }
    }

    private fun convertVless(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode? {
        val uuid = map["uuid"]?.toString()?.trim().orEmpty()
        if (uuid.isEmpty()) return null
        val flow = map["flow"]?.toString()?.trim().orEmpty()
        val tlsEnabled = asBool(map["tls"]) || map["reality-opts"] != null
        val obj = buildJsonObject {
            put("type", "vless")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("uuid", uuid)
            val net = map["network"]?.toString()?.trim()?.lowercase().orEmpty()
            if (flow.isNotEmpty() && (net.isEmpty() || net == "tcp" || net == "raw")) put("flow", flow)
            put("packet_encoding", (map["packet-encoding"] ?: map["packet_encoding"])?.toString()?.ifBlank { "xudp" } ?: "xudp")
            if (tlsEnabled) put("tls", buildTlsObject(server, map, forceEnabled = true))
            buildTransportObject(map)?.let { put("transport", it) }
            map["dialer-proxy"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { put("detour", it) }
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertVmess(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode? {
        val uuid = map["uuid"]?.toString()?.trim().orEmpty()
        if (uuid.isEmpty()) return null
        val alterId = map["alterId"]?.toString()?.toIntOrNull() ?: 0
        val security = map["cipher"]?.toString()?.trim()?.ifBlank { "auto" } ?: "auto"
        val tlsEnabled = asBool(map["tls"])
        val obj = buildJsonObject {
            put("type", "vmess")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("uuid", uuid)
            put("alter_id", alterId)
            put("security", security)
            if (tlsEnabled) put("tls", buildTlsObject(server, map, forceEnabled = true))
            buildTransportObject(map)?.let { put("transport", it) }
            map["dialer-proxy"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { put("detour", it) }
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertTrojan(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode? {
        val password = map["password"]?.toString().orEmpty()
        if (password.isEmpty()) return null
        val obj = buildJsonObject {
            put("type", "trojan")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("password", password)
            put("tls", buildTlsObject(server, map, forceEnabled = true))
            buildTransportObject(map)?.let { put("transport", it) }
            map["dialer-proxy"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { put("detour", it) }
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertShadowsocks(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode? {
        val method = (map["cipher"] ?: map["method"])?.toString()?.trim().orEmpty()
        val password = map["password"]?.toString().orEmpty()
        if (method.isEmpty()) return null
        val obj = buildJsonObject {
            put("type", "shadowsocks")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("method", method)
            put("password", password)
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertHysteria1(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode {
        val authStr = (map["auth-str"] ?: map["auth_str"] ?: map["auth"])?.toString().orEmpty()
        val up = parseMbps(map["up"]?.toString(), 50)
        val down = parseMbps(map["down"]?.toString(), 100)
        val obfs = map["obfs"]?.toString()?.trim().orEmpty()
        val obj = buildJsonObject {
            put("type", "hysteria")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("up_mbps", up)
            put("down_mbps", down)
            if (authStr.isNotEmpty()) put("auth_str", authStr)
            if (obfs.isNotEmpty()) put("obfs", obfs)
            put("tls", buildTlsObject(server, map, forceEnabled = true, includeUtls = false))
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertHysteria2(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode? {
        val password = map["password"]?.toString().orEmpty()
        if (password.isEmpty()) return null
        val obfs = map["obfs"]?.toString()?.trim().orEmpty()
        val obfsPwd = (map["obfs-password"] ?: map["obfs_password"])?.toString().orEmpty()
        val obj = buildJsonObject {
            put("type", "hysteria2")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("password", password)
            val portsRaw = map["ports"]?.toString()?.trim().orEmpty()
            if (portsRaw.isNotEmpty()) {
                val ranges = portsRaw.split(",", "/").mapNotNull { raw ->
                    val token = raw.trim().replace("-", ":")
                    when {
                        token.isEmpty() -> null
                        ":" in token -> token
                        token.toIntOrNull() != null -> "$token:$token"
                        else -> null
                    }
                }
                if (ranges.isNotEmpty()) {
                    putJsonArray("server_ports") { ranges.forEach { add(JsonPrimitive(it)) } }
                }
            }
            map["up"]?.toString()?.let { put("up_mbps", parseMbps(it, 50)) }
            map["down"]?.toString()?.let { put("down_mbps", parseMbps(it, 100)) }
            if (obfs.isNotEmpty() && !obfs.equals("none", ignoreCase = true) && obfsPwd.isNotEmpty()) {
                putJsonObject("obfs") {
                    put("type", obfs)
                    put("password", obfsPwd)
                }
            }
            put("tls", buildTlsObject(server, map, forceEnabled = true, includeUtls = false))
            map["dialer-proxy"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { put("detour", it) }
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertTuic(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode? {
        val uuid = map["uuid"]?.toString()?.trim().orEmpty()
        if (uuid.isEmpty()) return null
        val password = map["password"]?.toString().orEmpty()
        val cc = (map["congestion-controller"] ?: map["congestion_control"])?.toString()?.ifBlank { "bbr" } ?: "bbr"
        val udpMode = (map["udp-relay-mode"] ?: map["udp_relay_mode"])?.toString()?.ifBlank { "native" } ?: "native"
        val obj = buildJsonObject {
            put("type", "tuic")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("uuid", uuid)
            if (password.isNotEmpty()) put("password", password)
            put("congestion_control", cc)
            put("udp_relay_mode", udpMode)
            put("tls", buildTlsObject(server, map, forceEnabled = true, includeUtls = false))
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertWireGuardEndpoint(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode? {
        val privateKey = (map["private-key"] ?: map["private_key"])?.toString()?.trim().orEmpty()
        val publicKey = (map["public-key"] ?: map["public_key"])?.toString()?.trim().orEmpty()
        if (privateKey.isEmpty() || publicKey.isEmpty()) return null
        val rawIp = (map["ip"] ?: map["address"])?.toString()?.trim().orEmpty().ifBlank { "10.0.0.2/32" }
        val localPrefix = if (rawIp.contains("/")) rawIp else "$rawIp/32"
        val mtu = map["mtu"]?.toString()?.toIntOrNull() ?: 1280
        val psk = (map["pre-shared-key"] ?: map["pre_shared_key"])?.toString()?.trim().orEmpty()
        val reserved = (map["reserved"] as? List<*>)?.mapNotNull { it?.toString()?.toIntOrNull() }

        val obj = buildJsonObject {
            put("type", "wireguard")
            put("tag", tag)
            put("mtu", mtu)
            putJsonArray("address") {
                add(JsonPrimitive(localPrefix))
            }
            put("private_key", privateKey)
            putJsonArray("peers") {
                add(buildJsonObject {
                    put("address", server)
                    put("port", port)
                    put("public_key", publicKey)
                    if (psk.isNotEmpty()) put("pre_shared_key", psk)
                    putJsonArray("allowed_ips") {
                        add(JsonPrimitive("0.0.0.0/0"))
                        add(JsonPrimitive("::/0"))
                    }
                    if (reserved != null && reserved.size == 3) {
                        putJsonArray("reserved") {
                            reserved.forEach { add(JsonPrimitive(it)) }
                        }
                    }
                })
            }
        }
        return ConvertedNode(tag, obj, isEndpoint = true)
    }

    private fun convertSocks(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode {
        val user = map["username"]?.toString().orEmpty()
        val pass = map["password"]?.toString().orEmpty()
        val obj = buildJsonObject {
            put("type", "socks")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            put("version", "5")
            if (user.isNotEmpty()) put("username", user)
            if (pass.isNotEmpty()) put("password", pass)
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    private fun convertHttp(tag: String, server: String, port: Int, map: Map<String, Any?>): ConvertedNode {
        val user = map["username"]?.toString().orEmpty()
        val pass = map["password"]?.toString().orEmpty()
        val tlsEnabled = asBool(map["tls"])
        val obj = buildJsonObject {
            put("type", "http")
            put("tag", tag)
            put("server", server)
            put("server_port", port)
            if (user.isNotEmpty()) put("username", user)
            if (pass.isNotEmpty()) put("password", pass)
            if (tlsEnabled) put("tls", buildTlsObject(server, map, forceEnabled = true))
        }
        return ConvertedNode(tag, obj, isEndpoint = false)
    }

    @Suppress("UNCHECKED_CAST")
    private fun buildTlsObject(
        server: String,
        map: Map<String, Any?>,
        forceEnabled: Boolean,
        includeUtls: Boolean = true
    ): JsonObject {
        val sni = (map["servername"] ?: map["sni"] ?: map["peer"])?.toString()?.trim()?.ifBlank { server } ?: server
        val insecure = asBool(map["skip-cert-verify"]) || asBool(map["insecure"])
        val alpnList = when (val rawAlpn = map["alpn"]) {
            is List<*> -> rawAlpn.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            is String -> rawAlpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            else -> emptyList()
        }
        val fp = map["client-fingerprint"]?.toString()?.trim().orEmpty()
        val realityOpts = map["reality-opts"] as? Map<String, Any?>
        val pbk = realityOpts?.get("public-key")?.toString()?.trim().orEmpty()
        val sid = realityOpts?.get("short-id")?.toString()?.trim().orEmpty()

        return buildJsonObject {
            put("enabled", forceEnabled)
            put("server_name", sni)
            if (insecure) put("insecure", true)
            if (alpnList.isNotEmpty() && pbk.isEmpty()) {
                putJsonArray("alpn") { alpnList.forEach { add(JsonPrimitive(it)) } }
            }
            if (includeUtls && (fp.isNotEmpty() || pbk.isNotEmpty())) {
                putJsonObject("utls") {
                    put("enabled", true)
                    val validFps = setOf("chrome", "firefox", "edge", "safari", "360", "qq", "ios", "android", "random", "randomized")
                    val safeFp = fp.lowercase().takeIf { it in validFps } ?: "chrome"
                    put("fingerprint", safeFp)
                }
            }
            if (pbk.isNotEmpty()) {
                putJsonObject("reality") {
                    put("enabled", true)
                    put("public_key", pbk)
                    if (sid.isNotEmpty()) put("short_id", sid)
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun buildTransportObject(map: Map<String, Any?>): JsonObject? {
        val network = map["network"]?.toString()?.trim()?.lowercase() ?: "tcp"
        return when (network) {
            "ws" -> {
                val wsOpts = map["ws-opts"] as? Map<String, Any?> ?: emptyMap()
                val rawPath = wsOpts["path"]?.toString()?.ifBlank { "/" } ?: "/"
                val edMatch = Regex("""([?&])ed=(\d+)""").find(rawPath)
                val pathEd = edMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
                val path = if (edMatch != null) {
                    rawPath.replace(Regex("""([?&])ed=\d+&?"""), "$1").trimEnd('?', '&').ifBlank { "/" }
                } else {
                    rawPath
                }
                val headers = wsOpts["headers"] as? Map<String, Any?>
                val isHttpUpgrade = asBool(wsOpts["v2ray-http-upgrade"])
                buildJsonObject {
                    put("type", if (isHttpUpgrade) "httpupgrade" else "ws")
                    put("path", path)
                    if (isHttpUpgrade) {
                        val host = headers?.entries?.firstOrNull { it.key.equals("host", ignoreCase = true) }?.value?.toString()
                        if (!host.isNullOrBlank()) put("host", host)
                    } else {
                        if (!headers.isNullOrEmpty()) {
                            putJsonObject("headers") {
                                for ((k, v) in headers) {
                                    if (v != null) put(k, v.toString())
                                }
                            }
                        }
                        val maxEarlyData = wsOpts["max-early-data"]?.toString()?.toIntOrNull() ?: pathEd
                        if (maxEarlyData != null && maxEarlyData > 0) put("max_early_data", maxEarlyData)
                        val edHeader = wsOpts["early-data-header-name"]?.toString()?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: if (pathEd != null && pathEd > 0) "Sec-WebSocket-Protocol" else null
                        if (!edHeader.isNullOrEmpty()) put("early_data_header_name", edHeader)
                    }
                }
            }
            "httpupgrade" -> {
                val wsOpts = map["ws-opts"] as? Map<String, Any?> ?: emptyMap()
                val path = wsOpts["path"]?.toString()?.ifBlank { "/" } ?: "/"
                val headers = wsOpts["headers"] as? Map<String, Any?>
                val host = headers?.entries?.firstOrNull { it.key.equals("host", ignoreCase = true) }?.value?.toString()
                buildJsonObject {
                    put("type", "httpupgrade")
                    put("path", path)
                    if (!host.isNullOrBlank()) put("host", host)
                }
            }
            "grpc" -> {
                val grpcOpts = map["grpc-opts"] as? Map<String, Any?> ?: emptyMap()
                val serviceName = (grpcOpts["grpc-service-name"] ?: grpcOpts["service-name"])?.toString().orEmpty()
                buildJsonObject {
                    put("type", "grpc")
                    if (serviceName.isNotEmpty()) put("service_name", serviceName)
                }
            }
            "h2", "http" -> {
                val h2Opts = (map["h2-opts"] ?: map["http-opts"]) as? Map<String, Any?> ?: emptyMap()
                val path = h2Opts["path"]?.toString()?.ifBlank { "/" } ?: "/"
                val hosts = (h2Opts["host"] as? List<*>)?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }.orEmpty()
                buildJsonObject {
                    put("type", "http")
                    put("path", path)
                    if (hosts.isNotEmpty()) {
                        putJsonArray("host") { hosts.forEach { add(JsonPrimitive(it)) } }
                    }
                }
            }
            else -> null
        }
    }

    private fun parseMbps(raw: String?, fallback: Int): Int {
        if (raw.isNullOrBlank()) return fallback
        val digits = Regex("""\d+""").find(raw)?.value?.toIntOrNull()
        return digits?.coerceAtLeast(1) ?: fallback
    }

    private fun asBool(v: Any?): Boolean = when (v) {
        is Boolean -> v
        is String -> v.equals("true", ignoreCase = true) || v == "1"
        is Number -> v.toInt() != 0
        else -> false
    }
}
