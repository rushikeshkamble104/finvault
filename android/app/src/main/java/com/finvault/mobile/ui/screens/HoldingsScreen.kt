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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.finvault.mobile.data.AssetType
import com.finvault.mobile.data.GoldHoldingSummary
import com.finvault.mobile.data.Holding
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.ui.components.HoldingsBarChart
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.ProfitGreen
import com.finvault.mobile.ui.theme.Rose500

private enum class HoldingSort(val label: String) {
    VALUE_DESC("Value ↓"),
    VALUE_ASC("Value ↑"),
    INVESTED_DESC("Invested ↓"),
    NAME_ASC("Name A–Z"),
    RATE_DESC("Rate ↓"),
}

@Composable
fun HoldingsScreen(
    holdings: List<Holding>,
    goldHoldings: List<GoldHoldingSummary> = emptyList(),
    selectedSubTab: Int = 0,
    onSelectSubTab: (Int) -> Unit = {},
    onSaveHolding: (Holding) -> Unit,
    onDeleteHolding: (Long) -> Unit,
) {
    var filter by remember { mutableStateOf("ALL") }
    var search by remember { mutableStateOf("") }
    var sortBy by remember { mutableStateOf(HoldingSort.VALUE_DESC) }
    var showAdd by remember { mutableStateOf(false) }

    val visible = remember(holdings, filter, search, sortBy) {
        val base = holdings.filter { h ->
            val matchesType = filter == "ALL" || h.assetType.equals(filter, true)
            val matchesSearch = search.isBlank() ||
                h.name.contains(search, true) ||
                h.institution.contains(search, true) ||
                h.assetType.contains(search, true) ||
                h.accountRef.contains(search, true)
            matchesType && matchesSearch
        }
        when (sortBy) {
            HoldingSort.VALUE_DESC -> base.sortedByDescending { it.currentValue }
            HoldingSort.VALUE_ASC -> base.sortedBy { it.currentValue }
            HoldingSort.INVESTED_DESC -> base.sortedByDescending { it.investedValue }
            HoldingSort.NAME_ASC -> base.sortedBy { it.name.lowercase() }
            HoldingSort.RATE_DESC -> base.sortedByDescending { it.interestRate ?: -1.0 }
        }
    }
    val chartData = AssetType.entries.map { type ->
        type.name to holdings.filter { it.assetType == type.name }.sumOf { it.currentValue }
    }
    val totalFilteredValue = visible.sumOf { it.currentValue }
    val totalFilteredInvested = visible.sumOf { it.investedValue }
    val totalFilteredPnl = totalFilteredValue - totalFilteredInvested

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                if (selectedSubTab == 0) "Accounts & Holdings" else "Gold Inventory",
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
                    text = { Text("Holdings (${holdings.size})", fontWeight = FontWeight.SemiBold) },
                )
                Tab(
                    selected = selectedSubTab == 1,
                    onClick = { onSelectSubTab(1) },
                    text = { Text("Gold (${goldHoldings.size})", fontWeight = FontWeight.SemiBold) },
                )
            }
        }

        if (selectedSubTab == 1) {
            GoldScreen(goldHoldings = goldHoldings, modifier = Modifier.weight(1f))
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
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(
                                        "HOLDINGS BY CATEGORY",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "${visible.size} · ${formatINR(totalFilteredValue)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = GoldAccent,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                                HoldingsBarChart(chartData)
                            }
                        }
                    }

                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = search,
                                onValueChange = { search = it },
                                placeholder = { Text("Search bank, FD, RD, stock, fund...") },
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
                                listOf("ALL" to "All")
                                    .plus(AssetType.entries.map { it.name to it.label })
                                    .forEach { (id, label) ->
                                        FilterChip(
                                            selected = filter == id,
                                            onClick = { filter = id },
                                            label = { Text(label) },
                                        )
                                    }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Sort:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                HoldingSort.entries.forEach { opt ->
                                    FilterChip(
                                        selected = sortBy == opt,
                                        onClick = { sortBy = opt },
                                        label = { Text(opt.label) },
                                    )
                                }
                            }
                            if (visible.isNotEmpty()) {
                                Text(
                                    "${visible.size} shown · Invested ${formatINR(totalFilteredInvested)} · P&L ${if (totalFilteredPnl >= 0) "+" else ""}${formatINR(totalFilteredPnl)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (totalFilteredPnl >= 0) ProfitGreen else Rose500,
                                )
                            }
                        }
                    }

                    if (visible.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    if (holdings.isEmpty()) "No holdings yet. Sync with Mac or tap + to add one." else "No holdings match your filter.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        items(visible, key = { it.id }) { h ->
                            val pnl = h.currentValue - h.investedValue
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("${h.assetType} · ${h.institution}", style = MaterialTheme.typography.labelSmall, color = GoldAccent)
                                        Text(h.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            buildString {
                                                append("Invested ${formatINR(h.investedValue)}")
                                                h.interestRate?.let { append(" · ${"%.2f".format(it)}% p.a.") }
                                                h.maturityDate?.takeIf { it.isNotBlank() }?.let { append(" · Matures $it") }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(formatINR(h.currentValue), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        if (h.investedValue > 0 && pnl != 0.0) {
                                            Text(
                                                "${if (pnl >= 0) "+" else ""}${formatINR(pnl)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (pnl >= 0) ProfitGreen else Rose500,
                                            )
                                        }
                                        IconButton(onClick = { onDeleteHolding(h.id) }, modifier = Modifier.size(30.dp)) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete holding", modifier = Modifier.size(16.dp))
                                        }
                                    }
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
                    Icon(Icons.Default.Add, contentDescription = "Add Holding")
                }
            }
        }
    }

    if (showAdd) {
        AddHoldingDialog(
            initialType = if (filter == "ALL") "BANK" else filter,
            onDismiss = { showAdd = false },
            onSave = {
                onSaveHolding(it)
                showAdd = false
            },
        )
    }
}

@Composable
private fun AddHoldingDialog(
    initialType: String,
    onDismiss: () -> Unit,
    onSave: (Holding) -> Unit,
) {
    var assetType by remember { mutableStateOf(initialType) }
    var institution by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var invested by remember { mutableStateOf("") }
    var current by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Holding") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AssetType.entries.forEach { t ->
                        FilterChip(
                            selected = assetType == t.name,
                            onClick = { assetType = t.name },
                            label = { Text(t.name) },
                        )
                    }
                }
                OutlinedTextField(
                    value = institution,
                    onValueChange = { institution = it },
                    label = { Text("Institution") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Account / Fund / Stock Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = invested,
                    onValueChange = { invested = it },
                    label = { Text("Invested Value (₹)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = current,
                    onValueChange = { current = it },
                    label = { Text("Current Value (₹)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val curVal = current.toDoubleOrNull() ?: return@Button
                    val invVal = invested.toDoubleOrNull() ?: curVal
                    if (institution.isNotBlank() && name.isNotBlank()) {
                        onSave(
                            Holding(
                                assetType = assetType,
                                institution = institution,
                                name = name,
                                currentValue = curVal,
                                investedValue = invVal,
                            )
                        )
                    }
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
