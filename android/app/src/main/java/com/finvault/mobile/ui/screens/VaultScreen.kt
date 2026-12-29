package com.finvault.mobile.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.finvault.mobile.data.CreditCardCycle
import com.finvault.mobile.data.Holding
import com.finvault.mobile.data.VaultSecretSummary
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.ui.theme.Emerald500
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.MaroonBright
import com.finvault.mobile.ui.theme.Rose500
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

private sealed interface VaultModalTarget {
    val label: String
    val bankName: String
    val productName: String
    val title: String

    data class Identity(
        val emailHint: String,
        val nameHint: String,
    ) : VaultModalTarget {
        override val label = "PERSONAL_IDENTITY"
        override val bankName = "ALL"
        override val productName = "IDENTITY"
        override val title = "Personal Details"
    }

    data class Card(val card: CreditCardCycle, val matchedLabel: String) : VaultModalTarget {
        override val label = matchedLabel
        override val bankName = card.bankName
        override val productName = "CREDIT_CARD"
        override val title = card.cardName
    }

    data class Bank(val holding: Holding, val matchedLabel: String) : VaultModalTarget {
        override val label = matchedLabel
        override val bankName = holding.institution
        override val productName = "BANK"
        override val title = holding.institution.ifBlank { holding.name }
    }

    data class Other(val secret: VaultSecretSummary) : VaultModalTarget {
        override val label = secret.label
        override val bankName = secret.bankName
        override val productName = secret.productName
        override val title = secret.label.replace('_', ' ')
    }
}

/**
 * Zero-RAM Vault: no master key is ever cached in memory.
 * Every card, bank account, and personal detail row provides Eye (reveal) and Edit buttons
 * matching FinVault Desktop, decrypting/encrypting strictly on-demand inside the modal
 * and zeroizing key bytes immediately in `finally`.
 */
