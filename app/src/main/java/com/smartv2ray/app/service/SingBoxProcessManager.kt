package com.smartv2ray.app.service

import android.os.Build
import com.smartv2ray.app.core.ClashApiClient
import com.smartv2ray.app.core.LogRedactor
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Manages the lifecycle of a single isolated sing-box native process.
 * Primary VPN and BackgroundProbeWorker each own their own SingBoxProcessManager
 * instance on distinct localhost ports so background cleanup NEVER terminates the primary VPN.
 */
class SingBoxProcessManager(
    private val instanceName: String,
    private val clashApiPort: Int,
    private val onFatalLine: (String) -> Unit = {},
    private val onUnexpectedExit: (exitCode: Int, lastLine: String?) -> Unit = { _, _ -> }
) {
    data class StartResult(
        val success: Boolean,
        val errorSummary: String = "",
        val isPermanentConfigError: Boolean = false
    )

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

    /**
     * Writes config JSON with owner-only permissions (0600), starts sing-box, consumes
     * stdout/stderr safely, and polls Clash API readiness in a cancellable bounded loop.
     */
    suspend fun start(
        binaryFile: File,
        workingDir: File,
        configFile: File,
        configJson: String,
        startupTimeoutMs: Long = 6_000L
    ): StartResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopInternal(gracefulTimeoutMs = 1_500L)

            if (!binaryFile.exists()) {
                return@withLock StartResult(
                    success = false,
                    errorSummary = "فایل اجرایی libsingbox.so یافت نشد.",
                    isPermanentConfigError = true
                )
            }

            try {
                configFile.writeText(configJson)
                // Protect temporary generated config file to owner read/write only
                configFile.setReadable(false, false)
                configFile.setReadable(true, true)
                configFile.setWritable(false, false)
                configFile.setWritable(true, true)
            } catch (e: Exception) {
                return@withLock StartResult(
                    success = false,
                    errorSummary = "خطا در ذخیره فایل کانفیگ: ${LogRedactor.redact(e.message.orEmpty())}",
                    isPermanentConfigError = true
                )
            }

            intentionalStop = false
            val capturedLines = CopyOnWriteArrayList<String>()

            val proc = try {
                ProcessBuilder(
                    binaryFile.absolutePath,
                    "run",
                    "-D",
                    workingDir.absolutePath,
                    "-c",
                    configFile.absolutePath
                )
                    .directory(workingDir)
                    .redirectErrorStream(true)
                    .start()
            } catch (e: Exception) {
                return@withLock StartResult(
                    success = false,
                    errorSummary = "خطا در اجرای sing-box ($instanceName): ${LogRedactor.redact(e.message.orEmpty())}",
                    isPermanentConfigError = true
                )
            }

            process = proc

            // Actively consume stdout/stderr so pipe buffer never stalls and credentials are redacted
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
                                if (clean.contains("FATAL", ignoreCase = true)) {
                                    onFatalLine(clean)
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }

            // Cancellable bounded readiness loop (fixes non-terminating return@repeat)
            val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(startupTimeoutMs)
            try {
                while (isActive && System.nanoTime() < deadlineNs) {
                    if (ClashApiClient.isReady(clashApiPort)) {
                        startExitMonitor(proc, capturedLines)
                        return@withLock StartResult(success = true)
                    }
                    if (!isProcessAliveCompat(proc)) {
                        delay(120)
                        val exitCode = try { proc.exitValue() } catch (_: Exception) { -1 }
                        val detail = capturedLines.lastOrNull()?.take(180)
                        val isPermanent = detail?.let {
                            it.contains("decode", ignoreCase = true) ||
                                it.contains("invalid", ignoreCase = true) ||
                                it.contains("duplicate", ignoreCase = true) ||
                                it.contains("permission denied", ignoreCase = true)
                        } ?: false
                        stopInternal(gracefulTimeoutMs = 500L)
                        val msg = if (!detail.isNullOrBlank()) {
                            "هسته sing-box با کد $exitCode بسته شد: $detail"
                        } else {
                            "هسته sing-box با کد $exitCode متوقف شد."
                        }
                        return@withLock StartResult(
                            success = false,
                            errorSummary = msg,
                            isPermanentConfigError = isPermanent
                        )
                    }
                    delay(150)
                }
            } catch (ce: CancellationException) {
                stopInternal(gracefulTimeoutMs = 800L)
                throw ce
            }

            val detail = capturedLines.lastOrNull()?.take(180)
            stopInternal(gracefulTimeoutMs = 800L)
            val msg = if (!detail.isNullOrBlank()) {
                "هسته sing-box آماده نشد ($detail)"
            } else {
                "هسته sing-box در مهلت ${startupTimeoutMs / 1000} ثانیه آماده نشد."
            }
            StartResult(success = false, errorSummary = msg, isPermanentConfigError = false)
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

    /**
     * Synchronous bounded cleanup safe for onDestroy() or finally blocks.
     */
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
