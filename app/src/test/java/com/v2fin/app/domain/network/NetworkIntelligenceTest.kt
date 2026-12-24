package com.v2fin.app.domain.network

import com.v2fin.app.model.IspSource
import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkIntelligenceTest {

    @Test
    fun carrierNormalizerMapsIranianMccMncAndNames() {
        assertEquals("MCI (Hamrah-e-Aval)", CarrierDetector.normalizeOperator("43211", ""))
        assertEquals("Irancell", CarrierDetector.normalizeOperator("43235", "IR-MTN"))
        assertEquals("Rightel", CarrierDetector.normalizeOperator("43220", ""))
        assertEquals("Irancell", CarrierDetector.normalizeOperator("", "MTN Irancell"))
        assertEquals("Unknown", CarrierDetector.normalizeOperator("", ""))
    }

    @Test
    fun ispDetectorNeverPerformsLookupWhenOptInDisabledOrVpnActive() {
        val detector = IspDetector()

        // Opt-in disabled -> must return NONE, never fabricate
        val noOptIn = detector.resolveWifiIsp(
            userAssignedLabel = null,
            optInPublicIpLookup = false,
            isVpnActive = false
        )
        assertEquals("", noOptIn.ispName)
        assertEquals(IspSource.NONE, noOptIn.source)

        // VPN active even when opted in -> MUST refuse lookup to avoid VPN exit IP attribution
        val vpnOn = detector.resolveWifiIsp(
            userAssignedLabel = null,
            optInPublicIpLookup = true,
            isVpnActive = true
        )
        assertEquals("", vpnOn.ispName)
        assertEquals(IspSource.NONE, vpnOn.source)

        // User-assigned Wi-Fi profile label always works offline with zero network calls
        val userLabeled = detector.resolveWifiIsp(
            userAssignedLabel = "Shatel Fiber Home",
            optInPublicIpLookup = false,
            isVpnActive = true
        )
        assertEquals("Shatel Fiber Home", userLabeled.ispName)
        assertEquals(IspSource.USER_PROFILE, userLabeled.source)
    }

    @Test
    fun ispDetectorParsesValidAsnJsonCleanly() {
        val sample = """{"success":true,"connection":{"asn":44244,"org":"Shatel","isp":"Aria Shatel Co."}}"""
        val parsed = IspDetector.parseIspJson(sample)
        assertEquals("Aria Shatel Co.", parsed.ispName)
        assertEquals("AS44244", parsed.ispAsn)
        assertEquals(IspSource.OPT_IN_PUBLIC_IP, parsed.source)
    }

    @Test
    fun ispDetectorParsesMultiProviderJsonAndSkipsUnvalidatedWifi() {
        val ipApiCo = """{"asn":"AS58224","org":"TCI"}"""
        val parsedIpApi = IspDetector.parseIspJson(ipApiCo)
        assertEquals("TCI", parsedIpApi.ispName)
        assertEquals("AS58224", parsedIpApi.ispAsn)

        val ipSb = """{"asn":43754,"asn_organization":"Asiatech"}"""
        val parsedIpSb = IspDetector.parseIspJson(ipSb)
        assertEquals("Asiatech", parsedIpSb.ispName)
        assertEquals("AS43754", parsedIpSb.ispAsn)

        // Connected to Wi-Fi without actual internet (not validated) -> MUST NOT perform lookup
        val detector = IspDetector()
        val unvalidated = detector.resolveWifiIsp(
            userAssignedLabel = null,
            optInPublicIpLookup = true,
            isVpnActive = false,
            isNetworkValidated = false
        )
        assertEquals("", unvalidated.ispName)
        assertEquals(IspSource.NONE, unvalidated.source)
    }
}
