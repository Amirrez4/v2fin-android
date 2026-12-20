package com.v2fin.app.data.remote

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.v2fin.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class AccountDto(
    @SerializedName("username") val username: String = "",
    @SerializedName("email") val email: String = "",
    @SerializedName("sub_id") val subId: String = "",
    @SerializedName("enabled") val enabled: Boolean = true,
    @SerializedName("used_bytes") val usedBytes: Long = 0L,
    @SerializedName("total_bytes") val totalBytes: Long = 0L,
    @SerializedName("expiry_epoch_ms") val expiryEpochMs: Long = 0L,
    @SerializedName("is_unlimited") val isUnlimited: Boolean = false
)

data class AuthLoginRequest(
    @SerializedName("username") val username: String,
    @SerializedName("password") val password: String
)

data class AuthLoginResponse(
    @SerializedName("access_token") val accessToken: String = "",
    @SerializedName("token_type") val tokenType: String = "bearer",
    @SerializedName("account") val account: AccountDto = AccountDto(),
    @SerializedName("configs") val configs: List<String> = emptyList(),
    @SerializedName("iran_bypass_packages") val iranBypassPackages: List<String> = emptyList(),
    @SerializedName("iran_bypass_domains") val iranBypassDomains: List<String> = emptyList(),
    @SerializedName("clean_cf_ips") val cleanCfIps: List<String> = emptyList(),
    @SerializedName("sync_interval_minutes") val syncIntervalMinutes: Int = 15,
    @SerializedName("operator_hints") val operatorHints: Map<String, List<String>> = emptyMap(),
    @SerializedName("wallet_balance_usd_cents") val walletBalanceUsdCents: Long = 0L,
    @SerializedName("wallet_balance_irr") val walletBalanceIrr: Long = 0L,
    @SerializedName("referral_code") val referralCode: String = "",
    @SerializedName("portal_base_url") val portalBaseUrl: String = ""
)

data class TelegramInitResponse(
    @SerializedName("nonce") val nonce: String = "",
    @SerializedName("expires_in_sec") val expiresInSec: Int = 300,
    @SerializedName("bot_username") val botUsername: String = "v2Fin_bot",
    @SerializedName("bot_url") val botUrl: String = ""
)

data class TelegramPollResponse(
    @SerializedName("status") val status: String = "pending",
    @SerializedName("access_token") val accessToken: String? = null,
    @SerializedName("token_type") val tokenType: String = "bearer",
    @SerializedName("account") val account: AccountDto? = null,
    @SerializedName("configs") val configs: List<String> = emptyList(),
    @SerializedName("iran_bypass_packages") val iranBypassPackages: List<String> = emptyList(),
    @SerializedName("iran_bypass_domains") val iranBypassDomains: List<String> = emptyList(),
    @SerializedName("clean_cf_ips") val cleanCfIps: List<String> = emptyList(),
    @SerializedName("sync_interval_minutes") val syncIntervalMinutes: Int = 15
)

data class ClientSyncResponse(
    @SerializedName("account") val account: AccountDto = AccountDto(),
    @SerializedName("configs") val configs: List<String> = emptyList(),
    @SerializedName("iran_bypass_packages") val iranBypassPackages: List<String> = emptyList(),
    @SerializedName("iran_bypass_domains") val iranBypassDomains: List<String> = emptyList(),
    @SerializedName("clean_cf_ips") val cleanCfIps: List<String> = emptyList(),
    @SerializedName("sync_interval_minutes") val syncIntervalMinutes: Int = 15,
    @SerializedName("operator_hints") val operatorHints: Map<String, List<String>> = emptyMap(),
    @SerializedName("wallet_balance_usd_cents") val walletBalanceUsdCents: Long = 0L,
    @SerializedName("wallet_balance_irr") val walletBalanceIrr: Long = 0L,
    @SerializedName("referral_code") val referralCode: String = "",
    @SerializedName("portal_base_url") val portalBaseUrl: String = ""
)

private data class ApiErrorDetail(
    @SerializedName("detail") val detail: String? = null
)

class AuthApiException(
    val statusCode: Int,
    override val message: String,
    val isUnauthorized: Boolean = statusCode == 401 || statusCode == 403
) : IOException(message)

/**
 * HTTP client for the companion SmartV2Ray server API (`https://tarazyar.top/api/v1/...`).
 *
 * Includes a resilient Cloudflare fallback DNS resolver for `tarazyar.top` so clients inside Iran
 * can authenticate and sync configs BEFORE establishing the VPN tunnel, even when system DNS
 * times out or returns sinkhole addresses.
 */
