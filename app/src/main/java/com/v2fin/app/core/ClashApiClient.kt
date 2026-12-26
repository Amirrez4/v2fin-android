package com.v2fin.app.core

import com.google.gson.Gson
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class OutboundDelayResult(
    val tag: String,
    val ok: Boolean,
    val delayMs: Long = -1L,
    val durationMs: Long = 0L,
    val errorCategory: String = ""
)

object ClashApiClient {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val gson = Gson()
    const val DEFAULT_DELAY_TEST_URL = "https://www.gstatic.com/generate_204"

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
     * Lists available proxy outbound tags registered in sing-box Clash API without mutating selection.
     */
    fun listProxyTags(apiPort: Int = SingBoxConfigGenerator.CLASH_API_PORT): Set<String> {
        return try {
            val req = Request.Builder().url("${baseUrl(apiPort)}/proxies").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptySet()
                val raw = resp.body?.string().orEmpty()
                val proxies = JsonParser.parseString(raw).asJsonObject.getAsJsonObject("proxies")
                proxies?.keySet()?.toSet() ?: emptySet()
            }
        } catch (_: Exception) {
            emptySet()
        }
    }

    /**
     * Independent outbound delay test via sing-box Clash API:
     * GET /proxies/{proxyTag}/delay?url={testUrl}&timeout={timeoutMs}
     *
     * Never modifies the active selector, allowing safe staggered racing and background probing.
     */
    fun testOutboundDelay(
        proxyTag: String,
        testUrl: String = DEFAULT_DELAY_TEST_URL,
        timeoutMs: Int = 3_500,
        apiPort: Int = SingBoxConfigGenerator.CLASH_API_PORT
    ): OutboundDelayResult {
        val startedAt = System.currentTimeMillis()
        if (proxyTag.isBlank()) {
            return OutboundDelayResult(proxyTag, ok = false, durationMs = 0L, errorCategory = "INVALID_TAG")
        }
        return try {
            val encodedTag = URLEncoder.encode(proxyTag, "UTF-8").replace("+", "%20")
            val encodedUrl = URLEncoder.encode(testUrl, "UTF-8")
            val boundedTimeout = timeoutMs.coerceIn(500, 10_000)
            val delayClient = client.newBuilder()
                .readTimeout((boundedTimeout + 1_200).toLong(), TimeUnit.MILLISECONDS)
                .callTimeout((boundedTimeout + 1_800).toLong(), TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url("${baseUrl(apiPort)}/proxies/$encodedTag/delay?url=$encodedUrl&timeout=$boundedTimeout")
                .get()
                .build()
            delayClient.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - startedAt
                if (!resp.isSuccessful) {
                    val cat = when (resp.code) {
                        404 -> "OUTBOUND_NOT_FOUND"
                        408, 504 -> "TIMEOUT"
                        else -> "HTTP_${resp.code}"
                    }
                    return OutboundDelayResult(proxyTag, ok = false, durationMs = elapsed, errorCategory = cat)
                }
                val raw = resp.body?.string().orEmpty()
                val obj = JsonParser.parseString(raw).asJsonObject
                val delayVal = obj.get("delay")?.asLong ?: -1L
                if (delayVal > 0L) {
                    OutboundDelayResult(proxyTag, ok = true, delayMs = delayVal, durationMs = elapsed)
                } else {
                    OutboundDelayResult(proxyTag, ok = false, durationMs = elapsed, errorCategory = "ZERO_DELAY")
                }
            }
        } catch (e: Exception) {
            OutboundDelayResult(
                tag = proxyTag,
                ok = false,
                durationMs = System.currentTimeMillis() - startedAt,
                errorCategory = e.javaClass.simpleName
            )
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
