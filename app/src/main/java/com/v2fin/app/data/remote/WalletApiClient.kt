package com.v2fin.app.data.remote

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

data class WalletSummaryDto(
    @SerializedName("balance_usd_cents") val balanceUsdCents: Long = 0L,
    @SerializedName("balance_irr") val balanceIrr: Long = 0L,
    @SerializedName("balance_toman") val balanceToman: Long = 0L,
    @SerializedName("usd_to_irr_rate") val usdToIrrRate: Long = 800_000L,
    @SerializedName("referral_bonus_percent") val referralBonusPercent: Int = 10,
    @SerializedName("crypto_discount_percent") val cryptoDiscountPercent: Int = 10,
    @SerializedName("portal_base_url") val portalBaseUrl: String = "",
)

data class RialPlanDto(
    @SerializedName("code") val code: String = "",
    @SerializedName("name_fa") val nameFa: String = "",
    @SerializedName("name_en") val nameEn: String = "",
    @SerializedName("quota_gb") val quotaGb: Int = 0,
    @SerializedName("days") val days: Int = 30,
    @SerializedName("price_toman") val priceToman: Long = 0L,
    @SerializedName("is_unlimited") val isUnlimited: Boolean = false,
)

data class PlanDto(
    @SerializedName("code") val code: String = "",
    @SerializedName("name_en") val nameEn: String = "",
    @SerializedName("name_fa") val nameFa: String = "",
    @SerializedName("quota_gb") val quotaGb: Int = 0,
    @SerializedName("is_unlimited") val isUnlimited: Boolean = false,
    @SerializedName("devices") val devices: Int = 2,
    @SerializedName("price_1m_cents") val price1mCents: Long = 0L,
    @SerializedName("price_3m_cents") val price3mCents: Long = 0L,
    @SerializedName("price_12m_cents") val price12mCents: Long = 0L,
    @SerializedName("is_addon") val isAddon: Boolean = false,
)

data class WebSsoDto(
    @SerializedName("token") val token: String = "",
    @SerializedName("portal_url") val portalUrl: String = "",
    @SerializedName("expires_in_sec") val expiresInSec: Int = 300,
)

data class CryptoAssetDto(
    @SerializedName("code") val code: String = "",
    @SerializedName("label") val label: String = "",
    @SerializedName("network") val network: String = "",
    @SerializedName("symbol") val symbol: String = "",
    @SerializedName("requires_memo") val requiresMemo: Boolean = false,
    @SerializedName("estimated_gas_usd") val estimatedGasUsd: String = "",
    @SerializedName("decimals") val decimals: Int = 2,
)

data class CryptoInvoiceDto(
    @SerializedName("id") val id: Int = 0,
    @SerializedName("asset") val asset: String = "",
    @SerializedName("network") val network: String = "",
    @SerializedName("address") val address: String = "",
    @SerializedName("memo") val memo: String = "",
    @SerializedName("base_usd_cents") val baseUsdCents: Long = 0L,
    @SerializedName("payable_usd_cents") val payableUsdCents: Long = 0L,
    @SerializedName("expected_amount") val expectedAmount: String = "",
    @SerializedName("status") val status: String = "pending",
    @SerializedName("expires_at") val expiresAt: Long = 0L,
)

data class ReferralSummaryDto(
    @SerializedName("referral_code") val referralCode: String = "",
    @SerializedName("referral_url") val referralUrl: String = "",
    @SerializedName("bonus_percent") val bonusPercent: Int = 10,
    @SerializedName("invited_count") val invitedCount: Int = 0,
    @SerializedName("earned_usd_cents") val earnedUsdCents: Long = 0L,
)

data class DailyUsageDto(
    @SerializedName("day_iso") val dayIso: String = "",
    @SerializedName("rx_bytes") val rxBytes: Long = 0L,
    @SerializedName("tx_bytes") val txBytes: Long = 0L,
    @SerializedName("total_bytes") val totalBytes: Long = 0L,
)

