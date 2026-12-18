package com.smartv2ray.app.domain.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import com.smartv2ray.app.data.TelemetryRepository
import com.smartv2ray.app.model.NetworkContext
import com.smartv2ray.app.model.NetworkType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkVpnBypassDetectionTest {

    private lateinit var context: Context
    private lateinit var cm: ConnectivityManager

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(cm).clearAllNetworks()
    }

    @Suppress("DEPRECATION")
    private fun registerNetwork(
        netId: Int,
        type: Int,
        transports: List<Int>,
        capabilities: List<Int>,
        isActive: Boolean = false
    ): Network {
        val network = ShadowNetwork.newInstance(netId)
        val info = ShadowNetworkInfo.newInstance(
            NetworkInfo.DetailedState.CONNECTED,
            type,
            0,
            true,
            true
        )
        val caps = ShadowNetworkCapabilities.newInstance()
        val shadowCaps = shadowOf(caps)
        transports.forEach { shadowCaps.addTransportType(it) }
        capabilities.forEach { shadowCaps.addCapability(it) }

        val scm = shadowOf(cm)
        scm.addNetwork(network, info)
        scm.setNetworkCapabilities(network, caps)
        if (isActive) {
            scm.setActiveNetworkInfo(info)
        }
        return network
    }

    @Test
    fun ignoresActiveVpnNetworkAndResolvesUnderlyingWifiInContextAndTelemetry() = runTest {
        registerNetwork(
            netId = 100,
            type = ConnectivityManager.TYPE_WIFI,
            transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
            capabilities = listOf(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED,
                NetworkCapabilities.NET_CAPABILITY_NOT_METERED
            ),
            isActive = false
        )
        registerNetwork(
            netId = 200,
            type = ConnectivityManager.TYPE_VPN,
            transports = listOf(NetworkCapabilities.TRANSPORT_VPN),
            capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isActive = true
        )

        val provider = NetworkContextProvider(context)
        val ctx = provider.getCurrentContext(optInPublicIpLookup = false, isVpnActive = true)
        assertEquals(NetworkType.WIFI, ctx.networkType)
        assertTrue(ctx.isValidated)
        assertFalse(ctx.isMetered)

        val telemetry = TelemetryRepository(context)
        assertEquals("WiFi", telemetry.detectNetworkType())
    }

    @Test
    fun prefersValidatedUnderlyingNetworkOverUnvalidatedOneWhenVpnIsActive() = runTest {
        registerNetwork(
            netId = 101,
            type = ConnectivityManager.TYPE_MOBILE,
            transports = listOf(NetworkCapabilities.TRANSPORT_CELLULAR),
            capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isActive = false
        )
        registerNetwork(
            netId = 102,
            type = ConnectivityManager.TYPE_MOBILE,
            transports = listOf(NetworkCapabilities.TRANSPORT_CELLULAR),
            capabilities = listOf(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED
            ),
            isActive = false
        )
        registerNetwork(
            netId = 201,
            type = ConnectivityManager.TYPE_VPN,
            transports = listOf(NetworkCapabilities.TRANSPORT_VPN),
            capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isActive = true
        )

        val resolved = NetworkContextProvider.resolveUnderlyingNetworkCapabilities(cm)
        assertNotNull(resolved)
        assertTrue(resolved!!.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        assertTrue(resolved.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))

        val telemetry = TelemetryRepository(context)
        assertEquals("Cellular", telemetry.detectNetworkType())
    }

    @Test
    fun returnsOfflineWhenOnlyVpnNetworkExistsWithNoUnderlyingInternetNetwork() = runTest {
        registerNetwork(
            netId = 202,
            type = ConnectivityManager.TYPE_VPN,
            transports = listOf(NetworkCapabilities.TRANSPORT_VPN),
            capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isActive = true
        )

        assertNull(NetworkContextProvider.resolveUnderlyingNetworkCapabilities(cm))
        val ctx = NetworkContextProvider(context).getCurrentContext(isVpnActive = true)
        assertEquals(NetworkType.OFFLINE, ctx.networkType)
        assertEquals("Offline", TelemetryRepository(context).detectNetworkType())
    }

    private fun awaitCondition(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun monitorIgnoresVpnCallbacksAndSuppressesTransientOfflineDuringHandover() {
        val wifiNet = registerNetwork(
            netId = 300,
            type = ConnectivityManager.TYPE_WIFI,
            transports = listOf(NetworkCapabilities.TRANSPORT_WIFI),
            capabilities = listOf(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED
            ),
            isActive = true
        )
        val vpnNet = registerNetwork(
            netId = 301,
            type = ConnectivityManager.TYPE_VPN,
            transports = listOf(NetworkCapabilities.TRANSPORT_VPN),
            capabilities = listOf(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isActive = true
        )

        val changes = CopyOnWriteArrayList<NetworkContext>()
        val monitor = NetworkChangeMonitor(
            context = context,
            provider = NetworkContextProvider(context),
            debounceMs = 60L,
            offlineGraceMs = 350L
        )
        monitor.start(
            isVpnActiveProvider = { true },
            optInIspProvider = { false },
            onNetworkChanged = { changes.add(it) }
        )

        val cb = monitor.activeCallback!!
        // Establish initial Wi-Fi baseline
        cb.onAvailable(wifiNet)
        awaitCondition { monitor.currentContext.value.networkType == NetworkType.WIFI }
        assertTrue(changes.isEmpty())

        // VPN callbacks must be completely ignored
        val vpnCaps = ShadowNetworkCapabilities.newInstance().apply {
            shadowOf(this).addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        }
        cb.onAvailable(vpnNet)
        cb.onCapabilitiesChanged(vpnNet, vpnCaps)
        cb.onLost(vpnNet)
        Thread.sleep(150L)
        assertTrue(changes.isEmpty())

        // Simulate brief Wi-Fi -> Cellular handover with transient OFFLINE gap
        shadowOf(cm).clearAllNetworks()
        cb.onLost(wifiNet)
        Thread.sleep(120L) // during offlineGraceMs (350ms), bring up Cellular
        val cellNet = registerNetwork(
            netId = 302,
            type = ConnectivityManager.TYPE_MOBILE,
            transports = listOf(NetworkCapabilities.TRANSPORT_CELLULAR),
            capabilities = listOf(
                NetworkCapabilities.NET_CAPABILITY_INTERNET,
                NetworkCapabilities.NET_CAPABILITY_VALIDATED
            ),
            isActive = true
        )
        cb.onAvailable(cellNet)
        awaitCondition { changes.isNotEmpty() }

        // OFFLINE was suppressed; only transition to CELLULAR was reported
        assertEquals(listOf(NetworkType.CELLULAR), changes.map { it.networkType })

        // Now simulate true offline lasting past offlineGraceMs
        shadowOf(cm).clearAllNetworks()
        cb.onLost(cellNet)
        awaitCondition { changes.size >= 2 }
        assertEquals(listOf(NetworkType.CELLULAR, NetworkType.OFFLINE), changes.map { it.networkType })

        monitor.stop()
    }
}
