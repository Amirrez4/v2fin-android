package com.v2fin.app.ui.tabs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.v2fin.app.R
import com.v2fin.app.data.remote.UsageResponseDto
import com.v2fin.app.ui.theme.V2FinColors
import java.util.Locale

private fun formatGb(bytes: Long): String {
    val gb = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    return String.format(Locale.US, "%.2f GB", gb)
}

@Composable
fun UsageTab(
    usage: UsageResponseDto?,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onSelectRangeDays: (Int) -> Unit,
    onRefresh: () -> Unit,
) {
    var selectedRange by remember { mutableIntStateOf(30) }
    val used = usage?.usedBytes ?: 0L
    val limit = usage?.limitBytes ?: 0L
    val isUnlimited = usage?.isUnlimited == true
    val progress = if (isUnlimited || limit <= 0L) 0.25f else (used.toFloat() / limit.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.usage_title),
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

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                Box(modifier = Modifier.size(106.dp), contentAlignment = Alignment.Center) {
                    val trackColor = MaterialTheme.colorScheme.surfaceVariant
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawArc(
                            color = trackColor,
                            startAngle = 0f,
                            sweepAngle = 360f,
                            useCenter = false,
                            style = Stroke(width = 14f, cap = StrokeCap.Round),
                        )
                        drawArc(
                            color = V2FinColors.Cyan,
                            startAngle = -90f,
                            sweepAngle = 360f * progress,
                            useCenter = false,
                            style = Stroke(width = 14f, cap = StrokeCap.Round),
                        )
                    }
                    Text(
                        text = if (isUnlimited) "∞" else "${(progress * 100).toInt()}%",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (isUnlimited) {
                            stringResource(R.string.usage_unlimited)
                        } else {
                            "${stringResource(R.string.usage_remaining)}: ${formatGb((limit - used).coerceAtLeast(0L))}"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${stringResource(R.string.usage_used)}: ${formatGb(used)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${stringResource(R.string.usage_download)}: ${formatGb(usage?.totalRxBytes ?: 0L)} · ${stringResource(R.string.usage_upload)}: ${formatGb(usage?.totalTxBytes ?: 0L)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedRange == 7,
                onClick = {
                    selectedRange = 7
                    onSelectRangeDays(7)
                },
                label = { Text(stringResource(R.string.usage_range_7d)) },
            )
            FilterChip(
                selected = selectedRange == 30,
                onClick = {
                    selectedRange = 30
                    onSelectRangeDays(30)
                },
                label = { Text(stringResource(R.string.usage_range_30d)) },
            )
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                val days = usage?.days.orEmpty()
                val maxVal = (days.maxOfOrNull { it.totalBytes } ?: 1L).coerceAtLeast(1L)
                if (days.isEmpty()) {
                    Text(
                        text = "No usage snapshots yet for this range.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 28.dp),
                    )
                } else {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                    ) {
                        val barCount = days.size.coerceAtLeast(1)
                        val gap = 4f
                        val barWidth = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(4f)
                        days.forEachIndexed { idx, item ->
                            val frac = (item.totalBytes.toFloat() / maxVal.toFloat()).coerceIn(0.05f, 1f)
                            val h = size.height * frac
                            drawRoundRect(
                                color = V2FinColors.Cyan,
                                topLeft = Offset(idx * (barWidth + gap), size.height - h),
                                size = Size(barWidth, h),
                                cornerRadius = CornerRadius(6f, 6f),
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Button(
            onClick = onRefresh,
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(stringResource(R.string.usage_loading))
            } else {
                Text(stringResource(R.string.usage_refresh))
            }
        }
    }
}
