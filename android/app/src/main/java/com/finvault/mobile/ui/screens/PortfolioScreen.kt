package com.finvault.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.finvault.mobile.data.AssetType
import com.finvault.mobile.data.BudgetPlanSummary
import com.finvault.mobile.data.CreditCardCycle
import com.finvault.mobile.data.FinanceTransaction
import com.finvault.mobile.data.GoldHoldingSummary
import com.finvault.mobile.data.Holding
import com.finvault.mobile.data.PortfolioSummary
import com.finvault.mobile.data.SyncMeta
import com.finvault.mobile.data.SyncedInsights
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.ui.components.AllocationDonutChart
import com.finvault.mobile.ui.components.CreditCardTile
import com.finvault.mobile.ui.theme.Amber500
import com.finvault.mobile.ui.theme.Emerald500
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.MaroonBright
import com.finvault.mobile.ui.theme.Rose500

@Composable
fun PortfolioScreen(
    summary: PortfolioSummary,
    cards: List<CreditCardCycle>,
    goldHoldings: List<GoldHoldingSummary>,
    budgetPlans: List<BudgetPlanSummary>,
    transactions: List<FinanceTransaction> = emptyList(),
    holdings: List<Holding> = emptyList(),
    syncedInsights: SyncedInsights = SyncedInsights(),
    syncMeta: SyncMeta,
    isPaired: Boolean,
    vaultUnlocked: Boolean,
    onOpenVault: () -> Unit,
    onSyncNow: () -> Unit,
    onOpenGold: () -> Unit = {},
    onOpenBudget: () -> Unit = {},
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
                    if (syncMeta.lastSyncedAt.isNotBlank()) {
                        val acct = syncMeta.accountEmail.ifBlank { "Paired Account" }
                        "Synced locally for $acct · ${syncMeta.lastSyncedAt.take(16).replace('T', ' ')}"
                    } else {
                        "100% local net worth, cashflow, gold & credit utilization."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (!isPaired && summary.netWorth == 0.0 && summary.allocation.isEmpty() && cards.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.45f)),
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            if (isPaired) "Ready to Sync" else "Connect to Your Mac",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (isPaired) {
                                "Your phone is paired. Tap Sync Now to refresh your portfolio, credit cards, gold inventory, budget plans, and transactions."
                            } else {
                                "Pair this phone with your Mac in Vault → Mac Connection using a 6-digit code. All synced data is stored encrypted locally on this device."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = if (isPaired) onSyncNow else onOpenVault,
                            colors = ButtonDefaults.buttonColors(containerColor = MaroonBright),
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isPaired) "Sync Now" else "Pair With Mac")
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

        if (goldHoldings.isNotEmpty() || budgetPlans.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val netGoldGrams = goldHoldings.sumOf {
                        if (it.transactionType.equals("SELL", true)) -it.purchaseWeightGrams else it.purchaseWeightGrams
                    }
                    val goldCurrent = goldHoldings.sumOf {
                        if (it.transactionType.equals("BUY", true)) it.currentValue else 0.0
                    }
                    val goldPnl = goldHoldings.sumOf {
                        if (it.transactionType.equals("BUY", true)) it.profitLoss else 0.0
                    }
                    KpiCard(
                        label = "GOLD INVENTORY (${goldHoldings.size})",
                        value = formatINR(goldCurrent),
                        sub = "${"%.2f".format(netGoldGrams)}g net · P&L ${formatINR(goldPnl)}",
                        valueColor = if (goldPnl >= 0) Emerald500 else Rose500,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenGold,
                    )
                    val latestBudget = budgetPlans.firstOrNull()
                    val latestActuals = latestBudget?.let { computeBudgetActuals(it, transactions) }
                    KpiCard(
                        label = "BUDGET (${latestBudget?.monthKey ?: "—"})",
                        value = formatINR(latestActuals?.cashBalance ?: 0.0),
                        sub = if (latestActuals != null) {
                            "Inc ${formatINR(latestActuals.monthlyIncome)} · Inv ${formatINR(latestActuals.investmentsSpent)}"
                        } else {
                            "No plan synced"
                        },
                        valueColor = if ((latestActuals?.cashBalance ?: 0.0) >= 0.0) Emerald500 else Rose500,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenBudget,
                    )
                }
            }
        }

        val upcomingMaturities = holdings.filter { !it.maturityDate.isNullOrBlank() }
            .sortedBy { it.maturityDate }
        if (upcomingMaturities.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "UPCOMING MATURITIES (${upcomingMaturities.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = GoldAccent,
                            fontWeight = FontWeight.SemiBold,
                        )
                        upcomingMaturities.take(6).forEach { h ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(h.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        "${h.institution} · ${h.maturityDate}${h.interestRate?.let { " · ${"%.2f".format(it)}%" } ?: ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(formatINR(h.currentValue), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        val insightItems = buildList {
            addAll(syncedInsights.portfolioSuggestions)
            addAll(syncedInsights.portfolioAnomalies)
            if (isEmpty() && summary.netWorth > 0) {
                val missingRateCount = holdings.count {
                    (it.assetType.equals("FD", true) || it.assetType.equals("RD", true)) && (it.interestRate == null || it.interestRate <= 0.0)
                }
                if (missingRateCount > 0) {
                    add(com.finvault.mobile.data.InsightItem(
                        "$missingRateCount deposit(s) missing interest rate",
                        "Add the p.a. rate on Mac to keep annual yield projections accurate.",
                        "medium"
                    ))
                }
                if (summary.utilizationPct > 30.0) {
                    add(com.finvault.mobile.data.InsightItem(
                        "Card utilization above 30%",
                        "Currently at ${"%.1f".format(summary.utilizationPct)}% across ${cards.size} cards.",
                        "high"
                    ))
                } else if (cards.isNotEmpty()) {
                    add(com.finvault.mobile.data.InsightItem(
                        "Healthy credit utilization",
                        "Currently at ${"%.1f".format(summary.utilizationPct)}% of your ${formatINR(summary.totalLimit)} limit.",
                        "info"
                    ))
                }
            }
        }
        if (syncedInsights.portfolioSummary.isNotBlank() || insightItems.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.35f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            "PORTFOLIO INSIGHTS",
                            style = MaterialTheme.typography.labelMedium,
                            color = GoldAccent,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (syncedInsights.portfolioSummary.isNotBlank()) {
                            Text(syncedInsights.portfolioSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        insightItems.take(5).forEach { ins ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(ins.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                if (ins.detail.isNotBlank()) {
                                    Text(ins.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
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
    onClick: (() -> Unit)? = null,
) {
    if (onClick != null) {
        Card(
            onClick = onClick,
            modifier = modifier,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.4f)),
        ) {
            KpiCardContent(label, value, "$sub · Tap to open →", valueColor)
        }
    } else {
        Card(
            modifier = modifier,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
        ) {
            KpiCardContent(label, value, sub, valueColor)
        }
    }
}

@Composable
private fun KpiCardContent(
    label: String,
    value: String,
    sub: String,
    valueColor: androidx.compose.ui.graphics.Color,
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
