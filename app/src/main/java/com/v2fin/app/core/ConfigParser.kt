package com.v2fin.app.core

import android.net.Uri
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.v2fin.app.model.ProxyConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.TimeUnit

object ConfigParser {
    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun fetchSubscriptionText(url: String): String {
        val req = Request.Builder()
            .url(url.trim())
            .header("User-Agent", "v2rayNG/1.9.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body?.string()?.trim() ?: ""
            return tryDecodeBase64IfNeeded(body)
        }
    }

    private fun tryDecodeBase64IfNeeded(raw: String): String {
        val lower = raw.lowercase()
        if (
            lower.contains("vless://") ||
            lower.contains("vmess://") ||
            lower.contains("trojan://") ||
            lower.contains("ss://") ||
            lower.contains("hysteria2://") ||
            lower.contains("hy2://")
        ) {
            return raw
        }
        return try {
            val clean = raw.replace("\n", "").replace("\r", "").trim()
            val decoded = String(Base64.decode(clean, Base64.DEFAULT), Charsets.UTF_8)
            if (decoded.contains("://")) decoded else raw
        } catch (_: Exception) {
            raw
        }
    }

    fun parseBulkText(text: String): List<ProxyConfig> {
        val decoded = tryDecodeBase64IfNeeded(text.trim())
        val lines = decoded.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val result = mutableListOf<ProxyConfig>()
        val usedTags = mutableSetOf<String>()

        lines.forEachIndexed { idx, line ->
            val parsed = when {
                line.startsWith("vless://", ignoreCase = true) -> parseVless(line, idx)
                line.startsWith("vmess://", ignoreCase = true) -> parseVmess(line, idx)
                line.startsWith("trojan://", ignoreCase = true) -> parseTrojan(line, idx)
                line.startsWith("ss://", ignoreCase = true) -> parseShadowsocks(line, idx)
                line.startsWith("hysteria2://", ignoreCase = true) ||
                    line.startsWith("hy2://", ignoreCase = true) -> parseHysteria2(line, idx)
                else -> null
            }
            if (parsed != null) {
                var uniqueTag = parsed.tag
                var counter = 1
                while (usedTags.contains(uniqueTag)) {
                    uniqueTag = "${parsed.tag}_$counter"
                    counter++
                }
                usedTags.add(uniqueTag)
                val fixedOutbound = parsed.singBoxOutboundJson.toMutableMap()
                fixedOutbound["tag"] = uniqueTag
                result.add(parsed.copy(tag = uniqueTag, singBoxOutboundJson = fixedOutbound))
            }
        }
        return result
    }

    private fun newUniqueTag(prefix: String): String {
        return "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(8)}"
    }

