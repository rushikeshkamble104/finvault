package com.finvault.mobile.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.finvault.mobile.data.VaultSecretSummary
import com.finvault.mobile.ui.theme.Amber500
import com.finvault.mobile.ui.theme.Emerald500

@Composable
fun VaultScreen(
    vaultInitialized: Boolean,
    vaultUnlocked: Boolean,
    secrets: List<VaultSecretSummary>,
    darkTheme: Boolean,
    screenshotProtection: Boolean,
    desktopUrl: String,
    desktopToken: String,
    serverUserLabel: String?,
    serverHasPin: Boolean,
    serverPinLocked: Boolean,
    statusMessage: String?,
    onToggleTheme: () -> Unit,
    onToggleScreenshotProtection: (Boolean) -> Unit,
    onInitVault: (String) -> Unit,
    onUnlockVault: (String) -> Unit,
    onLockVault: () -> Unit,
    onSaveIdentity: (String, String, String, String) -> Unit,
    onRevealSecret: (Long) -> String?,
    onDeleteSecret: (Long) -> Unit,
    onExportBundle: () -> Unit,
    onImportBundle: () -> Unit,
    onSyncDesktop: (String, String) -> Unit,
    onServerLogin: (String, String, String) -> Unit,
    onServerSignup: (String, String, String, String, String) -> Unit,
    onServerPinUnlock: (String) -> Unit,
    onServerSyncNow: () -> Unit,
    onServerLogout: () -> Unit,
) {
    var passphrase by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }

    var showIdentityForm by remember { mutableStateOf(false) }
    var fullName by remember { mutableStateOf("") }
    var dob by remember { mutableStateOf("") }
    var pan by remember { mutableStateOf("") }
    var mobile by remember { mutableStateOf("") }

    var revealedMap by remember { mutableStateOf<Map<Long, String>>(emptyMap()) }

    var urlInput by remember(desktopUrl) { mutableStateOf(desktopUrl) }
    var tokenInput by remember(desktopToken) { mutableStateOf(desktopToken) }

    var serverUrlInput by remember(desktopUrl) { mutableStateOf(desktopUrl) }
    var serverSignupMode by remember { mutableStateOf(false) }
    var serverUsername by remember { mutableStateOf("") }
    var serverDisplayName by remember { mutableStateOf("") }
    var serverPassword by remember { mutableStateOf("") }
    var serverPin by remember { mutableStateOf("") }
    var unlockPinInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Vault & Security", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "AES-256-GCM encrypted PII vault, .fvault backup, and Desktop pairing.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (!statusMessage.isNullOrBlank()) {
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

        // Vault Lock / Unlock Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, (if (vaultUnlocked) Emerald500 else Amber500).copy(alpha = 0.4f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (vaultUnlocked) Icons.Default.LockOpen else Icons.Default.Lock,
                                contentDescription = null,
                                tint = if (vaultUnlocked) Emerald500 else Amber500,
                            )
                            Text(
                                if (vaultUnlocked) "Vault Unlocked (RAM Only)"
                                else if (vaultInitialized) "Unlock Master Vault"
                                else "Create Master Passphrase",
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (vaultUnlocked) {
                            OutlinedButton(onClick = {
                                revealedMap = emptyMap()
                                onLockVault()
                            }) { Text("Lock") }
                        }
                    }

                    if (!vaultUnlocked) {
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text("Master Passphrase (8+ chars)") },
                            singleLine = true,
                            visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPass = !showPass }) {
                                    Icon(
                                        if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = "Toggle visibility",
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                if (vaultInitialized) onUnlockVault(passphrase) else onInitVault(passphrase)
                                passphrase = ""
                            },
                            enabled = passphrase.length >= 8,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (vaultInitialized) "Unlock Vault" else "Initialize & Unlock Vault")
                        }
                    } else {
                        Text(
                            "PBKDF2-HMAC-SHA256 (600,000 iterations) · Auto-locks after 15m idle or app background.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { showIdentityForm = !showIdentityForm }, modifier = Modifier.weight(1f)) {
                                Text(if (showIdentityForm) "Hide Form" else "Save Identity")
                            }
                            OutlinedButton(onClick = onExportBundle, modifier = Modifier.weight(1f)) {
                                Text("Export .fvault")
                            }
                        }
                    }
                }
            }
        }

        if (vaultUnlocked && showIdentityForm) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Encrypted Personal Identity", fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(value = fullName, onValueChange = { fullName = it }, label = { Text("Full Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = dob, onValueChange = { dob = it }, label = { Text("DOB (DDMMYYYY)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = mobile, onValueChange = { mobile = it }, label = { Text("Mobile Number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = pan, onValueChange = { pan = it.uppercase() }, label = { Text("PAN (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Button(
                            onClick = {
                                onSaveIdentity(fullName, dob, pan, mobile)
                                fullName = ""
                                dob = ""
                                pan = ""
                                mobile = ""
                                showIdentityForm = false
                            },
                            enabled = fullName.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Encrypt & Save in Vault") }
                    }
                }
            }
        }

        if (vaultUnlocked && secrets.isNotEmpty()) {
            item {
                Text(
                    "ENCRYPTED SECRETS (${secrets.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            items(secrets, key = { it.id }) { sec ->
                val revealed = revealedMap[sec.id]
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sec.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                revealed ?: sec.maskedPreview,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = {
                            revealedMap = if (revealed != null) {
                                revealedMap - sec.id
                            } else {
                                val r = onRevealSecret(sec.id)
                                if (r != null) revealedMap + (sec.id to r) else revealedMap
                            }
                        }) {
                            Icon(if (revealed != null) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Reveal secret")
                        }
                        IconButton(onClick = { onDeleteSecret(sec.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete secret")
                        }
                    }
                }
            }
        }

        // Offline .fvault Import
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Encrypted Backup Transfer (.fvault)", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Import an encrypted .fvault bundle exported from FinVault macOS or Windows. Zero plaintext leaves either device.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = onImportBundle, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Import .fvault Backup")
                    }
                }
            }
        }

        // Multi-user Server Account Login (Username / Password / PIN)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, Emerald500.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("FinVault Server Account (Optional)", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Connect to your self-hosted FinVault server (HTTPS) using username, password & optional quick PIN. Uses DB-only Minimal storage.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!serverUserLabel.isNullOrBlank()) {
                        Text(
                            "Signed in as $serverUserLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = Emerald500,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (serverPinLocked && serverHasPin) {
                            OutlinedTextField(
                                value = unlockPinInput,
                                onValueChange = { unlockPinInput = it.filter(Char::isDigit).take(8) },
                                label = { Text("Enter 4–8 Digit PIN") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(
                                onClick = {
                                    onServerPinUnlock(unlockPinInput)
                                    unlockPinInput = ""
                                },
                                enabled = unlockPinInput.length in 4..8,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Unlock With PIN") }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = onServerSyncNow, modifier = Modifier.weight(1f)) {
                                    Text("Sync From Server")
                                }
                                OutlinedButton(onClick = onServerLogout, modifier = Modifier.weight(1f)) {
                                    Text("Sign Out")
                                }
                            }
                        }
                    } else {
                        OutlinedTextField(
                            value = serverUrlInput,
                            onValueChange = { serverUrlInput = it },
                            label = { Text("Server HTTPS URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !serverSignupMode,
                                onClick = { serverSignupMode = false },
                                label = { Text("Sign In") },
                            )
                            FilterChip(
                                selected = serverSignupMode,
                                onClick = { serverSignupMode = true },
                                label = { Text("Create Account") },
                            )
                        }
                        OutlinedTextField(
                            value = serverUsername,
                            onValueChange = { serverUsername = it },
                            label = { Text("Username") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (serverSignupMode) {
                            OutlinedTextField(
                                value = serverDisplayName,
                                onValueChange = { serverDisplayName = it },
                                label = { Text("Display Name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        OutlinedTextField(
                            value = serverPassword,
                            onValueChange = { serverPassword = it },
                            label = { Text("Password (8+ chars)") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (serverSignupMode) {
                            OutlinedTextField(
                                value = serverPin,
                                onValueChange = { serverPin = it.filter(Char::isDigit).take(8) },
                                label = { Text("Quick PIN (4–8 digits, optional)") },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Button(
                            onClick = {
                                if (serverSignupMode) {
                                    onServerSignup(serverUrlInput, serverUsername, serverDisplayName, serverPassword, serverPin)
                                } else {
                                    onServerLogin(serverUrlInput, serverUsername, serverPassword)
                                }
                                serverPassword = ""
                                serverPin = ""
                            },
                            enabled = serverUsername.length >= 3 && serverPassword.length >= 8,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (serverSignupMode) "Create Account & Connect" else "Sign In & Sync")
                        }
                    }
                }
            }
        }

        // Desktop Companion Pairing
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Desktop Companion Sync (Optional)", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Use http://10.0.2.2:8085 on Android Emulator or HTTPS LAN URL on a physical phone. Non-loopback HTTP is blocked for security.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("Desktop API URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("Pairing Token (X-FinVault-Token)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = { onSyncDesktop(urlInput, tokenInput) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Sync With Desktop Now")
                    }
                }
            }
        }

        // Device Security & Appearance Settings
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Device Security & Appearance", fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Block Screenshots (FLAG_SECURE)", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Prevents screen capture & hides data in Recents",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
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
                }
            }
        }
    }
}
