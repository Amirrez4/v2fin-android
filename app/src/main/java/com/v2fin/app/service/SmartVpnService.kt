package com.v2fin.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import com.v2fin.app.R
import com.v2fin.app.core.ClashApiClient
import com.v2fin.app.core.IranBypassPresets
import com.v2fin.app.core.LogRedactor
import com.v2fin.app.core.SingBoxConfigGenerator
import com.v2fin.app.core.SmartProbeManager
import com.v2fin.app.data.AppRepository
import com.v2fin.app.data.TelemetryRepository
import com.v2fin.app.data.local.SmartV2RayDatabase
import com.v2fin.app.data.local.VpnSessionEntity
import com.v2fin.app.data.repository.DiagCategory
import com.v2fin.app.data.repository.DiagLevel
import com.v2fin.app.data.repository.DiagnosticLogRepository
import com.v2fin.app.domain.network.NetworkChangeMonitor
import com.v2fin.app.domain.network.NetworkContextProvider
import com.v2fin.app.domain.probe.ProbeOrchestrator
import com.v2fin.app.domain.probe.ProbePriority
import com.v2fin.app.domain.probe.ProbeSource
import com.v2fin.app.domain.smart.ConnectionRecoveryPolicy
import com.v2fin.app.domain.smart.RaceAttemptOutcome
import com.v2fin.app.domain.smart.ServerPredictionEngine
import com.v2fin.app.domain.smart.StaggeredRacingCoordinator
import com.v2fin.app.model.AppSettings
import com.v2fin.app.model.NetworkContext
import com.v2fin.app.model.NetworkType
import com.v2fin.app.model.ProxyConfig
import com.v2fin.app.model.VpnConnectionState
import com.v2fin.app.model.VpnStatus
import com.v2fin.app.notification.SmartAlertType
import com.v2fin.app.notification.SmartNotificationManager
import com.v2fin.app.ui.MainActivity
import com.v2fin.app.worker.BackgroundProbeWorker
import hev.htproxy.TProxyService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SmartVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.v2fin.app.ACTION_START"
        const val ACTION_STOP = "com.v2fin.app.ACTION_STOP"
        const val ACTION_TOGGLE = "com.v2fin.app.ACTION_TOGGLE"
        const val ACTION_FORCE_PROBE = "com.v2fin.app.ACTION_FORCE_PROBE"
        const val ACTION_SELECT_PROXY = "com.v2fin.app.ACTION_SELECT_PROXY"
        const val ACTION_CLEAR_MANUAL_OVERRIDE = "com.v2fin.app.ACTION_CLEAR_MANUAL_OVERRIDE"
        const val EXTRA_PROXY_TAG = "extra_proxy_tag"
        const val EXTRA_AUTO_CONNECT = "extra_auto_connect"

        private const val CHANNEL_ID = "v2fin_vpn_channel"
        private const val NOTIF_ID = 1001

        private val _status = MutableStateFlow(VpnStatus())
        val status: StateFlow<VpnStatus> = _status.asStateFlow()
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repository: AppRepository
    private lateinit var telemetryRepository: TelemetryRepository
    private lateinit var diagLogger: DiagnosticLogRepository
    private lateinit var networkContextProvider: NetworkContextProvider
    private lateinit var networkChangeMonitor: NetworkChangeMonitor
    private lateinit var notificationManager: SmartNotificationManager
    private lateinit var processManager: SingBoxProcessManager
    private lateinit var xraySidecarManager: XraySidecarManager
    private val predictionEngine = ServerPredictionEngine()
    private val staggeredRacingCoordinator = StaggeredRacingCoordinator()
    private val recoveryPolicy = ConnectionRecoveryPolicy()
    private val orchestrator: ProbeOrchestrator = ProbeOrchestrator.shared

    private var tunInterface: ParcelFileDescriptor? = null
    private var startJob: Job? = null
    private var probeLoopJob: Job? = null
    private var watchdogJob: Job? = null
    private var statsJob: Job? = null
    private var loadedConfigs: List<ProxyConfig> = emptyList()
    private var activeTag: String = ""
    private var activeServerSinceMs: Long = 0L
    private var manualOverrideActive: Boolean = false
    private var isStopped: Boolean = true
    private var pendingForceProbeAfterConnect: Boolean = false
    @Volatile
    private var currentNetworkContext: NetworkContext = NetworkContext()
    @Volatile
    private var activeXhttpPortMap: Map<String, Int> = emptyMap()
    @Volatile
    private var currentSessionId: Long = 0L

    private lateinit var probeManager: SmartProbeManager

    override fun onCreate() {
        super.onCreate()
        repository = AppRepository(applicationContext)
        telemetryRepository = TelemetryRepository(applicationContext)
        diagLogger = DiagnosticLogRepository(applicationContext)
        networkContextProvider = NetworkContextProvider(applicationContext)
        networkChangeMonitor = NetworkChangeMonitor(applicationContext, networkContextProvider)
        notificationManager = SmartNotificationManager(applicationContext)
        createNotificationChannel()

        processManager = SingBoxProcessManager(
            instanceName = "primary-vpn",
            clashApiPort = SingBoxConfigGenerator.CLASH_API_PORT,
            onFatalLine = { line ->
                appendLog("sing-box: $line", DiagLevel.ERROR, DiagCategory.SINGBOX)
            },
            onUnexpectedExit = { exitCode, lastLine ->
                if (!isStopped && _status.value.isConnected) {
                    val detail = lastLine?.take(140) ?: "بدون جزئیات"
                    appendLog(
                        "هشدار: هسته sing-box به صورت غیرمنتظره متوقف شد (کد $exitCode: $detail)",
                        DiagLevel.ERROR,
                        DiagCategory.SINGBOX
                    )
                    notificationManager.notifyEvent(
                        type = SmartAlertType.REPEATED_FAILURE,
                        title = "توقف غیرمنتظره هسته VPN",
                        body = "هسته sing-box متوقف شد (کد $exitCode). لطفاً مجدداً متصل شوید.",
                        settings = repository.loadSettings()
                    )
                    serviceScope.launch {
                        stopTunnel(stopServiceSelf = true)
                    }
                }
            }
        )

        xraySidecarManager = XraySidecarManager(
            instanceName = "primary-xray",
            onFatalLine = { line ->
                appendLog("xray: $line", DiagLevel.WARN, DiagCategory.SINGBOX)
            },
            onUnexpectedExit = { exitCode, lastLine ->
                if (!isStopped && _status.value.isConnected) {
                    val detail = lastLine?.take(120) ?: "بدون جزئیات"
                    appendLog(
                        "هشدار: هسته جانبی Xray متوقف شد (کد $exitCode: $detail)",
                        DiagLevel.WARN,
                        DiagCategory.SINGBOX
                    )
                }
            }
        )

        probeManager = SmartProbeManager(
            onLog = { msg -> appendLog(msg, DiagLevel.INFO, DiagCategory.PROBE) },
            onMetricsUpdated = { map ->
                _status.update { state ->
                    state.copy(
                        metricsMap = map,
                        activeMetrics = map[activeTag] ?: state.activeMetrics
                    )
                }
            },
            onSwitchProxy = { newConfig, metrics, emergency ->
                val ok = ClashApiClient.selectProxy(SingBoxConfigGenerator.AUTO_SELECTOR_TAG, newConfig.tag)
                if (ok) {
                    if (emergency) {
                        ClashApiClient.closeAllConnections()
                        manualOverrideActive = false
                    }
                    activeTag = newConfig.tag
                    activeServerSinceMs = System.currentTimeMillis()
                    val connState = if (metrics.ttfbMs > 2500L) VpnConnectionState.DEGRADED else VpnConnectionState.CONNECTED
                    _status.update {
                        it.copy(
                            connectionState = connState,
                            isConnected = true,
                            isConnecting = false,
                            activeTag = newConfig.tag,
                            activeName = newConfig.name,
                            activeMetrics = metrics,
                            manualOverrideActive = manualOverrideActive,
                            activeServerSinceMs = activeServerSinceMs,
                            lastUpdatedEpochMs = System.currentTimeMillis(),
                            errorReason = "",
                            statusMessage = "متصل به ${newConfig.name}"
                        )
                    }
                    val speedStr = String.format(Locale.US, "%.2f", metrics.downloadMbps)
                    val stabPct = (metrics.stabilityRate * 100).toInt()
                    updateNotification(
                        "متصل: ${newConfig.name}",
                        "سرعت: $speedStr Mbps | پایداری: $stabPct%"
                    )
                    val settings = repository.loadSettings()
                    if (emergency) {
                        notificationManager.notifyEvent(
                            type = SmartAlertType.EMERGENCY_FAILOVER,
                            title = "بازیابی اضطراری انجام شد",
                            body = "اتصال به ${newConfig.name} ($speedStr Mbps) منتقل شد.",
                            settings = settings
                        )
                    } else {
                        notificationManager.notifyEvent(
                            type = SmartAlertType.SMART_SWITCH,
                            title = "ارتقای هوشمند سرور",
                            body = "سوییچ بدون قطعی به ${newConfig.name} ($speedStr Mbps | پایداری $stabPct%).",
                            settings = settings
                        )
                    }
                }
            },
            onRecordTelemetry = { cfg, metrics ->
                val netCtx = currentNetworkContext
                if (!metrics.isAlive && (netCtx.networkType == NetworkType.OFFLINE || !isUnderlyingNetworkOnline())) {
                    return@SmartProbeManager
                }
                telemetryRepository.recordSample(
                    config = cfg,
                    metrics = metrics,
                    source = "foreground",
                    networkTypeOverride = netCtx.networkType.label,
                    operatorName = netCtx.operatorName,
                    operatorNormalized = netCtx.operatorNormalized,
                    mccMnc = netCtx.mccMnc,
                    ispName = netCtx.ispName,
                    ispAsn = netCtx.ispAsn,
                    networkProfileId = netCtx.networkProfileId,
                    isMetered = netCtx.isMetered,
                    isRoaming = netCtx.isRoaming
                )
            },
            onProgress = { stage, done, total ->
                orchestrator.updateProgress(stage, done, total)
                _status.update { it.copy(probeStageMessage = stage) }
            },
            isNetworkOnline = { isUnderlyingNetworkOnline() }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startTunnel()
            ACTION_STOP -> stopTunnel(stopServiceSelf = true)
            ACTION_TOGGLE -> handleNotificationToggle()
            ACTION_FORCE_PROBE -> triggerManualProbe()
            ACTION_SELECT_PROXY -> {
                val tag = intent.getStringExtra(EXTRA_PROXY_TAG)
                if (!tag.isNullOrBlank()) manualSwitch(tag)
            }
            ACTION_CLEAR_MANUAL_OVERRIDE -> {
                manualOverrideActive = false
                _status.update { it.copy(manualOverrideActive = false) }
                appendLog("قفل انتخاب دستی آزاد شد؛ بهینه‌سازی خودکار مجدداً فعال است.", DiagLevel.INFO, DiagCategory.VPN)
            }
        }
        return START_STICKY
    }

    private fun startTunnel() {
        if (_status.value.isConnected || _status.value.isConnecting) return

        loadedConfigs = repository.loadConfigs()
        if (loadedConfigs.isEmpty()) {
            appendLog("لیست کانفیگ‌ها خالی است؛ ابتدا حداقل یک کانفیگ اضافه کنید.", DiagLevel.WARN, DiagCategory.VPN)
            _status.update { it.copy(statusMessage = "ابتدا یک کانفیگ اضافه کنید") }
            return
        }

        BackgroundProbeWorker.cancelPendingWhenVpnStarts(applicationContext)
        orchestrator.cancelLowerPriorityProbes(ProbePriority.ACTIVE_HEALTH_CHECK)

        val settings = repository.loadSettings()
        isStopped = false
        manualOverrideActive = false
        _status.update {
            it.copy(
                connectionState = VpnConnectionState.CONNECTING,
                isConnecting = true,
                isConnected = false,
                manualOverrideActive = false,
                errorReason = "",
                statusMessage = "در حال بررسی شبکه و آماده‌سازی هسته..."
            )
        }
        appendLog("شروع اتصال با ${loadedConfigs.size} کانفیگ...", DiagLevel.INFO, DiagCategory.VPN)
        startForegroundSafe("در حال اتصال...", "بررسی اتصال اینترنت و آماده‌سازی sing-box")

        startJob?.cancel()
        startJob = serviceScope.launch {
            try {
                // Capture current network context BEFORE VPN tunnel starts
                currentNetworkContext = networkContextProvider.getCurrentContext(
                    optInPublicIpLookup = settings.optInPublicIpIspLookup,
                    isVpnActive = false
                )
                _status.update {
                    it.copy(
                        currentNetworkLabel = currentNetworkContext.networkType.label,
                        currentOperatorLabel = currentNetworkContext.displayLabel()
                    )
                }

                // STRICT GUARD: NEVER report CONNECTED if device has no network or Wi-Fi has no internet!
                if (currentNetworkContext.networkType == NetworkType.OFFLINE ||
                    !isUnderlyingNetworkOnline(requireValidated = true)
                ) {
                    val reason = if (currentNetworkContext.networkType == NetworkType.WIFI) {
                        "اتصال وای‌فای برقرار است اما دسترسی به اینترنت وجود ندارد."
                    } else {
                        "دستگاه به اینترنت متصل نیست."
                    }
                    throw IllegalStateException(reason)
                }

                // 1. Copy Iran .srs rules from assets to filesDir
                val rulesDir = File(filesDir, "rules").apply { mkdirs() }
                copyAssetIfExists("rules/geosite-ir.srs", File(rulesDir, "geosite-ir.srs"))
                copyAssetIfExists("rules/geoip-ir.srs", File(rulesDir, "geoip-ir.srs"))

                // 2. Context-aware Smart Instant Start using ServerPredictionEngine + operator hints
                val recentSamples = telemetryRepository.getSamplesSince(
                    System.currentTimeMillis() - 7L * 24L * 3_600_000L
                )
                val operatorHints = repository.loadOperatorHints()
                    .ifEmpty { ServerPredictionEngine.DEFAULT_OPERATOR_HINTS }
                val prediction = predictionEngine.predictBest(
                    configs = loadedConfigs,
                    samples = recentSamples,
                    currentContext = currentNetworkContext,
                    operatorHints = operatorHints
                )

                // Start optional Xray sidecar before sing-box if any XHTTP/SplitHTTP configs exist
                val xrayBin = File(applicationInfo.nativeLibraryDir, "libxray.so")
                val xrayConfigFile = File(filesDir, "xray_sidecar.json")
                val xrayResult = xraySidecarManager.startIfNeeded(
                    binaryFile = xrayBin,
                    workingDir = filesDir,
                    configFile = xrayConfigFile,
                    configs = loadedConfigs,
                    basePort = XraySidecarManager.PRIMARY_BASE_PORT,
                    startupTimeoutMs = 5_000L
                )
                if (XraySidecarManager.hasXhttpConfigs(loadedConfigs)) {
                    if (xrayResult.active) {
                        activeXhttpPortMap = xrayResult.portMap
                        appendLog(
                            "هسته Xray sidecar برای ${xrayResult.portMap.size} کانفیگ XHTTP فعال شد.",
                            DiagLevel.INFO,
                            DiagCategory.SINGBOX
                        )
                    } else {
                        activeXhttpPortMap = emptyMap()
                        val nonXhttpExists = loadedConfigs.any { !XraySidecarManager.needsXraySidecar(it) }
                        if (!nonXhttpExists) {
                            throw IllegalStateException(
                                xrayResult.errorSummary.ifBlank { "فایل اجرایی libxray.so برای کانفیگ‌های XHTTP یافت نشد." }
                            )
                        }
                        appendLog(
                            xrayResult.errorSummary.ifBlank { "هسته Xray راه‌اندازی نشد؛ اتصال با سایر پروتکل‌ها ادامه می‌یابد." },
                            DiagLevel.WARN,
                            DiagCategory.SINGBOX
                        )
                    }
                } else {
                    activeXhttpPortMap = emptyMap()
                }

                val rawAvailableConfigs = if (activeXhttpPortMap.isEmpty()) {
                    loadedConfigs.filterNot { XraySidecarManager.needsXraySidecar(it) }.ifEmpty { loadedConfigs }
                } else {
                    loadedConfigs
                }
                val availableConfigs = predictionEngine.orderForInitialConnect(
                    configs = rawAvailableConfigs,
                    samples = recentSamples,
                    currentContext = currentNetworkContext,
                    operatorHints = operatorHints
                )
                val initialConfig = availableConfigs.find { it.tag == prediction?.configTag } ?: availableConfigs.first()
                activeTag = initialConfig.tag
                activeServerSinceMs = System.currentTimeMillis()
                if (prediction != null) {
                    appendLog(
                        "شروع هوشمند با ${initialConfig.name} (${prediction.explanation})",
                        DiagLevel.INFO,
                        DiagCategory.PROBE
                    )
                    _status.update { it.copy(predictionExplanation = prediction.explanation) }
                }

                val launchResult = launchSingBoxProcess(
                    rulesDir = rulesDir,
                    iranGeoBypassEnabled = settings.iranGeoBypassEnabled,
                    forceDisableRuleSets = false
                )

                if (!launchResult.success) {
                    if (settings.iranGeoBypassEnabled) {
                        appendLog(
                            "تلاش مجدد بدون فایل‌های .srs (بایپس .ir و اپ‌های ایرانی همچنان فعال است)...",
                            DiagLevel.WARN,
                            DiagCategory.SINGBOX
                        )
                        val fallbackResult = launchSingBoxProcess(
                            rulesDir = rulesDir,
                            iranGeoBypassEnabled = true,
                            forceDisableRuleSets = true
                        )
                        if (!fallbackResult.success) {
                            throw IllegalStateException(fallbackResult.errorSummary)
                        }
                    } else {
                        throw IllegalStateException(launchResult.errorSummary)
                    }
                }

                _status.update { it.copy(statusMessage = "در حال ایجاد تونل VPN اندروید...") }

                // 3. Establish Android TUN interface ONCE
                val builder = Builder()
                    .setSession("V2Fin")
                    .setMtu(8500)
                    .addAddress("10.0.0.2", 30)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("198.18.0.2")

                try {
                    builder.addDisallowedApplication(packageName)
                } catch (_: Exception) {}

                val resolvedBypassPackages = resolveBypassedPackages(settings)
                resolvedBypassPackages.forEach { pkg ->
                    try {
                        builder.addDisallowedApplication(pkg)
                    } catch (_: Exception) {}
                }

                tunInterface = builder.establish()
                    ?: throw IllegalStateException("دسترسی VpnService توسط سیستم صادر نشد.")

                // 4. Write hev-socks5-tunnel YAML config with owner-only permissions
                val tproxyConfig = File(filesDir, "tproxy.yml")
                tproxyConfig.writeText(
                    """
                    tunnel:
                      mtu: 8500
                    socks5:
                      port: ${SingBoxConfigGenerator.MAIN_SOCKS_PORT}
                      address: 127.0.0.1
                      udp: 'udp'
                    mapdns:
                      address: 198.18.0.2
                      port: 53
                      network: 198.18.0.0
                      netmask: 255.254.0.0
                      cache-size: 10000
                    misc:
                      task-stack-size: 81920
                      log-level: warn
                    """.trimIndent()
                )
                tproxyConfig.setReadable(false, false)
                tproxyConfig.setReadable(true, true)

                if (!TProxyService.isLoaded) {
                    throw IllegalStateException(
                        "Native tunnel engine missing (${TProxyService.loadError ?: "libhev-socks5-tunnel.so"}). Please install the full APK release."
                    )
                }
                val started = TProxyService.TProxyStartService(
                    tproxyConfig.absolutePath,
                    tunInterface!!.fd
                )
                if (!started || !TProxyService.TProxyIsRunning()) {
                    throw IllegalStateException("راه‌اندازی tun2socks ناموفق بود.")
                }

                _status.update {
                    it.copy(
                        connectionState = VpnConnectionState.CONNECTING,
                        statusMessage = "در حال راستی‌آزمایی ترافیک واقعی از مسیر تونل..."
                    )
                }

                // MANDATORY REAL-TRAFFIC VERIFICATION BEFORE MARKING CONNECTED
                // Phase 1 Fast Connect + Staggered Racing via isolated Clash API outbound delay tests
                val raceResult = staggeredRacingCoordinator.race(availableConfigs) { cfg ->
                    val delayRes = ClashApiClient.testOutboundDelay(
                        proxyTag = cfg.tag,
                        timeoutMs = 3_500
                    )
                    RaceAttemptOutcome(
                        candidate = cfg,
                        success = delayRes.ok && delayRes.delayMs > 0L,
                        latencyMs = delayRes.delayMs,
                        durationMs = delayRes.durationMs,
                        errorCategory = delayRes.errorCategory
                    )
                }
                val racedWinner = raceResult.winner?.let { win ->
                    win.candidate to win.latencyMs
                }
                val verified = racedWinner ?: probeManager.verifyTunnelConnectivity(
                    configs = availableConfigs,
                    preferredTag = activeTag
                ) ?: throw IllegalStateException(
                    "تونل ایجاد شد اما هیچ سروری ترافیک واقعی عبور نداد (اتصال ناموفق)."
                )
                recoveryPolicy.onRecovered()

                val (verifiedConfig, initialDelayMs) = verified
                if (verifiedConfig.tag != activeTag) {
                    ClashApiClient.selectProxy(SingBoxConfigGenerator.AUTO_SELECTOR_TAG, verifiedConfig.tag)
                    activeTag = verifiedConfig.tag
                    activeServerSinceMs = System.currentTimeMillis()
                }
                val initialState = if (initialDelayMs > 2500L) VpnConnectionState.DEGRADED else VpnConnectionState.CONNECTED

                // Record verified VPN session in Room v2 table
                currentSessionId = runCatching {
                    SmartV2RayDatabase.getInstance(applicationContext).vpnSessionDao().insert(
                        VpnSessionEntity(
                            configTag = verifiedConfig.tag,
                            configName = verifiedConfig.name,
                            protocol = verifiedConfig.protocol,
                            server = verifiedConfig.server,
                            port = verifiedConfig.port,
                            startedAtMs = activeServerSinceMs,
                            avgDelayMs = initialDelayMs,
                            finalState = initialState.name,
                            networkLabel = currentNetworkContext.displayLabel()
                        )
                    )
                }.getOrDefault(0L)

                _status.update {
                    it.copy(
                        connectionState = initialState,
                        isConnecting = false,
                        isConnected = true,
                        activeTag = verifiedConfig.tag,
                        activeName = verifiedConfig.name,
                        activeServerSinceMs = activeServerSinceMs,
                        lastUpdatedEpochMs = System.currentTimeMillis(),
                        rxBytesPerSec = 0L,
                        txBytesPerSec = 0L,
                        sessionRxBytes = 0L,
                        sessionTxBytes = 0L,
                        errorReason = "",
                        statusMessage = "متصل به ${verifiedConfig.name} (${initialDelayMs}ms)"
                    )
                }
                appendLog(
                    "اتصال واقعی تایید شد روی ${currentNetworkContext.displayLabel()} — ${verifiedConfig.name} (${initialDelayMs}ms، ${resolvedBypassPackages.size} اپ بایپس).",
                    DiagLevel.INFO,
                    DiagCategory.VPN
                )
                updateNotification("متصل: ${verifiedConfig.name}", "تأخیر واقعی: ${initialDelayMs}ms")

                // 5. Start live traffic stats loop, network handover monitor, periodic probe loop, and health watchdog
                startTrafficStatsLoop()
                startNetworkHandoverMonitor()
                startPeriodicProbeLoop()
                startFastHealthWatchdog()
                if (pendingForceProbeAfterConnect) {
                    pendingForceProbeAfterConnect = false
                    triggerManualProbe()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = LogRedactor.redact(e.message ?: "خطای ناشناخته")
                appendLog("اتصال ناموفق: $errMsg", DiagLevel.ERROR, DiagCategory.VPN)
                stopTunnel(
                    stopServiceSelf = true,
                    terminalState = VpnConnectionState.CONNECTION_FAILED,
                    reason = errMsg
                )
            }
        }
    }

    private fun startNetworkHandoverMonitor() {
        networkChangeMonitor.start(
            isVpnActiveProvider = { _status.value.isConnected || _status.value.isConnecting },
            optInIspProvider = { repository.loadSettings().optInPublicIpIspLookup }
        ) { newCtx ->
            currentNetworkContext = newCtx
            _status.update {
                it.copy(
                    currentNetworkLabel = newCtx.networkType.label,
                    currentOperatorLabel = newCtx.displayLabel()
                )
            }
            if (newCtx.networkType == NetworkType.OFFLINE || !newCtx.isValidated) {
                if (_status.value.isConnected || _status.value.connectionState == VpnConnectionState.DEGRADED) {
                    _status.update {
                        it.copy(
                            connectionState = VpnConnectionState.CONNECTION_LOST,
                            isConnected = false,
                            errorReason = "ارتباط اینترنت دستگاه قطع شد",
                            statusMessage = "ارتباط از دست رفت — در انتظار بازگشت اینترنت..."
                        )
                    }
                    updateNotification("ارتباط از دست رفت", "اینترنت دستگاه قطع شده است")
                }
            } else if (_status.value.connectionState == VpnConnectionState.CONNECTION_LOST || _status.value.isConnected) {
                appendLog("تغییر/بازگشت شبکه تشخیص داده شد (${newCtx.displayLabel()})؛ بررسی مجدد تونل...", DiagLevel.INFO, DiagCategory.NETWORK)
                serviceScope.launch {
                    val delayMs = probeManager.measureActiveServerDelayMs(activeTag)
                    if (delayMs > 0L && tunInterface != null && !isStopped) {
                        val st = if (delayMs > 2500L) VpnConnectionState.DEGRADED else VpnConnectionState.CONNECTED
                        _status.update {
                            it.copy(
                                connectionState = st,
                                isConnected = true,
                                errorReason = "",
                                lastUpdatedEpochMs = System.currentTimeMillis(),
                                statusMessage = "متصل (${delayMs}ms)"
                            )
                        }
                    }
                    runCoordinatedProbe(
                        priority = ProbePriority.ACTIVE_HEALTH_CHECK,
                        source = ProbeSource.WATCHDOG,
                        force = true
                    )
                }
            }
        }
    }

    private suspend fun launchSingBoxProcess(
        rulesDir: File,
        iranGeoBypassEnabled: Boolean,
        forceDisableRuleSets: Boolean
    ): SingBoxProcessManager.StartResult {
        val configJson = SingBoxConfigGenerator.generateConfigJson(
            configs = loadedConfigs,
            initialTag = activeTag,
            rulesDir = rulesDir,
            iranGeoBypassEnabled = iranGeoBypassEnabled,
            forceDisableRuleSets = forceDisableRuleSets,
            xhttpBasePort = XraySidecarManager.PRIMARY_BASE_PORT,
            xhttpPortMap = activeXhttpPortMap
        )
        val configFile = File(filesDir, "singbox_config.json")
        val singBoxBin = File(applicationInfo.nativeLibraryDir, "libsingbox.so")
        return processManager.start(
            binaryFile = singBoxBin,
            workingDir = filesDir,
            configFile = configFile,
            configJson = configJson,
            startupTimeoutMs = 6_000L
        )
    }

    private fun startTrafficStatsLoop() {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            var prevRx = 0L
            var prevTx = 0L
            var prevNs = System.nanoTime()
            var initialized = false

            while (isActive && _status.value.isConnected) {
                delay(1_000L)
                if (!_status.value.isConnected) break
                try {
                    if (!TProxyService.isLoaded) break
                    val stats = TProxyService.TProxyGetStats()
                    if (stats.size >= 4) {
                        val txBytes = stats[1].coerceAtLeast(0L)
                        val rxBytes = stats[3].coerceAtLeast(0L)
                        val nowNs = System.nanoTime()
                        val elapsedMs = ((nowNs - prevNs) / 1_000_000L).coerceAtLeast(1L)

                        val rxPerSec = if (initialized) {
                            ((rxBytes - prevRx).coerceAtLeast(0L) * 1000L) / elapsedMs
                        } else 0L
                        val txPerSec = if (initialized) {
                            ((txBytes - prevTx).coerceAtLeast(0L) * 1000L) / elapsedMs
                        } else 0L

                        prevRx = rxBytes
                        prevTx = txBytes
                        prevNs = nowNs
                        initialized = true

                        _status.update {
                            it.copy(
                                rxBytesPerSec = rxPerSec,
                                txBytesPerSec = txPerSec,
                                sessionRxBytes = rxBytes,
                                sessionTxBytes = txBytes
                            )
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun resolveBypassedPackages(settings: AppSettings): Set<String> {
        val resolved = LinkedHashSet<String>()
        resolved.addAll(settings.bypassedPackages)
        resolved.addAll(IranBypassPresets.DEFAULT_IRANIAN_PACKAGES)
        try {
            val pm = packageManager
            val installed = pm.getInstalledApplications(0)
            for (appInfo in installed) {
                val pkg = appInfo.packageName ?: continue
                if (pkg == packageName || pkg in resolved || pkg in settings.explicitlyUnbypassedPackages) {
                    continue
                }
                val label = try {
                    pm.getApplicationLabel(appInfo)?.toString().orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (IranBypassPresets.isLikelyIranianApp(pkg, label)) {
                    resolved.add(pkg)
                }
            }
        } catch (_: Exception) {
        }
        resolved.removeAll(settings.explicitlyUnbypassedPackages)
        resolved.remove(packageName)
        return resolved
    }

    private fun isUnderlyingNetworkOnline(requireValidated: Boolean = true): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return currentNetworkContext.networkType != NetworkType.OFFLINE
            val nonVpnCaps = cm.allNetworks.mapNotNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                caps
            }
            if (nonVpnCaps.isNotEmpty()) {
                return if (requireValidated) {
                    nonVpnCaps.any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
                } else {
                    true
                }
            }
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps != null &&
                activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) {
                return if (requireValidated) activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) else true
            }
            false
        } catch (_: Exception) {
            currentNetworkContext.networkType != NetworkType.OFFLINE
        }
    }

    private fun startPeriodicProbeLoop() {
        probeLoopJob?.cancel()
        probeLoopJob = serviceScope.launch {
            runCoordinatedProbe(
                priority = ProbePriority.FOREGROUND_OPTIMIZATION,
                source = ProbeSource.INITIAL_EVALUATION,
                force = true
            )

            while (isActive && _status.value.isConnected) {
                val intervalMin = repository.loadSettings().probeIntervalMinutes.coerceAtLeast(1)
                delay(intervalMin * 60_000L)
                if (_status.value.isConnected) {
                    runCoordinatedProbe(
                        priority = ProbePriority.FOREGROUND_OPTIMIZATION,
                        source = ProbeSource.FOREGROUND_PERIODIC,
                        force = false
                    )
                }
            }
        }
    }

    private fun startFastHealthWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = serviceScope.launch {
            delay(25_000L)
            while (isActive && !isStopped) {
                delay(20_000L)
                if (isStopped || orchestrator.isProbeRunning() || activeTag.isBlank()) {
                    continue
                }
                if (!isUnderlyingNetworkOnline(requireValidated = true)) {
                    if (_status.value.connectionState != VpnConnectionState.CONNECTION_LOST) {
                        _status.update {
                            it.copy(
                                connectionState = VpnConnectionState.CONNECTION_LOST,
                                isConnected = false,
                                errorReason = "دسترسی اینترنت دستگاه قطع است",
                                statusMessage = "ارتباط از دست رفت (اینترنت قطع)"
                            )
                        }
                    }
                    continue
                }
                val delayFirst = probeManager.measureActiveServerDelayMs(activeTag)
                if (delayFirst <= 0L && !orchestrator.isProbeRunning()) {
                    _status.update {
                        it.copy(
                            connectionState = VpnConnectionState.DEGRADED,
                            statusMessage = "کیفیت اتصال کاهش یافت؛ در حال بررسی سرور جایگزین..."
                        )
                    }
                    delay(3_000L)
                    val delaySecond = probeManager.measureActiveServerDelayMs(activeTag)
                    if (delaySecond <= 0L && !isStopped) {
                        appendLog("نگهبان سلامت: قطعی مسیر فعال تشخیص داده شد؛ بازیابی اضطراری...", DiagLevel.WARN, DiagCategory.PROBE)
                        val recovered = probeManager.verifyTunnelConnectivity(
                            configs = loadedConfigs.filterNot { it.tag == activeTag }.ifEmpty { loadedConfigs },
                            preferredTag = activeTag
                        )
                        if (recovered != null) {
                            val (newCfg, newDelay) = recovered
                            if (ClashApiClient.selectProxy(SingBoxConfigGenerator.AUTO_SELECTOR_TAG, newCfg.tag)) {
                                activeTag = newCfg.tag
                                activeServerSinceMs = System.currentTimeMillis()
                                _status.update {
                                    it.copy(
                                        connectionState = if (newDelay > 2500L) VpnConnectionState.DEGRADED else VpnConnectionState.CONNECTED,
                                        isConnected = true,
                                        activeTag = newCfg.tag,
                                        activeName = newCfg.name,
                                        activeServerSinceMs = activeServerSinceMs,
                                        errorReason = "",
                                        statusMessage = "متصل (بازیابی‌شده: ${newCfg.name} · ${newDelay}ms)"
                                    )
                                }
                            }
                        } else {
                            _status.update {
                                it.copy(
                                    connectionState = VpnConnectionState.CONNECTION_LOST,
                                    isConnected = false,
                                    errorReason = "تونل فعال است اما هیچ سروری پاسخ نمی‌دهد",
                                    statusMessage = "ارتباط تونل قطع شده است"
                                )
                            }
                        }
                    }
                } else if (delayFirst > 2500L) {
                    _status.update {
                        it.copy(
                            connectionState = VpnConnectionState.DEGRADED,
                            isConnected = true,
                            statusMessage = "اتصال کند (${delayFirst}ms)"
                        )
                    }
                } else if (delayFirst > 0L && _status.value.connectionState != VpnConnectionState.CONNECTED) {
                    _status.update {
                        it.copy(
                            connectionState = VpnConnectionState.CONNECTED,
                            isConnected = true,
                            errorReason = "",
                            statusMessage = "متصل به ${_status.value.activeName} (${delayFirst}ms)"
                        )
                    }
                }
            }
        }
    }

    private fun triggerManualProbe() {
        if (!_status.value.isConnected) {
            pendingForceProbeAfterConnect = true
            if (!_status.value.isConnecting) {
                startTunnel()
            }
            return
        }
        serviceScope.launch {
            runCoordinatedProbe(
                priority = ProbePriority.MANUAL_PROBE,
                source = ProbeSource.MANUAL,
                force = true
            )
        }
    }

    private suspend fun runCoordinatedProbe(
        priority: ProbePriority,
        source: ProbeSource,
        force: Boolean
    ) {
        if (!isUnderlyingNetworkOnline()) {
            if (source == ProbeSource.MANUAL) {
                appendLog("شبکه آفلاین است؛ تست سرورها انجام نشد.", DiagLevel.INFO, DiagCategory.PROBE)
            }
            return
        }
        val outcome = orchestrator.runCoordinated(priority = priority, source = source) {
            _status.update { it.copy(isProbing = true) }
            try {
                val settings = repository.loadSettings()
                val configsToProbe = if (activeXhttpPortMap.isEmpty()) {
                    loadedConfigs.filterNot { XraySidecarManager.needsXraySidecar(it) }.ifEmpty { loadedConfigs }
                } else {
                    loadedConfigs
                }
                probeManager.runFullSmartCycle(
                    configs = configsToProbe,
                    currentActiveTag = activeTag,
                    settings = settings,
                    forceFullTest = force,
                    activeServerSinceMs = activeServerSinceMs,
                    manualOverrideActive = manualOverrideActive
                )
            } finally {
                _status.update { it.copy(isProbing = false, probeStageMessage = "") }
            }
        }
        if (!outcome.executed && source == ProbeSource.MANUAL) {
            appendLog("یک تست با اولویت بالاتر یا هم‌سطح در حال اجرا است.", DiagLevel.INFO, DiagCategory.PROBE)
        }
    }

    private fun manualSwitch(tag: String) {
        if (!_status.value.isConnected) return
        val cfg = loadedConfigs.find { it.tag == tag } ?: return
        serviceScope.launch {
            if (ClashApiClient.selectProxy(SingBoxConfigGenerator.AUTO_SELECTOR_TAG, tag)) {
                activeTag = tag
                activeServerSinceMs = System.currentTimeMillis()
                manualOverrideActive = true
                val metrics = _status.value.metricsMap[tag]
                _status.update {
                    it.copy(
                        activeTag = tag,
                        activeName = cfg.name,
                        activeMetrics = metrics,
                        manualOverrideActive = true,
                        activeServerSinceMs = activeServerSinceMs,
                        statusMessage = "سوییچ دستی بدون قطعی به ${cfg.name}"
                    )
                }
                appendLog("سوییچ دستی بدون قطعی به ${cfg.name} انجام شد (قفل دستی فعال).", DiagLevel.INFO, DiagCategory.VPN)
                updateNotification("متصل: ${cfg.name}", "انتخاب دستی (بدون قطعی)")
            }
        }
    }

    private fun stopTunnel(
        stopServiceSelf: Boolean,
        terminalState: VpnConnectionState = VpnConnectionState.DISCONNECTED,
        reason: String = ""
    ) {
        if (isStopped && !_status.value.isConnected && !_status.value.isConnecting) {
            if (terminalState != VpnConnectionState.DISCONNECTED || reason.isNotBlank()) {
                _status.update {
                    it.copy(
                        connectionState = terminalState,
                        errorReason = reason,
                        statusMessage = reason.ifBlank { "اتصال قطع شد" }
                    )
                }
            }
            if (stopServiceSelf) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }
        isStopped = true

        val sid = currentSessionId
        currentSessionId = 0L
        if (sid > 0L) {
            val rxFinal = _status.value.sessionRxBytes
            val txFinal = _status.value.sessionTxBytes
            val delayFinal = _status.value.activeMetrics?.ttfbMs ?: 0L
            serviceScope.launch {
                runCatching {
                    SmartV2RayDatabase.getInstance(applicationContext).vpnSessionDao().finishSession(
                        id = sid,
                        endedAtMs = System.currentTimeMillis(),
                        rxBytes = rxFinal,
                        txBytes = txFinal,
                        avgDelayMs = delayFinal,
                        finalState = terminalState.name
                    )
                }
            }
        }

        networkChangeMonitor.stop()
        startJob?.cancel()
        startJob = null
        probeLoopJob?.cancel()
        probeLoopJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        statsJob?.cancel()
        statsJob = null
        orchestrator.cancelAll()

        try {
            if (TProxyService.isLoaded && TProxyService.TProxyIsRunning()) {
                TProxyService.TProxyStopService()
            }
        } catch (_: Throwable) {}

        try {
            tunInterface?.close()
        } catch (_: Exception) {}
        tunInterface = null

        processManager.stopBlocking(gracefulTimeoutMs = 1_200L)
        xraySidecarManager.stopBlocking(gracefulTimeoutMs = 1_000L)
        activeXhttpPortMap = emptyMap()

        manualOverrideActive = false
        activeServerSinceMs = 0L

        _status.update {
            it.copy(
                connectionState = terminalState,
                isConnected = false,
                isConnecting = false,
                isProbing = false,
                activeTag = "",
                activeName = if (terminalState == VpnConnectionState.CONNECTION_FAILED) "اتصال ناموفق" else "متصل نیست",
                manualOverrideActive = false,
                activeServerSinceMs = 0L,
                probeStageMessage = "",
                rxBytesPerSec = 0L,
                txBytesPerSec = 0L,
                sessionRxBytes = 0L,
                sessionTxBytes = 0L,
                errorReason = reason,
                statusMessage = reason.ifBlank { "اتصال قطع شد" }
            )
        }
        appendLog("سرویس VPN متوقف شد.", DiagLevel.INFO, DiagCategory.VPN)
        recoveryPolicy.invalidateInFlight()
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (repository.loadSettings().showQuickToggleNotification) {
            showIdleQuickToggleNotification()
        }
        if (stopServiceSelf) {
            stopSelf()
        }
    }

    private fun copyAssetIfExists(assetPath: String, destFile: File) {
        try {
            assets.open(assetPath).use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } catch (_: Exception) {}
    }

    private fun appendLog(
        message: String,
        level: DiagLevel = DiagLevel.INFO,
        category: DiagCategory = DiagCategory.VPN
    ) {
        val safeMsg = LogRedactor.redact(message)
        diagLogger.logAsync(level, category, safeMsg)
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = "[$time] $safeMsg"
        _status.update { state ->
            val updated = (listOf(entry) + state.recentLogs).take(40)
            state.copy(recentLogs = updated)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "V2Fin VPN",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun handleNotificationToggle() {
        val st = _status.value
        if (st.isConnected || st.isConnecting) {
            stopTunnel(stopServiceSelf = true)
            return
        }
        if (VpnService.prepare(this) != null) {
            val permIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_AUTO_CONNECT, true)
            }
            startActivity(permIntent)
            return
        }
        startTunnel()
    }

    private fun buildNotification(
        title: String,
        text: String,
        isActiveSession: Boolean = true
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleActionIntent = Intent(this, SmartVpnService::class.java).apply {
            action = if (isActiveSession) ACTION_STOP else ACTION_TOGGLE
        }
        val togglePending = PendingIntent.getService(
            this,
            if (isActiveSession) 101 else 102,
            toggleActionIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val actionLabel = if (isActiveSession) "قطع اتصال" else "اتصال VPN"
        val actionIcon = if (isActiveSession) {
            android.R.drawable.ic_menu_close_clear_cancel
        } else {
            android.R.drawable.ic_media_play
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_vpn_notification)
            .setContentIntent(openIntent)
            .setOngoing(isActiveSession)
            .setOnlyAlertOnce(true)
            .addAction(actionIcon, actionLabel, togglePending)
            .build()
    }

    private fun showIdleQuickToggleNotification() {
        if (!notificationManager.hasNotificationPermission()) return
        try {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(
                NOTIF_ID,
                buildNotification(
                    title = "V2Fin آماده اتصال",
                    text = "برای روشن کردن VPN از همین نوار اقدام کنید",
                    isActiveSession = false
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun startForegroundSafe(title: String, text: String) {
        val notif = buildNotification(title, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(title, text))
    }

    override fun onDestroy() {
        stopTunnel(stopServiceSelf = false)
        serviceScope.cancel()
        super.onDestroy()
    }
}
