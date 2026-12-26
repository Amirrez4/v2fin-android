package com.v2fin.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.v2fin.app.core.IranBypassPresets
import com.v2fin.app.model.AppSettings
import com.v2fin.app.model.ClientAccount
import com.v2fin.app.model.ProxyConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.WeakHashMap

class AppRepository(context: Context) {

    private class SharedRepoState(
        val prefs: SharedPreferences,
        initialConfigs: List<ProxyConfig>,
        initialSettings: AppSettings,
        var hasMaterializedSettingsBaseline: Boolean
    ) {
        val configsFlow = MutableStateFlow(initialConfigs)
        val settingsFlow = MutableStateFlow(initialSettings)
    }

    companion object {
        private const val SECURE_PREFS_NAME = "smart_v2ray_secure_prefs"
        private const val LEGACY_PREFS_NAME = "smart_v2ray_prefs"

        private const val KEY_CONFIGS_JSON = "configs_json"
        private const val KEY_SETTINGS_JSON = "settings_json"
        private const val KEY_AUTH_TOKEN = "auth_access_token"
        private const val KEY_CLIENT_ACCOUNT_JSON = "client_account_json"
        private const val KEY_MANUAL_MODE = "auth_manual_mode"
        private const val KEY_LAST_SYNC_AT_MS = "last_sync_at_ms"
        private const val KEY_CLEAN_CF_IPS_JSON = "clean_cf_ips_json"
        private const val KEY_BYPASS_DOMAINS_JSON = "iran_bypass_domains_json"
        private const val KEY_OPERATOR_HINTS_JSON = "operator_hints_json"
        private const val KEY_LEGACY_MIGRATED = "legacy_prefs_migrated_v1"

        private val gson = Gson()
        private val stateLock = Any()
        private val statesByAppContext = WeakHashMap<Context, SharedRepoState>()

        private fun getOrCreateState(context: Context): SharedRepoState {
            val appCtx = context.applicationContext ?: context
            synchronized(stateLock) {
                statesByAppContext[appCtx]?.let { return it }
                val prefs = createPrefs(appCtx)
                val initialConfigs = readConfigsFromPrefs(prefs)
                val hasExistingSettings = readRawSettingsFromPrefs(prefs) != null
                val initialSettings = readSettingsFromPrefs(prefs)
                val state = SharedRepoState(prefs, initialConfigs, initialSettings, hasExistingSettings)
                statesByAppContext[appCtx] = state
                return state
            }
        }

        private fun createPrefs(appCtx: Context): SharedPreferences {
            val encrypted = try {
                val masterKey = MasterKey.Builder(appCtx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    appCtx,
                    SECURE_PREFS_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (_: Throwable) {
                null
            }
            if (encrypted != null) {
                migrateLegacyPrefsIfNeeded(appCtx, encrypted)
                return encrypted
            }
            return appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
        }

        private fun migrateLegacyPrefsIfNeeded(appCtx: Context, target: SharedPreferences) {
            if (target.getBoolean(KEY_LEGACY_MIGRATED, false)) return
            try {
                val legacy = appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
                val editor = target.edit()
                if (!target.contains(KEY_CONFIGS_JSON)) {
                    legacy.getString(KEY_CONFIGS_JSON, null)?.let { editor.putString(KEY_CONFIGS_JSON, it) }
                }
                if (!target.contains(KEY_SETTINGS_JSON)) {
                    legacy.getString(KEY_SETTINGS_JSON, null)?.let { editor.putString(KEY_SETTINGS_JSON, it) }
                }
                editor.putBoolean(KEY_LEGACY_MIGRATED, true).apply()
                if (legacy.contains(KEY_CONFIGS_JSON) || legacy.contains(KEY_SETTINGS_JSON)) {
                    legacy.edit()
                        .remove(KEY_CONFIGS_JSON)
                        .remove(KEY_SETTINGS_JSON)
                        .apply()
                }
            } catch (_: Throwable) {
                target.edit().putBoolean(KEY_LEGACY_MIGRATED, true).apply()
            }
        }

        private fun readConfigsFromPrefs(prefs: SharedPreferences): List<ProxyConfig> {
            val json = prefs.getString(KEY_CONFIGS_JSON, null) ?: return emptyList()
            return try {
                val type = object : TypeToken<List<ProxyConfig>>() {}.type
                gson.fromJson<List<ProxyConfig>>(json, type) ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun readRawSettingsFromPrefs(prefs: SharedPreferences): AppSettings? {
            val json = prefs.getString(KEY_SETTINGS_JSON, null) ?: return null
            return try {
                gson.fromJson(json, AppSettings::class.java)
            } catch (_: Exception) {
                null
            }
        }

        private fun readSettingsFromPrefs(prefs: SharedPreferences): AppSettings {
            val raw = readRawSettingsFromPrefs(prefs)
            return normalizeSettings(raw)
        }

        private fun normalizeSettings(raw: AppSettings?): AppSettings {
            val defaults = AppSettings()
            if (raw == null) {
                return defaults.copy(bypassedPackages = IranBypassPresets.DEFAULT_IRANIAN_PACKAGES)
            }
            @Suppress("USELESS_ELVIS")
            val currentBypassed = raw.bypassedPackages ?: emptySet()
            @Suppress("USELESS_ELVIS")
            val unbypassed = raw.explicitlyUnbypassedPackages ?: emptySet()
            @Suppress("USELESS_ELVIS")
            val subUrl = raw.subscriptionUrl ?: defaults.subscriptionUrl
            @Suppress("USELESS_ELVIS")
            val apiUrl = (raw.apiBaseUrl ?: defaults.apiBaseUrl).ifBlank { defaults.apiBaseUrl }
            val mergedBypassed = (currentBypassed + IranBypassPresets.DEFAULT_IRANIAN_PACKAGES) - unbypassed
            return raw.copy(
                bypassedPackages = mergedBypassed,
                explicitlyUnbypassedPackages = unbypassed,
                subscriptionUrl = subUrl,
                apiBaseUrl = apiUrl
            )
        }
    }

    private val sharedState = getOrCreateState(context)
    private val prefs: SharedPreferences = sharedState.prefs

    val configsFlow: StateFlow<List<ProxyConfig>> = sharedState.configsFlow.asStateFlow()
    val settingsFlow: StateFlow<AppSettings> = sharedState.settingsFlow.asStateFlow()

    fun loadConfigs(): List<ProxyConfig> {
        val loaded = readConfigsFromPrefs(prefs)
        sharedState.configsFlow.value = loaded
        return loaded
    }

    fun saveConfigs(configs: List<ProxyConfig>) {
        val snapshot = configs.toList()
        prefs.edit().putString(KEY_CONFIGS_JSON, gson.toJson(snapshot)).apply()
        sharedState.configsFlow.value = snapshot
    }

    fun loadSettings(): AppSettings {
        val normalized = readSettingsFromPrefs(prefs)
        sharedState.hasMaterializedSettingsBaseline = true
        sharedState.settingsFlow.value = normalized
        return normalized
    }

    fun saveSettings(settings: AppSettings) {
        val previousRaw = readRawSettingsFromPrefs(prefs)
        val previousBypassed = when {
            previousRaw != null -> normalizeSettings(previousRaw).bypassedPackages
            sharedState.hasMaterializedSettingsBaseline -> sharedState.settingsFlow.value.bypassedPackages
            else -> null
        }
        @Suppress("USELESS_ELVIS")
        val incomingBypassed = settings.bypassedPackages ?: emptySet()
        @Suppress("USELESS_ELVIS")
        val incomingUnbypassed = settings.explicitlyUnbypassedPackages ?: emptySet()

        val newlyRemoved = if (previousBypassed != null) {
            previousBypassed - incomingBypassed
        } else {
            emptySet()
        }
        val effectiveUnbypassed = (incomingUnbypassed + newlyRemoved) - incomingBypassed

        @Suppress("USELESS_ELVIS")
        val apiUrl = (settings.apiBaseUrl ?: AppSettings().apiBaseUrl)
            .ifBlank { AppSettings().apiBaseUrl }

        val toSave = settings.copy(
            bypassedPackages = incomingBypassed,
            explicitlyUnbypassedPackages = effectiveUnbypassed,
            apiBaseUrl = apiUrl
        )
        prefs.edit().putString(KEY_SETTINGS_JSON, gson.toJson(toSave)).apply()
        sharedState.hasMaterializedSettingsBaseline = true
        sharedState.settingsFlow.value = normalizeSettings(toSave)
    }

    fun saveAuthToken(token: String?) {
        val editor = prefs.edit()
        if (token.isNullOrBlank()) {
            editor.remove(KEY_AUTH_TOKEN)
        } else {
            editor.putString(KEY_AUTH_TOKEN, token)
        }
        editor.apply()
    }

    fun loadAuthToken(): String? = prefs.getString(KEY_AUTH_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun saveClientAccount(account: ClientAccount?) {
        val editor = prefs.edit()
        if (account == null) {
            editor.remove(KEY_CLIENT_ACCOUNT_JSON)
        } else {
            editor.putString(KEY_CLIENT_ACCOUNT_JSON, gson.toJson(account))
        }
        editor.apply()
    }

    fun loadClientAccount(): ClientAccount? {
        val json = prefs.getString(KEY_CLIENT_ACCOUNT_JSON, null) ?: return null
        return try {
            gson.fromJson(json, ClientAccount::class.java)
        } catch (_: Exception) {
            null
        }
    }

    fun saveManualMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MANUAL_MODE, enabled).apply()
    }

    fun isManualMode(): Boolean = prefs.getBoolean(KEY_MANUAL_MODE, false)

    fun saveLastSyncAtMs(epochMs: Long) {
        prefs.edit().putLong(KEY_LAST_SYNC_AT_MS, epochMs).apply()
    }

    fun loadLastSyncAtMs(): Long = prefs.getLong(KEY_LAST_SYNC_AT_MS, 0L)

    fun saveCleanCfIps(ips: List<String>) {
        prefs.edit().putString(KEY_CLEAN_CF_IPS_JSON, gson.toJson(ips)).apply()
    }

    fun loadCleanCfIps(): List<String> {
        val json = prefs.getString(KEY_CLEAN_CF_IPS_JSON, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<String>>() {}.type
            gson.fromJson<List<String>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveBypassDomains(domains: Set<String>) {
        prefs.edit().putString(KEY_BYPASS_DOMAINS_JSON, gson.toJson(domains)).apply()
    }

    fun loadBypassDomains(): Set<String> {
        val json = prefs.getString(KEY_BYPASS_DOMAINS_JSON, null) ?: return emptySet()
        return try {
            val type = object : TypeToken<Set<String>>() {}.type
            gson.fromJson<Set<String>>(json, type) ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun saveOperatorHints(hints: Map<String, List<String>>) {
        prefs.edit().putString(KEY_OPERATOR_HINTS_JSON, gson.toJson(hints)).apply()
    }

    fun loadOperatorHints(): Map<String, List<String>> {
        val json = prefs.getString(KEY_OPERATOR_HINTS_JSON, null) ?: return emptyMap()
        return try {
            val type = object : TypeToken<Map<String, List<String>>>() {}.type
            gson.fromJson<Map<String, List<String>>>(json, type) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveTrialVerification(deadlineMs: Long, botUrl: String) {
        prefs.edit()
            .putLong("trial_verify_deadline_ms", deadlineMs)
            .putString("trial_bot_url", botUrl)
            .apply()
    }

    fun loadTrialVerifyDeadlineMs(): Long = prefs.getLong("trial_verify_deadline_ms", 0L)

    fun loadTrialBotUrl(): String = prefs.getString("trial_bot_url", null).orEmpty()

    fun clearTrialVerification() {
        prefs.edit()
            .remove("trial_verify_deadline_ms")
            .remove("trial_bot_url")
            .apply()
    }

    fun clearAuthSession() {
        prefs.edit()
            .remove(KEY_AUTH_TOKEN)
            .remove(KEY_CLIENT_ACCOUNT_JSON)
            .remove(KEY_MANUAL_MODE)
            .remove(KEY_LAST_SYNC_AT_MS)
            .remove("trial_verify_deadline_ms")
            .remove("trial_bot_url")
            .apply()
    }

    fun putSecureString(key: String, value: String?) {
        val editor = prefs.edit()
        if (value == null) editor.remove(key) else editor.putString(key, value)
        editor.apply()
    }

    fun getSecureString(key: String): String? = prefs.getString(key, null)
}
