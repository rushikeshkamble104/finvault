package com.finvault.mobile.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.finvault.mobile.ui.theme.AppPalette
import com.finvault.mobile.ui.theme.Emerald500
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.MaroonBright
import com.finvault.mobile.ui.theme.Rose500
import com.finvault.mobile.update.AppUpdater

@Composable
fun ProfileSettingsScreen(
    displayName: String,
    email: String,
    darkTheme: Boolean,
    appPalette: AppPalette,
    updateState: AppUpdater.UpdateState,
    hasUpdateToken: Boolean,
    screenshotProtection: Boolean,
    devicePinEnabled: Boolean,
    devicePinSyncedFromMac: Boolean,
    diyPinEnabled: Boolean,
    pairedLanSummary: String?,
    lastSyncedAt: String,
    defaultLanIp: String,
    defaultLanPort: Int,
    pairBusy: Boolean,
    pairStatusMessage: String?,
    pairStatusIsError: Boolean,
    statusMessage: String?,
    onBack: () -> Unit,
    onToggleTheme: () -> Unit,
    onSelectPalette: (AppPalette) -> Unit,
    onCheckUpdates: () -> Unit,
    onInstallUpdate: () -> Unit,
    onOpenReleases: () -> Unit,
    onSaveUpdateToken: (String) -> Unit,
    onToggleScreenshotProtection: (Boolean) -> Unit,
    onSetDevicePin: (String) -> Unit,
    onLockDevicePin: () -> Unit,
    onClearDevicePin: () -> Unit,
    onPairOverWifi: (String, Int, String) -> Unit,
    onSyncPairedWifi: () -> Unit,
    onUnpairWifi: () -> Unit,
    onExportBundle: () -> Unit,
    onImportBundle: () -> Unit,
    onOpenWebPortal: () -> Unit,
) {
    var newDevicePin by remember { mutableStateOf("") }
    var lanIpInput by remember(defaultLanIp) { mutableStateOf(defaultLanIp) }
    var lanPortInput by remember(defaultLanPort) { mutableStateOf(defaultLanPort.toString()) }
    var pairCodeInput by remember { mutableStateOf("") }
    var tokenOpen by remember { mutableStateOf(false) }
    var tokenDraft by remember { mutableStateOf("") }

    val initial = displayName.ifBlank { email }.firstOrNull()?.uppercaseChar()?.toString() ?: "F"

    BackHandler(onBack = onBack)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Column {
                    Text("Profile & Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Account, Mac Wi-Fi sync, Quick PIN & security preferences.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // User Profile Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(MaroonBright),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(initial, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = GoldAccent)
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            displayName.ifBlank { if (email.isNotBlank()) email.substringBefore('@') else "FinVault User" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            email.ifBlank { "Pair with Mac to load profile" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            if (!pairedLanSummary.isNullOrBlank()) {
                                val syncPart = if (lastSyncedAt.isNotBlank()) " · Synced ${lastSyncedAt.take(16).replace('T', ' ')}" else ""
                                "Connected to Mac$syncPart"
                            } else {
                                "Not connected to Mac yet"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (!pairedLanSummary.isNullOrBlank()) Emerald500 else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (!statusMessage.isNullOrBlank() && statusMessage != pairStatusMessage) {
            item {
                Surface(
                    color = Emerald500.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, Emerald500.copy(alpha = 0.35f)),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(statusMessage, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Mac Wi-Fi Sync Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.5f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Mac Wi-Fi Sync", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Syncs your portfolio, cards, bank accounts, gold, budget, vault, and Quick PIN over Wi-Fi.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!pairedLanSummary.isNullOrBlank()) {
                        Surface(
                            color = Emerald500.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, Emerald500.copy(alpha = 0.35f)),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Emerald500, modifier = Modifier.size(16.dp))
                                    Text("Connected to Mac ($pairedLanSummary)", style = MaterialTheme.typography.bodySmall, color = Emerald500, fontWeight = FontWeight.Bold)
                                }
                                if (lastSyncedAt.isNotBlank()) {
                                    Text(
                                        "Last synced ${lastSyncedAt.take(16).replace('T', ' ')}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onSyncPairedWifi,
                                enabled = !pairBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = MaroonBright),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (pairBusy) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                } else {
                                    Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                                }
                                Spacer(Modifier.width(6.dp))
                                Text(if (pairBusy) "Syncing…" else "Sync Now")
                            }
                            OutlinedButton(onClick = onUnpairWifi, enabled = !pairBusy) { Text("Disconnect") }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = lanIpInput,
                                onValueChange = { lanIpInput = it },
                                label = { Text("Mac Wi-Fi IP") },
                                singleLine = true,
                                modifier = Modifier.weight(1.7f),
                            )
                            OutlinedTextField(
                                value = lanPortInput,
                                onValueChange = { lanPortInput = it.filter(Char::isDigit).take(5) },
                                label = { Text("Port") },
                                singleLine = true,
                                modifier = Modifier.weight(0.8f),
                            )
                        }
                        OutlinedTextField(
                            value = pairCodeInput,
                            onValueChange = { pairCodeInput = it.filter(Char::isDigit).take(6) },
                            label = { Text("6-Digit Pairing Code") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                onPairOverWifi(lanIpInput.trim(), lanPortInput.toIntOrNull() ?: 8086, pairCodeInput)
                                pairCodeInput = ""
                            },
                            enabled = !pairBusy && lanIpInput.isNotBlank() && pairCodeInput.length == 6,
                            colors = ButtonDefaults.buttonColors(containerColor = MaroonBright),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (pairBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            } else {
                                Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(if (pairBusy) "Connecting…" else "Pair & Sync Over Wi-Fi")
                        }
                    }
                    if (!pairStatusMessage.isNullOrBlank()) {
                        Surface(
                            color = (if (pairStatusIsError) Rose500 else Emerald500).copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, (if (pairStatusIsError) Rose500 else Emerald500).copy(alpha = 0.45f)),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                pairStatusMessage,
                                modifier = Modifier.padding(10.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (pairStatusIsError) Rose500 else Emerald500,
                            )
                        }
                    }
                }
            }
        }

        // Quick PIN Access Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Quick PIN Lock", fontWeight = FontWeight.SemiBold)
                    val pinStatus = when {
                        devicePinEnabled && devicePinSyncedFromMac -> "Active (synced from Mac)"
                        devicePinEnabled -> "Active (set on this device)"
                        else -> "Not set — sync with Mac or set below"
                    }
                    Text(
                        "FinVault PIN: $pinStatus · DIY Tools PIN: ${if (diyPinEnabled) "Active" else "Set inside DIY Tools"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (devicePinEnabled) Emerald500 else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = newDevicePin,
                        onValueChange = { newDevicePin = it.filter(Char::isDigit).take(8) },
                        label = { Text(if (devicePinEnabled) "Change PIN (4–8 digits)" else "Set PIN (4–8 digits)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onSetDevicePin(newDevicePin)
                                newDevicePin = ""
                            },
                            enabled = newDevicePin.length in 4..8,
                            colors = ButtonDefaults.buttonColors(containerColor = MaroonBright),
                            modifier = Modifier.weight(1f),
                        ) { Text(if (devicePinEnabled) "Update PIN" else "Enable PIN") }
                        if (devicePinEnabled) {
                            OutlinedButton(onClick = onLockDevicePin) { Text("Lock Now") }
                            TextButton(onClick = onClearDevicePin) { Text("Clear") }
                        }
                    }
                }
            }
        }

        // App Updates Card
        item {
            val updBusy = updateState.status == AppUpdater.Status.CHECKING ||
                updateState.status == AppUpdater.Status.DOWNLOADING ||
                updateState.status == AppUpdater.Status.VERIFYING ||
                updateState.status == AppUpdater.Status.INSTALLING
            val updColor = when (updateState.status) {
                AppUpdater.Status.ERROR -> Rose500
                AppUpdater.Status.UP_TO_DATE -> Emerald500
                else -> GoldAccent
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("App Updates", fontWeight = FontWeight.SemiBold)
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = GoldAccent.copy(alpha = 0.16f),
                        ) {
                            Text(
                                "v${updateState.currentVersion}",
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = GoldAccent,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onCheckUpdates,
                            enabled = !updBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (updateState.status == AppUpdater.Status.CHECKING) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            } else {
                                Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("Check for Updates")
                        }
                        if (updateState.status == AppUpdater.Status.AVAILABLE) {
                            OutlinedButton(onClick = onInstallUpdate, enabled = !updBusy) {
                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Update")
                            }
                        }
                    }
                    if (updateState.status == AppUpdater.Status.DOWNLOADING || updateState.status == AppUpdater.Status.VERIFYING) {
                        LinearProgressIndicator(
                            progress = { (updateState.progressPct / 100f).coerceIn(0.02f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (updateState.message.isNotBlank()) {
                        Surface(
                            color = updColor.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, updColor.copy(alpha = 0.45f)),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(updateState.message, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall, color = updColor)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { tokenOpen = !tokenOpen }) {
                            Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (hasUpdateToken) "Token (Saved)" else "Private Repo Token", style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = onOpenReleases) {
                            Text("Releases ↗", style = MaterialTheme.typography.labelSmall, color = GoldAccent)
                        }
                    }
                    if (tokenOpen) {
                        OutlinedTextField(
                            value = tokenDraft,
                            onValueChange = { tokenDraft = it },
                            label = { Text("GitHub read-only token") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onSaveUpdateToken(tokenDraft)
                                    tokenDraft = ""
                                    tokenOpen = false
                                },
                                enabled = tokenDraft.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            ) { Text("Save Token") }
                            if (hasUpdateToken) {
                                OutlinedButton(onClick = {
                                    onSaveUpdateToken("")
                                    tokenDraft = ""
                                }) { Text("Clear") }
                            }
                        }
                    }
                }
            }
        }

        // Security, Backups & Preferences Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Security & Preferences", fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Block Screenshots", style = MaterialTheme.typography.bodyMedium)
                            Text("Hides sensitive balances in Recents", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = screenshotProtection, onCheckedChange = onToggleScreenshotProtection)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Dark Theme", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = darkTheme, onCheckedChange = { onToggleTheme() })
                    }
                    Text("Theme Color", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        AppPalette.entries.forEach { pal ->
                            val selected = pal == appPalette
                            Surface(
                                onClick = { onSelectPalette(pal) },
                                shape = RoundedCornerShape(999.dp),
                                color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) GoldAccent else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                                ),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        modifier = Modifier.size(14.dp).clip(CircleShape).background(Color(pal.swatchHex)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        if (selected) {
                                            Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(10.dp))
                                        }
                                    }
                                    Text(pal.label.substringBefore(' '), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onExportBundle, modifier = Modifier.weight(1f)) { Text("Export Backup") }
                        OutlinedButton(onClick = onImportBundle, modifier = Modifier.weight(1f)) { Text("Import Backup") }
                    }
                    OutlinedButton(onClick = onOpenWebPortal, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open Web Portal / DIY Tools")
                    }
                }
            }
        }
    }
}