@Composable
fun VaultScreen(
    vaultInitialized: Boolean,
    secretHeaders: List<VaultSecretSummary>,
    cards: List<CreditCardCycle>,
    bankAccounts: List<Holding>,
    emailHint: String,
    displayNameHint: String,
    statusMessage: String?,
    onDecryptSecretOnce: suspend (passphrase: String, label: String) -> Result<JSONObject?>,
    onSaveSecretOnce: suspend (passphrase: String, label: String, bankName: String, productName: String, json: JSONObject) -> Result<Unit>,
    onDeleteSecret: (Long) -> Unit,
    onOpenSettings: () -> Unit,
) {
    var modalTarget by remember { mutableStateOf<VaultModalTarget?>(null) }
    var modalEditMode by remember { mutableStateOf(false) }

    val secretLabels = remember(secretHeaders) { secretHeaders.map { it.label.uppercase() }.toSet() }
    val hasIdentity = "PERSONAL_IDENTITY" in secretLabels

    val matchedCardLabels = remember(cards, secretHeaders) {
        cards.associateWith { card -> findMatchingCardLabel(card, secretHeaders) }
    }
    val matchedBankLabels = remember(bankAccounts, secretHeaders) {
        bankAccounts.associateWith { bank -> findMatchingBankLabel(bank, secretHeaders) }
    }
    val otherSecrets = remember(secretHeaders, matchedCardLabels, matchedBankLabels) {
        val used = mutableSetOf("PERSONAL_IDENTITY")
        used += matchedCardLabels.values.map { it.uppercase() }
        used += matchedBankLabels.values.map { it.uppercase() }
        secretHeaders.filter { it.label.uppercase() !in used }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Vault", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Protected vault. Tap the eye icon to view or edit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Settings")
                }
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

        // Personal Details Card
        item {
            Text(
                "PERSONAL DETAILS",
                style = MaterialTheme.typography.labelMedium,
                color = GoldAccent,
                fontWeight = FontWeight.SemiBold,
            )
        }
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.45f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        color = MaroonBright.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Badge, contentDescription = null, tint = GoldAccent)
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            displayNameHint.ifBlank { "Personal Identity" },
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (hasIdentity) "${emailHint.ifBlank { "Synced from Mac" }} · Encrypted details saved"
                            else "Tap edit to save Name, DOB, PAN & Mobile",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasIdentity) Emerald500 else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = {
                        modalTarget = VaultModalTarget.Identity(emailHint, displayNameHint)
                        modalEditMode = false
                    }) {
                        Icon(Icons.Default.Visibility, contentDescription = "Reveal personal details", tint = GoldAccent)
                    }
                    IconButton(onClick = {
                        modalTarget = VaultModalTarget.Identity(emailHint, displayNameHint)
                        modalEditMode = true
                    }) {
                        Icon(Icons.Default.Edit, contentDescription = "Edit personal details")
                    }
                }
            }
        }

        // Credit Cards Section
        item {
            Text(
                "CREDIT CARDS (${cards.size})",
                style = MaterialTheme.typography.labelMedium,
                color = GoldAccent,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (cards.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                ) {
                    Text(
                        "No credit cards synced yet. Pair with your Mac in Settings.",
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(cards) { card ->
                val matchedLabel = matchedCardLabels[card] ?: defaultCardLabel(card)
                val hasEncrypted = matchedLabel.uppercase() in secretLabels
                MetallicCardRow(
                    card = card,
                    hasEncryptedDetails = hasEncrypted,
                    onReveal = {
                        modalTarget = VaultModalTarget.Card(card, matchedLabel)
                        modalEditMode = false
                    },
                    onEdit = {
                        modalTarget = VaultModalTarget.Card(card, matchedLabel)
                        modalEditMode = true
                    },
                )
            }
        }

        // Bank Accounts Section
        item {
            Text(
                "BANK ACCOUNTS (${bankAccounts.size})",
                style = MaterialTheme.typography.labelMedium,
                color = GoldAccent,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (bankAccounts.isEmpty()) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)),
                ) {
                    Text(
                        "No bank accounts synced yet. Pair with your Mac in Settings.",
                        modifier = Modifier.padding(14.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            items(bankAccounts, key = { it.id }) { bank ->
                val matchedLabel = matchedBankLabels[bank] ?: defaultBankLabel(bank)
                val hasEncrypted = matchedLabel.uppercase() in secretLabels
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(bank.institution.ifBlank { bank.name }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                listOfNotNull(bank.name.takeIf { it.isNotBlank() }, bank.accountRef.takeIf { it.isNotBlank() }).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "${formatINR(bank.currentValue)}${if (hasEncrypted) " · Vault saved" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = GoldAccent,
                            )
                        }
                        IconButton(onClick = {
                            modalTarget = VaultModalTarget.Bank(bank, matchedLabel)
                            modalEditMode = false
                        }) {
                            Icon(Icons.Default.Visibility, contentDescription = "Reveal bank details", tint = GoldAccent)
                        }
                        IconButton(onClick = {
                            modalTarget = VaultModalTarget.Bank(bank, matchedLabel)
                            modalEditMode = true
                        }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit bank details")
                        }
                    }
                }
            }
        }

        if (otherSecrets.isNotEmpty()) {
            item {
                Text(
                    "OTHER VAULT RECORDS (${otherSecrets.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = GoldAccent,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            items(otherSecrets, key = { it.id }) { sec ->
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
                            Text(sec.label.replace('_', ' '), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(sec.bankName.ifBlank { sec.productName }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = {
                            modalTarget = VaultModalTarget.Other(sec)
                            modalEditMode = false
                        }) {
                            Icon(Icons.Default.Visibility, contentDescription = "Reveal record", tint = GoldAccent)
                        }
                        IconButton(onClick = { onDeleteSecret(sec.id) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete record")
                        }
                    }
                }
            }
        }
    }

    modalTarget?.let { target ->
        val hasEncrypted = target.label.uppercase() in secretLabels
        VaultDetailModal(
            target = target,
            vaultInitialized = vaultInitialized,
            hasEncryptedRecord = hasEncrypted,
            startInEdit = modalEditMode,
            onDismiss = { modalTarget = null },
            onDecryptOnce = { pass -> onDecryptSecretOnce(pass, target.label) },
            onSaveOnce = { pass, obj -> onSaveSecretOnce(pass, target.label, target.bankName, target.productName, obj) },
        )
    }
}

