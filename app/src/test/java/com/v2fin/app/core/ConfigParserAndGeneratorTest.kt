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

    @Test
    @Suppress("UNCHECKED_CAST")
    fun parsesHysteria2NormalAndPortHoppingMportVariants() {
        val sampleText = """
            hysteria2://hy2pass@13.140.95.158:9443?insecure=1&obfs=salamander&obfs-password=s1&alpn=h3#HY2-Single
            hysteria2://hy2pass@13.140.95.158:9443?insecure=1&obfs=salamander&obfs-password=s1&mport=25000-35000&alpn=h3#HY2-Hop-Default
            hy2://hy2pass@[2a13:7c00:9:16:f816:3eff:fec1:acf6]:9443?insecure=1&mport=25000-35000,40000-41000&hop_interval=45s#HY2-IPv6-Hop
            hy2://hy2pass@13.140.95.158:9443?mport=bad-range&hop=20#HY2-Invalid-Mport
        """.trimIndent()

        val configs = ConfigParser.parseBulkText(sampleText)
        assertEquals(4, configs.size)

        // 1. Standard single-port Hysteria2
        val single = configs[0]
        assertEquals(9443, single.port)
        assertEquals(9443, single.singBoxOutboundJson["server_port"])
        assertFalse(single.singBoxOutboundJson.containsKey("server_ports"))
        assertFalse(single.singBoxOutboundJson.containsKey("hop_interval"))

        // 2. Port-hopping with mport=25000-35000 -> colon format, server_port omitted, default hop_interval 30s
        val hop = configs[1]
        assertEquals(9443, hop.port)
        assertFalse(hop.singBoxOutboundJson.containsKey("server_port"))
        assertEquals(listOf("25000:35000"), hop.singBoxOutboundJson["server_ports"] as List<String>)
        assertEquals("30s", hop.singBoxOutboundJson["hop_interval"])

        // 3. IPv6 + multi-range mport + explicit hop_interval
        val hopV6 = configs[2]
        assertEquals("2a13:7c00:9:16:f816:3eff:fec1:acf6", hopV6.server)
        assertEquals("2a13:7c00:9:16:f816:3eff:fec1:acf6", hopV6.singBoxOutboundJson["server"])
        assertFalse(hopV6.singBoxOutboundJson.containsKey("server_port"))
        assertEquals(listOf("25000:35000", "40000:41000"), hopV6.singBoxOutboundJson["server_ports"] as List<String>)
        assertEquals("45s", hopV6.singBoxOutboundJson["hop_interval"])

        // 4. Invalid mport cleanly falls back to single server_port
        val invalid = configs[3]
        assertEquals(9443, invalid.singBoxOutboundJson["server_port"])
        assertFalse(invalid.singBoxOutboundJson.containsKey("server_ports"))

        // Verify sing-box JSON generation preserves server_ports and hop_interval without server_port
        val tempRulesDir = File(System.getProperty("java.io.tmpdir"), "smartv2ray_test_hy2").apply { mkdirs() }
        val mainJson = SingBoxConfigGenerator.generateConfigJson(
            configs = configs,
            initialTag = hop.tag,
            rulesDir = tempRulesDir,
            iranGeoBypassEnabled = true,
            forceDisableRuleSets = true
        )
        val outbounds = JsonParser.parseString(mainJson).asJsonObject.getAsJsonArray("outbounds")
        val hopOut = outbounds.first { it.asJsonObject.get("tag").asString == hop.tag }.asJsonObject
        assertFalse(hopOut.has("server_port"))
        assertEquals("25000:35000", hopOut.getAsJsonArray("server_ports")[0].asString)
        assertEquals("30s", hopOut.get("hop_interval").asString)
    }

    @Test
    fun generatesValidXraySidecarForXhttpReality6443AndXhttpTls5443() {
        val extraEncoded = "%7B%22xPaddingBytes%22%3A%22100-1000%22%2C%22xmux%22%3A%7B%22maxConcurrency%22%3A%2216-32%22%7D%7D"
        val sampleText = """
            vless://550e8400-e29b-41d4-a716-446655440000@13.140.95.158:6443?security=reality&type=xhttp&mode=stream-one&path=%2Fxh&extra=$extraEncoded&sni=pypi.org&fp=chrome&pbk=pubKeyABC&sid=12ab&spx=%2F#XHTTP
            vless://550e8400-e29b-41d4-a716-446655440001@13.140.95.158:5443?security=tls&type=xhttp&mode=stream-up&path=%2Fxtls&extra=$extraEncoded&fp=randomized&alpn=h2%2Chttp%2F1.1&insecure=1#VLESS-XHTTP-TLS
            vless://550e8400-e29b-41d4-a716-446655440002@13.140.95.158:5443?security=tls&type=xhttp&mode=packet-up&path=%2Fxpkt&sni=13.140.95.158&fp=chrome#VLESS-XHTTP-PacketUp
        """.trimIndent()

        val configs = ConfigParser.parseBulkText(sampleText)
        assertEquals(3, configs.size)

        val sidecarJson = XraySidecarManager.generateSidecarConfigJson(configs)
        val root = JsonParser.parseString(sidecarJson).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds")
        assertEquals(3, outbounds.size())

        // 1. XHTTP Reality (6443, stream-one, pypi.org, chrome, extra xPaddingBytes + xmux)
        val realityStream = outbounds[0].asJsonObject.getAsJsonObject("streamSettings")
        assertEquals("xhttp", realityStream.get("network").asString)
        assertEquals("reality", realityStream.get("security").asString)
        val realityXhttp = realityStream.getAsJsonObject("xhttpSettings")
        assertEquals("stream-one", realityXhttp.get("mode").asString)
        assertEquals("100-1000", realityXhttp.getAsJsonObject("extra").get("xPaddingBytes").asString)
        assertEquals(
            "16-32",
            realityXhttp.getAsJsonObject("extra").getAsJsonObject("xmux").get("maxConcurrency").asString
        )
        val realitySettings = realityStream.getAsJsonObject("realitySettings")
        assertEquals("pypi.org", realitySettings.get("serverName").asString)
        assertEquals("chrome", realitySettings.get("fingerprint").asString)

        // 2. VLESS-XHTTP-TLS (5443, stream-up, randomized fp, no raw IP SNI)
        val tlsStream = outbounds[1].asJsonObject.getAsJsonObject("streamSettings")
        assertEquals("tls", tlsStream.get("security").asString)
        assertEquals("stream-up", tlsStream.getAsJsonObject("xhttpSettings").get("mode").asString)
        val tlsSettings = tlsStream.getAsJsonObject("tlsSettings")
        assertFalse(tlsSettings.has("serverName"))
        assertEquals("randomized", tlsSettings.get("fingerprint").asString)
        assertEquals(true, tlsSettings.get("allowInsecure").asBoolean)

        // 3. Explicit raw-IP SNI on TLS is also omitted and packet-up mode is preserved
        val pktStream = outbounds[2].asJsonObject.getAsJsonObject("streamSettings")
        assertEquals("packet-up", pktStream.getAsJsonObject("xhttpSettings").get("mode").asString)
        assertFalse(pktStream.getAsJsonObject("tlsSettings").has("serverName"))
    }

    @Test
    fun preservesIpv4SanServerNameForIpv6XhttpTlsEndpoint() {
        val uri = "vless://550e8400-e29b-41d4-a716-446655440003@[2a13:7c00:9:16:f816:3eff:fec1:acf6]:5443" +
            "?alpn=h2%2Chttp%2F1.1&extra=%7B%22mode%22%3A%22stream-up%22%2C%22xPaddingBytes%22%3A%22100-1000%22%7D" +
            "&fp=chrome&mode=stream-up&path=%2F336d12cae9&security=tls&sni=13.140.95.158&type=xhttp#VLESS-XHTTP-TLS-V6"
        val configs = ConfigParser.parseBulkText(uri)
        assertEquals(1, configs.size)

        val sidecarJson = XraySidecarManager.generateSidecarConfigJson(configs)
        val root = JsonParser.parseString(sidecarJson).asJsonObject
        val outbounds = root.getAsJsonArray("outbounds")
        assertEquals(1, outbounds.size())
        val tlsSettings = outbounds[0].asJsonObject
            .getAsJsonObject("streamSettings")
            .getAsJsonObject("tlsSettings")
        assertEquals("13.140.95.158", tlsSettings.get("serverName").asString)
        assertEquals("chrome", tlsSettings.get("fingerprint").asString)
    }

    @Test
    fun routesVlessPostQuantumEncryptionTcpHttpToXraySidecarAndStripsFromSingBox() {
        val enc = "mlkem768x25519plus.random.0rtt.100-111-1111.75-0-111.50-0-3333.MrXVZ06Ciq2JBkfuJv-h8v7x8cXenaUjIGdtHbk5nR8"
        val uri = "vless://550e8400-e29b-41d4-a716-446655440004@185.178.35.169:8880" +
            "?encryption=$enc&headerType=http&host=hetzner.com&path=%2F&security=none&type=tcp#VLESS-PQ-HTTP"
        val configs = ConfigParser.parseBulkText(uri)
        assertEquals(1, configs.size)

        val cfg = configs[0]
        assertTrue(XraySidecarManager.isVlessEncryptedConfig(cfg))
        assertTrue(XraySidecarManager.needsXraySidecar(cfg))
        assertEquals(enc, cfg.singBoxOutboundJson["encryption"])
        assertEquals("http", cfg.singBoxOutboundJson["tcp_header_type"])
        assertEquals("hetzner.com", cfg.singBoxOutboundJson["tcp_host"])

        val sidecarJson = XraySidecarManager.generateSidecarConfigJson(configs)
        val root = JsonParser.parseString(sidecarJson).asJsonObject
        val out = root.getAsJsonArray("outbounds")[0].asJsonObject
        val user = out.getAsJsonObject("settings")
            .getAsJsonArray("vnext")[0].asJsonObject
            .getAsJsonArray("users")[0].asJsonObject
        assertEquals(enc, user.get("encryption").asString)
        val stream = out.getAsJsonObject("streamSettings")
        assertEquals("tcp", stream.get("network").asString)
        assertEquals("none", stream.get("security").asString)
        val hdr = stream.getAsJsonObject("tcpSettings").getAsJsonObject("header")
        assertEquals("http", hdr.get("type").asString)
        assertEquals("hetzner.com", hdr.getAsJsonObject("request").getAsJsonObject("headers").getAsJsonArray("Host")[0].asString)

        val tempRulesDir = File(System.getProperty("java.io.tmpdir"), "smartv2ray_test_pq").apply { mkdirs() }
        val mainJson = SingBoxConfigGenerator.generateConfigJson(
            configs = configs,
            initialTag = cfg.tag,
            rulesDir = tempRulesDir,
            iranGeoBypassEnabled = true,
            forceDisableRuleSets = true
        )
        val sbOut = JsonParser.parseString(mainJson).asJsonObject
            .getAsJsonArray("outbounds")
            .first { it.asJsonObject.get("tag").asString == cfg.tag }.asJsonObject
        assertEquals("socks", sbOut.get("type").asString)
        assertEquals(XraySidecarManager.PRIMARY_BASE_PORT, sbOut.get("server_port").asInt)
    }
}
