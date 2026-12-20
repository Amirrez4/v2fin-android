package com.v2fin.app.core

import android.content.Context
import android.telephony.TelephonyManager
import java.util.Locale

enum class BypassRegion(val code: String, val labelEn: String, val labelFa: String) {
    AUTO("AUTO", "Auto (Recommended)", "خودکار (پیشنهادی)"),
    IR("IR", "Iran Local Apps", "اپ‌های داخلی ایران"),
    TR("TR", "Turkey Local Apps", "اپ‌های محلی ترکیه"),
    RU("RU", "Russia Local Apps", "اپ‌های محلی روسیه"),
    CN("CN", "China Local Apps", "اپ‌های محلی چین"),
    GLOBAL("GLOBAL", "Global (LAN Only)", "جهانی (فقط شبکه محلی)"),
    OFF("OFF", "Off (Tunnel All)", "خاموش (تونل همه)");

    companion object {
        fun fromCode(raw: String?): BypassRegion {
            return entries.firstOrNull { it.code.equals(raw, ignoreCase = true) } ?: AUTO
        }
    }
}

object RegionalBypassManager {
    fun resolveEffectiveRegion(selected: BypassRegion, context: Context): BypassRegion {
        if (selected != BypassRegion.AUTO) return selected
        return detectDeviceRegion(context)
    }

    fun detectDeviceRegion(context: Context): BypassRegion {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val simCountry = tm?.simCountryIso?.lowercase(Locale.ROOT).orEmpty()
        val netCountry = tm?.networkCountryIso?.lowercase(Locale.ROOT).orEmpty()
        val localeCountry = Locale.getDefault().country.lowercase(Locale.ROOT)
        val localeLang = Locale.getDefault().language.lowercase(Locale.ROOT)
        val iso = listOf(simCountry, netCountry, localeCountry).firstOrNull { it.length == 2 }.orEmpty()

        return when {
            iso == "ir" || localeLang == "fa" -> BypassRegion.IR
            iso == "tr" -> BypassRegion.TR
            iso == "ru" -> BypassRegion.RU
            iso == "cn" -> BypassRegion.CN
            else -> BypassRegion.GLOBAL
        }
    }

    fun defaultBypassPackagesFor(region: BypassRegion): Set<String> {
        return when (region) {
            BypassRegion.IR -> IranBypassPresets.DEFAULT_IRANIAN_PACKAGES
            BypassRegion.TR,
            BypassRegion.RU,
            BypassRegion.CN,
            BypassRegion.GLOBAL,
            BypassRegion.OFF,
            BypassRegion.AUTO -> emptySet()
        }
    }

    fun defaultBypassDomainsFor(region: BypassRegion): List<String> {
        return when (region) {
            BypassRegion.IR -> listOf(
                "ir", "shaparak.ir", "bmi.ir", "bankmellat.ir", "tejaratbank.ir",
                "snapp.ir", "tapsi.ir", "digikala.com", "divar.ir", "aparat.com",
                "cafebazaar.ir", "myket.ir", "neshan.org", "balad.ir",
            )
            BypassRegion.TR -> listOf("gov.tr", "turkiye.gov.tr", "ziraatbank.com.tr", "garantibbva.com.tr")
            BypassRegion.RU -> listOf("gosuslugi.ru", "sberbank.ru", "yandex.ru")
            BypassRegion.CN -> listOf("qq.com", "weixin.qq.com", "alipay.com", "taobao.com")
            BypassRegion.GLOBAL,
            BypassRegion.OFF,
            BypassRegion.AUTO -> emptyList()
        }
    }
}