@Composable
private fun MetallicCardRow(
    card: CreditCardCycle,
    hasEncryptedDetails: Boolean,
    onReveal: () -> Unit,
    onEdit: () -> Unit,
) {
    val last4 = extractLast4(card.cardName)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.35f)),
    ) {
        Box(
            modifier = Modifier
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF421226), Color(0xFF2B111E), Color(0xFF170B11))
                    )
                )
                .padding(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            card.bankName.replace('_', ' ').uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = GoldAccent,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                        )
                        Text(
                            card.cardName,
                            style = MaterialTheme.typography.titleMedium,
                            color = Color(0xFFF7ECE6),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Row {
                        IconButton(onClick = onReveal) {
                            Icon(Icons.Default.Visibility, contentDescription = "Reveal card details", tint = GoldAccent)
                        }
                        IconButton(onClick = onEdit) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit card details", tint = Color(0xFFF7ECE6))
                        }
                    }
                }
                Text(
                    if (last4.length == 4) "••••  ••••  ••••  $last4" else "••••  ••••  ••••  ••••",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp,
                    color = Color(0xFFF7ECE6).copy(alpha = 0.9f),
                    letterSpacing = 1.5.sp,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column {
                        Text("STATEMENT DUE", style = MaterialTheme.typography.labelSmall, color = Color(0xFFC7AAB4))
                        Text(formatINR(card.statementDue), style = MaterialTheme.typography.bodyLarge, color = Color(0xFFF7ECE6), fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            "Limit ${formatINR(card.creditLimit)} · ${"%.1f".format(card.utilizationPct)}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFC7AAB4),
                        )
                        Text(
                            if (hasEncryptedDetails) "Full details saved" else "Statement only · Tap edit",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (hasEncryptedDetails) Emerald500 else GoldAccent.copy(alpha = 0.8f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultDetailModal(
    target: VaultModalTarget,
    vaultInitialized: Boolean,
    hasEncryptedRecord: Boolean,
    startInEdit: Boolean,
    onDismiss: () -> Unit,
    onDecryptOnce: suspend (String) -> Result<JSONObject?>,
    onSaveOnce: suspend (String, JSONObject) -> Result<Unit>,
) {
    val context = LocalContext.current
    var editMode by remember(target, startInEdit) { mutableStateOf(startInEdit) }
    var passphrase by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var revealed by remember(target) { mutableStateOf<JSONObject?>(null) }
    var secondsLeft by remember { mutableIntStateOf(0) }

    // Editable fields (cleared automatically when modal closes)
    var f1 by remember { mutableStateOf("") } // fullName | cardNumber | accountNumber
    var f2 by remember { mutableStateOf("") } // dob | expiry | ifsc
    var f3 by remember { mutableStateOf("") } // pan | cvv | branch
    var f4 by remember { mutableStateOf("") } // mobile | holderName | holderName
    var f5 by remember { mutableStateOf("") } // email | cardName | bankName

    LaunchedEffect(revealed) {
        if (revealed != null) {
            secondsLeft = 30
            while (secondsLeft > 0) {
                delay(1000)
                secondsLeft--
            }
            revealed = null
        }
    }

    LaunchedEffect(target, editMode, revealed) {
        val obj = revealed
        if (editMode && obj != null) {
            when (target) {
                is VaultModalTarget.Identity -> {
                    f1 = obj.optString("fullName")
                    f2 = obj.optString("dob")
                    f3 = obj.optString("pan")
                    f4 = obj.optString("mobileNumber")
                    f5 = obj.optString("email")
                }
                is VaultModalTarget.Card -> {
                    f1 = obj.optString("cardNumber")
                    f2 = obj.optString("expiry")
                    f3 = obj.optString("cvv")
                    f4 = obj.optString("holderName")
                    f5 = obj.optString("cardName").ifBlank { target.card.cardName }
                }
                is VaultModalTarget.Bank -> {
                    f1 = obj.optString("accountNumber").ifBlank { target.holding.accountRef }
                    f2 = obj.optString("ifsc")
                    f3 = obj.optString("branch")
                    f4 = obj.optString("holderName")
                    f5 = obj.optString("bankName").ifBlank { target.holding.institution }
                }
                is VaultModalTarget.Other -> {}
            }
        } else if (editMode && obj == null) {
            if (target is VaultModalTarget.Card) f5 = target.card.cardName
            if (target is VaultModalTarget.Bank) {
                f1 = target.holding.accountRef
                f5 = target.holding.institution
            }
            if (target is VaultModalTarget.Identity) {
                f1 = target.nameHint
                f5 = target.emailHint
            }
        }
    }

    val closeAndWipe = {
        revealed = null
        passphrase = ""
        f1 = ""; f2 = ""; f3 = ""; f4 = ""; f5 = ""
        onDismiss()
    }

    val copyValue: (String, String) -> Unit = { label, value ->
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, "$label copied", Toast.LENGTH_SHORT).show()
    }

    val scope = rememberCoroutineScope()

    Dialog(onDismissRequest = closeAndWipe) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.5f)),
            color = Color(0xFF1B0C13),
        ) {
            Column(
                modifier = Modifier
                    .background(Brush.verticalGradient(listOf(Color(0xFF3E1324), Color(0xFF1A0B12))))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            target.bankName.replace('_', ' ').uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = GoldAccent,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(target.title, style = MaterialTheme.typography.titleMedium, color = Color(0xFFF7ECE6), fontWeight = FontWeight.Bold)
                    }
                    Row {
                        if (!editMode && target !is VaultModalTarget.Other) {
                            IconButton(onClick = { editMode = true; error = null }) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit", tint = GoldAccent)
                            }
                        }
                        IconButton(onClick = closeAndWipe) {
                            Icon(Icons.Default.Close, contentDescription = "Close", tint = Color(0xFFF7ECE6))
                        }
                    }
                }

                // Always-visible synced non-secret summary
                if (target is VaultModalTarget.Card) {
                    HorizontalDivider(color = GoldAccent.copy(alpha = 0.25f))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SummaryChip("LIMIT", formatINR(target.card.creditLimit))
                        SummaryChip("DUE", formatINR(target.card.statementDue))
                        SummaryChip("USED", "${"%.1f".format(target.card.utilizationPct)}%")
                        SummaryChip("PERIOD", target.card.periodYm.replace('_', '-'))
                    }
                } else if (target is VaultModalTarget.Bank) {
                    HorizontalDivider(color = GoldAccent.copy(alpha = 0.25f))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SummaryChip("ACCOUNT", target.holding.accountRef.ifBlank { "—" })
                        SummaryChip("BALANCE", formatINR(target.holding.currentValue))
                    }
                }

                // Decrypted view (no key in RAM; auto-remasks in 30s)
                if (!editMode && revealed != null) {
                    HorizontalDivider(color = GoldAccent.copy(alpha = 0.25f))
                    Text(
                        "Auto-hides in ${secondsLeft}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = Emerald500,
                    )
                    val obj = revealed!!
                    val keys = obj.keys().asSequence().toList()
                    keys.forEach { k ->
                        val v = obj.optString(k).trim()
                        if (v.isNotEmpty() && v != "null") {
                            val prettyKey = k.replace(Regex("([A-Z])"), " $1").replaceFirstChar { it.uppercase() }
                            val displayVal = if (k == "cardNumber") formatCardNum(v) else v
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(prettyKey.uppercase(), style = MaterialTheme.typography.labelSmall, color = Color(0xFFC7AAB4))
                                    Text(displayVal, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFF7ECE6), fontWeight = FontWeight.SemiBold)
                                }
                                IconButton(onClick = { copyValue(prettyKey, v) }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy $prettyKey", tint = GoldAccent, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                } else if (!editMode && !hasEncryptedRecord) {
                    Surface(
                        color = GoldAccent.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, GoldAccent.copy(alpha = 0.35f)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "Statement details synced from Mac. Full encrypted number/expiry/CVV or IFSC haven't been saved in your Vault yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFF7ECE6),
                            )
                            if (target !is VaultModalTarget.Other) {
                                Button(
                                    onClick = { editMode = true },
                                    colors = ButtonDefaults.buttonColors(containerColor = MaroonBright),
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text("Add & Encrypt Details") }
                            }
                        }
                    }
                } else {
                    // Master Passphrase prompt (for reveal OR edit)
                    if (editMode) {
                        when (target) {
                            is VaultModalTarget.Identity -> {
                                OutlinedTextField(value = f1, onValueChange = { f1 = it }, label = { Text("Full Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f2, onValueChange = { f2 = it }, label = { Text("DOB (DDMMYYYY)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f3, onValueChange = { f3 = it.uppercase() }, label = { Text("PAN") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f4, onValueChange = { f4 = it }, label = { Text("Mobile") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f5, onValueChange = { f5 = it }, label = { Text("Email") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            }
                            is VaultModalTarget.Card -> {
                                OutlinedTextField(value = f5, onValueChange = { f5 = it }, label = { Text("Card Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f1, onValueChange = { f1 = it.filter(Char::isDigit).take(19) }, label = { Text("Full Card Number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(value = f2, onValueChange = { f2 = it.take(7) }, label = { Text("Expiry (MM/YY)") }, singleLine = true, modifier = Modifier.weight(1f))
                                    OutlinedTextField(value = f3, onValueChange = { f3 = it.filter(Char::isDigit).take(4) }, label = { Text("CVV") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.weight(1f))
                                }
                                OutlinedTextField(value = f4, onValueChange = { f4 = it }, label = { Text("Name on Card") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            }
                            is VaultModalTarget.Bank -> {
                                OutlinedTextField(value = f5, onValueChange = { f5 = it }, label = { Text("Bank Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f1, onValueChange = { f1 = it }, label = { Text("Account Number") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f2, onValueChange = { f2 = it.uppercase() }, label = { Text("IFSC Code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f3, onValueChange = { f3 = it }, label = { Text("Branch") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(value = f4, onValueChange = { f4 = it }, label = { Text("Account Holder") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            }
                            is VaultModalTarget.Other -> {}
                        }
                    }

                    OutlinedTextField(
                        value = passphrase,
                        onValueChange = { passphrase = it },
                        label = {
                            Text(if (vaultInitialized) "Vault Master Passphrase" else "Create Master Passphrase (8+ chars)")
                        },
                        singleLine = true,
                        visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPass = !showPass }) {
                                Icon(if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility, contentDescription = "Toggle")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (!error.isNullOrBlank()) {
                        Text(error!!, style = MaterialTheme.typography.bodySmall, color = Rose500)
                    }

                    Button(
                        onClick = {
                            val pw = passphrase
                            error = null
                            busy = true
                            scope.launch {
                                if (editMode) {
                                    val obj = buildPayload(target, f1, f2, f3, f4, f5)
                                    val res = onSaveOnce(pw, obj)
                                    busy = false
                                    if (res.isSuccess) {
                                        passphrase = ""
                                        revealed = obj
                                        editMode = false
                                    } else {
                                        error = res.exceptionOrNull()?.message ?: "Save failed"
                                    }
                                } else {
                                    val res = onDecryptOnce(pw)
                                    busy = false
                                    if (res.isSuccess) {
                                        passphrase = ""
                                        val dec = res.getOrNull()
                                        if (dec == null) error = "No encrypted details saved yet."
                                        else revealed = dec
                                    } else {
                                        error = res.exceptionOrNull()?.message ?: "Invalid master passphrase."
                                    }
                                }
                            }
                        },
                        enabled = !busy && passphrase.length >= 8,
                        colors = ButtonDefaults.buttonColors(containerColor = MaroonBright),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (editMode) "Encrypt & Save" else "Reveal Details")
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryChip(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Color(0xFFC7AAB4), fontSize = 9.sp)
        Text(value, style = MaterialTheme.typography.bodySmall, color = Color(0xFFF7ECE6), fontWeight = FontWeight.Bold)
    }
}

private fun buildPayload(target: VaultModalTarget, f1: String, f2: String, f3: String, f4: String, f5: String): JSONObject {
    return JSONObject().apply {
        when (target) {
            is VaultModalTarget.Identity -> {
                put("fullName", f1.trim())
                put("dob", f2.replace(Regex("[^0-9]"), ""))
                put("pan", f3.trim().uppercase())
                put("mobileNumber", f4.replace(Regex("[^0-9]"), ""))
                put("email", f5.trim())
            }
            is VaultModalTarget.Card -> {
                put("bank", target.card.bankName)
                put("cardName", f5.trim().ifBlank { target.card.cardName })
                put("cardNumber", f1.trim())
                put("cardLast4", f1.filter(Char::isDigit).takeLast(4).ifBlank { extractLast4(target.card.cardName) })
                put("expiry", f2.trim())
                put("cvv", f3.trim())
                put("holderName", f4.trim())
            }
            is VaultModalTarget.Bank -> {
                put("bankName", f5.trim().ifBlank { target.holding.institution })
                put("accountNumber", f1.trim())
                put("ifsc", f2.trim().uppercase())
                put("branch", f3.trim())
                put("holderName", f4.trim())
            }
            is VaultModalTarget.Other -> {}
        }
    }
}

private fun extractLast4(name: String): String =
    Regex("(\\d{4})\\s*$").find(name)?.groupValues?.get(1) ?: ""

private fun sanitizeSeg(raw: String): String =
    raw.trim().uppercase().replace(Regex("[^A-Z0-9]+"), "_").trim('_')

private fun defaultCardLabel(card: CreditCardCycle): String {
    val last4 = extractLast4(card.cardName).ifBlank { sanitizeSeg(card.cardName).take(12) }
    return "CARD_${sanitizeSeg(card.bankName)}_$last4"
}

private fun defaultBankLabel(bank: Holding): String {
    val ref = bank.accountRef.filter(Char::isLetterOrDigit).takeLast(4).ifBlank { sanitizeSeg(bank.name).take(10) }
    return "BANK_${sanitizeSeg(bank.institution.ifBlank { bank.name })}_$ref"
}

private fun findMatchingCardLabel(card: CreditCardCycle, headers: List<VaultSecretSummary>): String {
    val expected = defaultCardLabel(card)
    val last4 = extractLast4(card.cardName)
    return headers.firstOrNull { it.label.equals(expected, true) }?.label
        ?: if (last4.length == 4) {
            headers.firstOrNull {
                it.label.uppercase().startsWith("CARD_") && it.label.endsWith("_$last4")
            }?.label ?: expected
        } else expected
}

private fun findMatchingBankLabel(bank: Holding, headers: List<VaultSecretSummary>): String {
    val expected = defaultBankLabel(bank)
    val refLast4 = bank.accountRef.filter(Char::isDigit).takeLast(4)
    return headers.firstOrNull { it.label.equals(expected, true) }?.label
        ?: if (refLast4.length == 4) {
            headers.firstOrNull {
                it.label.uppercase().startsWith("BANK_") && it.label.endsWith("_$refLast4")
            }?.label ?: expected
        } else expected
}

private fun formatCardNum(raw: String): String =
    raw.filter(Char::isDigit).chunked(4).joinToString(" ")
