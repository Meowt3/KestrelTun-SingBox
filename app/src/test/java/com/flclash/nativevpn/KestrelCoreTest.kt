package com.flclash.nativevpn

import android.net.NetworkCapabilities
import com.flclash.nativevpn.core.AutoTestScheduler
import com.flclash.nativevpn.core.PingEngine
import com.flclash.nativevpn.core.SingBoxConfigGenerator
import com.flclash.nativevpn.data.SubscriptionParser
import com.flclash.nativevpn.model.AppThemeMode
import com.flclash.nativevpn.model.AppThemePalette
import com.flclash.nativevpn.model.AutoPingConfig
import com.flclash.nativevpn.model.PingState
import com.flclash.nativevpn.model.ProxyNode
import com.flclash.nativevpn.model.RoutingConfig
import com.flclash.nativevpn.model.ThemeConfig
import com.flclash.nativevpn.vpn.FlClashVpnService
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KestrelCoreTest {

    private fun node(id: String, name: String) = ProxyNode(
        id = id,
        name = name,
        type = "vless",
        server = "1.2.3.4",
        port = 443,
        rawYaml = "{name: \"$name\", type: vless, server: 1.2.3.4, port: 443, uuid: \"11111111-1111-1111-1111-111111111111\"}"
    )

    @Test
    fun sortNodesByLivePing_ordersSuccessAscThenTestingThenIdleThenTimeout() {
        val nodes = listOf(
            node("1", "Z-Timeout"),
            node("2", "B-Slow"),
            node("3", "A-Fast"),
            node("4", "C-Testing"),
            node("5", "D-Idle"),
            node("6", "E-FastTie")
        )
        val pings = mapOf(
            "1" to PingState.Timeout,
            "2" to PingState.Success(140),
            "3" to PingState.Success(55),
            "4" to PingState.Testing,
            "5" to PingState.Idle,
            "6" to PingState.Success(55)
        )

        val sorted = PingEngine.sortNodesByLivePing(nodes, pings, sortEnabled = true)
        assertEquals(
            listOf("3", "6", "2", "4", "5", "1"),
            sorted.map { it.id }
        )
    }

    @Test
    fun sortNodesByLivePing_preservesOrderWhenDisabled() {
        val nodes = listOf(node("1", "First"), node("2", "Second"), node("3", "Third"))
        val pings = mapOf("1" to PingState.Timeout, "2" to PingState.Success(20), "3" to PingState.Success(50))
        val result = PingEngine.sortNodesByLivePing(nodes, pings, sortEnabled = false)
        assertEquals(listOf("1", "2", "3"), result.map { it.id })
    }

    @Test
    fun themeConfig_supportsAmoledModeWithAllPalettesAndLegacyDeserialization() {
        val json = Json { ignoreUnknownKeys = true }
        val legacy = json.decodeFromString<ThemeConfig>("""{"mode":"DARK","palette":"AMOLED"}""")
        assertEquals(AppThemeMode.DARK, legacy.mode)
        assertEquals(AppThemePalette.AMOLED, legacy.palette)

        val modern = ThemeConfig(mode = AppThemeMode.AMOLED, palette = AppThemePalette.CRIMSON)
        val encoded = json.encodeToString(modern)
        val decoded = json.decodeFromString<ThemeConfig>(encoded)
        assertEquals(AppThemeMode.AMOLED, decoded.mode)
        assertEquals(AppThemePalette.CRIMSON, decoded.palette)
        assertTrue(AppThemePalette.entries.size >= 9)
    }

    @Test
    fun pingEngineConstants_matchSafeFastDefaults() {
        assertEquals(64, PingEngine.SAFE_FAST_CONCURRENCY)
        assertEquals(5000, PingEngine.DEFAULT_TIMEOUT_MS)
        assertEquals("http://www.gstatic.com/generate_204", PingEngine.DEFAULT_TEST_URL)
    }

    @Test
    fun smartQueue_putsPreviouslyAliveNodesFirstAndTimeoutsLast() {
        val nodes = listOf(node("dead", "Dead"), node("new", "New"), node("slow", "Slow"), node("fast", "Fast"))
        val prev = mapOf(
            "dead" to PingState.Timeout,
            "slow" to PingState.Success(220),
            "fast" to PingState.Success(45)
        )
        val ordered = PingEngine.orderNodesForSmartQueue(nodes, prev)
        assertEquals(listOf("fast", "slow", "new", "dead"), ordered.map { it.id })
    }

    @Test
    fun smartWatchdog_detectsOnlyRealTrafficStall() {
        assertFalse(AutoTestScheduler.isTrafficStalled(0L, 0L))
        assertFalse(AutoTestScheduler.isTrafficStalled(1024L, 0L))
        assertFalse(AutoTestScheduler.isTrafficStalled(8192L, 4096L))
        assertTrue(AutoTestScheduler.isTrafficStalled(4096L, 0L))
        assertTrue(AutoTestScheduler.isTrafficStalled(2048L, 512L))
    }

    @Test
    fun networkRecovery_ignoresMicroDropsAndEnforcesCooldownAndBackoff() {
        assertFalse(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 2_000L, transportChanged = false))
        assertFalse(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 4_999L, transportChanged = false))
        assertTrue(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 5_000L, transportChanged = false))
        assertTrue(AutoTestScheduler.shouldTriggerNetworkRecovery(lostDurationMs = 0L, transportChanged = true))

        assertFalse(AutoTestScheduler.isRecoveryCooldownActive(lastRecoveryMs = 0L, nowMs = 50_000L))
        assertTrue(AutoTestScheduler.isRecoveryCooldownActive(lastRecoveryMs = 10_000L, nowMs = 90_000L))
        assertFalse(AutoTestScheduler.isRecoveryCooldownActive(lastRecoveryMs = 10_000L, nowMs = 130_000L))

        assertEquals(3, AutoTestScheduler.POST_VERIFY_TOP_CANDIDATES)
        assertEquals(2, AutoTestScheduler.MAX_RECOVERY_RESCANS)
        assertEquals(10_000L, AutoTestScheduler.backoffDelayForRetry(0))
        assertEquals(25_000L, AutoTestScheduler.backoffDelayForRetry(1))
        assertEquals(25_000L, AutoTestScheduler.backoffDelayForRetry(5))
    }

    @Test
    fun autoPingConfig_legacyJsonDefaultsAutoRecoverOnDropTrue() {
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<AutoPingConfig>("""{"enabled":true,"intervalMinutes":15}""")
        assertTrue(decoded.autoRecoverOnDrop)
    }

    @Test
    fun proxyLogDetector_matchesSingBoxAndLegacyProxyErrorsAndIgnoresDirect() {
        // sing-box outbound error
        assertTrue(
            AutoTestScheduler.isProxyDialError(
                """ERROR outbound/vless[DE-1]: connection to api.example.com:443 failed: i/o timeout"""
            )
        )
        // Legacy mihomo format
        assertTrue(
            AutoTestScheduler.isProxyDialError(
                """level=warning msg="[TCP] dial PROXY (match Match/) 127.0.0.1:55374 --> api.tiktokv.com:443 error: 31.77.3.2:443 connect error: context deadline exceeded""""
            )
        )
        // DIRECT errors must never trigger failover
        assertFalse(
            AutoTestScheduler.isProxyDialError(
                """ERROR outbound/direct[DIRECT]: connection to yandex.ru:443 failed: i/o timeout"""
            )
        )
        assertFalse(
            AutoTestScheduler.isProxyDialError(
                """level=warning msg="[TCP] dial DIRECT (match DomainSuffix/ru) error: i/o timeout""""
            )
        )
        // Canceled sockets must be ignored
        assertFalse(
            AutoTestScheduler.isProxyDialError(
                """ERROR outbound/vless[DE-1]: connection failed: context canceled"""
            )
        )

        val window = ArrayDeque<Long>()
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 1_000L))
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 5_000L))
        assertTrue(AutoTestScheduler.recordErrorBurst(window, 10_000L))
        assertFalse(AutoTestScheduler.recordErrorBurst(window, 20_000L))
    }

    @Test
    fun smartWatchdog_enforcesSwitchGracePeriodAndHealthyCheckCooldown() {
        assertFalse(AutoTestScheduler.isWithinSwitchGracePeriod(0L, 10_000L))
        assertTrue(AutoTestScheduler.isWithinSwitchGracePeriod(10_000L, 14_000L))
        assertFalse(AutoTestScheduler.isWithinSwitchGracePeriod(10_000L, 16_000L))

        assertFalse(AutoTestScheduler.isHealthyCheckCooldownActive(0L, 10_000L))
        assertTrue(AutoTestScheduler.isHealthyCheckCooldownActive(10_000L, 40_000L))
        assertFalse(AutoTestScheduler.isHealthyCheckCooldownActive(10_000L, 55_000L))
    }

    @Test
    fun effectiveTransport_prefersWifiOverDualWifiCellularWithoutFlapping() {
        val wifi = NetworkCapabilities.TRANSPORT_WIFI
        val cell = NetworkCapabilities.TRANSPORT_CELLULAR
        assertEquals(wifi, FlClashVpnService.resolveEffectiveTransport(listOf(wifi, cell)))
        assertEquals(wifi, FlClashVpnService.resolveEffectiveTransport(listOf(cell, wifi)))
        assertEquals(cell, FlClashVpnService.resolveEffectiveTransport(listOf(cell)))
        assertEquals(-1, FlClashVpnService.resolveEffectiveTransport(emptyList()))
    }

    @Test
    fun autoSwitchTolerance_preventsFlappingWithinThreshold() {
        assertFalse(AutoTestScheduler.shouldSwitchWithTolerance("n1", 55, "n2", 50, 10))
        assertFalse(AutoTestScheduler.shouldSwitchWithTolerance("n1", 60, "n2", 50, 10))
        assertTrue(AutoTestScheduler.shouldSwitchWithTolerance("n1", 65, "n2", 50, 10))
        assertTrue(AutoTestScheduler.shouldSwitchWithTolerance("n1", null, "n2", 50, 10))
        assertTrue(AutoTestScheduler.shouldSwitchWithTolerance(null, null, "n2", 50, 10))
    }

    @Test
    fun subscriptionParser_handlesBase64Ipv6AndNativeSingBoxJson() {
        val raw = "vless://11111111-1111-1111-1111-111111111111@example.com:443?security=reality&pbk=PUBKEY123&sid=abcd&fp=chrome&flow=xtls-rprx-vision&type=tcp#DE | Fast [1]\n" +
            "ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ=@[::1]:8443#IPv6 Node\n" +
            "wireguard://PRIVKEY@198.51.100.1:51820?publickey=PUBKEY&address=10.0.0.2/32#WG-1"
        val b64 = java.util.Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
        val parsed = SubscriptionParser.parse(b64, "sub1")
        assertEquals(3, parsed.size)
        assertEquals("DE | Fast [1]", parsed[0].name)
        assertEquals("::1", parsed[1].server)
        assertEquals(8443, parsed[1].port)
        assertEquals("wireguard", parsed[2].type)

        // Generate full sing-box v1.14 JSON and verify structure
        val configStr = SingBoxConfigGenerator.generateFromNodes(parsed, RoutingConfig(), selectedExactName = "DE | Fast [1]")
        val root = Json.parseToJsonElement(configStr).jsonObject
        assertNotNull(root["dns"])
        assertNotNull(root["inbounds"])
        assertNotNull(root["outbounds"])
        assertNotNull(root["endpoints"])
        assertNotNull(root["route"])
        assertNotNull(root["experimental"])

        val endpoints = root["endpoints"]!!.jsonArray
        assertEquals(1, endpoints.size)
        assertEquals("wireguard", endpoints[0].jsonObject["type"]!!.jsonPrimitive.content)

        val outbounds = root["outbounds"]!!.jsonArray
        val vless = outbounds.first { it.jsonObject["tag"]?.jsonPrimitive?.content == "DE | Fast [1]" }.jsonObject
        assertEquals("vless", vless["type"]!!.jsonPrimitive.content)
        assertEquals("xtls-rprx-vision", vless["flow"]!!.jsonPrimitive.content)
        assertEquals("PUBKEY123", vless["tls"]!!.jsonObject["reality"]!!.jsonObject["public_key"]!!.jsonPrimitive.content)

        // Native sing-box JSON subscription parsing
        val sbSub = """{"outbounds":[{"type":"hysteria2","tag":"HY2-NL","server":"nl.example.com","server_port":443,"password":"secret"},{"type":"direct","tag":"direct"}]}"""
        val sbParsed = SubscriptionParser.parse(sbSub, "sub2")
        assertEquals(1, sbParsed.size)
        assertEquals("HY2-NL", sbParsed[0].name)
        assertEquals("hysteria2", sbParsed[0].type)
    }

    @Test
    fun localization_supportsAllSixLanguages() {
        val codes = com.flclash.nativevpn.i18n.AppLanguage.entries.map { it.code }
        assertTrue(codes.containsAll(listOf("en", "ru", "zh", "es", "de", "tr")))
        for (code in codes) {
            val s = com.flclash.nativevpn.i18n.stringsFor(code)
            assertEquals(code, s.languageCode)
            assertTrue(s.onboardingTitle.isNotBlank())
            assertTrue(s.rescanAction.isNotBlank())
        }
    }

    @Test
    fun pingEngine_treatsLatencyAtOrAboveTimeoutAsInvalid() {
        assertTrue(PingEngine.isValidLatency(66, 3000))
        assertTrue(PingEngine.isValidLatency(2999, 3000))
        assertFalse(PingEngine.isValidLatency(3000, 3000))
        assertFalse(PingEngine.isValidLatency(3001, 3000))
        assertFalse(PingEngine.isValidLatency(0, 3000))
        assertFalse(PingEngine.isValidLatency(null, 3000))
    }

    @Test
    fun normalizeSingBoxTestUrl_bypassesForcedHttpsAndMigratesLegacyDefault() {
        assertEquals(
            "HTTP://www.gstatic.com/generate_204",
            com.flclash.nativevpn.core.MihomoApiClient.normalizeSingBoxTestUrl("http://www.gstatic.com/generate_204")
        )
        assertEquals(
            "HTTP://www.gstatic.com/generate_204",
            com.flclash.nativevpn.core.MihomoApiClient.normalizeSingBoxTestUrl("https://www.gstatic.com/generate_204")
        )
        assertEquals(
            "HTTP://cp.cloudflare.com/generate_204",
            com.flclash.nativevpn.core.MihomoApiClient.normalizeSingBoxTestUrl("http://cp.cloudflare.com/generate_204")
        )
        assertEquals(
            "https://cp.cloudflare.com/generate_204",
            com.flclash.nativevpn.core.MihomoApiClient.normalizeSingBoxTestUrl("https://cp.cloudflare.com/generate_204")
        )
    }

    @Test
    fun configGenerator_enforcesGvisorIpv4TunAndSanitizesNodes() {
        val nodes = SubscriptionParser.parse(
            """
            proxies:
              - name: "VLESS-Reality"
                type: vless
                server: 1.1.1.1
                port: 443
                uuid: 11111111-1111-1111-1111-111111111111
                flow: xtls-rprx-vision
                tls: true
                servername: www.microsoft.com
                alpn: [h2, http/1.1]
                reality-opts:
                  public-key: AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
                  short-id: 1234
                dialer-proxy: "MissingRelayNode"
              - name: "VLESS-WS-ED"
                type: vless
                server: 2.2.2.2
                port: 443
                uuid: 22222222-2222-2222-2222-222222222222
                flow: xtls-rprx-vision
                network: ws
                tls: true
                ws-opts:
                  path: "/ws?ed=2048"
              - name: "Hy2-Hop"
                type: hysteria2
                server: 3.3.3.3
                port: 443
                ports: "443,20000-50000"
                password: secret
            """.trimIndent(),
            "sub-1"
        )
        val cfg = SingBoxConfigGenerator.generateFromNodes(
            allNodes = nodes,
            routing = RoutingConfig(),
            selectedExactName = "VLESS-Reality",
            includeTun = true
        )
        assertTrue(cfg.contains("\"stack\": \"gvisor\""))
        assertTrue(cfg.contains("172.19.0.1/30"))
        assertFalse(cfg.contains("fdfe:dcba:9876"))
        assertFalse(cfg.contains("store_rdrc"))
        assertFalse(cfg.contains("MissingRelayNode"))
        assertTrue(cfg.contains("\"packet_encoding\": \"xudp\""))
        assertTrue(cfg.contains("\"max_early_data\": 2048"))
        assertTrue(cfg.contains("\"Sec-WebSocket-Protocol\""))
        assertTrue(cfg.contains("\"443:443\""))
        assertTrue(cfg.contains("\"20000:50000\""))
    }

    @Test
    fun stringPreservingYaml_preservesOctalAndLeadingZeroRealityShortId() {
        val nodes = SubscriptionParser.parse(
            """
            proxies:
              - name: "Reality-Octal-SID"
                type: vless
                server: 1.1.1.1
                port: 443
                uuid: 11111111-1111-1111-1111-111111111111
                tls: true
                servername: www.microsoft.com
                client-fingerprint: invalid_fp
                reality-opts:
                  public-key: AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA
                  short-id: 01234567
              - name: "Reality-Sci-SID"
                type: vless
                server: 2.2.2.2
                port: 443
                uuid: 22222222-2222-2222-2222-222222222222
                tls: true
                servername: www.microsoft.com
                reality-opts:
                  public-key: BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB
                  short-id: 1234e5
            """.trimIndent(),
            "sub-yaml"
        )
        val cfg = SingBoxConfigGenerator.generateFromNodes(nodes, RoutingConfig(), includeTun = true)
        assertTrue("Leading-zero octal short-id must stay verbatim", cfg.contains("\"short_id\": \"01234567\""))
        assertTrue("Scientific-looking hex short-id must stay verbatim", cfg.contains("\"short_id\": \"1234e5\""))
        assertTrue("Invalid uTLS fingerprint should fallback to chrome", cfg.contains("\"fingerprint\": \"chrome\""))
        assertTrue("Default domain resolver must use local Android DNS", cfg.contains("\"default_domain_resolver\": \"dns-local\""))
        assertTrue("Default remote DNS should use fast TCP over PROXY", cfg.contains("\"type\": \"tcp\""))
    }
}
