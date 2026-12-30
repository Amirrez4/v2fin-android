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
import com.v2fin.app.core.SingBoxConfigGenerator
import com.v2fin.app.service.SmartVpnService
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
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
    @SerializedName("portal_base_url") val portalBaseUrl: String = "",
    @SerializedName("is_trial") val isTrial: Boolean = false,
    @SerializedName("trial_verify_deadline_ms") val trialVerifyDeadlineMs: Long = 0L,
    @SerializedName("trial_bot_url") val trialBotUrl: String = ""
)

data class TrialStartRequest(
    @SerializedName("device_id") val deviceId: String
)

data class TrialStatusResponse(
    @SerializedName("status") val status: String = "pending_verify",
    @SerializedName("message_fa") val messageFa: String = "",
    @SerializedName("switched_login") val switchedLogin: AuthLoginResponse? = null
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
                    future.get(800L, TimeUnit.MILLISECONDS)
                        .filterNot { isPoisonedAddress(it) }
                } catch (_: Exception) {
                    emptyList()
                }

                val bootstrapAddresses = runCatching {
                    BootstrapResolver.resolveBootstrapAddresses(hostname)
                }.getOrDefault(emptyList())

                val seen = LinkedHashSet<String>()
                val combined = mutableListOf<InetAddress>()
                // Priority: 1) Decrypted remote bootstrap server IPs, 2) Clean system DNS, 3) Legacy fallbacks
                for (addr in bootstrapAddresses + systemAddresses + fallbackAddresses) {
                    val ip = addr.hostAddress
                    if (ip != null && seen.add(ip)) {
                        combined.add(addr)
                    }
                }
                return combined.ifEmpty { fallbackAddresses }
            }
        }

        private fun isPoisonedAddress(addr: InetAddress): Boolean {
            val host = addr.hostAddress ?: return true
            // Common Iranian DPI/DNS-poisoning sinkhole subnet (10.10.34.x) and loopback/unspecified
            return host.startsWith("10.10.34.") ||
                addr.isLoopbackAddress ||
                addr.isAnyLocalAddress
        }

        /**
         * Dynamic ProxySelector: because SmartVpnService calls addDisallowedApplication(packageName)
         * to prevent sing-box/Xray socket loops, app-originated HTTP requests to tarazyar.top would
         * otherwise bypass TUN and hit Iranian DPI (Connection reset). When V2Fin VPN is connected,
         * route app API traffic through sing-box's local SOCKS5 inbound (127.0.0.1:10808) first,
         * falling back to direct if local SOCKS is unavailable or VPN is disconnected.
         */
        val vpnAwareProxySelector: ProxySelector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val host = uri?.host?.lowercase().orEmpty()
                if (host == "127.0.0.1" || host == "localhost" || host == "::1") {
                    return listOf(Proxy.NO_PROXY)
                }
                val vpnConnected = runCatching { SmartVpnService.status.value.isConnected }.getOrDefault(false)
                return if (vpnConnected) {
                    listOf(
                        Proxy(
                            Proxy.Type.SOCKS,
                            InetSocketAddress("127.0.0.1", SingBoxConfigGenerator.MAIN_SOCKS_PORT)
                        ),
                        Proxy.NO_PROXY
                    )
                } else {
                    listOf(Proxy.NO_PROXY)
                }
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
                // OkHttp automatically falls back to the next proxy in select() list (Proxy.NO_PROXY)
            }
        }

        fun createDefaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .proxySelector(vpnAwareProxySelector)
            .dns(resilientDns)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()

        fun createFragmentingOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .proxySelector(vpnAwareProxySelector)
            .dns(resilientDns)
            .socketFactory(FragmentingSocketFactory(chunkSize = 16, chunkDelayMs = 2L))
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()

        private val sharedFragmentingClient: OkHttpClient by lazy { createFragmentingOkHttpClient() }

        private fun isBlockedDomain(host: String): Boolean =
            host.equals("tarazyar.top", ignoreCase = true) || host.endsWith(".tarazyar.top", ignoreCase = true)

        private fun rewriteToBaseUrl(request: Request, baseUrl: String): Request {
            val pathAndQuery = request.url.encodedPath +
                (request.url.encodedQuery?.let { "?$it" }.orEmpty())
            val altUrl = "${baseUrl.trimEnd('/')}$pathAndQuery"
            return request.newBuilder().url(altUrl).build()
        }

        /**
         * Fast zero-VPN request executor shared by AuthApiClient, WalletApiClient, and AppUpdateChecker.
         *
         * When VPN is disconnected and target host is the blocked domain `tarazyar.top`, skips waiting
         * for poisoned DNS / reset SNI and dials the decrypted direct ingress IP base URL first (~250ms).
         * On failure, immediately force-refreshes `bootstrap.enc` in parallel across mirrors and retries.
         */
        fun <T> executeResponseWithBootstrapFallback(
            client: OkHttpClient,
            request: Request,
            parser: (okhttp3.Response) -> T
        ): T {
            val vpnConnected = runCatching { SmartVpnService.status.value.isConnected }.getOrDefault(false)
            val originalHost = request.url.host
            var lastErr: IOException? = null

            // Fast path when VPN is off: dial direct bootstrap IP URL(s) FIRST (no blocked SNI!)
            if (!vpnConnected && isBlockedDomain(originalHost)) {
                val directBases = runCatching {
                    BootstrapResolver.ensureFreshBaseUrls(forceRefresh = false)
                }.getOrDefault(emptyList())
                for (base in directBases) {
                    val directReq = rewriteToBaseUrl(request, base)
                    try {
                        return client.newCall(directReq).execute().use(parser)
                    } catch (e: IOException) {
                        if (e is AuthApiException) throw e
                        lastErr = e
                    }
                }
                // Cached direct IP failed (e.g. rotated/filtered) -> force parallel refresh across mirrors
                val refreshedBases = runCatching {
                    BootstrapResolver.ensureFreshBaseUrls(forceRefresh = true)
                }.getOrDefault(emptyList())
                for (base in refreshedBases) {
                    if (directBases.contains(base)) continue
                    val directReq = rewriteToBaseUrl(request, base)
                    try {
                        return client.newCall(directReq).execute().use(parser)
                    } catch (e: IOException) {
                        if (e is AuthApiException) throw e
                        lastErr = e
                    }
                }
                // Last resort: try original domain with fast TLS ClientHello fragmentation
                try {
                    return sharedFragmentingClient.newCall(request).execute().use(parser)
                } catch (e: IOException) {
                    if (e is AuthApiException) throw e
                    throw lastErr ?: e
                }
            }

            // VPN connected (or non-blocked target): hit original URL directly through tunnel/proxy
            try {
                return client.newCall(request).execute().use(parser)
            } catch (firstErr: IOException) {
                if (firstErr is AuthApiException || vpnConnected) throw firstErr
                val refreshedBases = runCatching {
                    BootstrapResolver.ensureFreshBaseUrls(forceRefresh = true)
                }.getOrDefault(emptyList())
                for (base in refreshedBases) {
                    val altReq = rewriteToBaseUrl(request, base)
                    if (altReq.url == request.url) continue
                    try {
                        return client.newCall(altReq).execute().use(parser)
                    } catch (e: IOException) {
                        if (e is AuthApiException) throw e
                        lastErr = e
                    }
                }
                throw lastErr ?: firstErr
            }
        }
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

    suspend fun startFreeTrial(
        deviceId: String,
        baseUrl: String = defaultBaseUrl
    ): AuthLoginResponse = withContext(Dispatchers.IO) {
        val url = "${normalizeBaseUrl(baseUrl)}/api/v1/auth/trial/start"
        val payload = gson.toJson(TrialStartRequest(deviceId = deviceId.trim()))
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

    suspend fun getTrialStatus(
        accessToken: String,
        baseUrl: String = defaultBaseUrl
    ): TrialStatusResponse = withContext(Dispatchers.IO) {
        val url = "${normalizeBaseUrl(baseUrl)}/api/v1/auth/trial/status"
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .build()
        executeJson(request, TrialStatusResponse::class.java)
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
        return try {
            executeResponseWithBootstrapFallback(httpClient, request) { response ->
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
                gson.fromJson(rawBody, clazz)
                    ?: throw AuthApiException(response.code, "پاسخ خالی از سرور دریافت شد")
            }
        } catch (e: AuthApiException) {
            throw e
        } catch (e: IOException) {
            throw mapIoException(e)
        }
    }

    private fun mapIoException(e: IOException): AuthApiException = when (e) {
        is UnknownHostException -> AuthApiException(0, "خطا در دسترسی به سرور احراز هویت (DNS)", isUnauthorized = false)
        else -> AuthApiException(0, e.message ?: "خطا در ارتباط با سرور", isUnauthorized = false)
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        return if (trimmed.isBlank()) DEFAULT_BASE_URL else trimmed
    }
}
