package com.finvault.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.finvault.mobile.data.AssetType
import com.finvault.mobile.data.CreditCardCycle
import com.finvault.mobile.data.PortfolioSummary
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.ui.components.AllocationDonutChart
import com.finvault.mobile.ui.components.CreditCardTile
import com.finvault.mobile.ui.theme.Amber500
import com.finvault.mobile.ui.theme.Emerald500
import com.finvault.mobile.ui.theme.Rose500

@Composable
fun PortfolioScreen(
    summary: PortfolioSummary,
    cards: List<CreditCardCycle>,
    vaultUnlocked: Boolean,
    onOpenVault: () -> Unit,
    onLoadDemoData: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Portfolio", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "100% local net worth, cashflow, and credit utilization.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            Surface(
                onClick = onOpenVault,
                shape = RoundedCornerShape(14.dp),
                color = if (vaultUnlocked) Emerald500.copy(alpha = 0.12f) else Amber500.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, if (vaultUnlocked) Emerald500.copy(alpha = 0.35f) else Amber500.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        if (vaultUnlocked) Icons.Default.LockOpen else Icons.Default.Lock,
                        contentDescription = null,
                        tint = if (vaultUnlocked) Emerald500 else Amber500,
                    )
                    Text(
                        if (vaultUnlocked) "AES-256-GCM Vault unlocked in RAM. Zero cloud sync."
                        else "Vault locked. Tap to unlock or set up your master passphrase.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        if (summary.netWorth == 0.0 && summary.allocation.isEmpty() && cards.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Welcome to FinVault", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Add holdings manually, pair with Desktop FinVault in the Vault tab, or load anonymized demo data to explore all charts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = onLoadDemoData) {
                            Text("Load Anonymized Demo Data")
                        }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KpiCard(
                    label = "NET WORTH",
                    value = formatINR(summary.netWorth),
                    sub = "Invested ${formatINR(summary.totalInvested)}",
                    modifier = Modifier.weight(1f),
                )
                KpiCard(
                    label = "UNREALIZED P&L",
                    value = formatINR(summary.unrealizedPnl),
                    sub = if (summary.totalInvested > 0) "${"%.1f".format((summary.unrealizedPnl / summary.totalInvested) * 100)}% overall" else "Add holdings",
                    valueColor = if (summary.unrealizedPnl >= 0) Emerald500 else Rose500,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KpiCard(
                    label = "CASHFLOW (${summary.cashflowMonth})",
                    value = formatINR(summary.monthlyIncome - summary.monthlySpend),
                    sub = "In ${formatINR(summary.monthlyIncome)} · Out ${formatINR(summary.monthlySpend)}",
                    modifier = Modifier.weight(1f),
                )
                KpiCard(
                    label = "CARD UTILIZATION",
                    value = "${"%.1f".format(summary.utilizationPct)}%",
                    sub = "${formatINR(summary.totalDue)} / ${formatINR(summary.totalLimit)}",
                    valueColor = if (summary.utilizationPct > 30.0) Amber500 else Emerald500,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (summary.allocation.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "ASSET ALLOCATION",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                        )
                        AllocationDonutChart(summary.allocation)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                        summary.allocation.forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "${AssetType.entries.find { it.name == row.assetType }?.label ?: row.assetType} (${row.count})",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    formatINR(row.currentValue),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }

        if (cards.isNotEmpty()) {
            item {
                Text(
                    "CREDIT CARD WALLET (${cards.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            items(cards) { card ->
                CreditCardTile(card)
            }
        }
    }
}

@Composable
private fun KpiCard(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    valueColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurface,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = 1,
            )
            Text(
                sub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
            )
        }
    }
}
