package com.v2fin.app.data.remote

import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BootstrapResolverTest {

    private val testKeyHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private fun encrypt(json: String, keyHex: String): String {
        val key = BootstrapResolver.hexToBytes(keyHex)
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val cipherText = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + cipherText, Base64.NO_WRAP)
    }

    @Test
    fun decryptsValidAes256GcmBootstrapPayloadAndRejectsTampering() {
        val json = """{"version":1,"api_ips":["13.140.95.158"],"api_ipv6":["2a13:7c00:9:16:f816:3eff:fec1:acf6"],"updated_at":1766700000}"""
        val token = encrypt(json, testKeyHex)

        val decoded = BootstrapResolver.decryptPayload(token, testKeyHex)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.version)
        assertEquals(listOf("13.140.95.158"), decoded.apiIps)
        assertEquals(listOf("2a13:7c00:9:16:f816:3eff:fec1:acf6"), decoded.apiIpv6)

        // Wrong key must fail GCM authentication tag verification
        val wrongKey = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"
        assertNull(BootstrapResolver.decryptPayload(token, wrongKey))

        // Tampered ciphertext must fail GCM authentication tag verification
        val raw = Base64.decode(token, Base64.DEFAULT)
        raw[raw.lastIndex] = (raw[raw.lastIndex].toInt() xor 0xFF).toByte()
        val tampered = Base64.encodeToString(raw, Base64.NO_WRAP)
        assertNull(BootstrapResolver.decryptPayload(tampered, testKeyHex))
    }

    @Test
    fun rejectsPoisonedAndLoopbackIps() {
        assertTrue(BootstrapResolver.isValidSafeIp("13.140.95.158"))
        assertFalse(BootstrapResolver.isValidSafeIp("10.10.34.35"))
        assertFalse(BootstrapResolver.isValidSafeIp("127.0.0.1"))
        assertFalse(BootstrapResolver.isValidSafeIp(""))
    }

    @Test
    fun selectsFreshestPayloadAcrossStaleAndNewMirrors() {
        val stale = BootstrapPayload(
            version = 1,
            apiIps = listOf("13.140.86.122"),
            apiBaseUrls = listOf("https://13.140.86.122"),
            updatedAt = 1798360735L
        )
        val fresh = BootstrapPayload(
            version = 1,
            apiIps = listOf("185.178.34.72"),
            apiBaseUrls = listOf("https://185.178.34.72"),
            updatedAt = 1798597196L
        )
        val picked = BootstrapResolver.selectFreshestPayload(listOf(stale, fresh))
        assertNotNull(picked)
        assertEquals(listOf("185.178.34.72"), picked!!.apiIps)
        assertEquals(listOf("https://185.178.34.72"), picked.apiBaseUrls)
    }
}
