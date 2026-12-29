package com.finvault.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.finvault.mobile.data.GoldHoldingSummary
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.ProfitGreen
import com.finvault.mobile.ui.theme.Rose500

private enum class GoldSort(val label: String) {
    DATE_DESC("Date ↓"),
    DATE_ASC("Date ↑"),
    VALUE_DESC("Value ↓"),
    WEIGHT_DESC("Weight ↓"),
    PNL_DESC("P&L ↓"),
}

@Composable
fun GoldScreen(
    goldHoldings: List<GoldHoldingSummary>,
    modifier: Modifier = Modifier,
) {
    var search by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf("ALL") }
    var purityFilter by remember { mutableStateOf("ALL") }
    var ownerFilter by remember { mutableStateOf("ALL") }
    var sortBy by remember { mutableStateOf(GoldSort.DATE_DESC) }

    val owners = remember(goldHoldings) {
        goldHoldings.map { it.personName.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
    }
    val purities = remember(goldHoldings) {
        listOf("24K", "22K", "18K").plus(
            goldHoldings.map { it.purity.trim().uppercase() }.filter { it.isNotEmpty() }
        ).distinct()
    }

    val filtered = remember(goldHoldings, search, typeFilter, purityFilter, ownerFilter, sortBy) {
        val base = goldHoldings.filter { g ->
            val matchesType = typeFilter == "ALL" || g.transactionType.equals(typeFilter, true)
            val matchesPurity = purityFilter == "ALL" || g.purity.equals(purityFilter, true)
            val matchesOwner = ownerFilter == "ALL" || g.personName.equals(ownerFilter, true)
            val matchesSearch = search.isBlank() ||
                g.itemDescription.contains(search, true) ||
                g.personName.contains(search, true) ||
                g.purity.contains(search, true) ||
                g.purchaseDate.contains(search, true)
            matchesType && matchesPurity && matchesOwner && matchesSearch
        }
        when (sortBy) {
            GoldSort.DATE_DESC -> base.sortedByDescending { it.purchaseDate }
            GoldSort.DATE_ASC -> base.sortedBy { it.purchaseDate }
            GoldSort.VALUE_DESC -> base.sortedByDescending { it.currentValue }
            GoldSort.WEIGHT_DESC -> base.sortedByDescending { it.purchaseWeightGrams }
            GoldSort.PNL_DESC -> base.sortedByDescending { it.profitLoss }
        }
    }

    val netGrams = filtered.sumOf {
        if (it.transactionType.equals("SELL", true)) -it.purchaseWeightGrams else it.purchaseWeightGrams
    }
    val totalCurrent = filtered.sumOf {
        if (it.transactionType.equals("BUY", true)) it.currentValue else 0.0
    }
    val buyInvested = filtered.sumOf {
        if (it.transactionType.equals("BUY", true)) it.purchaseAmount else 0.0
    }
    val totalPnl = filtered.sumOf {
        if (it.transactionType.equals("BUY", true)) it.profitLoss else 0.0
    }
    val pnlPct = if (buyInvested > 0) (totalPnl / buyInvested) * 100.0 else 0.0
    val hasActiveFilter = search.isNotBlank() || typeFilter != "ALL" || purityFilter != "ALL" || ownerFilter != "ALL"

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GoldKpiCard(
                        label = "NET WEIGHT",
                        value = "${"%.2f".format(netGrams)} g",
                        sub = "${filtered.size} entr${if (filtered.size == 1) "y" else "ies"}",
                        valueColor = GoldAccent,
                        modifier = Modifier.weight(1f),
                    )
                    GoldKpiCard(
                        label = "CURRENT VALUE",
                        value = formatINR(totalCurrent.coerceAtLeast(0.0)),
                        sub = "Buy cost ${formatINR(buyInvested.coerceAtLeast(0.0))}",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GoldKpiCard(
                        label = "TOTAL P&L",
                        value = "${if (totalPnl >= 0) "+" else ""}${formatINR(totalPnl)}",
                        sub = if (buyInvested > 0) "${"%.1f".format(pnlPct)}% return" else "No cost basis",
                        valueColor = if (totalPnl >= 0) ProfitGreen else Rose500,
                        modifier = Modifier.weight(1f),
                    )
                    GoldKpiCard(
                        label = "BUY / SELL",
                        value = "${filtered.count { it.transactionType.equals("BUY", true) }} / ${filtered.count { it.transactionType.equals("SELL", true) }}",
                        sub = if (owners.isEmpty()) "No owners" else "${owners.size} owner${if (owners.size == 1) "" else "s"}",
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Search item, owner, purity, date...") },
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
                    listOf("ALL" to "All", "BUY" to "Buy (+)", "SELL" to "Sell (−)").forEach { (id, label) ->
                        FilterChip(selected = typeFilter == id, onClick = { typeFilter = id }, label = { Text(label) })
                    }
                    VerticalDivider(modifier = Modifier.height(24.dp).align(Alignment.CenterVertically))
                    FilterChip(selected = purityFilter == "ALL", onClick = { purityFilter = "ALL" }, label = { Text("All Karat") })
                    purities.forEach { p ->
                        FilterChip(selected = purityFilter.equals(p, true), onClick = { purityFilter = p }, label = { Text(p) })
                    }
                }

                if (owners.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(selected = ownerFilter == "ALL", onClick = { ownerFilter = "ALL" }, label = { Text("All Owners") })
                        owners.forEach { o ->
                            FilterChip(selected = ownerFilter.equals(o, true), onClick = { ownerFilter = o }, label = { Text(o) })
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Sort:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    GoldSort.entries.forEach { opt ->
                        FilterChip(selected = sortBy == opt, onClick = { sortBy = opt }, label = { Text(opt.label) })
                    }
                    if (hasActiveFilter) {
                        TextButton(
                            onClick = {
                                search = ""
                                typeFilter = "ALL"
                                purityFilter = "ALL"
                                ownerFilter = "ALL"
                            }
                        ) {
                            Text("Reset")
                        }
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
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
                        Text(
                            if (goldHoldings.isEmpty()) "No Gold Inventory Synced Yet" else "No matching gold entries",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (goldHoldings.isEmpty()) {
                                "Sync with your Mac in Profile & Settings to view all gold buy/sell entries, karats, and live P&L here."
                            } else {
                                "Try clearing your search or filter chips."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(filtered, key = { "${it.id}-${it.purchaseDate}-${it.transactionType}" }) { g ->
                val isSell = g.transactionType.equals("SELL", true)
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, (if (isSell) Rose500 else GoldAccent).copy(alpha = 0.35f)),
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = (if (isSell) Rose500 else ProfitGreen).copy(alpha = 0.16f),
                                ) {
                                    Text(
                                        if (isSell) "SELL" else "BUY",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isSell) Rose500 else ProfitGreen,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = GoldAccent.copy(alpha = 0.15f),
                                ) {
                                    Text(
                                        g.purity.uppercase(),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GoldAccent,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            Text(g.purchaseDate, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    g.itemDescription.ifBlank { if (isSell) "Gold Sold" else "Gold Purchase" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "${g.personName} · ${if (isSell) "−" else "+"}${"%.3f".format(g.purchaseWeightGrams)} g",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    formatINR(if (isSell) g.purchaseAmount else g.currentValue),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (!isSell) {
                                    val pnlColor = if (g.profitLoss >= 0) ProfitGreen else Rose500
                                    Text(
                                        "${if (g.profitLoss >= 0) "+" else ""}${formatINR(g.profitLoss)} P&L",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = pnlColor,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }

                        if (!isSell && g.purchaseAmount > 0) {
                            Text(
                                "Purchase cost: ${formatINR(g.purchaseAmount)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GoldKpiCard(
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
