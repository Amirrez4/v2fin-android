package com.v2fin.app.data.remote

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.v2fin.app.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class BootstrapPayload(
    @SerializedName("version") val version: Int = 1,
    @SerializedName("api_ips") val apiIps: List<String> = emptyList(),
    @SerializedName("api_ipv6") val apiIpv6: List<String> = emptyList(),
    @SerializedName("api_base_urls") val apiBaseUrls: List<String> = emptyList(),
    @SerializedName("updated_at") val updatedAt: Long = 0L
)

/**
 * Fetches and decrypts an AES-256-GCM encrypted `bootstrap.enc` file from redundant GitHub/CDN
 * mirrors so V2Fin can discover the active API server IP for `tarazyar.top` during first-time
 * login even when Iranian ISP DNS is poisoned (10.10.34.x) or Cloudflare IPs are blocked.
 *
 * Wire format of `bootstrap.enc`: Base64(12-byte IV || ciphertext || 16-byte GCM tag).
 * The decrypted IPs are only used inside [AuthApiClient.resilientDns]; TLS certificate
 * verification against `tarazyar.top` remains strictly enforced.
 */
object BootstrapResolver {

    private const val PREF_NAME = "v2fin_bootstrap_cache"
    private const val KEY_CACHED_IPS = "cached_api_ips_csv"
    private const val KEY_CACHED_BASE_URLS = "cached_api_base_urls_csv"
    private const val KEY_CACHED_UPDATED_AT = "cached_updated_at"
    private const val KEY_CACHED_AT_MS = "cached_at_ms"
    private const val CACHE_TTL_MS = 30L * 60L * 1000L // 30 minutes
    private const val MIN_FETCH_COOLDOWN_MS = 10_000L
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BITS = 128

    private val gson = Gson()
    private val lastFetchAttemptMs = AtomicLong(0L)
    private val mirrorExecutor = java.util.concurrent.Executors.newFixedThreadPool(4) { r ->
        Thread(r, "bootstrap-mirror").apply { isDaemon = true }
    }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var inMemoryIps: List<String> = emptyList()

    @Volatile
    private var inMemoryBaseUrls: List<String> = emptyList()

    @Volatile
    private var inMemoryUpdatedAt: Long = 0L

    // Ordered by reliability & purge speed (gcore dropped due to stale CDN lag)
    private val defaultMirrors = listOf(
        "https://raw.githubusercontent.com/Amirrez4/v2fin-android/main/bootstrap.enc",
        "https://fastly.jsdelivr.net/gh/Amirrez4/v2fin-android@main/bootstrap.enc",
        "https://cdn.jsdelivr.net/gh/Amirrez4/v2fin-android@main/bootstrap.enc",
        "https://testingcf.jsdelivr.net/gh/Amirrez4/v2fin-android@main/bootstrap.enc"
    )

