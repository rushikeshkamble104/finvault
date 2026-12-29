package com.finvault.mobile.data

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

enum class NavTab(val label: String) {
    PORTFOLIO("Portfolio"),
    HOLDINGS("Holdings"),
    TRENDS("Trends"),
    VAULT("Vault"),
}

enum class AssetType(val label: String, val colorHex: Long) {
    BANK("Bank", 0xFF0EA5E9),
    FD("FD", 0xFF10B981),
    RD("RD", 0xFF14B8A6),
    STOCK("Stocks", 0xFF6366F1),
    MF("Mutual Funds", 0xFFF59E0B),
}

data class Holding(
    val id: Long = 0L,
    val assetType: String,
    val institution: String,
    val name: String,
    val accountRef: String = "",
    val currentValue: Double,
    val investedValue: Double,
    val interestRate: Double? = null,
    val maturityDate: String? = null,
    val source: String = "MANUAL",
)

data class FinanceTransaction(
    val id: Long = 0L,
    val txnDate: String,
    val merchant: String,
    val description: String = "",
    val amount: Double,
    val txnType: String, // DEBIT | CREDIT
    val category: String = "Uncategorized",
    val source: String = "MANUAL",
    val bankName: String = "",
    val sourceLabel: String = "",
    val isCreditCard: Boolean = false,
)

data class CreditCardCycle(
    val id: Long = 0L,
    val bankName: String,
    val cardName: String,
    val periodYm: String,
    val creditLimit: Double,
    val statementDue: Double,
    val minimumDue: Double = 0.0,
) {
    val utilizationPct: Double
        get() = if (creditLimit > 0.0) (statementDue / creditLimit) * 100.0 else 0.0
}

data class VaultSecretSummary(
    val id: Long,
    val label: String,
    val bankName: String,
    val productName: String,
    val maskedPreview: String,
)

data class MonthlyPoint(
    val month: String,
    val income: Double,
    val spend: Double,
)

data class CategoryTotal(
    val category: String,
    val total: Double,
)

data class AllocationItem(
    val assetType: String,
    val count: Int,
    val currentValue: Double,
    val investedValue: Double,
)

data class PortfolioSummary(
    val netWorth: Double,
    val totalInvested: Double,
    val monthlyIncome: Double,
    val monthlySpend: Double,
    val cashflowMonth: String,
    val totalLimit: Double,
    val totalDue: Double,
    val allocation: List<AllocationItem>,
) {
    val unrealizedPnl: Double get() = netWorth - totalInvested
    val utilizationPct: Double get() = if (totalLimit > 0.0) (totalDue / totalLimit) * 100.0 else 0.0
}

data class GoldHoldingSummary(
    val id: Long = 0L,
    val personName: String,
    val purchaseDate: String,
    val purchaseWeightGrams: Double,
    val purity: String,
    val transactionType: String,
    val itemDescription: String,
    val purchaseAmount: Double,
    val currentValue: Double,
    val profitLoss: Double,
)

data class BudgetPlanSummary(
    val monthKey: String,
    val monthlyIncome: Double,
    val needsTarget: Double,
    val wantsTarget: Double,
    val investmentsTarget: Double,
    val needsSpent: Double,
    val wantsSpent: Double,
    val investmentsSpent: Double,
    val cashBalance: Double,
    val source: String,
)

data class SyncMeta(
    val lastSyncedAt: String = "",
    val accountEmail: String = "",
    val accountDisplayName: String = "",
)

data class InsightItem(
    val title: String,
    val detail: String,
    val severity: String = "info",
)

data class SyncedInsights(
    val portfolioSummary: String = "",
    val portfolioSuggestions: List<InsightItem> = emptyList(),
    val portfolioAnomalies: List<InsightItem> = emptyList(),
    val budgetHealthScore: Int = -1,
    val budgetSummary: String = "",
    val budgetRecommendations: List<InsightItem> = emptyList(),
)

fun formatINR(value: Double): String {
    val fmt = NumberFormat.getCurrencyInstance(Locale.Builder().setLanguage("en").setRegion("IN").build())
    fmt.maximumFractionDigits = 0
    return fmt.format(if (value.isFinite()) value else 0.0)
}

fun formatCompactINR(value: Double): String {
    if (!value.isFinite() || value == 0.0) return "₹0"
    val a = abs(value)
    return when {
        a >= 1_00_00_000 -> "₹%.1fCr".format(value / 1_00_00_000)
        a >= 1_00_000 -> "₹%.1fL".format(value / 1_00_000)
        a >= 1_000 -> "₹%.0fK".format(value / 1_000)
        else -> "₹%.0f".format(value)
    }
}

fun humanizeCode(raw: String): String = raw.replace('_', ' ')
