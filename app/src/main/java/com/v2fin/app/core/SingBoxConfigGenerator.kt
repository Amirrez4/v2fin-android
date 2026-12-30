package com.v2fin.app.core

import com.google.gson.GsonBuilder
import com.v2fin.app.model.ProxyConfig
import com.v2fin.app.service.XraySidecarManager
import java.io.File

object SingBoxConfigGenerator {
    const val MAIN_SOCKS_PORT = 10808
    const val PROBE_SOCKS_PORT = 10809
    const val CLASH_API_PORT = 9090

    // Isolated ports for lightweight background probing when VPN is OFF
    const val BG_PROBE_SOCKS_PORT = 10819
    const val BG_CLASH_API_PORT = 9099

    const val AUTO_SELECTOR_TAG = "auto-selector"
    const val PROBE_SELECTOR_TAG = "probe-selector"

    private val gson = GsonBuilder().setPrettyPrinting().create()

    @Suppress("UNCHECKED_CAST")
    private fun sanitizeOutboundForSingBox(raw: Map<String, Any>, tag: String): MutableMap<String, Any> {
        val out = raw.toMutableMap()
        out["tag"] = tag
        out.remove("encryption")
        out.remove("tcp_header_type")
        out.remove("tcp_host")
        out.remove("tcp_path")

        val tls = (out["tls"] as? Map<String, Any>)?.toMutableMap()
        if (tls != null) {
            tls.remove("pin_sha256")
            tls.remove("pinSHA256")
            val reality = (tls["reality"] as? Map<String, Any>)?.toMutableMap()
            if (reality != null) {
                reality.remove("spider_x")
                tls["reality"] = reality
            }
            out["tls"] = tls
        }
        return out
    }

    private fun deduplicateOutbounds(
        configs: List<ProxyConfig>,
        xhttpBasePort: Int = XraySidecarManager.PRIMARY_BASE_PORT,
        xhttpPortMap: Map<String, Int>? = null
    ): Pair<List<String>, List<Map<String, Any>>> {
        val resolvedXhttpPorts = xhttpPortMap ?: XraySidecarManager.assignPorts(configs, basePort = xhttpBasePort)
        val usedTags = mutableSetOf<String>()
        val normalizedOutbounds = mutableListOf<Map<String, Any>>()
        val proxyTags = mutableListOf<String>()
        val deferredUnbackedXhttp = mutableListOf<Pair<String, Int>>()

        configs.forEachIndexed { idx, cfg ->
            var tag = cfg.tag.ifBlank { "proxy_$idx" }
            var suffix = 1
            while (!usedTags.add(tag)) {
                tag = "${cfg.tag}_$suffix"
                suffix++
            }

            if (XraySidecarManager.needsXraySidecar(cfg)) {
                val sidecarPort = resolvedXhttpPorts[tag]
                if (sidecarPort != null) {
                    proxyTags.add(tag)
                    normalizedOutbounds.add(
                        mapOf(
                            "type" to "socks",
                            "tag" to tag,
                            "server" to "127.0.0.1",
                            "server_port" to sidecarPort
                        )
                    )
                } else {
                    deferredUnbackedXhttp.add(tag to (xhttpBasePort + idx))
                }
            } else {
                proxyTags.add(tag)
                normalizedOutbounds.add(sanitizeOutboundForSingBox(cfg.singBoxOutboundJson, tag))
            }
        }

        // Graceful fallback if all configs are XHTTP and libxray.so is absent: keep valid selector schema
        if (proxyTags.isEmpty() && deferredUnbackedXhttp.isNotEmpty()) {
            deferredUnbackedXhttp.forEach { (tag, port) ->
                proxyTags.add(tag)
                normalizedOutbounds.add(
                    mapOf(
                        "type" to "socks",
                        "tag" to tag,
                        "server" to "127.0.0.1",
                        "server_port" to port
                    )
                )
            }
        }

        return proxyTags to normalizedOutbounds
    }

