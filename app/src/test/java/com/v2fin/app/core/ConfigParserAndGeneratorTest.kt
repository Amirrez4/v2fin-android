package com.v2fin.app.core

import com.google.gson.JsonParser
import com.v2fin.app.service.XraySidecarManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfigParserAndGeneratorTest {

    @Test
    fun parsesVlessAndTrojanAndGeneratesValidSingBoxJson() {
        val sampleText = """
            vless://550e8400-e29b-41d4-a716-446655440000@1.2.3.4:443?security=tls&type=ws&path=%2Fws&sni=cdn.example.com#VLESS-WS
            trojan://secretPass@5.6.7.8:8443?security=tls&type=grpc&serviceName=grpcSvc&sni=grpc.example.com#Trojan-gRPC
        """.trimIndent()

        val configs = ConfigParser.parseBulkText(sampleText)
        assertEquals(2, configs.size)
        assertEquals("VLESS", configs[0].protocol.uppercase())
        assertEquals("TROJAN", configs[1].protocol.uppercase())

        val tempRulesDir = File(System.getProperty("java.io.tmpdir"), "smartv2ray_test_rules").apply { mkdirs() }
        val mainJson = SingBoxConfigGenerator.generateConfigJson(
            configs = configs,
            initialTag = configs[0].tag,
            rulesDir = tempRulesDir,
            iranGeoBypassEnabled = true,
            forceDisableRuleSets = true
        )
        val parsedMain = JsonParser.parseString(mainJson).asJsonObject
        assertTrue(parsedMain.has("inbounds"))
        assertTrue(parsedMain.has("outbounds"))
        assertTrue(parsedMain.has("route"))
        assertTrue(parsedMain.has("experimental"))

        val bgJson = SingBoxConfigGenerator.generateProbeOnlyConfigJson(configs)
        val parsedBg = JsonParser.parseString(bgJson).asJsonObject
        val inbounds = parsedBg.getAsJsonArray("inbounds")
        assertEquals(1, inbounds.size())
        assertEquals(
            SingBoxConfigGenerator.BG_PROBE_SOCKS_PORT,
            inbounds[0].asJsonObject.get("listen_port").asInt
        )
        val clashApi = parsedBg.getAsJsonObject("experimental").getAsJsonObject("clash_api")
        assertEquals("127.0.0.1:${SingBoxConfigGenerator.BG_CLASH_API_PORT}", clashApi.get("external_controller").asString)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun parsesXhttpSplithttpAndHysteria2WithAllParameters() {
        val sampleText = """
            vless://550e8400-e29b-41d4-a716-446655440000@203.0.113.10:6443?security=reality&type=xhttp&mode=packet-up&path=%2Fxhttp-path&host=cdn.tarazyar.top&extra=%7B%22xPaddingBytes%22%3A%22100-1000%22%7D&sni=www.google.com&fp=firefox&pbk=pubKey123&sid=abcd12&spx=%2Fspider&alpn=h2%2Chttp%2F1.1#VLESS-XHTTP-Reality
            vless://550e8400-e29b-41d4-a716-446655440001@188.114.99.224:443?security=tls&type=splithttp&mode=auto&path=%2Fsplit&host=edge.tarazyar.top&sni=edge.tarazyar.top&fp=chrome&alpn=h2#VLESS-SplitHTTP
            hysteria2://hy2pass@203.0.113.10:443?sni=hy2.example.com&insecure=1&obfs=salamander&obfs-password=obfsSecret&upmbps=50&downmbps=200&pinSHA256=sha256%2Fabc123&alpn=h3#HY2-Primary
            hy2://hy2pass2@203.0.113.10:8443?sni=hy2alt.example.com&allowInsecure=true#HY2-Short
        """.trimIndent()

        val configs = ConfigParser.parseBulkText(sampleText)
        assertEquals(4, configs.size)

        // 1. VLESS XHTTP Reality
        val xhttpCfg = configs[0]
        assertEquals("VLESS", xhttpCfg.protocol)
        val xhttpTransport = xhttpCfg.singBoxOutboundJson["transport"] as Map<String, Any>
        assertEquals("xhttp", xhttpTransport["type"])
        assertEquals("packet-up", xhttpTransport["mode"])
        assertEquals("/xhttp-path", xhttpTransport["path"])
        assertEquals("cdn.tarazyar.top", xhttpTransport["host"])
        assertEquals("{\"xPaddingBytes\":\"100-1000\"}", xhttpTransport["extra"])

        val xhttpTls = xhttpCfg.singBoxOutboundJson["tls"] as Map<String, Any>
        assertEquals("www.google.com", xhttpTls["server_name"])
        assertEquals(listOf("h2", "http/1.1"), xhttpTls["alpn"])
        val reality = xhttpTls["reality"] as Map<String, Any>
        assertEquals("pubKey123", reality["public_key"])
        assertEquals("abcd12", reality["short_id"])
        assertEquals("/spider", reality["spider_x"])

        // 2. VLESS SplitHTTP normalized to xhttp
        val splitCfg = configs[1]
        val splitTransport = splitCfg.singBoxOutboundJson["transport"] as Map<String, Any>
        assertEquals("xhttp", splitTransport["type"])
        assertEquals("/split", splitTransport["path"])

        // 3. Hysteria2 full
        val hy2Cfg = configs[2]
        assertEquals("Hysteria2", hy2Cfg.protocol)
        assertEquals("hysteria2", hy2Cfg.singBoxOutboundJson["type"])
        assertEquals("hy2pass", hy2Cfg.singBoxOutboundJson["password"])
        assertEquals(50, hy2Cfg.singBoxOutboundJson["up_mbps"])
        assertEquals(200, hy2Cfg.singBoxOutboundJson["down_mbps"])
        val obfs = hy2Cfg.singBoxOutboundJson["obfs"] as Map<String, Any>
        assertEquals("salamander", obfs["type"])
        assertEquals("obfsSecret", obfs["password"])
        val hy2Tls = hy2Cfg.singBoxOutboundJson["tls"] as Map<String, Any>
        assertEquals(true, hy2Tls["insecure"])
        assertEquals("hy2.example.com", hy2Tls["server_name"])
        assertEquals("sha256/abc123", hy2Tls["pin_sha256"])
        assertEquals(listOf("h3"), hy2Tls["alpn"])

        // 4. hy2:// scheme
        val hy2Short = configs[3]
        assertEquals("Hysteria2", hy2Short.protocol)
        assertEquals(8443, hy2Short.port)
    }

    @Test
    fun mapsXhttpToXraySocksSidecarAndSanitizesSingBoxOutbounds() {
        val sampleText = """
            vless://550e8400-e29b-41d4-a716-446655440000@203.0.113.10:6443?security=reality&type=xhttp&mode=auto&path=%2Fxhttp&host=cdn.tarazyar.top&extra=%7B%22xPaddingBytes%22%3A%22100-500%22%7D&sni=www.google.com&fp=chrome&pbk=pubKey123&sid=abcd&spx=%2F#XHTTP-Node
            hysteria2://hy2pass@203.0.113.10:443?sni=hy2.example.com&pinSHA256=sha256%2Fabc&alpn=h3#HY2-Node
        """.trimIndent()

        val configs = ConfigParser.parseBulkText(sampleText)
        assertEquals(2, configs.size)
        val xhttpTag = configs[0].tag
        val hy2Tag = configs[1].tag

        // Verify XraySidecarManager JSON
        val sidecarJson = XraySidecarManager.generateSidecarConfigJson(configs)
        val sidecarObj = JsonParser.parseString(sidecarJson).asJsonObject
        val sidecarInbounds = sidecarObj.getAsJsonArray("inbounds")
        assertEquals(1, sidecarInbounds.size())
        assertEquals(XraySidecarManager.PRIMARY_BASE_PORT, sidecarInbounds[0].asJsonObject.get("port").asInt)
        assertEquals("socks", sidecarInbounds[0].asJsonObject.get("protocol").asString)

        val sidecarOutbounds = sidecarObj.getAsJsonArray("outbounds")
        assertEquals(1, sidecarOutbounds.size())
        val stream = sidecarOutbounds[0].asJsonObject.getAsJsonObject("streamSettings")
        assertEquals("xhttp", stream.get("network").asString)
        assertEquals("reality", stream.get("security").asString)
        val xhttpSettings = stream.getAsJsonObject("xhttpSettings")
        assertTrue(xhttpSettings.get("extra").isJsonObject)
        assertEquals("100-500", xhttpSettings.getAsJsonObject("extra").get("xPaddingBytes").asString)
        assertEquals("/", stream.getAsJsonObject("realitySettings").get("spiderX").asString)

        val rules = sidecarObj.getAsJsonObject("routing").getAsJsonArray("rules")
        assertEquals(1, rules.size())
        assertEquals(xhttpTag, rules[0].asJsonObject.get("outboundTag").asString)

        // Verify SingBoxConfigGenerator emits socks outbound for xhttp and strips non-v1.11.4 fields
        val tempRulesDir = File(System.getProperty("java.io.tmpdir"), "smartv2ray_test_rules2").apply { mkdirs() }
        val mainJson = SingBoxConfigGenerator.generateConfigJson(
            configs = configs,
            initialTag = xhttpTag,
            rulesDir = tempRulesDir,
            iranGeoBypassEnabled = true,
            forceDisableRuleSets = true
        )
        val mainObj = JsonParser.parseString(mainJson).asJsonObject
        val outbounds = mainObj.getAsJsonArray("outbounds")
        val xhttpSbOut = outbounds.firstOrNull { it.asJsonObject.get("tag").asString == xhttpTag }?.asJsonObject
        assertNotNull(xhttpSbOut)
        assertEquals("socks", xhttpSbOut!!.get("type").asString)
        assertEquals("127.0.0.1", xhttpSbOut.get("server").asString)
        assertEquals(XraySidecarManager.PRIMARY_BASE_PORT, xhttpSbOut.get("server_port").asInt)

        val hy2SbOut = outbounds.firstOrNull { it.asJsonObject.get("tag").asString == hy2Tag }?.asJsonObject
        assertNotNull(hy2SbOut)
        assertEquals("hysteria2", hy2SbOut!!.get("type").asString)
        assertFalse(hy2SbOut.getAsJsonObject("tls").has("pin_sha256"))

        // Verify Iranian DNS uses local ISP resolver outside TUN + 8.8.8.8 fallback
        val dnsServers = mainObj.getAsJsonObject("dns").getAsJsonArray("servers")
        val directDns = dnsServers.firstOrNull { it.asJsonObject.get("tag").asString == "dns-direct" }?.asJsonObject
        assertEquals("local", directDns?.get("address")?.asString)
        val fallbackDns = dnsServers.firstOrNull { it.asJsonObject.get("tag").asString == "dns-fallback" }?.asJsonObject
        assertEquals("8.8.8.8", fallbackDns?.get("address")?.asString)

        // Verify graceful fallback when libxray.so is absent (xhttpPortMap = emptyMap())
        val fallbackJson = SingBoxConfigGenerator.generateConfigJson(
            configs = configs,
            initialTag = hy2Tag,
            rulesDir = tempRulesDir,
            iranGeoBypassEnabled = true,
            forceDisableRuleSets = true,
            xhttpPortMap = emptyMap()
        )
        val fallbackObj = JsonParser.parseString(fallbackJson).asJsonObject
        val fallbackOutbounds = fallbackObj.getAsJsonArray("outbounds")
        assertTrue(fallbackOutbounds.none { it.asJsonObject.get("tag").asString == xhttpTag })
        assertTrue(fallbackOutbounds.any { it.asJsonObject.get("tag").asString == hy2Tag })
    }

    @Test
    fun ownDomainIsNotBypassedToDirectWhileEdgeDomainUsesDirectRoute() {
        val configs = ConfigParser.parseBulkText(
            "vless://550e8400-e29b-41d4-a716-446655440000@188.114.99.224:2053?security=tls&type=ws&path=%2Fws&sni=edge.tarazyar.top&host=edge.tarazyar.top#CF-WS"
        )
        val tempRulesDir = File(System.getProperty("java.io.tmpdir"), "smartv2ray_test_rules3").apply { mkdirs() }
        val json = SingBoxConfigGenerator.generateConfigJson(
            configs = configs,
            initialTag = configs.first().tag,
            rulesDir = tempRulesDir,
            iranGeoBypassEnabled = true,
            forceDisableRuleSets = true
        )
        val root = JsonParser.parseString(json).asJsonObject
        val routeRules = root.getAsJsonObject("route").getAsJsonArray("rules")
        val directSuffixes = routeRules
            .map { it.asJsonObject }
            .filter { it.get("outbound")?.asString == "direct" && it.has("domain_suffix") }
            .flatMap { it.getAsJsonArray("domain_suffix").map { el -> el.asString } }

        assertTrue(directSuffixes.contains("edge.tarazyar.top"))
        assertFalse(directSuffixes.contains("tarazyar.top"))
        assertFalse(directSuffixes.contains("www.tarazyar.top"))

        val dnsRules = root.getAsJsonObject("dns").getAsJsonArray("rules")
        val directDnsSuffixes = dnsRules
            .map { it.asJsonObject }
            .filter { it.get("server")?.asString == "dns-direct" && it.has("domain_suffix") }
            .flatMap { it.getAsJsonArray("domain_suffix").map { el -> el.asString } }

        assertTrue(directDnsSuffixes.contains("edge.tarazyar.top"))
        assertFalse(directDnsSuffixes.contains("tarazyar.top"))
    }
}
