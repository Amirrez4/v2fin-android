package com.v2fin.app.data.remote

import android.content.Context
import android.os.Build
import com.v2fin.app.BuildConfig
import com.v2fin.app.core.LogRedactor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Zero-SDK redacted crash & diagnostic uploader.
 * - `direct` flavor: enabled by default (toggleable in Settings)
 * - `foss` flavor (F-Droid compliant): disabled by default (strictly opt-in)
 */
object CrashAndDiagnosticUploader {
    private const val PREF_NAME = "v2fin_diag_prefs"
    private const val KEY_ENABLED = "diagnostics_enabled"
    private const val PENDING_FILE = "pending_crash.json"
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun isEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_ENABLED, BuildConfig.ENABLE_DEFAULT_DIAGNOSTICS)
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun installUncaughtHandler(context: Context) {
        val appCtx = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                if (isEnabled(appCtx)) {
                    val summary = LogRedactor.redact("${throwable::class.java.simpleName}: ${throwable.message.orEmpty()}").take(480)
                    val trace = LogRedactor.redact(throwable.stackTraceToString()).take(12_000)
                    val payload = JSONObject().apply {
                        put("app_version", BuildConfig.APP_VERSION)
                        put("flavor", BuildConfig.FLAVOR_NAME)
                        put("os_version", "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
                        put("device_model", "${Build.MANUFACTURER} ${Build.MODEL}")
                        put("abi", Build.SUPPORTED_ABIS.firstOrNull().orEmpty())
                        put("kind", "crash")
                        put("summary", summary)
                        put("stacktrace", trace)
                    }
                    File(appCtx.filesDir, PENDING_FILE).writeText(payload.toString())
                }
            } catch (_: Throwable) {
                // Never crash inside crash handler
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    suspend fun flushPendingCrash(
        context: Context,
        apiBaseUrl: String,
        bearerToken: String,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isEnabled(context) || bearerToken.isBlank() || apiBaseUrl.isBlank()) return@withContext false
        val file = File(context.filesDir, PENDING_FILE)
        if (!file.exists()) return@withContext false
        val bodyText = runCatching { file.readText() }.getOrNull().orEmpty()
        if (bodyText.isBlank()) return@withContext false

        return@withContext runCatching {
            val req = Request.Builder()
                .url("${apiBaseUrl.trimEnd('/')}/api/v1/telemetry/diagnostics")
                .addHeader("Authorization", "Bearer $bearerToken")
                .post(bodyText.toRequestBody(jsonMedia))
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    file.delete()
                    true
                } else {
                    false
                }
            }
        }.getOrDefault(false)
    }
}
