package com.smartv2ray.app.domain.network

import android.content.Context
import android.os.Build
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

data class CarrierInfo(
    val rawOperatorName: String = "",
    val normalizedOperator: String = "Unknown",
    val mccMnc: String = "",
    val isRoaming: Boolean = false
)

/**
 * Dual-SIM aware cellular carrier detector using only non-sensitive public telephony metadata
 * (networkOperator MCC/MNC and networkOperatorName).
 *
 * Strictly NEVER accesses IMSI, ICCID, phone number, IMEI, or SIM serial.
 * Gracefully degrades to "Unknown" if telephony metadata is unavailable.
 */
object CarrierDetector {

    private val mccMncMap: Map<String, String> = mapOf(
        "43211" to "MCI (Hamrah-e-Aval)",
        "43235" to "Irancell",
        "43220" to "Rightel",
        "43214" to "TKC",
        "43219" to "MTCE",
        "43232" to "Taliya",
        "43208" to "Shatel Mobile",
        "43270" to "TCI",
        "43293" to "Iraphone"
    )

    fun normalizeOperator(mccMnc: String, rawOperatorName: String): String {
        val cleanCode = mccMnc.filter { it.isDigit() }
        if (cleanCode.isNotEmpty()) {
            mccMncMap[cleanCode]?.let { return it }
        }
        val lower = rawOperatorName.trim().lowercase()
        return when {
            lower.contains("irancell") || lower.contains("mtn") -> "Irancell"
            lower.contains("mci") || lower.contains("hamrah") || lower.contains("ir-tci") || lower == "ir-mci" -> "MCI (Hamrah-e-Aval)"
            lower.contains("rightel") -> "Rightel"
            lower.contains("shatel") -> "Shatel Mobile"
            lower.contains("taliya") -> "Taliya"
            rawOperatorName.isNotBlank() -> rawOperatorName.trim()
            else -> "Unknown"
        }
    }

    fun detectActiveCellularCarrier(context: Context): CarrierInfo {
        return try {
            val baseTm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                ?: return CarrierInfo()

            val activeTm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val dataSubId = SubscriptionManager.getDefaultDataSubscriptionId()
                if (dataSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID) {
                    baseTm.createForSubscriptionId(dataSubId)
                } else {
                    baseTm
                }
            } else {
                baseTm
            }

            val mccMnc = activeTm.networkOperator.orEmpty().trim()
            val rawName = activeTm.networkOperatorName.orEmpty().trim()
            val roaming = activeTm.isNetworkRoaming
            val normalized = normalizeOperator(mccMnc, rawName)

            CarrierInfo(
                rawOperatorName = rawName,
                normalizedOperator = normalized,
                mccMnc = mccMnc,
                isRoaming = roaming
            )
        } catch (_: SecurityException) {
            CarrierInfo()
        } catch (_: Exception) {
            CarrierInfo()
        }
    }
}
