package com.smartv2ray.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {

    @Test
    fun redactsUuidsSubscriptionUrlsAndSecrets() {
        val raw = "Failed connecting vless://550e8400-e29b-41d4-a716-446655440000@example.com:443?pbk=secretPubKey123#Test " +
            "from https://sub.example.org/api/v1/client/subscribe?token=mySuperSecretToken99 " +
            "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig"

        val redacted = LogRedactor.redact(raw)

        assertFalse(redacted.contains("550e8400-e29b-41d4-a716-446655440000"))
        assertFalse(redacted.contains("mySuperSecretToken99"))
        assertFalse(redacted.contains("secretPubKey123"))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(redacted.contains("[REDACTED"))
    }

    @Test
    fun stripsAnsiEscapeSequences() {
        val raw = "\u001B[31mFATAL\u001B[0m[0000] start service: bind failed"
        val clean = LogRedactor.redact(raw)
        assertFalse(clean.contains("\u001B"))
        assertTrue(clean.contains("FATAL"))
    }

    @Test
    fun redactsHysteria2AndHy2UrisAndObfsPassword() {
        val raw = "dial error hysteria2://mySecretPass@edge.example.com:443?obfs=salamander&obfs-password=salamanderSecret&sni=edge.example.com#HY2 " +
            "and hy2://anotherPass99@1.2.3.4:8443?insecure=1#HY2-Alt"

        val redacted = LogRedactor.redact(raw)

        assertFalse(redacted.contains("mySecretPass"))
        assertFalse(redacted.contains("anotherPass99"))
        assertFalse(redacted.contains("salamanderSecret"))
        assertTrue(redacted.contains("hysteria2://[REDACTED]"))
        assertTrue(redacted.contains("hy2://[REDACTED]"))
    }
}