    /**
     * Minimal, zero-TUN sing-box config used strictly by BackgroundProbeWorker
     * when the main VPN is OFF (runs for ~15-20s on isolated ports 10819/9099).
     */
    fun generateProbeOnlyConfigJson(
        configs: List<ProxyConfig>,
        probePort: Int = BG_PROBE_SOCKS_PORT,
        clashApiPort: Int = BG_CLASH_API_PORT,
        xhttpBasePort: Int = XraySidecarManager.BG_BASE_PORT,
        xhttpPortMap: Map<String, Int>? = null
    ): String {
        val (proxyTags, normalizedOutbounds) = deduplicateOutbounds(
            configs = configs,
            xhttpBasePort = xhttpBasePort,
            xhttpPortMap = xhttpPortMap
        )
        val defaultTag = proxyTags.first()

        val outbounds = mutableListOf<Map<String, Any>>()
        outbounds.add(
            mapOf(
                "type" to "selector",
                "tag" to PROBE_SELECTOR_TAG,
                "outbounds" to proxyTags,
                "default" to defaultTag
            )
        )
        outbounds.addAll(normalizedOutbounds)
        outbounds.add(mapOf("type" to "direct", "tag" to "direct"))

        val root = linkedMapOf<String, Any>(
            "log" to mapOf("level" to "error", "timestamp" to false),
            "dns" to mapOf(
                "servers" to listOf(
                    mapOf("tag" to "dns-direct", "address" to "local", "detour" to "direct"),
                    mapOf("tag" to "dns-fallback", "address" to "8.8.8.8", "detour" to "direct")
                ),
                "final" to "dns-direct",
                "strategy" to "ipv4_only"
            ),
            "inbounds" to listOf(
                mapOf(
                    "type" to "mixed",
                    "tag" to "probe-in",
                    "listen" to "127.0.0.1",
                    "listen_port" to probePort
                )
            ),
            "outbounds" to outbounds,
            "route" to linkedMapOf<String, Any>(
                "rules" to listOf(
                    mapOf("inbound" to listOf("probe-in"), "outbound" to PROBE_SELECTOR_TAG)
                ),
                "final" to PROBE_SELECTOR_TAG
            ),
            "experimental" to mapOf(
                "clash_api" to mapOf(
                    "external_controller" to "127.0.0.1:$clashApiPort"
                )
            )
        )
        return gson.toJson(root)
    }