    // Plain fast client for healthy CDN/GitHub mirrors (no ClientHello fragmentation sleep)
    private val fastBootstrapHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    // Fragmenting fallback only if plain mirror fetch fails completely
    private val bootstrapHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .socketFactory(FragmentingSocketFactory(chunkSize = 16, chunkDelayMs = 2L))
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        val cached = loadCachedIps()
        if (cached.isNotEmpty()) {
            inMemoryIps = cached
        }
        val cachedUrls = loadCachedBaseUrls()
        if (cachedUrls.isNotEmpty()) {
            inMemoryBaseUrls = cachedUrls
        }
        inMemoryUpdatedAt = loadCachedUpdatedAt()
    }

    /**
     * Returns decrypted API server IPs (IPv4 + IPv6) from cache, refreshing in parallel across
     * mirrors if the cache is empty, expired, or force-refreshed. Picks the payload with the
     * highest `updated_at` so stale CDN mirrors can never overwrite a fresher IP.
     */
    fun resolveBootstrapAddresses(
        hostname: String,
        forceRefresh: Boolean = false
    ): List<InetAddress> {
        val now = System.currentTimeMillis()
        val cached = inMemoryIps.ifEmpty { loadCachedIps() }
        val cachedAt = loadCachedAtMs()
        val needsRefresh = forceRefresh || cached.isEmpty() || (now - cachedAt > CACHE_TTL_MS)

        val ips = if (needsRefresh && canAttemptFetch(now, forceRefresh)) {
            fetchAndDecryptFromMirrors(forceRefresh).takeIf { it.isNotEmpty() }?.also { fresh ->
                inMemoryIps = fresh
                saveCachedIps(fresh, now)
            } ?: cached
        } else {
            cached
        }

        return ips.mapNotNull { rawIp ->
            runCatching {
                val parsed = InetAddress.getByName(rawIp)
                InetAddress.getByAddress(hostname, parsed.address)
            }.getOrNull()
        }
    }

    /**
     * Ensures direct HTTPS API base URLs (e.g. `https://185.178.34.72`) are available without
     * blocking on DNS-poisoned/SNI-blocked `tarazyar.top`.
     */
    fun ensureFreshBaseUrls(forceRefresh: Boolean = false): List<String> {
        val now = System.currentTimeMillis()
        val cached = inMemoryBaseUrls.ifEmpty { loadCachedBaseUrls() }
        val cachedAt = loadCachedAtMs()
        val needsRefresh = forceRefresh || cached.isEmpty() || (now - cachedAt > CACHE_TTL_MS)
        if (needsRefresh && canAttemptFetch(now, forceRefresh)) {
            val freshIps = fetchAndDecryptFromMirrors(forceRefresh)
            if (freshIps.isNotEmpty()) {
                inMemoryIps = freshIps
                saveCachedIps(freshIps, now)
            }
        }
        return inMemoryBaseUrls.ifEmpty { loadCachedBaseUrls() }
    }

    private fun canAttemptFetch(nowMs: Long, force: Boolean): Boolean {
        val prev = lastFetchAttemptMs.get()
        val cooldown = if (force) 2_500L else MIN_FETCH_COOLDOWN_MS
        if (nowMs - prev < cooldown) return false
        return lastFetchAttemptMs.compareAndSet(prev, nowMs)
    }

    internal fun selectFreshestPayload(candidates: List<BootstrapPayload>): BootstrapPayload? {
        return candidates
            .filter { it.apiIps.isNotEmpty() || it.apiIpv6.isNotEmpty() || it.apiBaseUrls.isNotEmpty() }
            .maxByOrNull { it.updatedAt }
    }

    private fun fetchFromMirrorsParallel(client: OkHttpClient, keyHex: String, bypassCacheQuery: Boolean): BootstrapPayload? {
        val futures = defaultMirrors.map { baseUrl ->
            val url = if (bypassCacheQuery) "$baseUrl?t=${System.currentTimeMillis() / 1000}" else baseUrl
            java.util.concurrent.CompletableFuture.supplyAsync({
                runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header("Cache-Control", "no-cache")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body?.string()?.trim().orEmpty()
                        if (body.isEmpty()) return@use null
                        decryptPayload(body, keyHex)
                    }
                }.getOrNull()
            }, mirrorExecutor)
        }

        val collected = java.util.Collections.synchronizedList(mutableListOf<BootstrapPayload>())
        val latch = java.util.concurrent.CountDownLatch(futures.size)
        var firstSuccessAtMs = 0L
        futures.forEach { f ->
            f.whenComplete { payload, _ ->
                if (payload != null) {
                    collected.add(payload)
                    if (firstSuccessAtMs == 0L) {
                        firstSuccessAtMs = System.currentTimeMillis()
                    }
                }
                latch.countDown()
            }
        }

        // Wait up to 4.5s total, or 900ms grace after the first mirror answers so fresher mirrors win
        val start = System.currentTimeMillis()
        while (latch.count > 0) {
            val elapsed = System.currentTimeMillis() - start
            if (elapsed >= 4_500L) break
            if (firstSuccessAtMs > 0L && System.currentTimeMillis() - firstSuccessAtMs >= 900L) break
            runCatching { latch.await(100L, TimeUnit.MILLISECONDS) }
        }
        return selectFreshestPayload(collected.toList())
    }

    private fun fetchAndDecryptFromMirrors(forceRefresh: Boolean): List<String> {
        val keyHex = BuildConfig.BOOTSTRAP_KEY_HEX.trim()
        if (keyHex.length != 64) return emptyList()

        val payload = fetchFromMirrorsParallel(fastBootstrapHttp, keyHex, bypassCacheQuery = forceRefresh)
            ?: fetchFromMirrorsParallel(bootstrapHttp, keyHex, bypassCacheQuery = forceRefresh)
            ?: return emptyList()

        if (payload.updatedAt > 0L && payload.updatedAt < inMemoryUpdatedAt && inMemoryIps.isNotEmpty() && !forceRefresh) {
            return inMemoryIps
        }
        if (payload.updatedAt > 0L) {
            inMemoryUpdatedAt = payload.updatedAt
            saveCachedUpdatedAt(payload.updatedAt)
        }

        val combined = (payload.apiIps + payload.apiIpv6)
            .map { it.trim().trim('[', ']') }
            .filter { isValidSafeIp(it) }
            .distinct()
        val urls = payload.apiBaseUrls
            .map { it.trim().trimEnd('/') }
            .filter { it.startsWith("https://") || it.startsWith("http://") }
            .distinct()
        if (urls.isNotEmpty()) {
            inMemoryBaseUrls = urls
            saveCachedBaseUrls(urls)
        }
        return combined
    }

    internal fun decryptPayload(base64Token: String, keyHex: String): BootstrapPayload? {
        return try {
            val keyBytes = hexToBytes(keyHex)
            if (keyBytes.size != 32) return null
            val raw = Base64.decode(base64Token.trim(), Base64.DEFAULT)
            if (raw.size <= GCM_IV_BYTES + 16) return null

            val iv = raw.copyOfRange(0, GCM_IV_BYTES)
            val cipherTextWithTag = raw.copyOfRange(GCM_IV_BYTES, raw.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secretKey = SecretKeySpec(keyBytes, "AES")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            val plainBytes = cipher.doFinal(cipherTextWithTag)
            val json = String(plainBytes, Charsets.UTF_8)
            gson.fromJson(json, BootstrapPayload::class.java)
        } catch (_: Exception) {
            null
        }
    }

    internal fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex length" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    internal fun isValidSafeIp(ip: String): Boolean {
        if (ip.isBlank() || ip.startsWith("10.10.34.")) return false
        return try {
            val addr = InetAddress.getByName(ip)
            !addr.isLoopbackAddress && !addr.isAnyLocalAddress && !addr.isLinkLocalAddress
        } catch (_: Exception) {
            false
        }
    }

    private fun loadCachedIps(): List<String> {
        val ctx = appContext ?: return emptyList()
        val prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val csv = prefs.getString(KEY_CACHED_IPS, "").orEmpty()
        return csv.split(",").map { it.trim() }.filter { isValidSafeIp(it) }
    }

    private fun loadCachedAtMs(): Long {
        val ctx = appContext ?: return 0L
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_CACHED_AT_MS, 0L)
    }

    fun getBootstrapBaseUrls(): List<String> =
        inMemoryBaseUrls.ifEmpty { loadCachedBaseUrls() }

    private fun loadCachedBaseUrls(): List<String> {
        val ctx = appContext ?: return emptyList()
        val csv = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_CACHED_BASE_URLS, "").orEmpty()
        return csv.split(",").map { it.trim() }.filter { it.startsWith("https://") || it.startsWith("http://") }
    }

    private fun saveCachedBaseUrls(urls: List<String>) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CACHED_BASE_URLS, urls.joinToString(","))
            .apply()
    }

    private fun saveCachedIps(ips: List<String>, nowMs: Long) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CACHED_IPS, ips.joinToString(","))
            .putLong(KEY_CACHED_AT_MS, nowMs)
            .apply()
    }

    private fun loadCachedUpdatedAt(): Long {
        val ctx = appContext ?: return 0L
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_CACHED_UPDATED_AT, 0L)
    }

    private fun saveCachedUpdatedAt(updatedAt: Long) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_CACHED_UPDATED_AT, updatedAt)
            .apply()
    }
}
