package com.smartv2ray.app.model

enum class NetworkType(val label: String) {
    WIFI("WiFi"),
    CELLULAR("Cellular"),
    ETHERNET("Ethernet"),
    OTHER("Other"),
    OFFLINE("Offline"),
    UNKNOWN("Unknown")
}

enum class IspSource {
    NONE,
    USER_PROFILE,
    OPT_IN_PUBLIC_IP
}

data class NetworkContext(
    val networkType: NetworkType = NetworkType.UNKNOWN,
    val operatorName: String = "",
    val operatorNormalized: String = "Unknown",
    val mccMnc: String = "",
    val ispName: String = "",
    val ispAsn: String = "",
    val ispSource: IspSource = IspSource.NONE,
    val networkProfileId: String = "",
    val isMetered: Boolean = false,
    val isRoaming: Boolean = false,
    val isValidated: Boolean = false,
    val capturedAtMs: Long = System.currentTimeMillis()
) {
    fun displayLabel(): String = when (networkType) {
        NetworkType.CELLULAR -> {
            val op = operatorNormalized.takeIf { it.isNotBlank() && it != "Unknown" }
                ?: operatorName.takeIf { it.isNotBlank() }
                ?: "Cellular"
            if (isRoaming) "$op (Roaming)" else op
        }
        NetworkType.WIFI -> {
            if (ispName.isNotBlank()) "WiFi • $ispName" else "WiFi"
        }
        NetworkType.ETHERNET -> {
            if (ispName.isNotBlank()) "Ethernet • $ispName" else "Ethernet"
        }
        else -> networkType.label
    }
}
