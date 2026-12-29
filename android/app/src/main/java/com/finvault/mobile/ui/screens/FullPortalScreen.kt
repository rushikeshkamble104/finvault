package com.finvault.mobile.ui.screens

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.finvault.mobile.security.DeviceSecurityStore
import com.finvault.mobile.sync.CompanionSyncClient
import com.finvault.mobile.ui.theme.GoldAccent
import com.finvault.mobile.ui.theme.MaroonBright
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Hosts FinVault live web app (default http://127.0.0.1:5173 over USB adb reverse) or DIY Tools
 * (http://127.0.0.1:15173 over SSH/adb tunnel or HTTPS URL) inside a hardened WebView.
 *
 * Exposes `window.RKAndroid` strictly when the loaded origin matches the trusted DIY Tools
 * endpoint so PIN setup/unlock (`isPinConfigured`, `setPin`, `verifyPin -> 1|0|-1`), refresh token
 * storage, and Base64 file downloads work natively via Android Keystore.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FullPortalScreen(
    portalUrl: String,
    securityStore: DeviceSecurityStore,
    onSavePortalUrl: (String) -> Unit,
    onSwitchToOfflineVault: () -> Unit,
    onLockPinNow: () -> Unit,
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var progress by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var showUrlDialog by remember { mutableStateOf(false) }
    var urlDraft by remember(portalUrl) { mutableStateOf(portalUrl) }
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    val validatedUrl = remember(portalUrl) {
        runCatching { CompanionSyncClient.validateUrl(portalUrl) }.getOrNull()
    }
    val parsedUri = remember(validatedUrl) { validatedUrl?.let { runCatching { Uri.parse(it) }.getOrNull() } }
    val allowedHost = remember(parsedUri) { parsedUri?.host?.lowercase() }
    val allowedPort = remember(parsedUri) { parsedUri?.port ?: -1 }
    val isDiyEndpoint = remember(allowedHost, allowedPort) {
        isTrustedDiyToolsEndpoint(allowedHost, allowedPort)
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        pendingFileCallback?.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
        pendingFileCallback = null
    }

    BackHandler(enabled = webViewRef?.canGoBack() == true) {
        webViewRef?.goBack()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (isDiyEndpoint) "DIY Tools (PIN Ready)" else "FinVault Live",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = GoldAccent,
                    )
                    Text(
                        validatedUrl ?: "Invalid URL — tap edit",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (securityStore.isPinConfigured(DeviceSecurityStore.SCOPE_FINVAULT)) {
                        IconButton(onClick = onLockPinNow) {
                            Icon(Icons.Default.Security, contentDescription = "Lock with PIN", tint = GoldAccent)
                        }
                    }
                    IconButton(onClick = { showUrlDialog = true }) {
                        Icon(Icons.Default.Edit, contentDescription = "Configure URL", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = {
                        loadError = null
                        webViewRef?.reload()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Reload", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = onSwitchToOfflineVault) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(16.dp), tint = GoldAccent)
                        Spacer(Modifier.width(4.dp))
                        Text("Back", color = GoldAccent, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        if (loading && progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = GoldAccent,
            )
        }

        if (validatedUrl == null) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                ) {
                    Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Valid HTTPS or USB URL Required", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Non-loopback plain HTTP is blocked for security. Use http://127.0.0.1:5173 (FinVault USB), http://127.0.0.1:15173 (DIY Tools tunnel), or an https:// server URL.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { showUrlDialog = true }) { Text("Set Server URL") }
                    }
                }
            }
        } else {
            key(validatedUrl, isDiyEndpoint) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, false)

                                val currentHostRef = AtomicReference<String?>(allowedHost)
                                val currentPortRef = AtomicInteger(allowedPort)

                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    allowFileAccess = false
                                    allowContentAccess = true
                                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    setSupportZoom(true)
                                    builtInZoomControls = true
                                    displayZoomControls = false
                                    cacheMode = WebSettings.LOAD_DEFAULT
                                    if (isDiyEndpoint) {
                                        userAgentString = "$userAgentString DIYToolsAndroid/FinVault"
                                    }
                                }

                                // Attach origin-guarded RKAndroid bridge strictly for DIY Tools endpoint
                                if (isDiyEndpoint) {
                                    addJavascriptInterface(
                                        DiyToolsPinBridge(
                                            context = ctx.applicationContext,
                                            store = securityStore,
                                            isOriginTrusted = { isTrustedDiyToolsEndpoint(currentHostRef.get(), currentPortRef.get()) },
                                        ),
                                        "RKAndroid",
                                    )
                                }

                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        val target = request?.url ?: return true
                                        val scheme = target.scheme?.lowercase() ?: ""
                                        val host = target.host?.lowercase() ?: ""
                                        if ((scheme == "https" || scheme == "http") && allowedHost != null && host == allowedHost) {
                                            return false
                                        }
                                        if (scheme == "https" && (host == "accounts.google.com" || host == "github.com")) {
                                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, target)) }
                                        }
                                        return true
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                        val u = url?.let { runCatching { Uri.parse(it) }.getOrNull() }
                                        currentHostRef.set(u?.host?.lowercase())
                                        currentPortRef.set(u?.port ?: -1)
                                        super.onPageStarted(view, url, favicon)
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loading = false
                                        val u = url?.let { runCatching { Uri.parse(it) }.getOrNull() }
                                        currentHostRef.set(u?.host?.lowercase())
                                        currentPortRef.set(u?.port ?: -1)

                                        // Sync non-secret remembered username hint into device store
                                        val keyName = if (isDiyEndpoint) "rk_last_identifier" else "finvault_last_identifier"
                                        view?.evaluateJavascript("try{localStorage.getItem('$keyName')||''}catch(e){''}") { raw ->
                                            val cleaned = raw?.trim('"')?.takeIf { it.isNotBlank() && it != "null" } ?: return@evaluateJavascript
                                            val scope = if (isDiyEndpoint) DeviceSecurityStore.SCOPE_DIY else DeviceSecurityStore.SCOPE_FINVAULT
                                            securityStore.saveRememberedUser(scope, cleaned)
                                        }
                                        super.onPageFinished(view, url)
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: android.webkit.WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            loading = false
                                            loadError = error?.description?.toString() ?: "Unable to connect to $validatedUrl"
                                        }
                                    }
                                }

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        progress = newProgress
                                        loading = newProgress < 100
                                    }

                                    override fun onShowFileChooser(
                                        webView: WebView?,
                                        filePathCallback: ValueCallback<Array<Uri>>?,
                                        fileChooserParams: FileChooserParams?,
                                    ): Boolean {
                                        pendingFileCallback?.onReceiveValue(null)
                                        pendingFileCallback = filePathCallback
                                        filePicker.launch(arrayOf("*/*"))
                                        return true
                                    }
                                }

                                setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                                    runCatching {
                                        if (url.startsWith("http://") || url.startsWith("https://")) {
                                            val filename = URLUtil.guessFileName(url, contentDisposition, mimetype)
                                            val req = DownloadManager.Request(Uri.parse(url)).apply {
                                                setMimeType(mimetype)
                                                addRequestHeader("User-Agent", userAgent)
                                                CookieManager.getInstance().getCookie(url)?.let { addRequestHeader("Cookie", it) }
                                                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                                            }
                                            val dm = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                                            dm.enqueue(req)
                                            Toast.makeText(ctx, "Downloading $filename…", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(ctx, "File generated in app.", Toast.LENGTH_SHORT).show()
                                        }
                                    }.onFailure {
                                        Toast.makeText(ctx, "Download failed: ${it.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }

                                loadUrl(validatedUrl)
                                webViewRef = this
                            }
                        },
                        update = { wv -> webViewRef = wv },
                    )

                    if (loadError != null) {
                        Surface(
                            modifier = Modifier.fillMaxSize().padding(20.dp),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)),
                        ) {
                            Column(
                                modifier = Modifier.padding(22.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("Can't Reach App", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    "Tried $validatedUrl ($loadError).\n\n" +
                                        "• FinVault USB: adb reverse tcp:5173 tcp:5173 && adb reverse tcp:8085 tcp:8085\n" +
                                        "• DIY Tools Tunnel: forward port 15173 to 161.118.174.154:5173 via ssh -L + adb reverse\n" +
                                        "• Offline Vault & Encrypted Wi-Fi Sync work with zero USB cable!",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Button(
                                        onClick = {
                                            loadError = null
                                            loading = true
                                            webViewRef?.loadUrl(validatedUrl)
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = MaroonBright),
                                    ) { Text("Retry") }
                                    OutlinedButton(onClick = { showUrlDialog = true }) { Text("Change URL") }
                                    TextButton(onClick = onSwitchToOfflineVault) { Text("Offline Vault", color = GoldAccent) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showUrlDialog) {
        AlertDialog(
            onDismissRequest = { showUrlDialog = false },
            title = { Text("App Endpoint URL") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Pick a preset or enter your HTTPS URL. Plain HTTP is restricted to USB loopback only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = urlDraft.trim() == "http://127.0.0.1:5173",
                            onClick = { urlDraft = "http://127.0.0.1:5173" },
                            label = { Text("FinVault :5173") },
                        )
                        FilterChip(
                            selected = urlDraft.trim() == "http://127.0.0.1:15173",
                            onClick = { urlDraft = "http://127.0.0.1:15173" },
                            label = { Text("DIY Tools :15173") },
                        )
                    }
                    OutlinedTextField(
                        value = urlDraft,
                        onValueChange = { urlDraft = it },
                        singleLine = true,
                        label = { Text("URL") },
                        placeholder = { Text("http://127.0.0.1:5173") },
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val trimmed = urlDraft.trim().trimEnd('/')
                    showUrlDialog = false
                    loadError = null
                    loading = true
                    onSavePortalUrl(trimmed)
                }) { Text("Save & Load") }
            },
            dismissButton = {
                TextButton(onClick = { showUrlDialog = false }) { Text("Cancel") }
            },
        )
    }
}

