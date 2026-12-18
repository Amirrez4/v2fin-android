package com.smartv2ray.app.core

object IranBypassPresets {
    /**
     * Curated package names of major Iranian mobile banking, payment, rideshare,
     * shopping, navigation, and domestic social/messenger apps.
     * These bypass the Android VpnService TUN interface completely via addDisallowedApplication().
     */
    val DEFAULT_IRANIAN_PACKAGES: Set<String> = setOf(
        // Mobile Banking & Neobanks
        "com.sib.blu",                       // BluBank (بلوبانک)
        "com.samanpr.blu",                   // BluBank alt
        "com.behpardakht.mobilebanking",     // Bank Mellat (همراه بانک ملت)
        "com.bankmellat.mobilebanking",      // Bank Mellat alt (همراه بانک ملت)
        "com.bpm.moba",                      // Emza Mellat (امضای ملت)
        "com.bmi.bam",                       // Bank Melli BAM (بام ملی)
        "ir.bmi.melli",                      // Melli
        "ir.tejaratbank.tata.mobile.android.tejarat", // Bank Tejarat (همراه بانک تجارت)
        "com.bsi.mobilebank",                // Bank Saderat (همراه بانک صادرات)
        "com.sepah.mobilebank",              // Bank Sepah (همراه بانک سپه)
        "com.bpi.mobilebank",                // Bank Pasargad (همراه بانک پاسارگاد)
        "ir.wepod.app",                      // Wepod (ویپاد)
        "com.saman.mobilebank",              // Bank Saman (همراه بانک سامان)
        "com.bki.mobilebank",                // Bank Keshavarzi (همراه بانک کشاورزی)
        "com.refah.mobilebank",              // Bank Refah (همراه بانک رفاه)
        "ir.shahr.mobilebank",               // Bank Shahr (همراه پلاس شهر)
        "com.parsian.mobilebank",            // Bank Parsian (همراه بانک پارسیان)
        "com.enbank.mobilebank",             // Eghtesad Novin
        "com.sina.mobilebank",               // Bank Sina
        "com.ayandeh.mobilebank",            // Bank Ayandeh
        "mob.banking.android.resalat",       // Resalat MBanking (همراه بانک رسالت)
        "com.bankmellat.sekeh",              // Sekeh (سکه)
        "com.sadadpsp.eva",                  // Iva (ایوا)

        // Payment, FinTech, Gold & Wallets
        "com.asanpardakht.android",          // AsanPardakht AP (آپ)
        "com.fcp.app724",                    // 724
        "ir.top.app",                        // Top (تاپ)
        "com.behpardakht.pna",               // BehPardakht
        "ir.digipay.app",                    // DigiPay (دیجی‌پی)
        "ir.toman.app",                      // Toman
        "com.ebcom.ewano",                   // Ewano (اوانو)
        "gold.milli.app",                    // Mili (میلی)
        "com.novin.talasea",                 // Talasea (طلاسی)
        "ir.samincard.cardholder.starCard",  // Ozone (اوزون)
        "com.tara360.tara.production",       // Tara (تارا)
        "com.sharjbook",                     // ChargeBook (شارژبوک)

        // Rideshare, Delivery & Shopping
        "cab.snapp.passenger",               // Snapp (اسنپ)
        "cab.snapp.driver",                  // Snapp Driver
        "com.zoodfood.android",              // SnappFood (اسنپ‌فود)
        "taxi.tap30.passenger",              // Tapsi (تپسی)
        "com.digikala",                      // Digikala (دیجی‌کالا)
        "ir.divar",                          // Divar (دیوار)
        "ir.sheypoor.android",               // Sheypoor (شیپور)
        "ir.torob.android",                  // Torob (ترب)
        "com.basalam.app",                   // Basalam (باسلام)
        "ir.alopeyk.customer",               // Alopeyk (الوپیک)
        "ir.mrbilit.app",                    // MrBilit
        "com.alibaba.ir",                    // Alibaba.ir (علی‌بابا)

        // Navigation, Telecom, Gov & Utilities
        "ir.balad",                          // Balad (بلد)
        "org.rajman.neshan.traffic.navigator", // Neshan (نشان)
        "com.mtnirancell.myirancell",        // MyIrancell (ایرانسل من)
        "com.mci.mycompanion",               // MyMCI (همراه من)
        "ir.rightel.myrightel",              // Rightel
        "com.tamin.taminhamrah",             // Tamin-e Man (تامین من)
        "com.mobiliha.badesaba",             // BadeSaba (بادصبا)
        "com.mobiliha.badesaba.play",        // BadeSaba Play (بادصبا)
        "com.zarebin.browser",               // Zarebin (ذره‌بین)
        "app.gapgpt.twa",                    // GapGPT (گپ‌جی‌پی‌تی)
        "com.hoda.hoda",                     // Hoda (هدی)
        "com.gss.crocodile",                 // Hoda alt (هدی)

        // Domestic Messengers, Social & Media
        "ir.eitaa.messenger",                // Eitaa (ایتا)
        "ir.nasim",                          // Bale (بله)
        "ir.resaneh1.iptv",                  // Rubika (روبیکا)
        "app.rbmain.a",                      // Rubika alt
        "mobi.mmdt.ottplus",                 // SoroushPlus (سروش پلاس)
        "ir.medu.shad",                      // Shad (شاد)
        "net.igap.android",                  // iGap (آی‌گپ)
        "com.sabaidea.aparat",               // Aparat (آپارات)
        "com.sabaidea.filimo",               // Filimo (فیلیمو)
        "ir.namava.android",                 // Namava (نماوا)
        "ir.telewebion",                     // Telewebion (تلوبیون)
        "ir.cafebazaar.bazaar",              // CafeBazaar (کافه‌بازار)
        "ir.mservices.market"                // Myket (مایکت)
    )

