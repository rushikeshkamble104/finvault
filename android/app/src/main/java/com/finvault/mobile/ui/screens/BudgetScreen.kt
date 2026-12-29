package com.finvault.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.finvault.mobile.data.BudgetPlanSummary
import com.finvault.mobile.data.FinanceTransaction
import com.finvault.mobile.data.InsightItem
import com.finvault.mobile.data.SyncedInsights
import com.finvault.mobile.data.formatCompactINR
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.ui.theme.Amber500
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.ProfitGreen
import com.finvault.mobile.ui.theme.Rose500

private val INVEST_CATS = setOf(
    "Investments", "Mutual Funds", "Stocks & Equity", "FD Deposit", "RD Deposit", "Gold & Metals", "PPF & NPS"
)
private val NEEDS_CATS = setOf(
    "Rent & Housing", "EMI & Loans", "Utilities & Telecom", "Groceries", "Healthcare",
    "Insurance", "Education", "Transport", "Fuel", "Fees & Charges"
)
private val EXCLUDED_CATS = setOf("Credit Card Payment", "Self Transfer")

data class ComputedBudgetActuals(
    val monthlyIncome: Double,
    val needsSpent: Double,
    val wantsSpent: Double,
    val uncategorizedSpent: Double,
    val investmentsSpent: Double,
    val totalExpenses: Double,
    val totalOutflow: Double,
    val cashBalance: Double,
    val savingsRate: Double,
)

fun computeBudgetActuals(
    plan: BudgetPlanSummary,
    transactions: List<FinanceTransaction>,
): ComputedBudgetActuals {
    val monthDebits = transactions.filter {
        it.txnType.equals("DEBIT", true) && it.txnDate.startsWith(plan.monthKey)
    }
    var detNeeds = 0.0
    var detWants = 0.0
    var detUncat = 0.0
    var detInv = 0.0
    for (t in monthDebits) {
        val cat = t.category.ifBlank { "Uncategorized" }
        if (cat in EXCLUDED_CATS) continue
        when {
            cat == "Uncategorized" -> detUncat += t.amount
            cat in INVEST_CATS -> detInv += t.amount
            cat in NEEDS_CATS -> detNeeds += t.amount
            else -> detWants += t.amount
        }
    }
    val liveDebitTotal = detNeeds + detWants + detInv + detUncat
    val needsSpent = if (liveDebitTotal > 0.0) detNeeds else plan.needsSpent
    val wantsSpent = if (liveDebitTotal > 0.0) detWants else plan.wantsSpent
    val invSpent = if (liveDebitTotal > 0.0) detInv else plan.investmentsSpent
    val uncatSpent = if (liveDebitTotal > 0.0) detUncat else 0.0

    val totalExpenses = needsSpent + wantsSpent + uncatSpent
    val totalOutflow = totalExpenses + invSpent
    val cashBalance = plan.monthlyIncome - totalOutflow
    val savingsRate = if (plan.monthlyIncome > 0.0) {
        ((plan.monthlyIncome - totalExpenses) / plan.monthlyIncome) * 100.0
    } else 0.0
    return ComputedBudgetActuals(
        monthlyIncome = plan.monthlyIncome,
        needsSpent = needsSpent,
        wantsSpent = wantsSpent,
        uncategorizedSpent = uncatSpent,
        investmentsSpent = invSpent,
        totalExpenses = totalExpenses,
        totalOutflow = totalOutflow,
        cashBalance = cashBalance,
        savingsRate = savingsRate,
    )
}

