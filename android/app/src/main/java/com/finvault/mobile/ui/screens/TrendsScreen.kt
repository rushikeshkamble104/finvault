package com.finvault.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.finvault.mobile.data.BudgetPlanSummary
import com.finvault.mobile.data.CategoryTotal
import com.finvault.mobile.data.FinanceTransaction
import com.finvault.mobile.data.MonthlyPoint
import com.finvault.mobile.data.SyncedInsights
import com.finvault.mobile.data.formatCompactINR
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.ui.components.MonthlyCashflowLineChart
import com.finvault.mobile.ui.theme.Emerald500
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.ProfitGreen
import com.finvault.mobile.ui.theme.Rose500
import java.time.LocalDate

private fun formatBankLabel(raw: String): String = when {
    raw.isBlank() || raw.equals("Other", true) || raw.equals("OTHER", true) -> ""
    else -> raw.replace('_', ' ')
}

private enum class TxnSort(val label: String) {
    DATE_DESC("Date ↓"),
    DATE_ASC("Date ↑"),
    AMT_DESC("Amount ↓"),
    AMT_ASC("Amount ↑"),
    MERCHANT_ASC("Merchant A–Z"),
    CATEGORY_ASC("Category"),
}

@Composable
fun TrendsScreen(
    monthly: List<MonthlyPoint>,
    categories: List<CategoryTotal>,
    transactions: List<FinanceTransaction>,
    budgetPlans: List<BudgetPlanSummary> = emptyList(),
    syncedInsights: SyncedInsights = SyncedInsights(),
    selectedSubTab: Int = 0,
    onSelectSubTab: (Int) -> Unit = {},
    onAddTransaction: (FinanceTransaction) -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf("") }
    var accountTypeFilter by remember { mutableStateOf("") }
    var bankFilter by remember { mutableStateOf("") }
    var cardFilter by remember { mutableStateOf("") }
    var categoryFilter by remember { mutableStateOf("") }
    var monthFilter by remember { mutableStateOf("") }
    var sortBy by remember { mutableStateOf(TxnSort.DATE_DESC) }
    var showAdd by remember { mutableStateOf(false) }

    val availableBanks = remember(transactions) {
        transactions.map { it.bankName.trim() }
            .filter { it.isNotEmpty() && !it.equals("Other", true) }
            .groupingBy { it }
            .eachCount()
            .entries.sortedByDescending { it.value }
            .map { it.key }
    }
    val availableCards = remember(transactions, bankFilter, accountTypeFilter) {
        transactions.filter { t ->
            (bankFilter.isEmpty() || t.bankName.equals(bankFilter, true)) &&
                (accountTypeFilter.isEmpty() ||
                    (accountTypeFilter == "CREDIT_CARD" && t.isCreditCard) ||
                    (accountTypeFilter == "BANK_ACCOUNT" && !t.isCreditCard))
        }
            .map { it.sourceLabel.trim() }
            .filter { it.isNotEmpty() && !it.equals("Other Account", true) }
            .groupingBy { it }
            .eachCount()
            .entries.sortedByDescending { it.value }
            .map { it.key }
    }
    val availableMonths = remember(transactions) {
        transactions.mapNotNull { it.txnDate.take(7).takeIf { ym -> ym.length == 7 } }
            .distinct()
            .sortedDescending()
    }
    val availableCategories = remember(transactions) {
        transactions.map { it.category.ifBlank { "Uncategorized" } }
            .groupingBy { it }
            .eachCount()
            .entries.sortedByDescending { it.value }
            .map { it.key }
    }

    val filtered = remember(transactions, search, typeFilter, accountTypeFilter, bankFilter, cardFilter, categoryFilter, monthFilter, sortBy) {
        val base = transactions.filter { t ->
            val matchesType = typeFilter.isEmpty() || t.txnType.equals(typeFilter, true)
            val matchesAcctType = accountTypeFilter.isEmpty() ||
                (accountTypeFilter == "CREDIT_CARD" && t.isCreditCard) ||
                (accountTypeFilter == "BANK_ACCOUNT" && !t.isCreditCard)
            val matchesBank = bankFilter.isEmpty() || t.bankName.equals(bankFilter, true)
            val matchesCard = cardFilter.isEmpty() || t.sourceLabel.equals(cardFilter, true)
            val matchesCat = categoryFilter.isEmpty() || t.category.ifBlank { "Uncategorized" }.equals(categoryFilter, true)
            val matchesMonth = monthFilter.isEmpty() || t.txnDate.startsWith(monthFilter)
            val matchesSearch = search.isBlank() ||
                t.merchant.contains(search, true) ||
                t.description.contains(search, true) ||
                t.category.contains(search, true) ||
                t.bankName.replace('_', ' ').contains(search, true) ||
                t.sourceLabel.contains(search, true)
            matchesType && matchesAcctType && matchesBank && matchesCard && matchesCat && matchesMonth && matchesSearch
        }
        when (sortBy) {
            TxnSort.DATE_DESC -> base.sortedWith(compareByDescending<FinanceTransaction> { it.txnDate }.thenByDescending { it.id })
            TxnSort.DATE_ASC -> base.sortedWith(compareBy<FinanceTransaction> { it.txnDate }.thenBy { it.id })
            TxnSort.AMT_DESC -> base.sortedByDescending { it.amount }
            TxnSort.AMT_ASC -> base.sortedBy { it.amount }
            TxnSort.MERCHANT_ASC -> base.sortedBy { it.merchant.lowercase() }
            TxnSort.CATEGORY_ASC -> base.sortedBy { it.category.lowercase() }
        }
    }

    val filteredOut = remember(filtered) { filtered.filter { it.txnType.equals("DEBIT", true) }.sumOf { it.amount } }
    val filteredIn = remember(filtered) { filtered.filter { it.txnType.equals("CREDIT", true) }.sumOf { it.amount } }
    val hasActiveFilter = search.isNotBlank() || typeFilter.isNotEmpty() || accountTypeFilter.isNotEmpty() ||
        bankFilter.isNotEmpty() || cardFilter.isNotEmpty() || categoryFilter.isNotEmpty() || monthFilter.isNotEmpty()

    val displayedCategories = remember(hasActiveFilter, filtered, categories) {
        if (!hasActiveFilter) {
            categories
        } else {
            filtered.filter { it.txnType.equals("DEBIT", true) }
                .groupBy { it.category.ifBlank { "Uncategorized" } }
                .map { (cat, list) -> CategoryTotal(cat, list.sumOf { it.amount }) }
                .sortedByDescending { it.total }
                .take(8)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (selectedSubTab == 0) "Trends & Ledger" else "Budget Tracker",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            TabRow(
                selectedTabIndex = selectedSubTab.coerceIn(0, 1),
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = GoldAccent,
            ) {
                Tab(
                    selected = selectedSubTab == 0,
                    onClick = { onSelectSubTab(0) },
                    text = { Text("Trends & Ledger", fontWeight = FontWeight.SemiBold) },
                )
                Tab(
                    selected = selectedSubTab == 1,
                    onClick = { onSelectSubTab(1) },
                    text = { Text("Budget (${budgetPlans.size})", fontWeight = FontWeight.SemiBold) },
                )
            }
        }

        if (selectedSubTab == 1) {
            BudgetScreen(
                budgetPlans = budgetPlans,
                transactions = transactions,
                syncedInsights = syncedInsights,
                modifier = Modifier.weight(1f),
            )
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(
                                    "MONTH-ON-MONTH INCOME VS SPEND",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                MonthlyCashflowLineChart(monthly)
                            }
                        }
                    }

                    if (displayedCategories.isNotEmpty()) {
                        item {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                            ) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        if (hasActiveFilter) "FILTERED SPEND CATEGORIES" else "TOP SPEND CATEGORIES",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    displayedCategories.forEach { cat ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            Text(cat.category, style = MaterialTheme.typography.bodyMedium)
                                            Text(formatINR(cat.total), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = search,
                                onValueChange = { search = it },
                                placeholder = { Text("Search merchant, description, category...") },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                trailingIcon = if (search.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { search = "" }) {
                                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                                        }
                                    }
                                } else null,
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf("" to "All", "DEBIT" to "Debit", "CREDIT" to "Credit").forEach { (id, label) ->
                                    FilterChip(
                                        selected = typeFilter == id,
                                        onClick = { typeFilter = id },
                                        label = { Text(label) },
                                    )
                                }
                                VerticalDivider(modifier = Modifier.height(24.dp).align(Alignment.CenterVertically))
                                listOf("" to "All Accounts", "CREDIT_CARD" to "Credit Cards", "BANK_ACCOUNT" to "Bank Accounts").forEach { (id, label) ->
                                    FilterChip(
                                        selected = accountTypeFilter == id,
                                        onClick = {
                                            accountTypeFilter = id
                                            cardFilter = ""
                                        },
                                        label = { Text(label) },
                                    )
                                }
                            }
                            if (availableBanks.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Bank:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FilterChip(
                                        selected = bankFilter.isEmpty(),
                                        onClick = {
                                            bankFilter = ""
                                            cardFilter = ""
                                        },
                                        label = { Text("All") },
                                    )
                                    availableBanks.forEach { b ->
                                        FilterChip(
                                            selected = bankFilter.equals(b, true),
                                            onClick = {
                                                bankFilter = if (bankFilter.equals(b, true)) "" else b
                                                cardFilter = ""
                                            },
                                            label = { Text(formatBankLabel(b)) },
                                        )
                                    }
                                }
                            }
                            if (availableCards.size > 1 && (bankFilter.isNotEmpty() || accountTypeFilter == "CREDIT_CARD")) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Card:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FilterChip(selected = cardFilter.isEmpty(), onClick = { cardFilter = "" }, label = { Text("All") })
                                    availableCards.forEach { c ->
                                        FilterChip(
                                            selected = cardFilter.equals(c, true),
                                            onClick = { cardFilter = if (cardFilter.equals(c, true)) "" else c },
                                            label = { Text(c) },
                                        )
                                    }
                                }
                            }
                            if (availableMonths.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Month:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FilterChip(selected = monthFilter.isEmpty(), onClick = { monthFilter = "" }, label = { Text("All") })
                                    availableMonths.take(24).forEach { ym ->
                                        FilterChip(selected = monthFilter == ym, onClick = { monthFilter = ym }, label = { Text(ym) })
                                    }
                                }
                            }
                            if (availableCategories.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Cat:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    FilterChip(selected = categoryFilter.isEmpty(), onClick = { categoryFilter = "" }, label = { Text("All") })
                                    availableCategories.forEach { cat ->
                                        FilterChip(
                                            selected = categoryFilter.equals(cat, true),
                                            onClick = { categoryFilter = if (categoryFilter.equals(cat, true)) "" else cat },
                                            label = { Text(cat) },
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Sort:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TxnSort.entries.forEach { opt ->
                                    FilterChip(selected = sortBy == opt, onClick = { sortBy = opt }, label = { Text(opt.label) })
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "${filtered.size} txns · Out ${formatCompactINR(filteredOut)} · In ${formatCompactINR(filteredIn)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = GoldAccent,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                if (hasActiveFilter) {
                                    TextButton(
                                        onClick = {
                                            search = ""
                                            typeFilter = ""
                                            accountTypeFilter = ""
                                            bankFilter = ""
                                            cardFilter = ""
                                            categoryFilter = ""
                                            monthFilter = ""
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("Clear")
                                    }
                                }
                            }
                        }
                    }

                    if (filtered.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("No matching transactions.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    } else {
                        items(filtered, key = { it.id }) { t ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(t.merchant, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        val acctLabel = t.sourceLabel.ifBlank { formatBankLabel(t.bankName) }
                                        Text(
                                            buildString {
                                                append(t.txnDate)
                                                append(" · ")
                                                append(t.category)
                                                if (acctLabel.isNotBlank() && acctLabel != "Other Account") {
                                                    append(" · ")
                                                    append(acctLabel)
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        "${if (t.txnType == "CREDIT") "+" else "-"}${formatINR(t.amount)}",
                                        color = if (t.txnType == "CREDIT") ProfitGreen else Rose500,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }
                    }
                }

                FloatingActionButton(
                    onClick = { showAdd = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(18.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Add Transaction")
                }
            }
        }
    }

    if (showAdd) {
        AddTransactionDialog(
            onDismiss = { showAdd = false },
            onSave = {
                onAddTransaction(it)
                showAdd = false
            },
        )
    }
}

@Composable
private fun AddTransactionDialog(
    onDismiss: () -> Unit,
    onSave: (FinanceTransaction) -> Unit,
) {
    var merchant by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(LocalDate.now().toString()) }
    var txnType by remember { mutableStateOf("DEBIT") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Transaction") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = txnType == "DEBIT", onClick = { txnType = "DEBIT" }, label = { Text("Debit") })
                    FilterChip(selected = txnType == "CREDIT", onClick = { txnType = "CREDIT" }, label = { Text("Credit") })
                }
                OutlinedTextField(value = merchant, onValueChange = { merchant = it }, label = { Text("Merchant") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = amount,
                    onValueChange = { amount = it },
                    label = { Text("Amount (₹)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(value = date, onValueChange = { date = it }, label = { Text("Date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val amt = amount.toDoubleOrNull() ?: return@Button
                    if (merchant.isNotBlank() && amt > 0.0) {
                        onSave(
                            FinanceTransaction(
                                txnDate = date.trim(),
                                merchant = merchant.trim(),
                                amount = amt,
                                txnType = txnType,
                                source = "MANUAL",
                            )
                        )
                    }
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
