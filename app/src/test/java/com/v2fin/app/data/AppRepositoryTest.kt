package com.v2fin.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.v2fin.app.core.IranBypassPresets
import com.v2fin.app.model.AppSettings
import com.v2fin.app.model.ClientAccount
import com.v2fin.app.model.ClientTier
import com.v2fin.app.model.ProxyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppRepositoryTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun loadSettingsAutoMergesDefaultsAndRespectsExplicitlyUnbypassedPackages() {
        val repo = AppRepository(context)
        val initial = repo.loadSettings()
        assertTrue(initial.bypassedPackages.containsAll(IranBypassPresets.DEFAULT_IRANIAN_PACKAGES))
        assertEquals("https://tarazyar.top", initial.apiBaseUrl)

        val targetPkg = IranBypassPresets.DEFAULT_IRANIAN_PACKAGES.first()
        repo.saveSettings(
            initial.copy(bypassedPackages = initial.bypassedPackages - targetPkg)
        )

        val afterUncheck = repo.loadSettings()
        assertFalse(afterUncheck.bypassedPackages.contains(targetPkg))
        assertTrue(afterUncheck.explicitlyUnbypassedPackages.contains(targetPkg))

        // Re-checking removes it from explicitlyUnbypassedPackages
        repo.saveSettings(
            afterUncheck.copy(bypassedPackages = afterUncheck.bypassedPackages + targetPkg)
        )
        val afterRecheck = repo.loadSettings()
        assertTrue(afterRecheck.bypassedPackages.contains(targetPkg))
        assertFalse(afterRecheck.explicitlyUnbypassedPackages.contains(targetPkg))
    }

    @Test
    fun loadSettingsSafelyNormalizesLegacyJsonMissingNewFields() {
        val repo = AppRepository(context)
        // Simulate legacy JSON lacking explicitlyUnbypassedPackages, apiBaseUrl, and newer presets
        repo.putSecureString(
            "settings_json",
            """{"probeIntervalMinutes":10,"bypassedPackages":["com.example.custom"]}"""
        )

        val loaded = repo.loadSettings()
        assertEquals(10, loaded.probeIntervalMinutes)
        assertTrue(loaded.bypassedPackages.contains("com.example.custom"))
        assertTrue(loaded.bypassedPackages.containsAll(IranBypassPresets.DEFAULT_IRANIAN_PACKAGES))
        assertEquals(emptySet<String>(), loaded.explicitlyUnbypassedPackages)
        assertEquals("https://tarazyar.top", loaded.apiBaseUrl)
    }

    @Test
    fun stateFlowsShareReactiveUpdatesAcrossRepositoryInstances() {
        val repoA = AppRepository(context)
        val repoB = AppRepository(context)

        val cfg = ProxyConfig(
            id = "1",
            tag = "proxy-1",
            name = "Test Node",
            protocol = "vless",
            server = "1.2.3.4",
            port = 443,
            rawUri = "vless://uuid@1.2.3.4:443#Test",
            singBoxOutboundJson = mapOf("type" to "vless")
        )
        repoA.saveConfigs(listOf(cfg))
        assertEquals(listOf(cfg), repoB.configsFlow.value)

        val updatedSettings = AppSettings(
            probeIntervalMinutes = 12,
            clientModeAdvancedUnlocked = true,
            autoConnectOnLogin = false
        )
        repoA.saveSettings(updatedSettings)
        assertEquals(12, repoB.settingsFlow.value.probeIntervalMinutes)
        assertTrue(repoB.settingsFlow.value.clientModeAdvancedUnlocked)
        assertFalse(repoB.settingsFlow.value.autoConnectOnLogin)
    }

    @Test
    fun authSessionHelpersPersistAndClearCleanly() {
        val repo = AppRepository(context)
        val account = ClientAccount(
            username = "ali",
            email = "ali@example.com",
            subId = "sub_123",
            enabled = true,
            usedBytes = 5_000_000_000L,
            totalBytes = 20_000_000_000L,
            expiryEpochMs = System.currentTimeMillis() + 86_400_000L,
            isUnlimited = false,
            tier = ClientTier.PRO
        )
        repo.saveAuthToken("jwt-token-xyz")
        repo.saveClientAccount(account)
        repo.saveManualMode(true)
        repo.saveLastSyncAtMs(123456789L)
        repo.saveCleanCfIps(listOf("188.114.99.224"))
        repo.saveBypassDomains(setOf(".ir", "digikala.com"))
        repo.saveOperatorHints(mapOf("MCI" to listOf("REALITY-443", "XHTTP")))

        assertEquals("jwt-token-xyz", repo.loadAuthToken())
        assertEquals("ali", repo.loadClientAccount()?.username)
        assertEquals(ClientTier.PRO, repo.loadClientAccount()?.tier)
        assertTrue(repo.isManualMode())
        assertEquals(123456789L, repo.loadLastSyncAtMs())
        assertEquals(listOf("188.114.99.224"), repo.loadCleanCfIps())
        assertEquals(setOf(".ir", "digikala.com"), repo.loadBypassDomains())
        assertEquals(mapOf("MCI" to listOf("REALITY-443", "XHTTP")), repo.loadOperatorHints())

        repo.clearAuthSession()
        assertNull(repo.loadAuthToken())
        assertNull(repo.loadClientAccount())
        assertFalse(repo.isManualMode())
        assertEquals(0L, repo.loadLastSyncAtMs())
    }
}
