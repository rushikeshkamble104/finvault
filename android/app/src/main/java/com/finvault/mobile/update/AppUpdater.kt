package com.finvault.mobile.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.finvault.mobile.BuildConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * In-app updater for FinVault Android matching desktop/updater.js behavior:
 *  - Checks GitHub Releases API (`rushikeshkamble104/finvault`) over strictly allowlisted HTTPS hosts.
 *  - Supports an optional read-only GitHub token stored encrypted in Android Keystore.
 *  - Strips Authorization header on cross-host redirects to GitHub asset storage.
 *  - Verifies SHA-256 against asset.digest or SHA256SUMS.txt before handing APK to Package Installer.
 */
object AppUpdater {

    const val GITHUB_REPO = "rushikeshkamble104/finvault"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
    const val RELEASES_PAGE_URL = "https://github.com/$GITHUB_REPO/releases"

    private val ALLOWED_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
    )

    enum class Status { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, VERIFYING, INSTALLING, ERROR }

    data class UpdateState(
        val status: Status = Status.IDLE,
        val currentVersion: String = BuildConfig.VERSION_NAME,
        val latestVersion: String = "",
        val releaseUrl: String = RELEASES_PAGE_URL,
        val assetName: String = "",
        val assetUrl: String = "",
        val assetBrowserUrl: String = "",
        val expectedSha256: String = "",
        val progressPct: Int = 0,
        val message: String = "",
    )

    internal fun isAllowedHttpsUrl(rawUrl: String): Boolean = runCatching {
        val uri = URI(rawUrl)
        uri.scheme.equals("https", ignoreCase = true) &&
            ALLOWED_HOSTS.contains((uri.host ?: "").lowercase())
    }.getOrDefault(false)

    internal fun isApiHost(rawUrl: String): Boolean = runCatching {
        URI(rawUrl).host.equals("api.github.com", ignoreCase = true)
    }.getOrDefault(false)

    internal fun parseSemver(tag: String): IntArray? {
        val cleaned = tag.trim().removePrefix("v").removePrefix("V").substringBefore('-')
        val parts = cleaned.split('.')
        if (parts.size < 3) return null
        val nums = IntArray(3)
        for (i in 0..2) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n < 0) return null
            nums[i] = n
        }
        return nums
    }

    internal fun compareSemver(a: String, b: String): Int {
        val pa = parseSemver(a) ?: return 0
        val pb = parseSemver(b) ?: return 0
        for (i in 0..2) {
            if (pa[i] != pb[i]) return if (pa[i] > pb[i]) 1 else -1
        }
        return 0
    }

    internal fun normalizeSha256(digest: String?): String {
        if (digest.isNullOrBlank()) return ""
        val match = Regex("^(?:sha256:)?([a-fA-F0-9]{64})$").find(digest.trim()) ?: return ""
        return match.groupValues[1].lowercase()
    }

    internal fun parseChecksumForFile(checksumText: String, filename: String): String {
        for (line in checksumText.lineSequence()) {
            val m = Regex("^([a-fA-F0-9]{64})\\s+\\*?(.+)$").find(line.trim()) ?: continue
            val listed = m.groupValues[2].trim().substringAfterLast('/')
            if (listed == filename) return m.groupValues[1].lowercase()
        }
        return ""
    }

    internal fun selectApkAsset(assets: JSONArray): JSONObject? {
        var fallback: JSONObject? = null
        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            if (name.equals("finvault.apk", ignoreCase = true)) return a
            if (fallback == null) fallback = a
        }
        return fallback
    }

    fun checkForUpdates(token: String, currentVersion: String = BuildConfig.VERSION_NAME): UpdateState {
        val cleanToken = token.trim()
        return try {
            val (code, body) = httpGetTextWithCode(
                LATEST_RELEASE_API,
                cleanToken,
                "application/vnd.github+json",
            )
            if (code == 404 && cleanToken.isEmpty()) {
                return UpdateState(
                    status = Status.ERROR,
                    currentVersion = currentVersion,
                    message = "Repository is private or no public release found (HTTP 404). Add a read-only GitHub token below, make the repo/releases public, or open Releases in your browser.",
                )
            }
            if ((code == 401 || code == 403) && cleanToken.isNotEmpty()) {
                return UpdateState(
                    status = Status.ERROR,
                    currentVersion = currentVersion,
                    message = "GitHub token rejected or lacks read access (HTTP $code). Verify or clear the token below.",
                )
            }
            if (code != 200) {
                return UpdateState(
                    status = Status.ERROR,
                    currentVersion = currentVersion,
                    message = "GitHub Releases check failed (HTTP $code).",
                )
            }

            val release = JSONObject(body)
            val tag = release.optString("tag_name", "").trim()
            val assets = release.optJSONArray("assets") ?: JSONArray()
            val apk = selectApkAsset(assets)
            val htmlUrl = release.optString("html_url", RELEASES_PAGE_URL)
                .takeIf { isAllowedHttpsUrl(it) } ?: RELEASES_PAGE_URL

            if (tag.isEmpty() || apk == null) {
                return UpdateState(
                    status = Status.UP_TO_DATE,
                    currentVersion = currentVersion,
                    latestVersion = tag.ifEmpty { currentVersion },
                    releaseUrl = htmlUrl,
                    message = "No Android APK package found on the latest release.",
                )
            }

            val cmp = compareSemver(tag, currentVersion)
            val assetName = apk.optString("name", "finvault.apk")
            val assetUrl = apk.optString("url", "")
            val assetBrowserUrl = apk.optString("browser_download_url", "")
            var expectedSha = normalizeSha256(apk.optString("digest", ""))

            if (expectedSha.isEmpty()) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    if (a.optString("name", "").equals("SHA256SUMS.txt", ignoreCase = true)) {
                        val sUrl = if (cleanToken.isNotEmpty() && a.optString("url").isNotEmpty()) a.optString("url") else a.optString("browser_download_url")
                        val accept = if (cleanToken.isNotEmpty() && a.optString("url").isNotEmpty()) "application/octet-stream" else "*/*"
                        runCatching {
                            val (sc, sums) = httpGetTextWithCode(sUrl, cleanToken, accept)
                            if (sc == 200) expectedSha = parseChecksumForFile(sums, assetName)
                        }
                        break
                    }
                }
            }

            if (cmp > 0) {
                UpdateState(
                    status = Status.AVAILABLE,
                    currentVersion = currentVersion,
                    latestVersion = tag,
                    releaseUrl = htmlUrl,
                    assetName = assetName,
                    assetUrl = assetUrl,
                    assetBrowserUrl = assetBrowserUrl,
                    expectedSha256 = expectedSha,
                    message = "Update $tag is available (you have v$currentVersion).",
                )
            } else {
                UpdateState(
                    status = Status.UP_TO_DATE,
                    currentVersion = currentVersion,
                    latestVersion = tag,
                    releaseUrl = htmlUrl,
                    assetName = assetName,
                    message = "You are up to date (v$currentVersion).",
                )
            }
        } catch (ex: Exception) {
            UpdateState(
                status = Status.ERROR,
                currentVersion = currentVersion,
                message = "Update check failed: ${ex.message ?: "Check network connection."}",
            )
        }
    }

    fun downloadAndVerifyApk(
        context: Context,
        state: UpdateState,
        token: String,
        onProgress: (Int) -> Unit,
    ): Result<File> = runCatching {
        val cleanToken = token.trim()
        val downloadUrl = if (cleanToken.isNotEmpty() && state.assetUrl.isNotBlank()) state.assetUrl else state.assetBrowserUrl
        require(downloadUrl.isNotBlank() && isAllowedHttpsUrl(downloadUrl)) { "Blocked or missing download URL." }

        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val safeName = state.assetName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "finvault.apk" }
        val destFile = File(updatesDir, safeName)
        if (destFile.exists()) destFile.delete()

        val initialAccept = if (cleanToken.isNotEmpty() && isApiHost(downloadUrl)) "application/octet-stream" else "*/*"
        val sha256 = downloadWithRedirects(downloadUrl, destFile, cleanToken, initialAccept, onProgress, 5)
        if (state.expectedSha256.isNotEmpty() && !sha256.equals(state.expectedSha256, ignoreCase = true)) {
            destFile.delete()
            error("SHA-256 checksum mismatch. Update aborted for safety.")
        }
        destFile
    }

    fun promptInstallApk(context: Context, apkFile: File): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return "Allow \"Install unknown apps\" for FinVault, then tap Install Update again."
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return null
    }

    fun openReleasesInBrowser(context: Context, url: String) {
        val safeUrl = url.takeIf { isAllowedHttpsUrl(it) } ?: RELEASES_PAGE_URL
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun httpGetTextWithCode(
        urlStr: String,
        token: String,
        accept: String,
        redirectsLeft: Int = 5,
    ): Pair<Int, String> {
        require(isAllowedHttpsUrl(urlStr)) { "Blocked non-allowlisted update URL." }
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "FinVault-Android/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", accept)
            if (token.isNotEmpty() && isApiHost(urlStr)) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
        return try {
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location")
            if (code in 300..399 && !loc.isNullOrBlank() && redirectsLeft > 0) {
                httpGetTextWithCode(loc, token, "*/*", redirectsLeft - 1)
            } else {
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
                code to text
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadWithRedirects(
        urlStr: String,
        destFile: File,
        token: String,
        accept: String,
        onProgress: (Int) -> Unit,
        redirectsLeft: Int,
    ): String {
        require(isAllowedHttpsUrl(urlStr)) { "Blocked non-allowlisted download URL." }
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 20_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "FinVault-Android/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", accept)
            if (token.isNotEmpty() && isApiHost(urlStr)) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
        return try {
            val code = conn.responseCode
            val loc = conn.getHeaderField("Location")
            if (code in 300..399 && !loc.isNullOrBlank() && redirectsLeft > 0) {
                downloadWithRedirects(loc, destFile, token, "*/*", onProgress, redirectsLeft - 1)
            } else {
                if (code != 200) error("Download failed (HTTP $code).")
                val total = conn.contentLengthLong
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(16 * 1024)
                var copied = 0L
                var lastPct = -1
                conn.inputStream.use { input ->
                    FileOutputStream(destFile).use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            md.update(buf, 0, n)
                            copied += n
                            if (total > 0) {
                                val pct = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            }
        } finally {
            conn.disconnect()
        }
    }
}
