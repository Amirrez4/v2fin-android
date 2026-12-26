package com.v2fin.app.data

import com.v2fin.app.core.ConfigParser
import com.v2fin.app.data.remote.AccountDto
import com.v2fin.app.data.remote.AuthApiClient
import com.v2fin.app.data.remote.AuthApiException
import com.v2fin.app.model.AuthState
import com.v2fin.app.model.ClientAccount
import com.v2fin.app.model.ClientTier
import com.v2fin.app.model.SyncBundle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Coordinates client authentication (username/password & Telegram one-tap bot login),
 * secure session persistence via [AppRepository], and automatic config/quota syncing.
 */
sealed class TrialStatusOutcome {
    object Pending : TrialStatusOutcome()
    data class Verified(val messageFa: String) : TrialStatusOutcome()
    data class SwitchedToExisting(val username: String, val messageFa: String) : TrialStatusOutcome()
    data class Revoked(val messageFa: String) : TrialStatusOutcome()
}

class AuthRepository(
    private val appRepository: AppRepository,
    private val apiClient: AuthApiClient = AuthApiClient()
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var telegramPollJob: Job? = null

    private val _authState = MutableStateFlow<AuthState>(loadInitialAuthState())
    val authState: StateFlow<AuthState> = _authState.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncFeedback = MutableStateFlow<String?>(null)
    val syncFeedback: StateFlow<String?> = _syncFeedback.asStateFlow()

    private var syncIntervalMinutes: Int = 15

    private fun loadInitialAuthState(): AuthState {
        val token = appRepository.loadAuthToken()
        val account = appRepository.loadClientAccount()
        return when {
            !token.isNullOrBlank() && account != null -> AuthState.Authenticated(
                account = account,
                accessToken = token,
                lastSyncAtMs = appRepository.loadLastSyncAtMs()
            )
            else -> AuthState.Unauthenticated
        }
    }

    suspend fun loginWithCredentials(username: String, password: String): Result<SyncBundle> {
        if (username.isBlank() || password.isBlank()) {
            val msg = "نام کاربری و رمز عبور را وارد کنید."
            _authState.value = AuthState.Error(msg)
            return Result.failure(IllegalArgumentException(msg))
        }

        cancelTelegramPollingOnly()
        _authState.value = AuthState.Loading
        _syncFeedback.value = null

        return try {
            val baseUrl = appRepository.loadSettings().apiBaseUrl
            val resp = apiClient.login(username.trim(), password, baseUrl)
            val bundle = applyAuthPayload(
                accessToken = resp.accessToken,
                accountDto = resp.account,
                configUris = resp.configs,
                bypassPackages = resp.iranBypassPackages,
                bypassDomains = resp.iranBypassDomains,
                cleanCfIps = resp.cleanCfIps,
                intervalMin = resp.syncIntervalMinutes,
                operatorHints = resp.operatorHints
            )
            _authState.value = AuthState.Authenticated(
                account = bundle.account,
                accessToken = resp.accessToken,
                lastSyncAtMs = bundle.syncedAtMs
            )
            Result.success(bundle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "خطا در ورود به حساب کاربری"
            _authState.value = AuthState.Error(msg)
            Result.failure(e)
        }
    }

    suspend fun startFreeTrial(deviceId: String): Result<SyncBundle> {
        if (deviceId.isBlank()) {
            val msg = "شناسه دستگاه قابل تشخیص نیست."
            _authState.value = AuthState.Error(msg)
            return Result.failure(IllegalArgumentException(msg))
        }

        cancelTelegramPollingOnly()
        _authState.value = AuthState.Loading
        _syncFeedback.value = null

        return try {
            val baseUrl = appRepository.loadSettings().apiBaseUrl
            val resp = apiClient.startFreeTrial(deviceId, baseUrl)
            if (resp.isTrial && resp.trialVerifyDeadlineMs > 0L) {
                appRepository.saveTrialVerification(resp.trialVerifyDeadlineMs, resp.trialBotUrl)
            } else {
                appRepository.clearTrialVerification()
            }
            val bundle = applyAuthPayload(
                accessToken = resp.accessToken,
                accountDto = resp.account,
                configUris = resp.configs,
                bypassPackages = resp.iranBypassPackages,
                bypassDomains = resp.iranBypassDomains,
                cleanCfIps = resp.cleanCfIps,
                intervalMin = resp.syncIntervalMinutes,
                operatorHints = resp.operatorHints
            )
            _authState.value = AuthState.Authenticated(
                account = bundle.account,
                accessToken = resp.accessToken,
                lastSyncAtMs = bundle.syncedAtMs
            )
            Result.success(bundle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "خطا در فعال‌سازی تست رایگان"
            _authState.value = AuthState.Error(msg)
            Result.failure(e)
        }
    }

    suspend fun startTelegramLogin(): Result<AuthState.TelegramPending> {
        cancelTelegramPollingOnly()
        _authState.value = AuthState.Loading
        _syncFeedback.value = null

        return try {
            val baseUrl = appRepository.loadSettings().apiBaseUrl
            val init = apiClient.initTelegramLogin(baseUrl)
            val botUrl = init.botUrl.ifBlank {
                "https://t.me/${init.botUsername}?start=app_${init.nonce}"
            }
            val pending = AuthState.TelegramPending(
                nonce = init.nonce,
                botUrl = botUrl,
                botUsername = init.botUsername.ifBlank { "v2Fin_bot" },
                expiresInSec = init.expiresInSec.coerceAtLeast(30)
            )
            _authState.value = pending
            startTelegramPolling(pending, baseUrl)
            Result.success(pending)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: "خطا در شروع ورود با تلگرام"
            _authState.value = AuthState.Error(msg)
            Result.failure(e)
        }
    }

    private fun startTelegramPolling(pending: AuthState.TelegramPending, baseUrl: String) {
        telegramPollJob = repoScope.launch {
            val deadlineMs = System.currentTimeMillis() + (pending.expiresInSec * 1000L)
            while (isActive && System.currentTimeMillis() < deadlineMs) {
                delay(2000L)
                if (!isActive) break
                try {
                    val poll = apiClient.pollTelegramLogin(pending.nonce, baseUrl)
                    when (poll.status.lowercase()) {
                        "approved" -> {
                            val token = poll.accessToken
                            val dto = poll.account
                            if (!token.isNullOrBlank() && dto != null) {
                                val bundle = applyAuthPayload(
                                    accessToken = token,
                                    accountDto = dto,
                                    configUris = poll.configs,
                                    bypassPackages = poll.iranBypassPackages,
                                    bypassDomains = poll.iranBypassDomains,
                                    cleanCfIps = poll.cleanCfIps,
                                    intervalMin = poll.syncIntervalMinutes
                                )
                                _authState.value = AuthState.Authenticated(
                                    account = bundle.account,
                                    accessToken = token,
                                    lastSyncAtMs = bundle.syncedAtMs
                                )
                                return@launch
                            }
                        }
                        "expired" -> {
                            _authState.value = AuthState.Error("زمان تایید در تلگرام به پایان رسید. دوباره تلاش کنید.")
                            return@launch
                        }
                        else -> {
                            // Still pending; continue polling
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AuthApiException) {
                    if (e.statusCode == 404) {
                        _authState.value = AuthState.Error("درخواست ورود یافت نشد یا منقضی شده است.")
                        return@launch
                    }
                    // Other transient errors keep polling until deadline
                } catch (_: Exception) {
                    // Network hiccup: keep polling until deadline
                }
            }
            if (isActive && _authState.value is AuthState.TelegramPending) {
                _authState.value = AuthState.Error("زمان تایید تلگرام به پایان رسید. دوباره تلاش کنید.")
            }
        }
    }

    suspend fun checkTrialStatus(): TrialStatusOutcome {
        val token = (authState.value as? AuthState.Authenticated)?.accessToken
            ?: appRepository.loadAuthToken()
            ?: return TrialStatusOutcome.Pending
        return try {
            val baseUrl = appRepository.loadSettings().apiBaseUrl
            val statusResp = apiClient.getTrialStatus(token, baseUrl)
            when (statusResp.status.lowercase()) {
                "verified" -> {
                    appRepository.clearTrialVerification()
                    TrialStatusOutcome.Verified(
                        statusResp.messageFa.ifBlank { "حساب تست رایگان شما با موفقیت تایید شد." }
                    )
                }
                "switched_to_existing" -> {
                    val switched = statusResp.switchedLogin
                    appRepository.clearTrialVerification()
                    if (switched != null && switched.accessToken.isNotBlank()) {
                        val bundle = applyAuthPayload(
                            accessToken = switched.accessToken,
                            accountDto = switched.account,
                            configUris = switched.configs,
                            bypassPackages = switched.iranBypassPackages,
                            bypassDomains = switched.iranBypassDomains,
                            cleanCfIps = switched.cleanCfIps,
                            intervalMin = switched.syncIntervalMinutes,
                            operatorHints = switched.operatorHints
                        )
                        _authState.value = AuthState.Authenticated(
                            account = bundle.account,
                            accessToken = switched.accessToken,
                            lastSyncAtMs = bundle.syncedAtMs
                        )
                        TrialStatusOutcome.SwitchedToExisting(
                            username = bundle.account.username,
                            messageFa = statusResp.messageFa.ifBlank {
                                "اشتراک فعال شما شناسایی شد؛ اکانت تست غیرفعال و به اشتراک اصلی شما متصل شدید."
                            }
                        )
                    } else {
                        TrialStatusOutcome.Pending
                    }
                }
                "revoked_timeout", "revoked_ineligible" -> {
                    appRepository.clearAuthSession()
                    appRepository.saveConfigs(emptyList())
                    val msg = statusResp.messageFa.ifBlank { "اکانت تست رایگان شما باطل شد." }
                    _authState.value = AuthState.Error(msg)
                    TrialStatusOutcome.Revoked(msg)
                }
                else -> TrialStatusOutcome.Pending
            }
        } catch (_: Exception) {
            TrialStatusOutcome.Pending
        }
    }

    fun cancelTelegramLogin() {
        cancelTelegramPollingOnly()
        _authState.value = AuthState.Unauthenticated
    }

    suspend fun syncIfNeeded(force: Boolean = false): Result<SyncBundle?> {
        val current = _authState.value
        val token = when (current) {
            is AuthState.Authenticated -> current.accessToken
            else -> appRepository.loadAuthToken()
        } ?: return Result.success(null)

        val now = System.currentTimeMillis()
        val lastSync = appRepository.loadLastSyncAtMs()
        val throttleMs = syncIntervalMinutes.coerceAtLeast(1) * 60_000L
        if (!force && lastSync > 0L && (now - lastSync) < throttleMs) {
            return Result.success(null)
        }

        if (_isSyncing.value) return Result.success(null)
        _isSyncing.value = true

        return try {
            val baseUrl = appRepository.loadSettings().apiBaseUrl
            val resp = apiClient.syncClient(token, baseUrl)
            val bundle = applyAuthPayload(
                accessToken = token,
                accountDto = resp.account,
                configUris = resp.configs,
                bypassPackages = resp.iranBypassPackages,
                bypassDomains = resp.iranBypassDomains,
                cleanCfIps = resp.cleanCfIps,
                intervalMin = resp.syncIntervalMinutes,
                operatorHints = resp.operatorHints
            )
            _authState.value = AuthState.Authenticated(
                account = bundle.account,
                accessToken = token,
                lastSyncAtMs = bundle.syncedAtMs
            )
            _syncFeedback.value = if (force) "حساب و سرورها به‌روزرسانی شدند (${bundle.configUris.size} سرور)." else null
            Result.success(bundle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AuthApiException) {
            if (e.isUnauthorized) {
                appRepository.clearAuthSession()
                appRepository.saveConfigs(emptyList())
                _authState.value = AuthState.Error("نشست کاربری منقضی شده است. لطفاً دوباره وارد شوید.")
            } else if (force) {
                _syncFeedback.value = "خطا در همگام‌سازی: ${e.message}"
            }
            Result.failure(e)
        } catch (e: Exception) {
            if (force) {
                _syncFeedback.value = "خطا در همگام‌سازی: ${e.message ?: "خطای شبکه"}"
            }
            Result.failure(e)
        } finally {
            _isSyncing.value = false
        }
    }

    fun logout() {
        val wasAuthenticated = _authState.value is AuthState.Authenticated ||
            !appRepository.loadAuthToken().isNullOrBlank()
        cancelTelegramPollingOnly()
        _syncFeedback.value = null
        appRepository.clearAuthSession()
        if (wasAuthenticated) {
            appRepository.saveConfigs(emptyList())
        }
        _authState.value = AuthState.Unauthenticated
    }

    fun clearError() {
        if (_authState.value is AuthState.Error) {
            _authState.value = AuthState.Unauthenticated
        }
    }

    fun clearSyncFeedback() {
        _syncFeedback.value = null
    }

    private fun cancelTelegramPollingOnly() {
        telegramPollJob?.cancel()
        telegramPollJob = null
    }

    private fun applyAuthPayload(
        accessToken: String,
        accountDto: AccountDto,
        configUris: List<String>,
        bypassPackages: List<String>,
        bypassDomains: List<String>,
        cleanCfIps: List<String>,
        intervalMin: Int,
        operatorHints: Map<String, List<String>> = emptyMap()
    ): SyncBundle {
        val now = System.currentTimeMillis()
        val account = accountDto.toDomain(now)
        syncIntervalMinutes = intervalMin.coerceAtLeast(1)

        appRepository.saveManualMode(false)
        appRepository.saveAuthToken(accessToken)
        appRepository.saveClientAccount(account)
        appRepository.saveLastSyncAtMs(now)
        appRepository.saveCleanCfIps(cleanCfIps)
        appRepository.saveBypassDomains(bypassDomains.toSet())
        if (operatorHints.isNotEmpty()) {
            appRepository.saveOperatorHints(operatorHints)
        }

        val parsedConfigs = if (configUris.isNotEmpty()) {
            ConfigParser.parseBulkText(configUris.joinToString("\n"))
        } else {
            emptyList()
        }
        appRepository.saveConfigs(parsedConfigs)

        if (bypassPackages.isNotEmpty()) {
            val currentSettings = appRepository.loadSettings()
            val merged = (currentSettings.bypassedPackages + bypassPackages) -
                currentSettings.explicitlyUnbypassedPackages
            appRepository.saveSettings(currentSettings.copy(bypassedPackages = merged))
        }

        return SyncBundle(
            account = account,
            configUris = configUris,
            iranBypassPackages = bypassPackages.toSet(),
            iranBypassDomains = bypassDomains.toSet(),
            cleanCfIps = cleanCfIps,
            syncIntervalMinutes = syncIntervalMinutes,
            syncedAtMs = now
        )
    }

    private fun AccountDto.toDomain(syncedAtMs: Long): ClientAccount {
        val tier = when {
            isUnlimited -> ClientTier.UNLIMITED
            totalBytes >= 200L * 1024L * 1024L * 1024L -> ClientTier.PRO
            totalBytes > 0L -> ClientTier.STANDARD
            else -> ClientTier.FREE
        }
        return ClientAccount(
            username = username,
            email = email,
            subId = subId,
            enabled = enabled,
            usedBytes = usedBytes,
            totalBytes = totalBytes,
            expiryEpochMs = expiryEpochMs,
            isUnlimited = isUnlimited,
            tier = tier,
            lastSyncedAtMs = syncedAtMs
        )
    }
}