    fun generateConfigJson(
        configs: List<ProxyConfig>,
        initialTag: String,
        rulesDir: File,
        iranGeoBypassEnabled: Boolean,
        forceDisableRuleSets: Boolean = false,
        xhttpBasePort: Int = XraySidecarManager.PRIMARY_BASE_PORT,
        xhttpPortMap: Map<String, Int>? = null
    ): String {
        val (proxyTags, normalizedOutbounds) = deduplicateOutbounds(
            configs = configs,
            xhttpBasePort = xhttpBasePort,
            xhttpPortMap = xhttpPortMap
        )
        val defaultTag = if (proxyTags.contains(initialTag)) initialTag else proxyTags.first()
        val outbounds = mutableListOf<Map<String, Any>>()

        // 1. Main user traffic selector (hot-swapped via Clash API without disconnect)
        outbounds.add(
            mapOf(
                "type" to "selector",
                "tag" to AUTO_SELECTOR_TAG,
                "outbounds" to proxyTags,
                "default" to defaultTag
            )
        )

        // 2. Isolated probe selector (used exclusively by SmartProbeManager on port 10809)
        outbounds.add(
            mapOf(
                "type" to "selector",
                "tag" to PROBE_SELECTOR_TAG,
                "outbounds" to proxyTags,
                "default" to defaultTag
            )
        )

        // 3. All user V2Ray proxy configs (XHTTP mapped to local Xray SOCKS5 sidecar ports)
        outbounds.addAll(normalizedOutbounds)

        // 4. Direct outbound (sing-box v1.11 uses route actions for dns/block)
        outbounds.add(mapOf("type" to "direct", "tag" to "direct"))

        val geositeFile = File(rulesDir, "geosite-ir.srs")
        val geoipFile = File(rulesDir, "geoip-ir.srs")
        val hasRuleSets = !forceDisableRuleSets &&
            iranGeoBypassEnabled &&
            geositeFile.exists() && geositeFile.length() > 100 &&
            geoipFile.exists() && geoipFile.length() > 100

        val dnsRules = mutableListOf<Map<String, Any>>(
            mapOf("outbound" to "any", "server" to "dns-direct"),
            mapOf("domain_suffix" to listOf("edge.tarazyar.top"), "server" to "dns-direct")
        )
        if (iranGeoBypassEnabled) {
            dnsRules.add(mapOf("domain_suffix" to listOf(".ir"), "server" to "dns-direct"))
            if (hasRuleSets) {
                dnsRules.add(mapOf("rule_set" to listOf("geosite-ir"), "server" to "dns-direct"))
            }
        }

        // NOTE: tarazyar.top & www.tarazyar.top are intentionally NOT bypassed to direct,
        // so when VPN is connected, API sync & portal traffic route safely through the tunnel.
        val routeRules = mutableListOf<Map<String, Any>>(
            mapOf("action" to "sniff"),
            mapOf("protocol" to "dns", "action" to "hijack-dns"),
            mapOf("inbound" to listOf("probe-in"), "outbound" to PROBE_SELECTOR_TAG),
            mapOf("ip_is_private" to true, "outbound" to "direct"),
            mapOf("domain_suffix" to listOf("edge.tarazyar.top"), "outbound" to "direct")
        )

        if (iranGeoBypassEnabled) {
            routeRules.add(mapOf("domain_suffix" to listOf(".ir"), "outbound" to "direct"))
            if (hasRuleSets) {
                routeRules.add(mapOf("rule_set" to listOf("geosite-ir", "geoip-ir"), "outbound" to "direct"))
            }
        }

        val ruleSets = mutableListOf<Map<String, Any>>()
        if (hasRuleSets) {
            ruleSets.add(
                mapOf(
                    "tag" to "geosite-ir",
                    "type" to "local",
                    "format" to "binary",
                    "path" to geositeFile.absolutePath
                )
            )
            ruleSets.add(
                mapOf(
                    "tag" to "geoip-ir",
                    "type" to "local",
                    "format" to "binary",
                    "path" to geoipFile.absolutePath
                )
            )
        }

        val directDnsAddress = "local"

        val root = linkedMapOf<String, Any>(
            "log" to mapOf(
                "level" to "warn",
                "timestamp" to true
            ),
            "dns" to mapOf(
                "servers" to listOf(
                    mapOf(
                        "tag" to "dns-proxy",
                        "address" to "https://1.1.1.1/dns-query",
                        "address_resolver" to "dns-direct",
                        "detour" to AUTO_SELECTOR_TAG
                    ),
                    mapOf(
                        "tag" to "dns-direct",
                        "address" to directDnsAddress,
                        "detour" to "direct"
                    ),
                    mapOf(
                        "tag" to "dns-fallback",
                        "address" to "8.8.8.8",
                        "detour" to "direct"
                    )
                ),
                "rules" to dnsRules,
                "final" to "dns-proxy",
                "strategy" to "ipv4_only"
            ),
            "inbounds" to listOf(
                mapOf(
                    "type" to "mixed",
                    "tag" to "main-in",
                    "listen" to "127.0.0.1",
                    "listen_port" to MAIN_SOCKS_PORT
                ),
                mapOf(
                    "type" to "mixed",
                    "tag" to "probe-in",
                    "listen" to "127.0.0.1",
                    "listen_port" to PROBE_SOCKS_PORT
                )
            ),
            "outbounds" to outbounds,
            "route" to linkedMapOf<String, Any>(
                "rules" to routeRules,
                "rule_set" to ruleSets,
                "final" to AUTO_SELECTOR_TAG
            ),
            "experimental" to mapOf(
                "clash_api" to mapOf(
                    "external_controller" to "127.0.0.1:$CLASH_API_PORT"
                )
            )
        )

        return gson.toJson(root)
    }
}
