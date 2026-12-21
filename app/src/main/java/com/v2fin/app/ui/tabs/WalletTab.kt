package com.v2fin.app.ui.tabs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.v2fin.app.BuildConfig
import com.v2fin.app.R
import com.v2fin.app.data.remote.CryptoAssetDto
import com.v2fin.app.data.remote.CryptoInvoiceDto
import com.v2fin.app.data.remote.PlanDto
import com.v2fin.app.data.remote.ReferralSummaryDto
import com.v2fin.app.data.remote.RialPlanDto
import com.v2fin.app.data.remote.WalletSummaryDto
import com.v2fin.app.ui.components.generateQrBitmap
import com.v2fin.app.ui.theme.V2FinColors
import java.text.NumberFormat
import java.util.Locale

@Composable
fun WalletTab(
    wallet: WalletSummaryDto?,
    plans: List<PlanDto>,
    rialPlans: List<RialPlanDto>,
    cryptoAssets: List<CryptoAssetDto>,
    activeInvoice: CryptoInvoiceDto?,
    referral: ReferralSummaryDto?,
    errorMessage: String? = null,
    onOpenWebPortal: () -> Unit,
    onCreateCryptoInvoice: (asset: String, baseUsdCents: Long) -> Unit,
    onBuyPlan: (planCode: String) -> Unit,
) {
    val context = LocalContext.current
    var currencyTab by remember { mutableIntStateOf(0) } // 0 = Toman/IRR, 1 = USD/Crypto
    var selectedAsset by remember(cryptoAssets) { mutableStateOf(cryptoAssets.firstOrNull()?.code ?: "USDT_TON") }
    var usdInput by remember { mutableStateOf("5") }
    val botUsername = BuildConfig.TELEGRAM_BOT_USERNAME.ifBlank { "v2Fin_bot" }.trimStart('@')
    val nf = remember { NumberFormat.getIntegerInstance(Locale.US) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.wallet_title),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        if (!errorMessage.isNullOrBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        TabRow(selectedTabIndex = currencyTab) {
            Tab(
                selected = currencyTab == 0,
                onClick = { currencyTab = 0 },
                text = { Text(stringResource(R.string.wallet_tab_rial)) },
            )
            Tab(
                selected = currencyTab == 1,
                onClick = { currencyTab = 1 },
                text = { Text(stringResource(R.string.wallet_tab_usd)) },
            )
        }

        if (currencyTab == 0) {
            // === RIAL / TOMAN WALLET (Synced from @v2Fin_bot) ===
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.wallet_balance_toman),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val toman = wallet?.balanceToman ?: ((wallet?.balanceIrr ?: 0L) / 10L)
                    Text(
                        text = "${nf.format(toman)} تومان",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = V2FinColors.Emerald,
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { openExternalUrl(context, "https://t.me/$botUsername") },
                    ) {
                        Text(stringResource(R.string.wallet_tg_button))
                    }
                    Text(
                        text = stringResource(R.string.wallet_tg_desc),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (rialPlans.isNotEmpty()) {
                Text(
                    stringResource(R.string.wallet_rial_plans_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                rialPlans.forEach { rp ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column {
                                Text(rp.nameFa.ifBlank { rp.nameEn }, fontWeight = FontWeight.Bold)
                                Text(
                                    text = "${nf.format(rp.priceToman)} تومان",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(onClick = { openExternalUrl(context, "https://t.me/$botUsername") }) {
                                Text(stringResource(R.string.wallet_buy_in_bot))
                            }
                        }
                    }
                }
            }
        } else {
            // === USD / CRYPTO WALLET ===
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.wallet_balance_usd),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val balUsd = (wallet?.balanceUsdCents ?: 0L) / 100.0
                    Text(
                        text = String.format(Locale.US, "$%.2f", balUsd),
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = V2FinColors.Cyan,
                    )
                    Button(onClick = onOpenWebPortal, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.wallet_topup_web))
                    }
                    Text(
                        text = stringResource(R.string.wallet_topup_web_desc),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (cryptoAssets.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(R.string.wallet_crypto_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            cryptoAssets.take(4).forEach { asset ->
                                FilterChip(
                                    selected = selectedAsset == asset.code,
                                    onClick = { selectedAsset = asset.code },
                                    label = { Text(asset.symbol) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = usdInput,
                            onValueChange = { usdInput = it },
                            label = { Text("USD") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val cents = ((usdInput.toDoubleOrNull() ?: 5.0) * 100).toLong().coerceAtLeast(100L)
                                onCreateCryptoInvoice(selectedAsset, cents)
                            },
                        ) {
                            Text(stringResource(R.string.wallet_create_invoice))
                        }

                        if (activeInvoice != null) {
                            val bmp = remember(activeInvoice.address) { generateQrBitmap(activeInvoice.address, 300) }
                            if (bmp != null) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "QR",
                                    modifier = Modifier
                                        .size(150.dp)
                                        .align(Alignment.CenterHorizontally),
                                )
                            }
                            Text("${activeInvoice.expectedAmount} ${activeInvoice.asset} (${activeInvoice.status})", fontWeight = FontWeight.Bold)
                            Text(activeInvoice.address, style = MaterialTheme.typography.bodySmall)
                            if (activeInvoice.memo.isNotBlank()) {
                                Text(
                                    "${stringResource(R.string.wallet_memo_required)}: ${activeInvoice.memo}",
                                    color = V2FinColors.Amber,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            OutlinedButton(onClick = { copyText(context, activeInvoice.address) }) {
                                Text(stringResource(R.string.wallet_copy))
                            }
                        }
                    }
                }
            }

            if (plans.isNotEmpty()) {
                Text(
                    stringResource(R.string.wallet_plans_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                plans.forEach { p ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(p.nameEn, fontWeight = FontWeight.Bold)
                                val quotaTxt = if (p.isUnlimited) {
                                    stringResource(R.string.plan_unlimited)
                                } else {
                                    stringResource(R.string.plan_quota_gb, p.quotaGb)
                                }
                                val devTxt = if (p.devices > 0) " · ${stringResource(R.string.plan_devices, p.devices)}" else ""
                                Text(
                                    text = if (p.isAddon) "$quotaTxt · Add-on" else "$quotaTxt$devTxt · FI",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = if (p.isAddon) {
                                        String.format(Locale.US, "$%.2f", p.price1mCents / 100.0)
                                    } else {
                                        String.format(
                                            Locale.US,
                                            "$%.2f/mo · 3m: $%.2f · 12m: $%.2f",
                                            p.price1mCents / 100.0,
                                            p.price3mCents / 100.0,
                                            p.price12mCents / 100.0,
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = V2FinColors.Cyan,
                                )
                            }
                            Button(onClick = { onBuyPlan(p.code) }) {
                                Text("Buy")
                            }
                        }
                    }
                }
            }
        }

        if (referral != null && referral.referralUrl.isNotBlank()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.wallet_referral_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        stringResource(R.string.wallet_referral_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Invited: ${referral.invitedCount} · Earned: $${String.format(Locale.US, "%.2f", referral.earnedUsdCents / 100.0)}",
                        style = MaterialTheme.typography.labelMedium,
                    )
                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, referral.referralUrl)
                            }
                            context.startActivity(Intent.createChooser(send, referral.referralCode))
                        },
                    ) {
                        Text(stringResource(R.string.wallet_referral_share))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

fun openPortalInCustomTab(context: Context, url: String) {
    openExternalUrl(context, url)
}

fun openExternalUrl(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

private fun copyText(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("v2fin", text))
    Toast.makeText(context, context.getString(R.string.wallet_copied), Toast.LENGTH_SHORT).show()
}