    private fun parseVless(uriStr: String, index: Int): ProxyConfig? {
        return try {
            val uri = Uri.parse(uriStr)
            val uuid = uri.userInfo?.takeIf { it.isNotBlank() } ?: return null
            val host = uri.host?.trim('[', ']')?.takeIf { it.isNotBlank() } ?: return null
            val port = if (uri.port > 0) uri.port else 443
            val name = decodeFragment(uri.fragment, "VLESS-$host-$index")
            val tag = newUniqueTag("proxy_vless")

            val security = uri.getQueryParameter("security")?.takeIf { it.isNotBlank() } ?: "none"
            val type = uri.getQueryParameter("type")?.takeIf { it.isNotBlank() } ?: "tcp"
            val encryption = uri.getQueryParameter("encryption")?.takeIf {
                it.isNotBlank() && !it.equals("none", ignoreCase = true)
            }
            val headerType = uri.getQueryParameter("headerType")?.takeIf { it.isNotBlank() }
            val sni = uri.getQueryParameter("sni")?.takeIf { it.isNotBlank() } ?: host
            val fp = uri.getQueryParameter("fp")?.takeIf { it.isNotBlank() } ?: "chrome"
            val rawFlow = uri.getQueryParameter("flow")?.takeIf { it.isNotBlank() }
            val flow = rawFlow?.let {
                if (it.startsWith("xtls-rprx-vision")) "xtls-rprx-vision" else it
            }
            val pbk = uri.getQueryParameter("pbk")?.takeIf { it.isNotBlank() }
            val sid = uri.getQueryParameter("sid") ?: ""
            val spx = uri.getQueryParameter("spx")?.takeIf { it.isNotBlank() }
            val alpnList = parseAlpnList(uri.getQueryParameter("alpn"))
            val allowInsecure = isTruthyFlag(uri.getQueryParameter("allowInsecure")) ||
                isTruthyFlag(uri.getQueryParameter("insecure"))

            val outbound = mutableMapOf<String, Any>(
                "type" to "vless",
                "tag" to tag,
                "server" to host,
                "server_port" to port,
                "uuid" to uuid,
                "packet_encoding" to "xudp"
            )
            if (!encryption.isNullOrBlank()) {
                outbound["encryption"] = encryption
            }
            if (type.equals("tcp", ignoreCase = true) && headerType.equals("http", ignoreCase = true)) {
                outbound["tcp_header_type"] = "http"
                uri.getQueryParameter("host")?.takeIf { it.isNotBlank() }?.let { outbound["tcp_host"] = it }
                uri.getQueryParameter("path")?.takeIf { it.isNotBlank() }?.let { outbound["tcp_path"] = it }
            }
            if (!flow.isNullOrBlank()) {
                outbound["flow"] = flow
            }

            if (security.equals("tls", ignoreCase = true) || security.equals("reality", ignoreCase = true)) {
                val tlsMap = mutableMapOf<String, Any>(
                    "enabled" to true,
                    "server_name" to sni,
                    "insecure" to allowInsecure,
                    "utls" to mapOf("enabled" to true, "fingerprint" to fp)
                )
                if (alpnList.isNotEmpty()) {
                    tlsMap["alpn"] = alpnList
                }
                if (security.equals("reality", ignoreCase = true) && !pbk.isNullOrBlank()) {
                    val realityMap = mutableMapOf<String, Any>(
                        "enabled" to true,
                        "public_key" to pbk,
                        "short_id" to sid
                    )
                    if (!spx.isNullOrBlank()) {
                        realityMap["spider_x"] = spx
                    }
                    tlsMap["reality"] = realityMap
                }
                outbound["tls"] = tlsMap
            }

            buildTransport(
                type = type,
                path = uri.getQueryParameter("path"),
                hostHeader = uri.getQueryParameter("host"),
                serviceName = uri.getQueryParameter("serviceName"),
                mode = uri.getQueryParameter("mode"),
                extra = uri.getQueryParameter("extra")
            )?.let { outbound["transport"] = it }

            ProxyConfig(
                id = UUID.randomUUID().toString(),
                tag = tag,
                name = name,
                protocol = "VLESS",
                server = host,
                port = port,
                rawUri = uriStr,
                singBoxOutboundJson = outbound
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseVmess(uriStr: String, index: Int): ProxyConfig? {
        return try {
            val encoded = uriStr.removePrefix("vmess://").trim()
            val jsonStr = String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
            val obj = gson.fromJson(jsonStr, JsonObject::class.java)

            val host = obj.get("add")?.asString?.takeIf { it.isNotBlank() } ?: return null
            val port = obj.get("port")?.asString?.toIntOrNull() ?: return null
            val uuid = obj.get("id")?.asString?.takeIf { it.isNotBlank() } ?: return null
            val alterId = obj.get("aid")?.asString?.toIntOrNull() ?: 0
            val scy = obj.get("scy")?.asString?.takeIf { it.isNotBlank() } ?: "auto"
            val net = obj.get("net")?.asString?.takeIf { it.isNotBlank() } ?: "tcp"
            val tls = obj.get("tls")?.asString ?: ""
            val sni = obj.get("sni")?.asString?.takeIf { it.isNotBlank() }
                ?: obj.get("host")?.asString?.takeIf { it.isNotBlank() }
                ?: host
            val path = obj.get("path")?.asString
            val hostHeader = obj.get("host")?.asString
            val ps = obj.get("ps")?.asString?.takeIf { it.isNotBlank() } ?: "VMess-$host-$index"
            val tag = newUniqueTag("proxy_vmess")

            val outbound = mutableMapOf<String, Any>(
                "type" to "vmess",
                "tag" to tag,
                "server" to host,
                "server_port" to port,
                "uuid" to uuid,
                "security" to scy,
                "alter_id" to alterId
            )

            if (tls.equals("tls", ignoreCase = true)) {
                outbound["tls"] = mapOf(
                    "enabled" to true,
                    "server_name" to sni,
                    "insecure" to false,
                    "utls" to mapOf("enabled" to true, "fingerprint" to "chrome")
                )
            }

            buildTransport(
                type = net,
                path = path,
                hostHeader = hostHeader,
                serviceName = path
            )?.let { outbound["transport"] = it }

            ProxyConfig(
                id = UUID.randomUUID().toString(),
                tag = tag,
                name = ps,
                protocol = "VMess",
                server = host,
                port = port,
                rawUri = uriStr,
                singBoxOutboundJson = outbound
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseTrojan(uriStr: String, index: Int): ProxyConfig? {
        return try {
            val uri = Uri.parse(uriStr)
            val password = uri.userInfo?.takeIf { it.isNotBlank() } ?: return null
            val host = uri.host?.trim('[', ']')?.takeIf { it.isNotBlank() } ?: return null
            val port = if (uri.port > 0) uri.port else 443
            val name = decodeFragment(uri.fragment, "Trojan-$host-$index")
            val tag = newUniqueTag("proxy_trojan")

            val sni = uri.getQueryParameter("sni")?.takeIf { it.isNotBlank() } ?: host
            val fp = uri.getQueryParameter("fp")?.takeIf { it.isNotBlank() } ?: "chrome"
            val type = uri.getQueryParameter("type")?.takeIf { it.isNotBlank() } ?: "tcp"
            val alpnList = parseAlpnList(uri.getQueryParameter("alpn"))
            val allowInsecure = isTruthyFlag(uri.getQueryParameter("allowInsecure")) ||
                isTruthyFlag(uri.getQueryParameter("insecure"))

            val tlsMap = mutableMapOf<String, Any>(
                "enabled" to true,
                "server_name" to sni,
                "insecure" to allowInsecure,
                "utls" to mapOf("enabled" to true, "fingerprint" to fp)
            )
            if (alpnList.isNotEmpty()) {
                tlsMap["alpn"] = alpnList
            }

            val outbound = mutableMapOf<String, Any>(
                "type" to "trojan",
                "tag" to tag,
                "server" to host,
                "server_port" to port,
                "password" to password,
                "tls" to tlsMap
            )

            buildTransport(
                type = type,
                path = uri.getQueryParameter("path"),
                hostHeader = uri.getQueryParameter("host"),
                serviceName = uri.getQueryParameter("serviceName"),
                mode = uri.getQueryParameter("mode"),
                extra = uri.getQueryParameter("extra")
            )?.let { outbound["transport"] = it }

            ProxyConfig(
                id = UUID.randomUUID().toString(),
                tag = tag,
                name = name,
                protocol = "Trojan",
                server = host,
                port = port,
                rawUri = uriStr,
                singBoxOutboundJson = outbound
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseHysteria2(uriStr: String, index: Int): ProxyConfig? {
        return try {
            val normalized = when {
                uriStr.startsWith("hy2://", ignoreCase = true) -> "hysteria2://" + uriStr.substring(6)
                uriStr.startsWith("hysteria2://", ignoreCase = true) -> "hysteria2://" + uriStr.substring(12)
                else -> uriStr
            }
            val uri = Uri.parse(normalized)
            val password = uri.userInfo?.takeIf { it.isNotBlank() } ?: return null
            val host = uri.host?.trim('[', ']')?.takeIf { it.isNotBlank() } ?: return null
            val port = if (uri.port > 0) uri.port else 443
            val name = decodeFragment(uri.fragment, "HY2-$host-$index")
            val tag = newUniqueTag("proxy_hy2")

            val sni = uri.getQueryParameter("sni")?.takeIf { it.isNotBlank() }
                ?: uri.getQueryParameter("peer")?.takeIf { it.isNotBlank() }
                ?: host
            val insecure = isTruthyFlag(uri.getQueryParameter("insecure")) ||
                isTruthyFlag(uri.getQueryParameter("allowInsecure"))
            val obfs = uri.getQueryParameter("obfs")?.takeIf {
                it.isNotBlank() && !it.equals("none", ignoreCase = true)
            }
            val obfsPassword = uri.getQueryParameter("obfs-password")?.takeIf { it.isNotBlank() }
            val upMbps = parseMbps(uri.getQueryParameter("upmbps") ?: uri.getQueryParameter("up"))
            val downMbps = parseMbps(uri.getQueryParameter("downmbps") ?: uri.getQueryParameter("down"))
            val pinSha256 = (uri.getQueryParameter("pinSHA256") ?: uri.getQueryParameter("pinsha256"))
                ?.takeIf { it.isNotBlank() }
            val alpnList = parseAlpnList(uri.getQueryParameter("alpn"))
            val serverPorts = parseHysteria2PortRanges(uri.getQueryParameter("mport"))
            val hopInterval = parseHopInterval(
                uri.getQueryParameter("hop_interval") ?: uri.getQueryParameter("hop")
            )

            val tlsMap = mutableMapOf<String, Any>(
                "enabled" to true,
                "server_name" to sni,
                "insecure" to insecure
            )
            if (alpnList.isNotEmpty()) {
                tlsMap["alpn"] = alpnList
            }
            if (!pinSha256.isNullOrBlank()) {
                tlsMap["pin_sha256"] = pinSha256
            }

            val outbound = mutableMapOf<String, Any>(
                "type" to "hysteria2",
                "tag" to tag,
                "server" to host,
                "password" to password,
                "tls" to tlsMap
            )
            if (serverPorts.isNotEmpty()) {
                // sing-box v1.11.4 uses colon-delimited server_ports ranges and omits server_port
                outbound["server_ports"] = serverPorts
                outbound["hop_interval"] = hopInterval
            } else {
                outbound["server_port"] = port
            }
            if (upMbps != null && upMbps > 0) {
                outbound["up_mbps"] = upMbps
            }
            if (downMbps != null && downMbps > 0) {
                outbound["down_mbps"] = downMbps
            }
            if (!obfs.isNullOrBlank() && !obfsPassword.isNullOrBlank()) {
                outbound["obfs"] = mapOf(
                    "type" to obfs,
                    "password" to obfsPassword
                )
            }

            ProxyConfig(
                id = UUID.randomUUID().toString(),
                tag = tag,
                name = name,
                protocol = "Hysteria2",
                server = host,
                port = port,
                rawUri = uriStr,
                singBoxOutboundJson = outbound
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseShadowsocks(uriStr: String, index: Int): ProxyConfig? {
        return try {
            val noPrefix = uriStr.removePrefix("ss://")
            val hashParts = noPrefix.split("#", limit = 2)
            val name = decodeFragment(hashParts.getOrNull(1), "SS-$index")
            val mainPart = hashParts[0].split("?", limit = 2)[0]

            val methodPass: String
            val hostPort: String
            if (mainPart.contains("@")) {
                val atParts = mainPart.split("@", limit = 2)
                methodPass = try {
                    String(Base64.decode(atParts[0], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
                } catch (_: Exception) {
                    URLDecoder.decode(atParts[0], "UTF-8")
                }
                hostPort = atParts[1]
            } else {
                val full = String(Base64.decode(mainPart, Base64.DEFAULT), Charsets.UTF_8)
                val atParts = full.split("@", limit = 2)
                methodPass = atParts[0]
                hostPort = atParts[1]
            }

            val mp = methodPass.split(":", limit = 2)
            val method = mp[0]
            val password = mp[1]
            val lastColon = hostPort.lastIndexOf(":")
            val host = hostPort.substring(0, lastColon).trim('[', ']')
            val port = hostPort.substring(lastColon + 1).toInt()
            val tag = newUniqueTag("proxy_ss")

            val outbound = mapOf<String, Any>(
                "type" to "shadowsocks",
                "tag" to tag,
                "server" to host,
                "server_port" to port,
                "method" to method,
                "password" to password
            )

            ProxyConfig(
                id = UUID.randomUUID().toString(),
                tag = tag,
                name = name,
                protocol = "Shadowsocks",
                server = host,
                port = port,
                rawUri = uriStr,
                singBoxOutboundJson = outbound
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildTransport(
        type: String,
        path: String?,
        hostHeader: String?,
        serviceName: String?,
        mode: String? = null,
        extra: String? = null
    ): Map<String, Any>? {
        return when (type.lowercase()) {
            "ws" -> {
                val map = mutableMapOf<String, Any>(
                    "type" to "ws",
                    "path" to (path?.takeIf { it.isNotBlank() } ?: "/")
                )
                if (!hostHeader.isNullOrBlank()) {
                    map["headers"] = mapOf("Host" to hostHeader)
                }
                map
            }
            "grpc" -> mapOf(
                "type" to "grpc",
                "service_name" to (serviceName?.takeIf { it.isNotBlank() } ?: "")
            )
            "httpupgrade" -> {
                val map = mutableMapOf<String, Any>(
                    "type" to "httpupgrade",
                    "path" to (path?.takeIf { it.isNotBlank() } ?: "/")
                )
                if (!hostHeader.isNullOrBlank()) {
                    map["host"] = hostHeader
                }
                map
            }
            "xhttp", "splithttp" -> {
                val map = mutableMapOf<String, Any>(
                    "type" to "xhttp",
                    "mode" to (mode?.takeIf { it.isNotBlank() } ?: "auto"),
                    "path" to (path?.takeIf { it.isNotBlank() } ?: "/")
                )
                if (!hostHeader.isNullOrBlank()) {
                    map["host"] = hostHeader
                }
                if (!extra.isNullOrBlank()) {
                    map["extra"] = extra
                }
                map
            }
            else -> null
        }
    }

    private fun parseAlpnList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun isTruthyFlag(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        return raw == "1" || raw.equals("true", ignoreCase = true)
    }

    private fun parseMbps(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        return Regex("\\d+").find(raw)?.value?.toIntOrNull()
    }

    /**
     * Parses Hysteria2 `mport` values (e.g. `25000-35000`, `25000:35000`, or comma-separated
     * ranges/ports) into sing-box v1.11.4 `server_ports` colon format (`["25000:35000"]`).
     */
    internal fun parseHysteria2PortRanges(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val result = LinkedHashSet<String>()
        raw.split(",").forEach { token ->
            val clean = token.trim()
            if (clean.isEmpty()) return@forEach
            val sep = when {
                clean.contains('-') -> '-'
                clean.contains(':') -> ':'
                else -> null
            }
            if (sep != null) {
                val parts = clean.split(sep, limit = 2)
                val start = parts.getOrNull(0)?.trim()?.toIntOrNull()
                val end = parts.getOrNull(1)?.trim()?.toIntOrNull()
                if (start != null && end != null && start in 1..65535 && end in 1..65535 && start <= end) {
                    result.add("$start:$end")
                }
            } else {
                val single = clean.toIntOrNull()
                if (single != null && single in 1..65535) {
                    result.add("$single:$single")
                }
            }
        }
        return result.toList()
    }

    internal fun parseHopInterval(raw: String?): String {
        val clean = raw?.trim()?.lowercase().orEmpty()
        if (clean.isEmpty()) return "30s"
        clean.toIntOrNull()?.let { secs ->
            return "${secs.coerceIn(5, 3600)}s"
        }
        val durationPattern = Regex("^\\d+(ms|s|m|h)(\\d+(ms|s|m|h))*$")
        return if (durationPattern.matches(clean)) clean else "30s"
    }

    private fun decodeFragment(fragment: String?, fallback: String): String {
        if (fragment.isNullOrBlank()) return fallback
        return try {
            URLDecoder.decode(fragment, "UTF-8").ifBlank { fallback }
        } catch (_: Exception) {
            fragment
        }
    }
}