data class UsageResponseDto(
    @SerializedName("from_date") val fromDate: String = "",
    @SerializedName("to_date") val toDate: String = "",
    @SerializedName("total_rx_bytes") val totalRxBytes: Long = 0L,
    @SerializedName("total_tx_bytes") val totalTxBytes: Long = 0L,
    @SerializedName("total_bytes") val totalBytes: Long = 0L,
    @SerializedName("used_bytes") val usedBytes: Long = 0L,
    @SerializedName("limit_bytes") val limitBytes: Long = 0L,
    @SerializedName("remaining_bytes") val remainingBytes: Long = 0L,
    @SerializedName("used_percent") val usedPercent: Double = 0.0,
    @SerializedName("is_unlimited") val isUnlimited: Boolean = false,
    @SerializedName("expiry_epoch_ms") val expiryEpochMs: Long = 0L,
    @SerializedName("days_remaining") val daysRemaining: Int = 0,
    @SerializedName("last_updated_epoch_ms") val lastUpdatedEpochMs: Long = 0L,
    @SerializedName("days") val days: List<DailyUsageDto> = emptyList(),
)

data class CardInfoDto(
    @SerializedName("configured") val configured: Boolean = false,
    @SerializedName("card_number") val cardNumber: String = "",
    @SerializedName("card_holder") val cardHolder: String = "",
    @SerializedName("card_bank") val cardBank: String = "",
    @SerializedName("usd_to_irr_rate") val usdToIrrRate: Long = 800_000L,
    @SerializedName("preset_amounts_toman") val presetAmountsToman: List<Long> = listOf(
        50_000L, 90_000L, 120_000L, 185_000L, 250_000L, 500_000L
    ),
    @SerializedName("min_custom_amount_toman") val minCustomAmountToman: Long = 20_000L,
    @SerializedName("max_custom_amount_toman") val maxCustomAmountToman: Long = 50_000_000L,
    @SerializedName("ocr_enabled") val ocrEnabled: Boolean = true,
)

data class ReceiptResultDto(
    @SerializedName("id") val id: Int = 0,
    @SerializedName("amount_irr") val amountIrr: Long = 0L,
    @SerializedName("amount_toman") val amountToman: Long = 0L,
    @SerializedName("tracking_code") val trackingCode: String = "",
    @SerializedName("status") val status: String = "pending",
    @SerializedName("ocr_status") val ocrStatus: String = "SKIPPED",
    @SerializedName("ocr_detected_amount_toman") val ocrDetectedAmountToman: Long? = null,
    @SerializedName("ocr_confidence") val ocrConfidence: Double = 0.0,
    @SerializedName("ocr_summary") val ocrSummary: String = "",
    @SerializedName("created_at") val createdAt: Long = 0L,
)

