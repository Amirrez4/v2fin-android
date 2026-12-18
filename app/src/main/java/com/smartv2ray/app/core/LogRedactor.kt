package com.smartv2ray.app.core

/**
 * Redacts credentials, subscription URLs, UUIDs, passwords, tokens, Bearer headers,
 * and permanent SIM/phone identifiers before any text is written to diagnostic logs or exported reports.
 */
object LogRedactor {
    private val ansiRegex = Regex("\\u001B\\[[;\\d]*m")
    private val uuidRegex = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val proxyUriRegex = Regex("(vless|vmess|trojan|ss|hysteria2|hy2)://[^\\s\"']+", RegexOption.IGNORE_CASE)
    private val httpUrlWithQueryRegex = Regex("https?://[^\\s\"']+\\?[^\\s\"']+", RegexOption.IGNORE_CASE)
    private val bearerRegex = Regex("(Bearer|Basic)\\s+[A-Za-z0-9._~+/=-]+", RegexOption.IGNORE_CASE)
    private val authKeyValueRegex = Regex(
        "(password|passwd|obfs-password|obfs_password|secret|token|authorization|pbk|public_key|short_id|imsi|iccid|msisdn)\\s*[:=]\\s*[\"']?[^\\s,\"'&}]+[\"']?",
        RegexOption.IGNORE_CASE
    )

    fun redact(input: String): String {
        var out = ansiRegex.replace(input, "")
        out = proxyUriRegex.replace(out) { m -> "${m.groupValues[1]}://[REDACTED]" }
        out = httpUrlWithQueryRegex.replace(out) { m ->
            val raw = m.value
            val qIdx = raw.indexOf('?')
            if (qIdx > 0) "${raw.substring(0, qIdx)}?[REDACTED]" else "[REDACTED_URL]"
        }
        out = bearerRegex.replace(out) { m -> "${m.groupValues[1]} [REDACTED]" }
        out = uuidRegex.replace(out, "[REDACTED_UUID]")
        out = authKeyValueRegex.replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        return out.trim()
    }
}
