package com.v2fin.app.service

import android.os.Build
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.v2fin.app.core.LogRedactor
import com.v2fin.app.model.ProxyConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Manages an optional Xray-core sidecar process (`libxray.so`) exclusively for XHTTP / SplitHTTP
 * outbounds, exposing each XHTTP outbound on a dedicated local SOCKS5 port (10820+) so sing-box
 * selectors (`auto-selector`, `probe-selector`) can hot-swap across ALL protocols seamlessly.
 */
class XraySidecarManager(
    private val instanceName: String = "primary-xray",
    private val onFatalLine: (String) -> Unit = {},
    private val onUnexpectedExit: (exitCode: Int, lastLine: String?) -> Unit = { _, _ -> }
) {
    data class StartResult(
        val success: Boolean,
        val active: Boolean,
        val binaryMissing: Boolean = false,
        val portMap: Map<String, Int> = emptyMap(),
        val errorSummary: String = ""
    )

    companion object {
        const val PRIMARY_BASE_PORT = 10820
        const val BG_BASE_PORT = 10860

        private val gson = GsonBuilder().setPrettyPrinting().create()

        @Suppress("UNCHECKED_CAST")
        fun isXhttpConfig(config: ProxyConfig): Boolean {
            val transport = config.singBoxOutboundJson["transport"] as? Map<String, Any> ?: return false
            val type = (transport["type"] as? String)?.lowercase() ?: return false
            return type == "xhttp" || type == "splithttp"
        }

        fun isVlessEncryptedConfig(config: ProxyConfig): Boolean {
            val enc = (config.singBoxOutboundJson["encryption"] as? String)?.trim().orEmpty()
            return enc.isNotEmpty() && !enc.equals("none", ignoreCase = true)
        }

        fun needsXraySidecar(config: ProxyConfig): Boolean = isXhttpConfig(config) || isVlessEncryptedConfig(config)

        fun hasXhttpConfigs(configs: List<ProxyConfig>): Boolean = configs.any { needsXraySidecar(it) }

        fun assignPorts(
            configs: List<ProxyConfig>,
            basePort: Int = PRIMARY_BASE_PORT
        ): Map<String, Int> {
            val usedTags = mutableSetOf<String>()
            val result = linkedMapOf<String, Int>()
            var nextPort = basePort
            configs.forEachIndexed { idx, cfg ->
                var tag = cfg.tag.ifBlank { "proxy_$idx" }
                var suffix = 1
                while (!usedTags.add(tag)) {
                    tag = "${cfg.tag}_$suffix"
                    suffix++
                }
                if (needsXraySidecar(cfg)) {
                    result[tag] = nextPort
                    nextPort++
                }
            }
            return result
        }

        fun generateSidecarConfigJson(
            configs: List<ProxyConfig>,
            basePort: Int = PRIMARY_BASE_PORT
        ): String {
            val usedTags = mutableSetOf<String>()
            val inbounds = mutableListOf<Map<String, Any>>()
            val outbounds = mutableListOf<Map<String, Any>>()
            val rules = mutableListOf<Map<String, Any>>()
            var nextPort = basePort

            configs.forEachIndexed { idx, cfg ->
                var tag = cfg.tag.ifBlank { "proxy_$idx" }
                var suffix = 1
                while (!usedTags.add(tag)) {
                    tag = "${cfg.tag}_$suffix"
                    suffix++
                }
                if (!needsXraySidecar(cfg)) return@forEachIndexed

                val localPort = nextPort++
                val inboundTag = "in_$tag"

                inbounds.add(
                    mapOf(
                        "tag" to inboundTag,
                        "listen" to "127.0.0.1",
                        "port" to localPort,
                        "protocol" to "socks",
                        "settings" to mapOf(
                            "auth" to "noauth",
                            "udp" to true
                        )
                    )
                )

                val xrayOutbound = buildXrayOutbound(tag, cfg)
                if (xrayOutbound != null) {
                    outbounds.add(xrayOutbound)
                    rules.add(
                        mapOf(
                            "type" to "field",
                            "inboundTag" to listOf(inboundTag),
                            "outboundTag" to tag
                        )
                    )
                }
            }

            val root = linkedMapOf<String, Any>(
                "log" to mapOf("loglevel" to "warning"),
                "inbounds" to inbounds,
                "outbounds" to outbounds,
                "routing" to mapOf(
                    "domainStrategy" to "AsIs",
                    "rules" to rules
                )
            )
            return gson.toJson(root)
        }

        @Suppress("UNCHECKED_CAST")
        private fun buildXrayOutbound(tag: String, cfg: ProxyConfig): Map<String, Any>? {
            val sb = cfg.singBoxOutboundJson
            val protocol = (sb["type"] as? String)?.lowercase() ?: return null
            val server = (sb["server"] as? String)?.trim('[', ']') ?: cfg.server.trim('[', ']')
            val port = (sb["server_port"] as? Number)?.toInt() ?: cfg.port

            val settings: Map<String, Any> = when (protocol) {
                "vless" -> {
                    val uuid = sb["uuid"] as? String ?: return null
                    val encryption = (sb["encryption"] as? String)?.trim()?.takeIf { it.isNotBlank() } ?: "none"
                    val user = mutableMapOf<String, Any>(
                        "id" to uuid,
                        "encryption" to encryption
                    )
                    (sb["flow"] as? String)?.trim()?.takeIf { it.isNotBlank() && encryption.equals("none", ignoreCase = true) }?.let {
                        user["flow"] = it
                    }
                    mapOf(
                        "vnext" to listOf(
                            mapOf(
                                "address" to server,
                                "port" to port,
                                "users" to listOf(user)
                            )
                        )
                    )
                }
                "trojan" -> {
                    val password = sb["password"] as? String ?: return null
                    mapOf(
                        "servers" to listOf(
                            mapOf(
                                "address" to server,
                                "port" to port,
                                "password" to password
                            )
                        )
                    )
                }
                "vmess" -> {
                    val uuid = sb["uuid"] as? String ?: return null
                    val alterId = (sb["alter_id"] as? Number)?.toInt() ?: 0
                    val security = sb["security"] as? String ?: "auto"
                    mapOf(
                        "vnext" to listOf(
                            mapOf(
                                "address" to server,
                                "port" to port,
                                "users" to listOf(
                                    mapOf(
                                        "id" to uuid,
                                        "alterId" to alterId,
                                        "security" to security
                                    )
                                )
                            )
                        )
                    )
                }
                else -> return null
            }

            val transport = sb["transport"] as? Map<String, Any> ?: emptyMap()
            val transportType = (transport["type"] as? String)?.trim()?.lowercase().orEmpty()
            val streamSettings = mutableMapOf<String, Any>()
            if (transportType == "xhttp" || transportType == "splithttp") {
                val normalizedMode = when ((transport["mode"] as? String)?.trim()?.lowercase()) {
                    "auto", "packet-up", "stream-up", "stream-one" -> (transport["mode"] as String).trim().lowercase()
                    else -> "auto"
                }
                val xhttpSettings = mutableMapOf<String, Any>(
                    "path" to ((transport["path"] as? String)?.takeIf { it.isNotBlank() } ?: "/"),
                    "mode" to normalizedMode
                )
                (transport["host"] as? String)?.takeIf { it.isNotBlank() }?.let {
                    xhttpSettings["host"] = it
                }
                when (val extraRaw = transport["extra"]) {
                    is String -> {
                        if (extraRaw.isNotBlank()) {
                            try {
                                val parsedExtra = JsonParser.parseString(extraRaw)
                                if (parsedExtra.isJsonObject) {
                                    xhttpSettings["extra"] = parsedExtra
                                }
                            } catch (_: Exception) {
                            }
                        }
                    }
                    is Map<*, *> -> {
                        if (extraRaw.isNotEmpty()) {
                            val parsedExtra = gson.toJsonTree(extraRaw)
                            if (parsedExtra.isJsonObject) {
                                xhttpSettings["extra"] = parsedExtra
                            }
                        }
                    }
                }
                streamSettings["network"] = "xhttp"
                streamSettings["xhttpSettings"] = xhttpSettings
            } else {
                streamSettings["network"] = "tcp"
                val tcpHeaderType = (sb["tcp_header_type"] as? String)?.trim()?.lowercase()
                if (tcpHeaderType == "http") {
                    val hostVal = (sb["tcp_host"] as? String)?.trim()?.takeIf { it.isNotBlank() }
                    val pathVal = (sb["tcp_path"] as? String)?.trim()?.takeIf { it.isNotBlank() } ?: "/"
                    val reqHeaders = mutableMapOf<String, Any>(
                        "Connection" to listOf("keep-alive"),
                        "Pragma" to "no-cache"
                    )
                    if (hostVal != null) {
                        reqHeaders["Host"] = hostVal.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    }
                    streamSettings["tcpSettings"] = mapOf(
                        "header" to mapOf(
                            "type" to "http",
                            "request" to mapOf(
                                "version" to "1.1",
                                "method" to "GET",
                                "path" to listOf(pathVal),
                                "headers" to reqHeaders
                            )
                        )
                    )
                }
            }

            val tlsMap = sb["tls"] as? Map<String, Any>
            val realityMap = tlsMap?.get("reality") as? Map<String, Any>
            val utlsMap = tlsMap?.get("utls") as? Map<String, Any>
            val rawSni = (tlsMap?.get("server_name") as? String)?.trim()?.takeIf { it.isNotBlank() }
            val fp = (utlsMap?.get("fingerprint") as? String)?.trim()?.takeIf { it.isNotBlank() } ?: "chrome"

            if (realityMap != null && realityMap["enabled"] == true) {
                streamSettings["security"] = "reality"
                val realitySettings = mutableMapOf<String, Any>(
                    "serverName" to (rawSni ?: server),
                    "fingerprint" to fp,
                    "publicKey" to (realityMap["public_key"] as? String ?: ""),
                    "shortId" to (realityMap["short_id"] as? String ?: "")
                )
                (realityMap["spider_x"] as? String)?.takeIf { it.isNotBlank() }?.let {
                    realitySettings["spiderX"] = it
                }
                streamSettings["realitySettings"] = realitySettings
            } else if (tlsMap?.get("enabled") == true) {
                streamSettings["security"] = "tls"
                val tlsSettings = mutableMapOf<String, Any>(
                    "allowInsecure" to (tlsMap["insecure"] == true),
                    "fingerprint" to fp
                )
                // RFC 6066 forbids raw IP literals in TLS wire SNI (Go crypto/tls omits them automatically).
                // Omit serverName when it matches the dialed IP; keep it when connecting to a different IP
                // literal (e.g., IPv6 endpoint sharing an IPv4-SAN cert) so TLS SAN verification succeeds.
                val cleanSni = rawSni?.trim()?.trim('[', ']')
                val keepServerName = !cleanSni.isNullOrBlank() && (
                    !isIpLiteral(cleanSni) ||
                        (isIpLiteral(server) && !cleanSni.equals(server, ignoreCase = true))
                    )
                if (keepServerName) {
                    tlsSettings["serverName"] = cleanSni!!
                }
                val alpn = (tlsMap["alpn"] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() }
                if (!alpn.isNullOrEmpty()) {
                    tlsSettings["alpn"] = alpn
                }
                streamSettings["tlsSettings"] = tlsSettings
            } else {
                streamSettings["security"] = "none"
            }

            return mapOf(
                "tag" to tag,
                "protocol" to protocol,
                "settings" to settings,
                "streamSettings" to streamSettings
            )
        }

        internal fun isIpLiteral(raw: String): Boolean {
            val clean = raw.trim().trim('[', ']')
            if (clean.isEmpty()) return false
            if (clean.contains(':')) return true
            val parts = clean.split('.')
            return parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.all { it.isDigit() } && (p.toIntOrNull() in 0..255)
            }
        }
    }

    private val mutex = Mutex()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var process: Process? = null
    private var outputReaderJob: Job? = null
    private var monitorJob: Job? = null
    @Volatile
    private var intentionalStop: Boolean = false

    private fun isProcessAliveCompat(proc: Process): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            proc.isAlive
        } else {
            try {
                proc.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }
    }

    fun isRunning(): Boolean {
        val p = process ?: return false
        return try {
            isProcessAliveCompat(p)
        } catch (_: Exception) {
            false
        }
    }

    private fun isPortOpen(port: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 180)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun startIfNeeded(
        binaryFile: File,
        workingDir: File,
        configFile: File,
        configs: List<ProxyConfig>,
        basePort: Int = PRIMARY_BASE_PORT,
        startupTimeoutMs: Long = 5_000L
    ): StartResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopInternal(gracefulTimeoutMs = 1_200L)

            val portMap = assignPorts(configs, basePort = basePort)
            if (portMap.isEmpty()) {
                return@withLock StartResult(success = true, active = false, portMap = emptyMap())
            }

            if (!binaryFile.exists()) {
                return@withLock StartResult(
                    success = false,
                    active = false,
                    binaryMissing = true,
                    portMap = emptyMap(),
                    errorSummary = "فایل اجرایی libxray.so یافت نشد؛ کانفیگ‌های XHTTP موقتاً در دسترس نیستند."
                )
            }

            val configJson = generateSidecarConfigJson(configs, basePort = basePort)
            try {
                configFile.writeText(configJson)
                configFile.setReadable(false, false)
                configFile.setReadable(true, true)
                configFile.setWritable(false, false)
                configFile.setWritable(true, true)
            } catch (e: Exception) {
                return@withLock StartResult(
                    success = false,
                    active = false,
                    errorSummary = "خطا در ذخیره فایل xray_sidecar.json: ${LogRedactor.redact(e.message.orEmpty())}"
                )
            }

            intentionalStop = false
            val capturedLines = CopyOnWriteArrayList<String>()

            val proc = try {
                ProcessBuilder(
                    binaryFile.absolutePath,
                    "run",
                    "-c",
                    configFile.absolutePath
                ).apply {
                    directory(workingDir)
                    redirectErrorStream(true)
                    environment()["XRAY_LOCATION_ASSET"] = workingDir.absolutePath
                }.start()
            } catch (e: Exception) {
                return@withLock StartResult(
                    success = false,
                    active = false,
                    errorSummary = "خطا در اجرای xray ($instanceName): ${LogRedactor.redact(e.message.orEmpty())}"
                )
            }

            process = proc

            outputReaderJob = ioScope.launch {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String? = null
                        while (isActive && reader.readLine().also { line = it } != null) {
                            val clean = LogRedactor.redact(line.orEmpty())
                            if (clean.isNotEmpty()) {
                                if (capturedLines.size < 30) {
                                    capturedLines.add(clean)
                                }
                                if (clean.contains("Failed", ignoreCase = true) ||
                                    clean.contains("FATAL", ignoreCase = true) ||
                                    clean.contains("error", ignoreCase = true)
                                ) {
                                    onFatalLine(clean)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }

            val firstPort = portMap.values.first()
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(startupTimeoutMs)
            try {
                while (isActive && System.nanoTime() < deadlineNs) {
                    if (isPortOpen(firstPort)) {
                        startExitMonitor(proc, capturedLines)
                        return@withLock StartResult(
                            success = true,
                            active = true,
                            portMap = portMap
                        )
                    }
                    if (!isProcessAliveCompat(proc)) {
                        delay(120)
                        val exitCode = try { proc.exitValue() } catch (_: Exception) { -1 }
                        val detail = capturedLines.lastOrNull()?.take(180)
                        stopInternal(gracefulTimeoutMs = 500L)
                        val msg = if (!detail.isNullOrBlank()) {
                            "هسته xray با کد $exitCode بسته شد: $detail"
                        } else {
                            "هسته xray با کد $exitCode متوقف شد."
                        }
                        return@withLock StartResult(
                            success = false,
                            active = false,
                            errorSummary = msg
                        )
                    }
                    delay(120)
                }
            } catch (ce: CancellationException) {
                stopInternal(gracefulTimeoutMs = 800L)
                throw ce
            }

            val detail = capturedLines.lastOrNull()?.take(180)
            stopInternal(gracefulTimeoutMs = 800L)
            val msg = if (!detail.isNullOrBlank()) {
                "هسته xray آماده نشد ($detail)"
            } else {
                "هسته xray در مهلت ${startupTimeoutMs / 1000} ثانیه آماده نشد."
            }
            StartResult(success = false, active = false, errorSummary = msg)
        }
    }

    private fun startExitMonitor(proc: Process, capturedLines: CopyOnWriteArrayList<String>) {
        monitorJob?.cancel()
        monitorJob = ioScope.launch {
            try {
                val exitCode = proc.waitFor()
                if (!intentionalStop && process === proc) {
                    onUnexpectedExit(exitCode, capturedLines.lastOrNull())
                }
            } catch (_: InterruptedException) {
            } catch (_: Exception) {
            }
        }
    }

    suspend fun stop(gracefulTimeoutMs: Long = 1_500L) = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopInternal(gracefulTimeoutMs)
        }
    }

    fun stopBlocking(gracefulTimeoutMs: Long = 1_000L) {
        stopInternal(gracefulTimeoutMs)
    }

    private fun stopInternal(gracefulTimeoutMs: Long) {
        intentionalStop = true
        monitorJob?.cancel()
        monitorJob = null

        val proc = process
        process = null
        if (proc != null) {
            try {
                proc.destroy()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val exited = proc.waitFor(gracefulTimeoutMs, TimeUnit.MILLISECONDS)
                    if (!exited && proc.isAlive) {
                        proc.destroyForcibly()
                        proc.waitFor(500, TimeUnit.MILLISECONDS)
                    }
                } else {
                    val deadline = System.currentTimeMillis() + gracefulTimeoutMs
                    while (isProcessAliveCompat(proc) && System.currentTimeMillis() < deadline) {
                        Thread.sleep(50)
                    }
                    if (isProcessAliveCompat(proc)) {
                        proc.destroy()
                    }
                }
            } catch (_: Exception) {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        proc.destroyForcibly()
                    } else {
                        proc.destroy()
                    }
                } catch (_: Exception) {}
            } finally {
                try { proc.inputStream.close() } catch (_: Exception) {}
                try { proc.errorStream.close() } catch (_: Exception) {}
                try { proc.outputStream.close() } catch (_: Exception) {}
            }
        }

        outputReaderJob?.cancel()
        outputReaderJob = null
    }
}
