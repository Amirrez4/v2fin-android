package com.smartv2ray.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IranBypassPresetsTest {

    @Test
    fun defaultPresetsContainAllRequestedIranianApps() {
        val required = listOf(
            "com.sabaidea.aparat",
            "ir.cafebazaar.bazaar",
            "com.ebcom.ewano",
            "app.gapgpt.twa",
            "com.hoda.hoda",
            "com.gss.crocodile",
            "gold.milli.app",
            "com.mtnirancell.myirancell",
            "com.mci.mycompanion",
            "org.rajman.neshan.traffic.navigator",
            "ir.samincard.cardholder.starCard",
            "mob.banking.android.resalat",
            "com.zarebin.browser",
            "com.asanpardakht.android",
            "com.bpm.moba",
            "com.mobiliha.badesaba",
            "com.mobiliha.badesaba.play",
            "com.tamin.taminhamrah",
            "com.tara360.tara.production",
            "com.sharjbook",
            "com.novin.talasea",
            "com.behpardakht.mobilebanking",
            "com.bankmellat.mobilebanking"
        )
        for (pkg in required) {
            assertTrue("Missing preset package: $pkg", IranBypassPresets.DEFAULT_IRANIAN_PACKAGES.contains(pkg))
        }
    }

    @Test
    fun isLikelyIranianAppMatchesByPackageAndLabelKeywords() {
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.example.hesabo", "Hesabo"))
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.unknown.app", "حسابو"))
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.unknown.wallet", "اوزون"))
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.unknown.ai", "گپ‌جی‌پی‌تی"))
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.unknown.gold", "میلی"))
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.unknown.sign", "امضای ملت"))
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.unknown.topup", "شارژبوک"))
        assertTrue(IranBypassPresets.isLikelyIranianApp("com.unknown.app", "ChargeBook"))
        assertTrue(IranBypassPresets.isLikelyIranianPackage("ir.custom.bank"))

        assertFalse(IranBypassPresets.isLikelyIranianApp("com.google.android.youtube", "YouTube"))
        assertFalse(IranBypassPresets.isLikelyIranianApp("org.telegram.messenger", "Telegram"))
    }
}
