package com.finvault.mobile

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.finvault.mobile.data.ChatMessage
import com.finvault.mobile.data.FinVaultDatabase
import com.finvault.mobile.data.NavTab
import com.finvault.mobile.sync.CompanionSyncClient
import com.finvault.mobile.ui.screens.*
import com.finvault.mobile.ui.theme.FinVaultTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private lateinit var db: FinVaultDatabase
    private var secureFlagState by mutableStateOf(true)
    private var vaultUnlockedState by mutableStateOf(false)
    private var serverHasPinState by mutableStateOf(false)
    private var serverPinLockedState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        db = FinVaultDatabase(applicationContext)
        applySecureFlag(secureFlagState)

        setContent {
            var darkTheme by remember { mutableStateOf(true) }
            var activeTab by remember { mutableStateOf(NavTab.PORTFOLIO) }
            var refreshTick by remember { mutableIntStateOf(0) }
            var statusMessage by remember { mutableStateOf<String?>(null) }
            var messages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
            var agentBusy by remember { mutableStateOf(false) }

            var desktopUrl by remember { mutableStateOf("http://10.0.2.2:8085") }
            var desktopToken by remember { mutableStateOf("") }
            var desktopPaired by remember { mutableStateOf(false) }

            var serverAccessToken by remember { mutableStateOf("") }
            var serverUserLabel by remember { mutableStateOf<String?>(null) }

            val exportLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/json")
            ) { uri ->
                if (uri != null) {
                    runCatching {
                        val json = db.exportVaultBundleJson()
                        contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
                        statusMessage = "Encrypted .fvault backup exported successfully."
                    }.onFailure {
                        statusMessage = "Export failed: ${it.message}"
                    }
                }
            }

            val importLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) {
                    runCatching {
                        val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                            ?: error("Unable to read selected file.")
                        val count = db.importVaultBundleJson(raw)
                        vaultUnlockedState = db.isVaultUnlocked()
                        refreshTick++
                        statusMessage = "Imported encrypted vault ($count secrets). Unlock with your master passphrase."
                    }.onFailure {
                        statusMessage = "Import failed: ${it.message}"
                    }
                }
            }

            val summary = remember(refreshTick) { db.computePortfolioSummary() }
            val holdings = remember(refreshTick) { db.listHoldings() }
            val cards = remember(refreshTick) { db.listCreditCardCycles() }
            val monthly = remember(refreshTick) { db.computeMonthlySeries() }
            val categories = remember(refreshTick) { db.computeTopCategories() }
            val txns = remember(refreshTick) { db.listTransactions() }
            val vaultInit = remember(refreshTick) { db.isVaultInitialized() }
            val secrets = remember(refreshTick, vaultUnlockedState) { db.listSecrets() }

            val isWide = LocalConfiguration.current.screenWidthDp >= 600

            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (darkTheme) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
            }

            FinVaultTheme(darkTheme = darkTheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val contentBody: @Composable (Modifier) -> Unit = { mod ->
                        Box(modifier = mod) {
                            when (activeTab) {
                                NavTab.PORTFOLIO -> PortfolioScreen(
                                    summary = summary,
                                    cards = cards,
                                    vaultUnlocked = vaultUnlockedState,
                                    onOpenVault = { activeTab = NavTab.VAULT },
                                    onLoadDemoData = {
                                        db.loadAnonymizedDemoData()
                                        refreshTick++
                                    },
                                )
                                NavTab.HOLDINGS -> HoldingsScreen(
                                    holdings = holdings,
                                    onSaveHolding = {
                                        db.saveHolding(it)
                                        refreshTick++
                                    },
                                    onDeleteHolding = { id ->
                                        db.deleteHolding(id)
                                        refreshTick++
                                    },
                                )
                                NavTab.TRENDS -> TrendsScreen(
                                    monthly = monthly,
                                    categories = categories,
                                    transactions = txns,
                                    onAddTransaction = {
                                        db.insertTransactionIfAbsent(it)
                                        refreshTick++
                                    },
                                )
                                NavTab.AGENT -> AgentScreen(
                                    messages = messages,
                                    busy = agentBusy,
                                    desktopPaired = desktopPaired,
                                    onAsk = { q ->
                                        messages = messages + ChatMessage(isUser = true, text = q)
                                        agentBusy = true
                                        lifecycleScope.launch {
                                            val reply = if (desktopPaired) {
                                                val (ok, ans) = withContext(Dispatchers.IO) {
                                                    CompanionSyncClient.askDesktopAgent(desktopUrl, desktopToken, q)
                                                }
                                                if (ok) ChatMessage(false, ans, "Desktop Ollama")
                                                else ChatMessage(false, db.answerOfflineQuestion(q), "Offline Analytics Fallback")
                                            } else {
                                                ChatMessage(false, db.answerOfflineQuestion(q), "Offline SQLite Analytics")
                                            }
                                            messages = messages + reply
                                            agentBusy = false
                                        }
                                    },
                                )
                                NavTab.VAULT -> VaultScreen(
                                    vaultInitialized = vaultInit,
                                    vaultUnlocked = vaultUnlockedState,
                                    secrets = secrets,
                                    darkTheme = darkTheme,
                                    screenshotProtection = secureFlagState,
                                    desktopUrl = desktopUrl,
                                    desktopToken = desktopToken,
                                    serverUserLabel = serverUserLabel,
                                    serverHasPin = serverHasPinState,
                                    serverPinLocked = serverPinLockedState,
                                    statusMessage = statusMessage,
                                    onToggleTheme = { darkTheme = !darkTheme },
                                    onToggleScreenshotProtection = { enabled ->
                                        secureFlagState = enabled
                                        applySecureFlag(enabled)
                                    },
                                    onInitVault = { pass ->
                                        lifecycleScope.launch {
                                            runCatching {
                                                withContext(Dispatchers.IO) { db.initializeVault(pass) }
                                                vaultUnlockedState = true
                                                refreshTick++
                                                statusMessage = "Vault initialized with AES-256-GCM (600,000 PBKDF2 iterations)."
                                            }.onFailure {
                                                statusMessage = it.message ?: "Unable to initialize vault."
                                            }
                                        }
                                    },
                                    onUnlockVault = { pass ->
                                        lifecycleScope.launch {
                                            runCatching {
                                                val ok = withContext(Dispatchers.IO) { db.unlockVault(pass) }
                                                vaultUnlockedState = ok
                                                refreshTick++
                                                statusMessage = if (ok) "Vault unlocked in RAM." else "Invalid master passphrase."
                                            }.onFailure {
                                                statusMessage = it.message ?: "Unlock blocked."
                                            }
                                        }
                                    },
                                    onLockVault = {
                                        db.lockVault()
                                        vaultUnlockedState = false
                                        refreshTick++
                                        statusMessage = "Vault locked & key zeroized from memory."
                                    },
                                    onSaveIdentity = { name, dob, pan, mob ->
                                        runCatching {
                                            val obj = JSONObject().apply {
                                                put("fullName", name.trim())
                                                put("dob", dob.replace(Regex("[^0-9]"), ""))
                                                put("pan", pan.trim().uppercase())
                                                put("mobileNumber", mob.replace(Regex("[^0-9]"), ""))
                                            }
                                            db.upsertSecret("PERSONAL_IDENTITY", "ALL", "IDENTITY", obj)
                                            refreshTick++
                                            statusMessage = "Identity encrypted and stored locally."
                                        }.onFailure {
                                            statusMessage = it.message ?: "Save failed."
                                        }
                                    },
                                    onRevealSecret = { id ->
                                        runCatching { db.revealSecret(id)?.toString(2) }.getOrNull()
                                    },
                                    onDeleteSecret = { id ->
                                        db.deleteSecret(id)
                                        refreshTick++
                                    },
                                    onExportBundle = { exportLauncher.launch("finvault-backup.fvault") },
                                    onImportBundle = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                                    onSyncDesktop = { url, token ->
                                        desktopUrl = url.trim()
                                        desktopToken = token.trim()
                                        lifecycleScope.launch {
                                            val res = withContext(Dispatchers.IO) {
                                                CompanionSyncClient.fetchSnapshot(desktopUrl, desktopToken)
                                            }
                                            if (res.ok && res.snapshot != null) {
                                                db.replaceFromCompanionSnapshot(res.snapshot)
                                                desktopPaired = true
                                                refreshTick++
                                            }
                                            statusMessage = res.message
                                        }
                                    },
                                    onServerLogin = { url, username, password ->
                                        desktopUrl = url.trim()
                                        lifecycleScope.launch {
                                            val session = withContext(Dispatchers.IO) {
                                                CompanionSyncClient.serverLogin(desktopUrl, username, password)
                                            }
                                            if (session.ok) {
                                                serverAccessToken = session.accessToken
                                                serverUserLabel = "${session.displayName} (@${session.username})"
                                                serverHasPinState = session.hasPin
                                                serverPinLockedState = false
                                                val snap = withContext(Dispatchers.IO) {
                                                    CompanionSyncClient.fetchSnapshot(desktopUrl, serverAccessToken, isBearerSession = true)
                                                }
                                                if (snap.ok && snap.snapshot != null) {
                                                    db.replaceFromCompanionSnapshot(snap.snapshot)
                                                    desktopPaired = true
                                                    refreshTick++
                                                }
                                                statusMessage = "${session.message} ${snap.message}"
                                            } else {
                                                statusMessage = session.message
                                            }
                                        }
                                    },
                                    onServerSignup = { url, username, displayName, password, pin ->
                                        desktopUrl = url.trim()
                                        lifecycleScope.launch {
                                            val session = withContext(Dispatchers.IO) {
                                                CompanionSyncClient.serverSignup(desktopUrl, username, displayName, password, pin)
                                            }
                                            if (session.ok) {
                                                serverAccessToken = session.accessToken
                                                serverUserLabel = "${session.displayName} (@${session.username})"
                                                serverHasPinState = session.hasPin
                                                serverPinLockedState = false
                                            }
                                            statusMessage = session.message
                                        }
                                    },
                                    onServerPinUnlock = { pin ->
                                        lifecycleScope.launch {
                                            val (ok, msg) = withContext(Dispatchers.IO) {
                                                CompanionSyncClient.serverPinUnlock(desktopUrl, serverAccessToken, pin)
                                            }
                                            if (ok) serverPinLockedState = false
                                            statusMessage = msg
                                        }
                                    },
                                    onServerSyncNow = {
                                        lifecycleScope.launch {
                                            val snap = withContext(Dispatchers.IO) {
                                                CompanionSyncClient.fetchSnapshot(desktopUrl, serverAccessToken, isBearerSession = true)
                                            }
                                            if (snap.ok && snap.snapshot != null) {
                                                db.replaceFromCompanionSnapshot(snap.snapshot)
                                                refreshTick++
                                            }
                                            statusMessage = snap.message
                                        }
                                    },
                                    onServerLogout = {
                                        serverAccessToken = ""
                                        serverUserLabel = null
                                        serverHasPinState = false
                                        serverPinLockedState = false
                                        desktopPaired = false
                                        statusMessage = "Signed out of server."
                                    },
                                )
                            }
                        }
                    }

                    if (isWide) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .windowInsetsPadding(WindowInsets.safeDrawing),
                        ) {
                            NavigationRail {
                                Spacer(Modifier.height(12.dp))
                                NavTab.entries.forEach { tab ->
                                    NavigationRailItem(
                                        selected = activeTab == tab,
                                        onClick = { activeTab = tab },
                                        icon = { Icon(tabIcon(tab), contentDescription = tab.label) },
                                        label = { Text(tab.label) },
                                    )
                                }
                            }
                            contentBody(Modifier.weight(1f).fillMaxHeight())
                        }
                    } else {
                        Scaffold(
                            contentWindowInsets = WindowInsets.safeDrawing,
                            bottomBar = {
                                NavigationBar {
                                    NavTab.entries.forEach { tab ->
                                        NavigationBarItem(
                                            selected = activeTab == tab,
                                            onClick = { activeTab = tab },
                                            icon = { Icon(tabIcon(tab), contentDescription = tab.label) },
                                            label = { Text(tab.label) },
                                        )
                                    }
                                }
                            },
                        ) { innerPadding ->
                            contentBody(Modifier.fillMaxSize().padding(innerPadding))
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Auto-lock vault in memory whenever the app moves to the background
        if (::db.isInitialized && db.isVaultUnlocked()) {
            db.lockVault()
            vaultUnlockedState = false
        }
        if (serverHasPinState) {
            serverPinLockedState = true
        }
    }

    private fun applySecureFlag(enabled: Boolean) {
        if (enabled) {
            window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    private fun tabIcon(tab: NavTab) = when (tab) {
        NavTab.PORTFOLIO -> Icons.Default.PieChart
        NavTab.HOLDINGS -> Icons.Default.AccountBalance
        NavTab.TRENDS -> Icons.AutoMirrored.Filled.TrendingUp
        NavTab.AGENT -> Icons.Default.SmartToy
        NavTab.VAULT -> Icons.Default.Security
    }
}
