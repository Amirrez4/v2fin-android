package com.smartv2ray.app.core

import com.google.gson.Gson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object ClashApiClient {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val gson = Gson()

    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    private fun baseUrl(apiPort: Int): String = "http://127.0.0.1:$apiPort"

    fun isReady(apiPort: Int = SingBoxConfigGenerator.CLASH_API_PORT): Boolean {
        return try {
            val req = Request.Builder().url("${baseUrl(apiPort)}/version").get().build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Zero-downtime hot-swap: changes the active outbound inside sing-box selector
     * without closing the Android TUN interface or killing healthy ongoing sockets.
     */
    fun selectProxy(
        selectorTag: String,
        proxyTag: String,
        apiPort: Int = SingBoxConfigGenerator.CLASH_API_PORT
    ): Boolean {
        return try {
            val encodedGroup = URLEncoder.encode(selectorTag, "UTF-8")
            val body = gson.toJson(mapOf("name" to proxyTag)).toRequestBody(jsonType)
            val req = Request.Builder()
                .url("${baseUrl(apiPort)}/proxies/$encodedGroup")
                .put(body)
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Only called on emergency failover when the previous proxy is completely dead,
     * so stuck sockets immediately reconnect through the new healthy proxy.
     */
    fun closeAllConnections(apiPort: Int = SingBoxConfigGenerator.CLASH_API_PORT): Boolean {
        return try {
            val req = Request.Builder()
                .url("${baseUrl(apiPort)}/connections")
                .delete()
                .build()
            client.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }
}
