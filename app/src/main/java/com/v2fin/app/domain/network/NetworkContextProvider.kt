package com.v2fin.app.domain.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.v2fin.app.data.local.SmartV2RayDatabase
import com.v2fin.app.model.IspSource
import com.v2fin.app.model.NetworkContext
import com.v2fin.app.model.NetworkType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Unified provider for the device's current network context.
 * Strictly separates cellular carrier metadata from Wi-Fi ISP labels.
 */
class NetworkContextProvider(
    private val context: Context,
    private val ispDetector: IspDetector = IspDetector()
) {
    companion object {
        const val DEFAULT_WIFI_PROFILE_ID = "wifi_default"
        const val DEFAULT_ETHERNET_PROFILE_ID = "ethernet_default"

        /**
         * Resolves the underlying physical non-VPN network capabilities.
         * When a VPN is active, ConnectivityManager.activeNetwork points to the VPN
         * interface (TRANSPORT_VPN), so we inspect allNetworks for the underlying
         * internet-capable non-VPN network, preferring validated transports.
         */
        fun resolveUnderlyingNetworkCapabilities(cm: ConnectivityManager): NetworkCapabilities? {
            val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps != null &&
                activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) {
                return activeCaps
            }

            @Suppress("DEPRECATION")
            val candidates = cm.allNetworks.mapNotNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@mapNotNull null
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@mapNotNull null
                caps
            }

            if (candidates.isNotEmpty()) {
                return candidates.maxWithOrNull(
                    compareBy<NetworkCapabilities>(
                        { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) },
                        {
                            it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        },
                        { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
                    )
                )
            }

            if (activeCaps != null && !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                return activeCaps
            }
            return null
        }
    }

    suspend fun getCurrentContext(
        optInPublicIpLookup: Boolean = false,
        isVpnActive: Boolean = false
    ): NetworkContext = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@withContext NetworkContext(networkType = NetworkType.UNKNOWN)

        val activeCaps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val vpnActiveDetected = isVpnActive ||
            (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)

        val caps = resolveUnderlyingNetworkCapabilities(cm)
            ?: return@withContext NetworkContext(networkType = NetworkType.OFFLINE)

        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        val isRoamingCap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING) else false

        val netType = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkType.ETHERNET
            else -> NetworkType.OTHER
        }

        when (netType) {
            NetworkType.CELLULAR -> {
                val carrier = CarrierDetector.detectActiveCellularCarrier(context)
                NetworkContext(
                    networkType = NetworkType.CELLULAR,
                    operatorName = carrier.rawOperatorName,
                    operatorNormalized = carrier.normalizedOperator,
                    mccMnc = carrier.mccMnc,
                    ispName = "",
                    ispAsn = "",
                    ispSource = IspSource.NONE,
                    networkProfileId = "cell_${carrier.mccMnc.ifBlank { carrier.normalizedOperator }}",
                    isMetered = isMetered,
                    isRoaming = carrier.isRoaming || isRoamingCap,
                    isValidated = isValidated
                )
            }
            NetworkType.WIFI, NetworkType.ETHERNET -> {
                // Strictly NEVER attach SIM operator metadata to Wi-Fi/Ethernet
                val profileId = if (netType == NetworkType.WIFI) DEFAULT_WIFI_PROFILE_ID else DEFAULT_ETHERNET_PROFILE_ID
                val userProfile = try {
                    SmartV2RayDatabase.getInstance(context).networkProfileDao().getById(profileId)
                } catch (_: Exception) {
                    null
                }
                val isp = ispDetector.resolveWifiIsp(
                    userAssignedLabel = userProfile?.userAssignedIsp?.ifBlank { userProfile.displayLabel },
                    optInPublicIpLookup = optInPublicIpLookup,
                    isVpnActive = vpnActiveDetected,
                    isNetworkValidated = isValidated
                )
                NetworkContext(
                    networkType = netType,
                    operatorName = "",
                    operatorNormalized = if (isp.ispName.isNotBlank()) isp.ispName else netType.label,
                    mccMnc = "",
                    ispName = isp.ispName,
                    ispAsn = isp.ispAsn,
                    ispSource = isp.source,
                    networkProfileId = profileId,
                    isMetered = isMetered,
                    isRoaming = false,
                    isValidated = isValidated
                )
            }
            else -> NetworkContext(
                networkType = netType,
                isMetered = isMetered,
                isRoaming = isRoamingCap,
                isValidated = isValidated
            )
        }
    }

    fun invalidateIspCache() {
        ispDetector.invalidateCache()
    }
}
