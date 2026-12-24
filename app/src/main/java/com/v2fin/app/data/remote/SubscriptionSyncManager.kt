package com.v2fin.app.data.remote

import com.v2fin.app.core.ConfigParser
import com.v2fin.app.model.ProxyConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class EndpointHealth(
    val url: String,
    val lastSuccessAtMs: Long = 0L,
    val lastDelayMs: Long = 0L,
    val consecutiveFailures: Int = 0,
    val lastError: String = ""
) {
    val isHealthy: Boolean get() = consecutiveFailures < 3
}

data class SubscriptionFetchResult(
    val success: Boolean,
    val configs: List<ProxyConfig> = emptyList(),
    val usedEndpoint: String = "",
    val fetchedAtMs: Long = System.currentTimeMillis(),
    val errorSummary: String = "",
    val keptPreviousConfigs: Boolean = false
)

/**
 * Resilient multi-endpoint subscription importer & updater.
 *
 * - Works without VPN whenever any direct/IPv4/IPv6/CDN mirror endpoint is reachable.
 * - Preserves strict HTTPS certificate & hostname verification.
 * - Orders endpoints by historical health + latency, retries transient failures with backoff,
 *   and NEVER overwrites existing valid configs on empty/corrupt/failed responses.
 */
class SubscriptionSyncManager(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(AuthApiClient.resilientDns)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(18, TimeUnit.SECONDS)
        .build(),
    private val backoffDelaysMs: List<Long> = listOf(250L, 750L)
) {
    private val endpointHealthMap = ConcurrentHashMap<String, EndpointHealth>()

    fun endpointSnapshots(): List<EndpointHealth> =
        endpointHealthMap.values.sortedBy { it.consecutiveFailures }

    fun prioritizeEndpoints(urls: List<String>): List<String> {
        val unique = urls.map { it.trim() }.filter { isSupportedEndpointUrl(it) }.distinct()
        return unique.sortedWith(
            compareBy<String>(
                { (endpointHealthMap[it]?.consecutiveFailures ?: 0) >= 3 },
                { endpointHealthMap[it]?.consecutiveFailures ?: 0 },
                { endpointHealthMap[it]?.lastDelayMs?.takeIf { d -> d > 0 } ?: Long.MAX_VALUE }
            )
        )
    }

    suspend fun fetchAndParse(
        endpoints: List<String>,
        fallbackConfigs: List<ProxyConfig> = emptyList()
    ): SubscriptionFetchResult = withContext(Dispatchers.IO) {
        val ordered = prioritizeEndpoints(endpoints)
        if (ordered.isEmpty()) {
            return@withContext SubscriptionFetchResult(
                success = false,
                configs = fallbackConfigs,
                errorSummary = "آدرس معتبری برای Subscription وارد نشده است (http/https).",
                keptPreviousConfigs = fallbackConfigs.isNotEmpty()
            )
        }

        val errors = mutableListOf<String>()
        for (url in ordered) {
            val attempts = 1 + backoffDelaysMs.size
            for (attempt in 0 until attempts) {
                if (attempt > 0) {
                    delay(backoffDelaysMs[attempt - 1])
                }
                val startNs = System.nanoTime()
                val outcome = tryFetchSingle(url)
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)

                if (outcome.configs.isNotEmpty()) {
                    endpointHealthMap[url] = EndpointHealth(
                        url = url,
                        lastSuccessAtMs = System.currentTimeMillis(),
                        lastDelayMs = elapsedMs,
                        consecutiveFailures = 0,
                        lastError = ""
                    )
                    return@withContext SubscriptionFetchResult(
                        success = true,
                        configs = outcome.configs,
                        usedEndpoint = url,
                        fetchedAtMs = System.currentTimeMillis(),
                        keptPreviousConfigs = false
                    )
                }

                val prevFail = endpointHealthMap[url]?.consecutiveFailures ?: 0
                endpointHealthMap[url] = EndpointHealth(
                    url = url,
                    lastSuccessAtMs = endpointHealthMap[url]?.lastSuccessAtMs ?: 0L,
                    lastDelayMs = endpointHealthMap[url]?.lastDelayMs ?: 0L,
                    consecutiveFailures = prevFail + 1,
                    lastError = outcome.error
                )
                if (attempt == attempts - 1) {
                    errors.add("${summarizeHost(url)}: ${outcome.error}")
                }
            }
        }

        // Preserve last valid configs on failure
        SubscriptionFetchResult(
            success = false,
            configs = fallbackConfigs,
            errorSummary = errors.joinToString(" | ").ifBlank { "دریافت Subscription از همه مسیرها ناموفق بود." },
            keptPreviousConfigs = fallbackConfigs.isNotEmpty()
        )
    }

    private data class SingleFetchOutcome(
        val configs: List<ProxyConfig> = emptyList(),
        val error: String = ""
    )

    private fun tryFetchSingle(url: String): SingleFetchOutcome {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "V2Fin-Android/2.2")
                .header("Accept", "text/plain, application/json")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return SingleFetchOutcome(error = "HTTP ${resp.code}")
                }
                val body = resp.body?.string()?.trim().orEmpty()
                if (body.isBlank()) {
                    return SingleFetchOutcome(error = "پاسخ خالی")
                }
                val parsed = ConfigParser.parseBulkText(body)
                if (parsed.isEmpty()) {
                    SingleFetchOutcome(error = "هیچ کانفیگ معتبری در پاسخ نبود")
                } else {
                    SingleFetchOutcome(configs = parsed)
                }
            }
        } catch (e: Exception) {
            SingleFetchOutcome(error = e.message ?: e::class.java.simpleName)
        }
    }

    companion object {
        fun isSupportedEndpointUrl(raw: String): Boolean {
            val s = raw.trim().lowercase()
            return (s.startsWith("https://") || s.startsWith("http://")) && s.length > 10
        }

        fun summarizeHost(url: String): String {
            return runCatching {
                val u = java.net.URI(url)
                u.host ?: url.take(32)
            }.getOrDefault(url.take(32))
        }

        fun isIpv6Host(host: String): Boolean {
            return runCatching {
                host.contains(":") && InetAddress.getByName(host) is java.net.Inet6Address
            }.getOrDefault(host.contains(":"))
        }
    }
}