    private val PACKAGE_KEYWORDS = listOf(
        "hesabo", "ozone", "starcard", "gapgpt", "milli", "emza", "moba",
        "sharjbook", "chargebook", "talasea", "taminhamrah", "badesaba",
        "ewano", "zarebin", "aparat", "filimo", "namava", "snapp", "tapsi",
        "digikala", "divar", "torob", "basalam", "eitaa", "rubika",
        "soroush", "neshan", "balad", "myirancell", "mycompanion",
        "cafebazaar", "myket", "behpardakht", "bankmellat", "resalat",
        "tara360", "asanpardakht", "wepod", "digipay", "blubank"
    )

    private val LABEL_KEYWORDS = listOf(
        "hesabo", "حسابو",
        "ozone", "اوزون",
        "gapgpt", "گپ‌جی‌پی‌تی", "گپ جی پی تی",
        "mili", "milli", "میلی",
        "emza", "امضای ملت", "امضا ملت",
        "chargebook", "sharjbook", "شارژبوک",
        "talasea", "طلاسی",
        "tamin", "تامین من", "تأمین من",
        "badesaba", "بادصبا",
        "ewano", "اوانو",
        "zarebin", "ذره‌بین", "ذره بین",
        "aparat", "آپارات",
        "cafebazaar", "کافه‌بازار", "کافه بازار",
        "bazaar", "بازار",
        "hoda", "هدی",
        "resalat", "رسالت",
        "tara", "تارا",
        "mellat", "همراه بانک ملت", "بانک ملت",
        "irancell", "ایرانسل",
        "همراه من", "mymci",
        "neshan", "نشان",
        "balad", "بلد",
        "snapp", "اسنپ",
        "tapsi", "تپسی",
        "digikala", "دیجی‌کالا", "دیجی کالا",
        "divar", "دیوار",
        "torob", "ترب",
        "blubank", "بلوبانک",
        "eitaa", "ایتا",
        "rubika", "روبیکا",
        "filimo", "فیلیمو",
        "namava", "نماوا",
        "آسان پرداخت", "آپ"
    )

    private fun normalizeLabel(raw: String): String {
        return raw
            .lowercase()
            .replace('ي', 'ی')
            .replace('ك', 'ک')
            .replace('\u200c', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun isLikelyIranianApp(pkg: String, label: String = ""): Boolean {
        if (DEFAULT_IRANIAN_PACKAGES.contains(pkg)) return true
        val lowerPkg = pkg.lowercase()
        if (lowerPkg.startsWith("ir.") || lowerPkg.endsWith(".ir") || lowerPkg.contains(".iran")) {
            return true
        }
        if (lowerPkg.contains("bank") && (
                lowerPkg.contains("ir") || lowerPkg.contains("mellat") ||
                    lowerPkg.contains("melli") || lowerPkg.contains("tejarat") ||
                    lowerPkg.contains("saderat") || lowerPkg.contains("sepah") ||
                    lowerPkg.contains("pasargad") || lowerPkg.contains("saman") ||
                    lowerPkg.contains("keshavarzi") || lowerPkg.contains("refah") ||
                    lowerPkg.contains("shahr") || lowerPkg.contains("parsian") ||
                    lowerPkg.contains("resalat")
                )
        ) {
            return true
        }
        if (PACKAGE_KEYWORDS.any { lowerPkg.contains(it) }) {
            return true
        }
        if (label.isNotBlank()) {
            val normLabel = normalizeLabel(label)
            val compactLabel = normLabel.replace(" ", "")
            if (LABEL_KEYWORDS.any { kw ->
                    val normKw = normalizeLabel(kw)
                    normLabel.contains(normKw) || compactLabel.contains(normKw.replace(" ", ""))
                }
            ) {
                return true
            }
        }
        return false
    }

    fun isLikelyIranianPackage(pkg: String): Boolean {
        return isLikelyIranianApp(pkg, "")
    }
}
