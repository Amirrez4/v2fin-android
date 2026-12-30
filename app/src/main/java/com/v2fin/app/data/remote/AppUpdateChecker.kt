package com.v2fin.app.data.remote

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class AppVersionInfoDto(
    @SerializedName("latest_version") val latestVersion: String = "",
    @SerializedName("min_supported_version") val minSupportedVersion: String = "",
    @SerializedName("download_url") val downloadUrl: String = "",
    @SerializedName("github_releases_url") val githubReleasesUrl: String = "",
    @SerializedName("release_notes_fa") val releaseNotesFa: String = "",
    @SerializedName("release_notes_en") val releaseNotesEn: String = "",
)

object AppUpdateChecker {
    private val gson = Gson()
    private val http: OkHttpClient = AuthApiClient.createDefaultOkHttpClient()

    /** Returns negative if a < b, 0 if equal, positive if a > b. */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").substringBefore("-").split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(pa.size, pb.size)
        for (i in 0 until maxLen) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    fun isUpdateAvailable(current: String, latest: String): Boolean {
        if (latest.isBlank()) return false
        return compareVersions(current, latest) < 0
    }

    fun isForceUpdateRequired(current: String, minSupported: String): Boolean {
        if (minSupported.isBlank()) return false
        return compareVersions(current, minSupported) < 0
    }

    suspend fun fetchLatest(baseUrl: String): AppVersionInfoDto = withContext(Dispatchers.IO) {
        val clean = baseUrl.trim().trimEnd('/').ifBlank { AuthApiClient.DEFAULT_BASE_URL }
        val req = Request.Builder()
            .url("$clean/api/v1/app/version")
            .get()
            .build()
        AuthApiClient.executeResponseWithBootstrapFallback(http, req) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            gson.fromJson(raw, AppVersionInfoDto::class.java)
        }
    }
}
