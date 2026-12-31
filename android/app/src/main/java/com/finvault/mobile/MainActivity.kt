package com.finvault.mobile

import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.finvault.mobile.data.FinVaultDatabase
import com.finvault.mobile.data.NavTab
import com.finvault.mobile.security.DeviceSecurityStore
import com.finvault.mobile.sync.LanSyncClient
import com.finvault.mobile.ui.components.PinGateOverlay
import com.finvault.mobile.ui.screens.*
import com.finvault.mobile.ui.theme.AppPalette
import com.finvault.mobile.ui.theme.FinVaultTheme
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.MaroonBright
import com.finvault.mobile.ui.theme.ProfitGreen
import com.finvault.mobile.update.AppUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private lateinit var db: FinVaultDatabase
    private lateinit var securityStore: DeviceSecurityStore
    private var secureFlagState by mutableStateOf(true)
    private var vaultUnlockedState by mutableStateOf(false)
    private var devicePinLockedState by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        db = FinVaultDatabase(applicationContext)
        securityStore = DeviceSecurityStore(applicationContext)
        devicePinLockedState = securityStore.isPinConfigured(DeviceSecurityStore.SCOPE_FINVAULT)
        applySecureFlag(secureFlagState)

        setContent {
            val prefs = remember { getSharedPreferences("finvault_prefs", MODE_PRIVATE) }
            var darkTheme by remember { mutableStateOf(prefs.getBoolean("dark_theme", true)) }
            var appPalette by remember { mutableStateOf(AppPalette.fromId(prefs.getString("app_palette", "maroon"))) }
            var updateState by remember { mutableStateOf(AppUpdater.UpdateState()) }
            var activeTab by remember { mutableStateOf(NavTab.PORTFOLIO) }
            var holdingsSubTab by remember { mutableIntStateOf(0) }
            var trendsSubTab by remember { mutableIntStateOf(0) }
            var showSettings by remember { mutableStateOf(false) }
            var showWebPortal by remember { mutableStateOf(false) }
            var refreshTick by remember { mutableIntStateOf(0) }
            var statusMessage by remember { mutableStateOf<String?>(null) }
            var pairStatusMessage by remember { mutableStateOf<String?>(null) }
            var pairStatusIsError by remember { mutableStateOf(false) }
            var pairBusy by remember { mutableStateOf(false) }
            var pinErrorMessage by remember { mutableStateOf<String?>(null) }
            var pendingPairAction by remember { mutableStateOf<(() -> Unit)?>(null) }

            var portalUrl by remember { mutableStateOf(prefs.getString("portal_url", "http://127.0.0.1:5173") ?: "http://127.0.0.1:5173") }

            val localNetPerm = "android.permission.ACCESS_LOCAL_NETWORK"
            val localNetLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                val action = pendingPairAction
                pendingPairAction = null
                if (granted) {
                    action?.invoke()
                } else {
                    pairStatusIsError = true
                    pairStatusMessage = "Allow Nearby Devices / Local Network permission in Android Settings to connect to your Mac over Wi-Fi."
                    statusMessage = pairStatusMessage
                }
            }

            fun runWithLocalNetworkPermission(action: () -> Unit) {
                if (Build.VERSION.SDK_INT >= 37 &&
                    ContextCompat.checkSelfPermission(applicationContext, localNetPerm) != PackageManager.PERMISSION_GRANTED
                ) {
                    pendingPairAction = action
                    localNetLauncher.launch(localNetPerm)
                } else {
                    action()
                }
            }

            fun applySyncedSnapshot(snapshot: JSONObject): String {
                db.replaceFromCompanionSnapshot(snapshot)
                var vaultNote = ""
                snapshot.optJSONObject("vaultBundle")?.let { bundle ->
                    val count = runCatching { db.importSyncedVaultBundle(bundle) }.getOrDefault(-1)
                    if (count >= 0) {
                        vaultUnlockedState = db.isVaultUnlocked()
                        vaultNote += " · Vault ($count secret${if (count == 1) "" else "s"})"
                    }
                }
                snapshot.optJSONObject("pinVerifier")?.let { pv ->
                    val ok = securityStore.importPinVerifier(
                        DeviceSecurityStore.SCOPE_FINVAULT,
                        pv.optString("hashB64"),
                        pv.optString("saltB64"),
                        pv.optInt("iterations", 0),
                    )
                    if (ok) vaultNote += " · PIN synced"
                }
                snapshot.optJSONObject("account")?.let { acct ->
                    val email = acct.optString("email").ifBlank { acct.optString("username") }
                    val name = acct.optString("displayName")
                    if (email.isNotBlank()) {
                        securityStore.saveRememberedUser(DeviceSecurityStore.SCOPE_FINVAULT, email, name)
                    }
                }
                return vaultNote
            }

            val exportLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.CreateDocument("application/json")
            ) { uri ->
                if (uri != null) {
                    runCatching {
                        val json = db.exportVaultBundleJson()
                        contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
                        statusMessage = "Encrypted backup exported."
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
            val bankAccounts = remember(refreshTick, holdings) { holdings.filter { it.assetType.equals("BANK", true) } }
            val cards = remember(refreshTick) { db.listCreditCardCycles() }
            val goldHoldings = remember(refreshTick) { db.listGoldHoldings() }
            val budgetPlans = remember(refreshTick) { db.listBudgetPlans() }
            val syncedInsights = remember(refreshTick) { db.loadSyncedInsights() }
            val syncMeta = remember(refreshTick) { db.getLastSyncMeta() }
            val monthly = remember(refreshTick) { db.computeMonthlySeries() }
            val categories = remember(refreshTick) { db.computeTopCategories() }
            val txns = remember(refreshTick) { db.listTransactions() }
            val vaultInit = remember(refreshTick) { db.isVaultInitialized() }
            val secretHeaders = remember(refreshTick) { db.listSecretHeaders() }
            val devicePinEnabled = remember(refreshTick) {
                securityStore.isPinConfigured(DeviceSecurityStore.SCOPE_FINVAULT)
            }
            val devicePinSyncedFromMac = remember(refreshTick) {
                securityStore.isPinSyncedFromMac(DeviceSecurityStore.SCOPE_FINVAULT)
            }
            val diyPinEnabled = remember(refreshTick) {
                securityStore.isPinConfigured(DeviceSecurityStore.SCOPE_DIY)
            }
            val pairedCfg = remember(refreshTick) { securityStore.loadPairedDevice() }
            val rememberedEmail = remember(refreshTick, syncMeta.accountEmail) {
                syncMeta.accountEmail.ifBlank { securityStore.getRememberedUser(DeviceSecurityStore.SCOPE_FINVAULT) }
            }
            val rememberedDisplayName = remember(refreshTick, syncMeta.accountDisplayName) {
                syncMeta.accountDisplayName.ifBlank { securityStore.getRememberedDisplayName(DeviceSecurityStore.SCOPE_FINVAULT) }
            }
            val avatarInitial = rememberedDisplayName.ifBlank { rememberedEmail }.firstOrNull()?.uppercaseChar()?.toString() ?: "F"

            val triggerSyncNow: () -> Unit = {
                val cfg = securityStore.loadPairedDevice()
                if (cfg == null) {
                    showSettings = true
                } else {
                    runWithLocalNetworkPermission {
                        pairBusy = true
                        pairStatusIsError = false
                        pairStatusMessage = "Syncing with Mac…"
                        lifecycleScope.launch {
                            val res = withContext(Dispatchers.IO) {
                                LanSyncClient.syncOverWifi(cfg.lanIp, cfg.lanPort, cfg.deviceId, cfg.deviceKeyB64)
                            }
                            pairBusy = false
                            pairStatusIsError = !res.ok
                            if (res.ok && res.snapshot != null) {
                                val extra = applySyncedSnapshot(res.snapshot)
                                pairStatusMessage = "Synced cleanly$extra."
                                refreshTick++
                            } else {
                                pairStatusMessage = res.message
                            }
                            statusMessage = pairStatusMessage
                        }
                    }
                }
            }

            val isWide = LocalConfiguration.current.screenWidthDp >= 600

            LaunchedEffect(darkTheme) {
                enableEdgeToEdge(
                    statusBarStyle = if (darkTheme) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                    navigationBarStyle = if (darkTheme) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                )
            }

            val hasUpdateToken = remember(refreshTick) { securityStore.hasUpdateToken() }

            FinVaultTheme(darkTheme = darkTheme, palette = appPalette) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (devicePinLockedState && devicePinEnabled) {
                        PinGateOverlay(
                            rememberedUser = rememberedEmail,
                            lockoutSeconds = securityStore.pinLockoutSecondsRemaining(DeviceSecurityStore.SCOPE_FINVAULT),
                            errorMessage = pinErrorMessage,
                            onVerifyPin = { candidate ->
                                when (securityStore.verifyPin(DeviceSecurityStore.SCOPE_FINVAULT, candidate)) {
                                    1 -> {
                                        devicePinLockedState = false
                                        pinErrorMessage = null
                                        refreshTick++
                                    }
                                    -1 -> pinErrorMessage = "Too many attempts. Locked for 60s."
                                    else -> pinErrorMessage = "Incorrect PIN. Try again."
                                }
                            },
                            onUsePasswordOrClear = {
                                devicePinLockedState = false
                                showSettings = true
                            },
                        )
                    } else if (showWebPortal) {
                        Box(
                            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                        ) {
                            FullPortalScreen(
                                portalUrl = portalUrl,
                                securityStore = securityStore,
                                onSavePortalUrl = { next ->
                                    portalUrl = next
                                    prefs.edit().putString("portal_url", next).apply()
                                },
                                onSwitchToOfflineVault = {
                                    showWebPortal = false
                                    refreshTick++
                                },
                                onLockPinNow = {
                                    pinErrorMessage = null
                                    devicePinLockedState = true
                                },
                            )
                        }
                    } else if (showSettings) {
                        Box(
                            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                        ) {
                            ProfileSettingsScreen(
                                displayName = rememberedDisplayName,
                                email = rememberedEmail,
                                darkTheme = darkTheme,
                                appPalette = appPalette,
                                updateState = updateState,
                                hasUpdateToken = hasUpdateToken,
                                screenshotProtection = secureFlagState,
                                devicePinEnabled = devicePinEnabled,
                                devicePinSyncedFromMac = devicePinSyncedFromMac,
                                diyPinEnabled = diyPinEnabled,
                                pairedLanSummary = pairedCfg?.let { "${it.lanIp}:${it.lanPort}" },
                                lastSyncedAt = syncMeta.lastSyncedAt,
                                defaultLanIp = securityStore.getLastLanIp(),
                                defaultLanPort = securityStore.getLastLanPort(),
                                pairBusy = pairBusy,
                                pairStatusMessage = pairStatusMessage,
                                pairStatusIsError = pairStatusIsError,
                                statusMessage = statusMessage,
                                onBack = { showSettings = false },
                                onToggleTheme = {
                                    darkTheme = !darkTheme
                                    prefs.edit().putBoolean("dark_theme", darkTheme).apply()
                                },
                                onSelectPalette = { next ->
                                    appPalette = next
                                    prefs.edit().putString("app_palette", next.id).apply()
                                },
                                onCheckUpdates = {
                                    updateState = updateState.copy(status = AppUpdater.Status.CHECKING, message = "Checking GitHub Releases…")
                                    lifecycleScope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            AppUpdater.checkForUpdates(securityStore.getUpdateToken())
                                        }
                                        updateState = res
                                    }
                                },
                                onInstallUpdate = {
                                    val snapshot = updateState
                                    updateState = snapshot.copy(status = AppUpdater.Status.DOWNLOADING, progressPct = 0, message = "Downloading ${snapshot.assetName}…")
                                    lifecycleScope.launch {
                                        val dl = withContext(Dispatchers.IO) {
                                            AppUpdater.downloadAndVerifyApk(applicationContext, snapshot, securityStore.getUpdateToken()) { pct ->
                                                runOnUiThread {
                                                    updateState = updateState.copy(
                                                        status = AppUpdater.Status.DOWNLOADING,
                                                        progressPct = pct,
                                                        message = "Downloading ${snapshot.assetName} ($pct%)…",
                                                    )
                                                }
                                            }
                                        }
                                        dl.onSuccess { apk ->
                                            val err = AppUpdater.promptInstallApk(this@MainActivity, apk)
                                            updateState = if (err != null) {
                                                snapshot.copy(status = AppUpdater.Status.AVAILABLE, message = err)
                                            } else {
                                                snapshot.copy(status = AppUpdater.Status.INSTALLING, progressPct = 100, message = "Opening Android installer…")
                                            }
                                        }.onFailure { ex ->
                                            updateState = snapshot.copy(status = AppUpdater.Status.ERROR, message = ex.message ?: "Download failed.")
                                        }
                                    }
                                },
                                onOpenReleases = { AppUpdater.openReleasesInBrowser(this@MainActivity, updateState.releaseUrl) },
                                onSaveUpdateToken = { raw ->
                                    securityStore.setUpdateToken(raw)
                                    updateState = updateState.copy(
                                        status = if (updateState.status == AppUpdater.Status.ERROR) AppUpdater.Status.IDLE else updateState.status,
                                        message = if (raw.isBlank()) "Saved GitHub token cleared." else "Read-only GitHub token saved securely.",
                                    )
                                    refreshTick++
                                },
                                onToggleScreenshotProtection = { enabled ->
                                    secureFlagState = enabled
                                    applySecureFlag(enabled)
                                },
                                onSetDevicePin = { newPin ->
                                    val ok = securityStore.setPin(DeviceSecurityStore.SCOPE_FINVAULT, newPin)
                                    statusMessage = if (ok) "Quick PIN updated locally." else "Enter 4–8 digits."
                                    refreshTick++
                                },
                                onLockDevicePin = {
                                    pinErrorMessage = null
                                    devicePinLockedState = true
                                },
                                onClearDevicePin = {
                                    securityStore.clearPin(DeviceSecurityStore.SCOPE_FINVAULT)
                                    devicePinLockedState = false
                                    statusMessage = "Quick PIN cleared."
                                    refreshTick++
                                },
                                onPairOverWifi = { host, port, code ->
                                    securityStore.saveLastHost(host, port)
                                    runWithLocalNetworkPermission {
                                        pairBusy = true
                                        pairStatusIsError = false
                                        pairStatusMessage = "Connecting to $host:$port…"
                                        lifecycleScope.launch {
                                            val devName = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
                                            val res = withContext(Dispatchers.IO) {
                                                LanSyncClient.pairOverWifi(host, port, code, devName)
                                            }
                                            pairBusy = false
                                            pairStatusIsError = !res.ok
                                            if (res.ok) {
                                                securityStore.savePairedDevice(
                                                    DeviceSecurityStore.PairedDeviceConfig(
                                                        deviceId = res.deviceId,
                                                        deviceKeyB64 = res.deviceKeyB64,
                                                        lanIp = host,
                                                        lanPort = port,
                                                        deviceName = devName,
                                                    )
                                                )
                                                val extra = res.snapshot?.let { applySyncedSnapshot(it) } ?: ""
                                                pairStatusMessage = "Connected & synced$extra."
                                                refreshTick++
                                            } else {
                                                pairStatusMessage = res.message
                                            }
                                            statusMessage = pairStatusMessage
                                        }
                                    }
                                },
                                onSyncPairedWifi = triggerSyncNow,
                                onUnpairWifi = {
                                    val cfg = securityStore.loadPairedDevice()
                                    lifecycleScope.launch {
                                        if (cfg != null) {
                                            withContext(Dispatchers.IO) {
                                                LanSyncClient.unpairOverWifi(cfg.lanIp, cfg.lanPort, cfg.deviceId, cfg.deviceKeyB64)
                                            }
                                        }
                                        securityStore.clearPairedDevice()
                                        pairStatusIsError = false
                                        pairStatusMessage = "Disconnected from Mac."
                                        statusMessage = pairStatusMessage
                                        refreshTick++
                                    }
                                },
                                onExportBundle = { exportLauncher.launch("finvault-backup.fvault") },
                                onImportBundle = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                                onOpenWebPortal = { showWebPortal = true },
                            )
                        }
                    } else {
                        val contentBody: @Composable (Modifier) -> Unit = { mod ->
                            Box(modifier = mod) {
                                when (activeTab) {
                                    NavTab.PORTFOLIO -> PortfolioScreen(
                                        summary = summary,
                                        cards = cards,
                                        goldHoldings = goldHoldings,
                                        budgetPlans = budgetPlans,
                                        transactions = txns,
                                        holdings = holdings,
                                        syncedInsights = syncedInsights,
                                        syncMeta = syncMeta,
                                        isPaired = pairedCfg != null,
                                        vaultUnlocked = vaultUnlockedState,
                                        onOpenVault = { showSettings = true },
                                        onSyncNow = triggerSyncNow,
                                        onOpenGold = {
                                            holdingsSubTab = 1
                                            activeTab = NavTab.HOLDINGS
                                        },
                                        onOpenBudget = {
                                            trendsSubTab = 1
                                            activeTab = NavTab.TRENDS
                                        },
                                    )
                                    NavTab.HOLDINGS -> HoldingsScreen(
                                        holdings = holdings,
                                        goldHoldings = goldHoldings,
                                        selectedSubTab = holdingsSubTab,
                                        onSelectSubTab = { holdingsSubTab = it },
                                        onSaveHolding = { db.saveHolding(it); refreshTick++ },
                                        onDeleteHolding = { id -> db.deleteHolding(id); refreshTick++ },
                                    )
                                    NavTab.TRENDS -> TrendsScreen(
                                        monthly = monthly,
                                        categories = categories,
                                        transactions = txns,
                                        budgetPlans = budgetPlans,
                                        syncedInsights = syncedInsights,
                                        selectedSubTab = trendsSubTab,
                                        onSelectSubTab = { trendsSubTab = it },
                                        onAddTransaction = { db.insertTransactionIfAbsent(it); refreshTick++ },
                                    )
                                    NavTab.VAULT -> VaultScreen(
                                        vaultInitialized = vaultInit,
                                        secretHeaders = secretHeaders,
                                        cards = cards,
                                        bankAccounts = bankAccounts,
                                        emailHint = rememberedEmail,
                                        displayNameHint = rememberedDisplayName,
                                        statusMessage = statusMessage,
                                        onDecryptSecretOnce = { pass, label ->
                                            withContext(Dispatchers.IO) {
                                                runCatching { db.decryptSecretByLabelOnce(pass, label) }
                                            }
                                        },
                                        onSaveSecretOnce = { pass, label, bankName, productName, obj ->
                                            withContext(Dispatchers.IO) {
                                                runCatching {
                                                    db.upsertSecretOnce(pass, label, bankName, productName, obj)
                                                }
                                            }.also { res ->
                                                if (res.isSuccess) {
                                                    statusMessage = "Saved securely on this device."
                                                    refreshTick++
                                                }
                                            }
                                        },
                                        onDeleteSecret = { id -> db.deleteSecret(id); refreshTick++ },
                                        onOpenSettings = { showSettings = true },
                                    )
                                }
                            }
                        }

                        if (isWide) {
                            Row(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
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
                                    Spacer(Modifier.weight(1f))
                                    NavigationRailItem(
                                        selected = false,
                                        onClick = { showSettings = true },
                                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                                        label = { Text("Settings") },
                                    )
                                }
                                contentBody(Modifier.weight(1f).fillMaxHeight())
                            }
                        } else {
                            Scaffold(
                                contentWindowInsets = WindowInsets.safeDrawing,
                                topBar = {
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        tonalElevation = 1.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("FinVault", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold)
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                Surface(
                                                    onClick = { showSettings = true },
                                                    shape = RoundedCornerShape(999.dp),
                                                    color = if (pairedCfg != null) ProfitGreen.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
                                                ) {
                                                    Text(
                                                        if (pairedCfg != null) "Connected" else "Not Connected",
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = if (pairedCfg != null) ProfitGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .size(32.dp)
                                                        .clip(CircleShape)
                                                        .background(MaroonBright)
                                                        .clickable { showSettings = true },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    Text(avatarInitial, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = GoldAccent)
                                                }
                                            }
                                        }
                                    }
                                },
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
    }

    override fun onStop() {
        super.onStop()
        if (::db.isInitialized && db.isVaultUnlocked()) {
            db.lockVault()
            vaultUnlockedState = false
        }
        if (::securityStore.isInitialized && securityStore.isPinConfigured(DeviceSecurityStore.SCOPE_FINVAULT)) {
            devicePinLockedState = true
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
        NavTab.VAULT -> Icons.Default.Security
    }
}
