package com.smartv2ray.app.domain.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.smartv2ray.app.model.NetworkContext
import com.smartv2ray.app.model.NetworkType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Monitors real-time physical network transitions (Wi-Fi <-> Cellular, operator change, reconnect)
 * while ignoring TRANSPORT_VPN networks and suppressing spurious OFFLINE transitions during
 * short Wi-Fi/Cellular handovers.
 */
class NetworkChangeMonitor(
    private val context: Context,
    private val provider: NetworkContextProvider = NetworkContextProvider(context),
    private val debounceMs: Long = 2_500L,
    private val offlineGraceMs: Long = 3_000L
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var debounceJob: Job? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var lastReportedSignature: String = ""
    private val ignoredVpnNetworks = ConcurrentHashMap.newKeySet<Network>()

    private val _currentContext = MutableStateFlow(NetworkContext())
    val currentContext: StateFlow<NetworkContext> = _currentContext.asStateFlow()

    internal val activeCallback: ConnectivityManager.NetworkCallback?
        get() = callback

    fun start(
        isVpnActiveProvider: () -> Boolean,
        optInIspProvider: () -> Boolean,
        onNetworkChanged: (NetworkContext) -> Unit
    ) {
        stop()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                    ignoredVpnNetworks.add(network)
                    return
                }
                ignoredVpnNetworks.remove(network)
                scheduleRefresh(isVpnActiveProvider, optInIspProvider, onNetworkChanged)
            }

            override fun onLost(network: Network) {
                if (ignoredVpnNetworks.remove(network)) {
                    return
                }
                val caps = cm.getNetworkCapabilities(network)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                    return
                }
                scheduleRefresh(isVpnActiveProvider, optInIspProvider, onNetworkChanged)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    ignoredVpnNetworks.add(network)
                    return
                }
                ignoredVpnNetworks.remove(network)
                scheduleRefresh(isVpnActiveProvider, optInIspProvider, onNetworkChanged)
            }
        }
        callback = cb
        try {
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {
        }
    }

    private fun scheduleRefresh(
        isVpnActiveProvider: () -> Boolean,
        optInIspProvider: () -> Boolean,
        onNetworkChanged: (NetworkContext) -> Unit
    ) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            provider.invalidateIspCache()
            var ctx = provider.getCurrentContext(
                optInPublicIpLookup = optInIspProvider(),
                isVpnActive = isVpnActiveProvider()
            )
            // Suppress transient OFFLINE states during brief Wi-Fi <-> Cellular handovers
            if (ctx.networkType == NetworkType.OFFLINE && offlineGraceMs > 0L) {
                delay(offlineGraceMs)
                provider.invalidateIspCache()
                ctx = provider.getCurrentContext(
                    optInPublicIpLookup = optInIspProvider(),
                    isVpnActive = isVpnActiveProvider()
                )
            }
            _currentContext.value = ctx
            val signature = "${ctx.networkType}|${ctx.operatorNormalized}|${ctx.ispName}"
            if (lastReportedSignature.isNotEmpty() && signature != lastReportedSignature) {
                onNetworkChanged(ctx)
            }
            lastReportedSignature = signature
        }
    }

    fun stop() {
        debounceJob?.cancel()
        debounceJob = null
        ignoredVpnNetworks.clear()
        val cb = callback ?: return
        callback = null
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        } catch (_: Exception) {
        }
    }
}
