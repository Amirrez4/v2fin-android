package com.smartv2ray.app.domain.network

import com.google.gson.JsonParser
import com.smartv2ray.app.model.IspSource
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
 */
class IspDetector(
    private val lookupEndpointUrl: String = "https://ipwho.is/",
    private val cacheTtlMs: Long = 15 * 60_000L,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()
) {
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
        nowMs: Long = System.currentTimeMillis()
    ): IspInfo {
        // 1. User-assigned Wi-Fi profile label always wins
        if (!userAssignedLabel.isNullOrBlank()) {
            return IspInfo(
                ispName = userAssignedLabel.trim(),
                ispAsn = "",
                source = IspSource.USER_PROFILE
            )
        }

        // 2. Refuse public-IP lookup unless explicitly opted-in AND VPN is OFF
        if (!optInPublicIpLookup || isVpnActive) {
            return IspInfo(source = IspSource.NONE)
        }

        // 3. Return valid cached result if fresh
        val cached = cachedIsp
        if (cached != null && (nowMs - cachedAtMs) in 0L..cacheTtlMs) {
            return cached
        }

        // 4. Perform privacy-safe ASN/ISP lookup (never stores raw IP)
        return try {
            val req = Request.Builder()
                .url(lookupEndpointUrl)
                .header("Accept", "application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return IspInfo(source = IspSource.NONE)
                val body = resp.body?.string() ?: return IspInfo(source = IspSource.NONE)
                val parsed = parseIspJson(body)
                if (parsed.ispName.isNotBlank()) {
                    cachedIsp = parsed
                    cachedAtMs = nowMs
                }
                parsed
            }
        } catch (_: Exception) {
            IspInfo(source = IspSource.NONE)
        }
    }

    companion object {
        fun parseIspJson(json: String): IspInfo {
            return try {
                val root = JsonParser.parseString(json).asJsonObject
                val conn = root.getAsJsonObject("connection")
                val isp = conn?.get("isp")?.asString?.trim()
                    ?: conn?.get("org")?.asString?.trim()
                    ?: root.get("org")?.asString?.trim()
                    ?: ""
                val asn = conn?.get("asn")?.asString?.trim()?.let { if (it.startsWith("AS")) it else "AS$it" }
                    ?: ""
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