class AuthApiClient(
    private val defaultBaseUrl: String = DEFAULT_BASE_URL,
    client: OkHttpClient? = null
) {
    companion object {
        val DEFAULT_BASE_URL: String get() = BuildConfig.DEFAULT_API_BASE_URL.ifBlank { "https://tarazyar.top" }
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val TARAZYAR_FALLBACK_IPS = listOf(
            byteArrayOf(188.toByte(), 114, 99, 224.toByte()),
            byteArrayOf(172.toByte(), 64, 229.toByte(), 10),
            byteArrayOf(104, 16, 213.toByte(), 74)
        )

        private val dnsExecutor = Executors.newCachedThreadPool { r ->
            Thread(r, "auth-dns-lookup").apply { isDaemon = true }
        }

        val resilientDns: Dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val isTargetHost = hostname.equals("tarazyar.top", ignoreCase = true) ||
                    hostname.endsWith(".tarazyar.top", ignoreCase = true)

                if (!isTargetHost) {
                    return Dns.SYSTEM.lookup(hostname)
                }

                val fallbackAddresses = TARAZYAR_FALLBACK_IPS.map { ipBytes ->
                    InetAddress.getByAddress(hostname, ipBytes)
                }

                val systemAddresses = try {
                    val future = CompletableFuture.supplyAsync({
                        Dns.SYSTEM.lookup(hostname)
                    }, dnsExecutor)
                    future.get(2500L, TimeUnit.MILLISECONDS)
                        .filterNot { isPoisonedAddress(it) }
                } catch (_: Exception) {
                    emptyList()
                }

                return if (systemAddresses.isNotEmpty()) {
                    val seen = systemAddresses.mapNotNull { it.hostAddress }.toMutableSet()
                    val combined = systemAddresses.toMutableList()
                    for (fb in fallbackAddresses) {
                        val ip = fb.hostAddress
                        if (ip != null && seen.add(ip)) {
                            combined.add(fb)
                        }
                    }
                    combined
                } else {
                    fallbackAddresses
                }
            }
        }

        private fun isPoisonedAddress(addr: InetAddress): Boolean {
            val host = addr.hostAddress ?: return true
            // Common Iranian DPI/DNS-poisoning sinkhole subnet (10.10.34.x) and loopback/unspecified
            return host.startsWith("10.10.34.") ||
                addr.isLoopbackAddress ||
                addr.isAnyLocalAddress
        }

        fun createDefaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(resilientDns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    private val gson = Gson()
    private val httpClient: OkHttpClient = client ?: createDefaultOkHttpClient()

    suspend fun login(
        username: String,
        password: String,
        baseUrl: String = defaultBaseUrl
    ): AuthLoginResponse = withContext(Dispatchers.IO) {
        val url = "${normalizeBaseUrl(baseUrl)}/api/v1/auth/login"
        val payload = gson.toJson(AuthLoginRequest(username = username.trim(), password = password))
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()
        executeJson(request, AuthLoginResponse::class.java)
    }

    suspend fun initTelegramLogin(
        baseUrl: String = defaultBaseUrl
    ): TelegramInitResponse = withContext(Dispatchers.IO) {
        val url = "${normalizeBaseUrl(baseUrl)}/api/v1/auth/telegram/init"
        val request = Request.Builder()
            .url(url)
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .build()
        executeJson(request, TelegramInitResponse::class.java)
    }

    suspend fun pollTelegramLogin(
        nonce: String,
        baseUrl: String = defaultBaseUrl
    ): TelegramPollResponse = withContext(Dispatchers.IO) {
        val base = normalizeBaseUrl(baseUrl)
        val parsedUrl = "$base/api/v1/auth/telegram/poll".toHttpUrlOrNull()
            ?: throw AuthApiException(0, "آدرس سرور نامعتبر است")
        val url = parsedUrl.newBuilder()
            .addQueryParameter("nonce", nonce)
            .build()
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .build()
        executeJson(request, TelegramPollResponse::class.java)
    }

    suspend fun syncClient(
        accessToken: String,
        baseUrl: String = defaultBaseUrl
    ): ClientSyncResponse = withContext(Dispatchers.IO) {
        val url = "${normalizeBaseUrl(baseUrl)}/api/v1/client/sync"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .build()
        executeJson(request, ClientSyncResponse::class.java)
    }

    private fun <T> executeJson(request: Request, clazz: Class<T>): T {
        try {
            httpClient.newCall(request).execute().use { response ->
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = try {
                        gson.fromJson(rawBody, ApiErrorDetail::class.java)?.detail
                    } catch (_: Exception) {
                        null
                    }
                    val msg = detail?.takeIf { it.isNotBlank() }
                        ?: "خطای سرور (${response.code})"
                    throw AuthApiException(response.code, msg)
                }
                return gson.fromJson(rawBody, clazz)
                    ?: throw AuthApiException(response.code, "پاسخ خالی از سرور دریافت شد")
            }
        } catch (e: AuthApiException) {
            throw e
        } catch (e: UnknownHostException) {
            throw AuthApiException(0, "خطا در دسترسی به سرور احراز هویت (DNS)", isUnauthorized = false)
        } catch (e: IOException) {
            throw AuthApiException(0, e.message ?: "خطا در ارتباط با سرور", isUnauthorized = false)
        }
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        return if (trimmed.isBlank()) DEFAULT_BASE_URL else trimmed
    }
}