@Composable
fun BudgetScreen(
    budgetPlans: List<BudgetPlanSummary>,
    transactions: List<FinanceTransaction>,
    syncedInsights: SyncedInsights = SyncedInsights(),
    modifier: Modifier = Modifier,
) {
    var selectedMonth by remember(budgetPlans) {
        mutableStateOf(budgetPlans.firstOrNull()?.monthKey ?: "")
    }
    val plan = budgetPlans.find { it.monthKey == selectedMonth } ?: budgetPlans.firstOrNull()

    val monthTxns = remember(transactions, plan?.monthKey) {
        val key = plan?.monthKey ?: ""
        if (key.isBlank()) emptyList() else transactions.filter { it.txnDate.startsWith(key) }
    }
    val monthCategories = remember(monthTxns) {
        monthTxns.filter { it.txnType.equals("DEBIT", true) }
            .groupBy { it.category.ifBlank { "Uncategorized" } }
            .mapValues { (_, list) -> list.sumOf { it.amount } }
            .entries.sortedByDescending { it.value }
            .take(8)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (budgetPlans.isEmpty() || plan == null) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text("No Budget Plan Synced Yet", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Sync with your Mac in Profile & Settings to view your monthly income, 50/30/20 allocation targets, cash balance, and savings rate.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            return@LazyColumn
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                budgetPlans.forEach { bp ->
                    FilterChip(
                        selected = bp.monthKey == plan.monthKey,
                        onClick = { selectedMonth = bp.monthKey },
                        label = { Text(bp.monthKey) },
                    )
                }
            }
        }

        val actuals = computeBudgetActuals(plan, transactions)
        val cashPositive = actuals.cashBalance >= 0.0

        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val sourceLabel = when (plan.source.uppercase()) {
                        "MAIL_SALARY_AUTO" -> "Prior Month Salary (Auto)"
                        "MAIL_AUTO" -> "Mail Auto"
                        "MANUAL" -> "Manual Entry"
                        else -> plan.source.replace('_', ' ')
                    }
                    BudgetKpiCard(
                        label = "MONTHLY INCOME",
                        value = formatINR(actuals.monthlyIncome),
                        sub = sourceLabel,
                        modifier = Modifier.weight(1f),
                    )
                    BudgetKpiCard(
                        label = "TOTAL OUTFLOW",
                        value = formatINR(actuals.totalOutflow),
                        sub = "Uncat ${formatCompactINR(actuals.uncategorizedSpent)} · Inv ${formatCompactINR(actuals.investmentsSpent)}",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BudgetKpiCard(
                        label = "CASH BALANCE",
                        value = formatINR(actuals.cashBalance),
                        sub = if (actuals.monthlyIncome > 0) "${"%.1f".format((actuals.totalOutflow / actuals.monthlyIncome) * 100.0)}% allocated" else "—",
                        valueColor = if (cashPositive) ProfitGreen else Rose500,
                        modifier = Modifier.weight(1f),
                    )
                    BudgetKpiCard(
                        label = "SAVINGS RATE",
                        value = "${"%.1f".format(actuals.savingsRate)}%",
                        sub = "Goal ≥ 20% (${formatCompactINR(actuals.monthlyIncome * 0.2)})",
                        valueColor = if (actuals.savingsRate >= 20.0) ProfitGreen else Amber500,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(
                        "50 / 30 / 20 ALLOCATION (${plan.monthKey})",
                        style = MaterialTheme.typography.labelMedium,
                        color = GoldAccent,
                        fontWeight = FontWeight.SemiBold,
                    )
                    BudgetBucketRow(
                        label = "Needs (Essentials)",
                        spent = actuals.needsSpent,
                        target = if (plan.needsTarget > 0) plan.needsTarget else actuals.monthlyIncome * 0.5,
                        positiveWhenHigher = false,
                    )
                    BudgetBucketRow(
                        label = "Wants (Lifestyle)",
                        spent = actuals.wantsSpent,
                        target = if (plan.wantsTarget > 0) plan.wantsTarget else actuals.monthlyIncome * 0.3,
                        positiveWhenHigher = false,
                    )
                    BudgetBucketRow(
                        label = "Investments (Wealth)",
                        spent = actuals.investmentsSpent,
                        target = if (plan.investmentsTarget > 0) plan.investmentsTarget else actuals.monthlyIncome * 0.2,
                        positiveWhenHigher = true,
                    )
                    if (actuals.uncategorizedSpent > 0.0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "Uncategorized debits (included in outflow)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                formatINR(actuals.uncategorizedSpent),
                                style = MaterialTheme.typography.labelSmall,
                                color = Amber500,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        val budgetTips = buildList {
            addAll(syncedInsights.budgetRecommendations)
            if (isEmpty()) {
                val invTarget = if (plan.investmentsTarget > 0) plan.investmentsTarget else actuals.monthlyIncome * 0.2
                if (actuals.investmentsSpent < invTarget && invTarget > 0) {
                    add(InsightItem(
                        "Investment gap this month",
                        "Invested ${formatINR(actuals.investmentsSpent)} of your ${formatINR(invTarget)} goal.",
                        "medium"
                    ))
                }
                if (actuals.savingsRate >= 20.0) {
                    add(InsightItem(
                        "On track for savings goal",
                        "Saving ${"%.1f".format(actuals.savingsRate)}% of income (target ≥ 20%).",
                        "info"
                    ))
                }
                if (actuals.uncategorizedSpent > 0.0) {
                    add(InsightItem(
                        "Uncategorized spends included",
                        "${formatINR(actuals.uncategorizedSpent)} in uncategorized debits is counted in your outflow.",
                        "low"
                    ))
                }
            }
        }
        if (syncedInsights.budgetHealthScore >= 0 || syncedInsights.budgetSummary.isNotBlank() || budgetTips.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.35f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "BUDGET INSIGHTS",
                                style = MaterialTheme.typography.labelMedium,
                                color = GoldAccent,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (syncedInsights.budgetHealthScore >= 0) {
                                Surface(shape = RoundedCornerShape(999.dp), color = (if (syncedInsights.budgetHealthScore >= 70) ProfitGreen else Amber500).copy(alpha = 0.16f)) {
                                    Text(
                                        "Score ${syncedInsights.budgetHealthScore}/100",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (syncedInsights.budgetHealthScore >= 70) ProfitGreen else Amber500,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        if (syncedInsights.budgetSummary.isNotBlank()) {
                            Text(syncedInsights.budgetSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        budgetTips.take(5).forEach { tip ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(tip.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                if (tip.detail.isNotBlank()) {
                                    Text(tip.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (monthCategories.isNotEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "SPEND BY CATEGORY (${plan.monthKey})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.SemiBold,
                        )
                        monthCategories.forEach { (cat, amt) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(cat, style = MaterialTheme.typography.bodyMedium)
                                Text(formatINR(amt), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        if (budgetPlans.size > 1) {
            item {
                Text(
                    "ALL SYNCED MONTHS (${budgetPlans.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            items(budgetPlans, key = { it.monthKey }) { bp ->
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { selectedMonth = bp.monthKey },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        if (bp.monthKey == plan.monthKey) GoldAccent else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text(bp.monthKey, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("Income ${formatCompactINR(bp.monthlyIncome)} · Inv ${formatCompactINR(bp.investmentsSpent)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            formatINR(bp.cashBalance),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (bp.cashBalance >= 0) ProfitGreen else Rose500,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BudgetBucketRow(
    label: String,
    spent: Double,
    target: Double,
    positiveWhenHigher: Boolean,
) {
    val ratio = if (target > 0.0) (spent / target).toFloat().coerceIn(0f, 1f) else 0f
    val pct = if (target > 0.0) (spent / target) * 100.0 else 0.0
    val barColor = when {
        positiveWhenHigher && pct >= 100.0 -> ProfitGreen
        positiveWhenHigher -> GoldAccent
        pct > 100.0 -> Rose500
        pct > 85.0 -> Amber500
        else -> ProfitGreen
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                "${formatINR(spent)} / ${formatINR(target)} (${"%.0f".format(pct)}%)",
                style = MaterialTheme.typography.labelSmall,
                color = barColor,
                fontWeight = FontWeight.SemiBold,
            )
        }
        LinearProgressIndicator(
            progress = { ratio },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(999.dp)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant,
        )
    }
}

@Composable
private fun BudgetKpiCard(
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
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = valueColor, maxLines = 1)
            Text(sub, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