private fun isTrustedDiyToolsEndpoint(host: String?, port: Int): Boolean {
    val h = host?.lowercase() ?: return false
    return (h == "127.0.0.1" && port == 15173) ||
        (h == "localhost" && port == 15173) ||
        h == "161.118.174.154"
}

/**
 * Origin-guarded JavaScript bridge matching DIY Tools' exact `window.RKAndroid` contract.
 * Secrets are stored encrypted with Android Keystore AES-256-GCM; PINs use PBKDF2 (120k rounds).
 */
private class DiyToolsPinBridge(
    private val context: Context,
    private val store: DeviceSecurityStore,
    private val isOriginTrusted: () -> Boolean,
) {
    @JavascriptInterface
    fun isPinConfigured(): Boolean =
        isOriginTrusted() && store.isPinConfigured(DeviceSecurityStore.SCOPE_DIY)

    @JavascriptInterface
    fun setPin(pin: String): Boolean {
        if (!isOriginTrusted()) return false
        return store.setPin(DeviceSecurityStore.SCOPE_DIY, pin)
    }

    @JavascriptInterface
    fun verifyPin(pin: String): Int {
        if (!isOriginTrusted()) return 0
        return store.verifyPin(DeviceSecurityStore.SCOPE_DIY, pin)
    }

    @JavascriptInterface
    fun noteActivity() {
        if (isOriginTrusted()) store.noteActivity(DeviceSecurityStore.SCOPE_DIY)
    }

    @JavascriptInterface
    fun setRefreshToken(token: String) {
        if (isOriginTrusted()) store.setRefreshToken(DeviceSecurityStore.SCOPE_DIY, token)
    }

    @JavascriptInterface
    fun getRefreshToken(): String {
        if (!isOriginTrusted()) return ""
        return store.getRefreshToken(DeviceSecurityStore.SCOPE_DIY)
    }

    @JavascriptInterface
    fun clearSessionSecrets() {
        if (isOriginTrusted()) store.clearSessionSecrets(DeviceSecurityStore.SCOPE_DIY)
    }

    @JavascriptInterface
    fun saveBase64File(filename: String, mimeType: String, base64: String): Boolean {
        if (!isOriginTrusted()) return false
        return runCatching {
            val safeName = filename.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "export.bin" }
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: return false
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
                cv.clear()
                cv.put(MediaStore.Downloads.IS_PENDING, 0)
                context.contentResolver.update(uri, cv, null, null)
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                dir.resolve(safeName).writeBytes(bytes)
            }
            true
        }.getOrDefault(false)
    }
}