class WalletApiClient(
    private val http: OkHttpClient = AuthApiClient.createDefaultOkHttpClient(),
) {
    private val gson = Gson()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun base(raw: String): String = raw.trim().trimEnd('/').ifBlank { AuthApiClient.DEFAULT_BASE_URL }

    suspend fun getWallet(baseUrl: String, token: String): WalletSummaryDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        execute(req, WalletSummaryDto::class.java)
    }

    suspend fun getPlans(baseUrl: String): List<PlanDto> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/plans")
            .get()
            .build()
        executeList(req, object : TypeToken<List<PlanDto>>() {})
    }

    suspend fun getRialPlans(baseUrl: String): List<RialPlanDto> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/rial-plans")
            .get()
            .build()
        executeList(req, object : TypeToken<List<RialPlanDto>>() {})
    }

    suspend fun createWebSso(baseUrl: String, token: String): WebSsoDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/web-sso")
            .header("Authorization", "Bearer $token")
            .post("{}".toRequestBody(jsonMedia))
            .build()
        execute(req, WebSsoDto::class.java)
    }

    suspend fun getCryptoAssets(baseUrl: String): List<CryptoAssetDto> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/crypto/assets")
            .get()
            .build()
        executeList(req, object : TypeToken<List<CryptoAssetDto>>() {})
    }

    suspend fun createCryptoInvoice(
        baseUrl: String,
        token: String,
        asset: String,
        baseUsdCents: Long,
    ): CryptoInvoiceDto = withContext(Dispatchers.IO) {
        val payload = gson.toJson(mapOf("asset" to asset, "base_usd_cents" to baseUsdCents))
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/crypto/invoices")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        execute(req, CryptoInvoiceDto::class.java)
    }

    suspend fun getCryptoInvoice(baseUrl: String, token: String, invoiceId: Int): CryptoInvoiceDto =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("${base(baseUrl)}/api/v1/wallet/crypto/invoices/$invoiceId")
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            execute(req, CryptoInvoiceDto::class.java)
        }

    suspend fun getCardInfo(baseUrl: String, token: String): CardInfoDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/card-info")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        execute(req, CardInfoDto::class.java)
    }

    suspend fun submitReceipt(
        baseUrl: String,
        token: String,
        amountIrr: Long,
        trackingCode: String,
    ): ReceiptResultDto = submitReceiptWithImage(
        baseUrl = baseUrl,
        token = token,
        amountToman = amountIrr / 10L,
        trackingCode = trackingCode,
        imageBytes = null,
        imageFilename = "receipt.jpg",
        imageMime = "image/jpeg"
    )

    suspend fun submitReceiptWithImage(
        baseUrl: String,
        token: String,
        amountToman: Long,
        trackingCode: String,
        imageBytes: ByteArray?,
        imageFilename: String = "receipt.jpg",
        imageMime: String = "image/jpeg",
    ): ReceiptResultDto = withContext(Dispatchers.IO) {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("amount_toman", amountToman.toString())
            .addFormDataPart("tracking_code", trackingCode.trim())
        if (imageBytes != null && imageBytes.isNotEmpty()) {
            val mediaType = imageMime.ifBlank { "image/jpeg" }.toMediaType()
            multipart.addFormDataPart(
                "image",
                imageFilename.ifBlank { "receipt.jpg" },
                imageBytes.toRequestBody(mediaType)
            )
        }
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/receipts")
            .header("Authorization", "Bearer $token")
            .post(multipart.build())
            .build()
        execute(req, ReceiptResultDto::class.java)
    }

    suspend fun purchasePlan(
        baseUrl: String,
        token: String,
        planCode: String,
        cycle: String = "1m",
    ): Boolean = withContext(Dispatchers.IO) {
        val payload = gson.toJson(mapOf("plan_code" to planCode, "cycle" to cycle))
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/wallet/purchase")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(jsonMedia))
            .build()
        AuthApiClient.executeResponseWithBootstrapFallback(http, req) { it.isSuccessful }
    }

    suspend fun getReferral(baseUrl: String, token: String): ReferralSummaryDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/referral")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        execute(req, ReferralSummaryDto::class.java)
    }

    suspend fun getUsage(
        baseUrl: String,
        token: String,
        fromDate: String,
        toDate: String,
    ): UsageResponseDto = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${base(baseUrl)}/api/v1/usage?from=$fromDate&to=$toDate")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        execute(req, UsageResponseDto::class.java)
    }

    private fun <T> execute(request: Request, clazz: Class<T>): T {
        return AuthApiClient.executeResponseWithBootstrapFallback(http, request) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val detail = runCatching {
                    com.google.gson.JsonParser.parseString(raw).asJsonObject.get("detail")?.asString
                }.getOrNull()
                throw IOException(detail?.takeIf { it.isNotBlank() } ?: "HTTP ${resp.code}: $raw")
            }
            gson.fromJson(raw, clazz)
        }
    }

    private fun <T> executeList(request: Request, typeToken: TypeToken<T>): T {
        return AuthApiClient.executeResponseWithBootstrapFallback(http, request) { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}: $raw")
            gson.fromJson(raw, typeToken.type)
        }
    }
}
