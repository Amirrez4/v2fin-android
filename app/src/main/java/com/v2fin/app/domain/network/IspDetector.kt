package com.v2fin.app.domain.network

import com.google.gson.JsonParser
import com.v2fin.app.model.IspSource
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class IspInfo(
    val ispName: String = "",
    val ispAsn: String = "",
    val source: IspSource = IspSource.NONE
)

/**
 * Privacy-preserving Wi-Fi / Fixed-Line ISP detector.
 *
 * Non-negotiable rules:
 * 1. NEVER infers Wi-Fi ISP from SIM carrier, SSID string, or DNS IP.
 * 2. Prefers explicit user-assigned network profile labels (zero network calls).
 * 3. Only performs optional public-IP ASN lookup when BOTH:
 *    - `optInPublicIpLookup == true`, AND
 *    - `isVpnActive == false` (refuses lookup while VPN is connected so VPN exit IP is never misattributed).
 * 4. Supports multi-provider fallback (`ipwho.is`, `ipapi.co`, `api.ip.sb`).
 */
class IspDetector(
    private val lookupEndpoints: List<String> = listOf(
        "https://ipwho.is/",
        "https://ipapi.co/json/",
        "https://api.ip.sb/geoip"
    ),
    private val cacheTtlMs: Long = 15 * 60_000L,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()
) {
    // Secondary constructor kept backwards compatible for unit tests passing single endpoint
    constructor(
        lookupEndpointUrl: String,
        cacheTtlMs: Long = 15 * 60_000L,
        httpClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    ) : this(listOf(lookupEndpointUrl), cacheTtlMs, httpClient)

    @Volatile
    private var cachedIsp: IspInfo? = null
    @Volatile
    private var cachedAtMs: Long = 0L

    fun invalidateCache() {
        cachedIsp = null
        cachedAtMs = 0L
    }

    fun resolveWifiIsp(
        userAssignedLabel: String?,
        optInPublicIpLookup: Boolean,
        isVpnActive: Boolean,
        isNetworkValidated: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): IspInfo {
        if (!userAssignedLabel.isNullOrBlank()) {
            return IspInfo(
                ispName = userAssignedLabel.trim(),
                ispAsn = "",
                source = IspSource.USER_PROFILE
            )
        }

        // Refuse lookup if disabled, VPN is ON (avoid misidentifying VPN exit), or Wi-Fi has no internet
        if (!optInPublicIpLookup || isVpnActive || !isNetworkValidated) {
            return IspInfo(source = IspSource.NONE)
        }

        val cached = cachedIsp
        if (cached != null && (nowMs - cachedAtMs) in 0L..cacheTtlMs) {
            return cached
        }

        for (endpoint in lookupEndpoints) {
            val result = tryFetchFromEndpoint(endpoint)
            if (result.ispName.isNotBlank()) {
                cachedIsp = result
                cachedAtMs = nowMs
                return result
            }
        }
        return IspInfo(source = IspSource.NONE)
    }

    private fun tryFetchFromEndpoint(url: String): IspInfo {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "V2Fin-Android/2.2")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return IspInfo(source = IspSource.NONE)
                val body = resp.body?.string() ?: return IspInfo(source = IspSource.NONE)
                parseIspJson(body)
            }
        } catch (_: Exception) {
            IspInfo(source = IspSource.NONE)
        }
    }

    companion object {
        fun parseIspJson(json: String): IspInfo {
            return try {
                val root = JsonParser.parseString(json).asJsonObject
                val conn = if (root.has("connection") && root.get("connection").isJsonObject) {
                    root.getAsJsonObject("connection")
                } else null

                val isp = conn?.get("isp")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: conn?.get("org")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: root.get("isp")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: root.get("organization")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: root.get("org")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: root.get("asn_organization")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: ""

                val rawAsn = conn?.get("asn")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: root.get("asn")?.takeIf { !it.isJsonNull }?.asString?.trim()
                    ?: ""
                val asn = if (rawAsn.isNotBlank()) {
                    if (rawAsn.startsWith("AS", ignoreCase = true)) rawAsn.uppercase() else "AS$rawAsn"
                } else ""

                if (isp.isBlank()) {
                    IspInfo(source = IspSource.NONE)
                } else {
                    IspInfo(ispName = isp, ispAsn = asn, source = IspSource.OPT_IN_PUBLIC_IP)
                }
            } catch (_: Exception) {
                IspInfo(source = IspSource.NONE)
            }
        }
    }
}
