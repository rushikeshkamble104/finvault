package com.finvault.mobile.sync

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Companion & self-hosted server sync client for FinVault Android.
 * Supports:
 * - Multi-user Server Mode (username/password/PIN + rotating Bearer tokens)
 * - Optional LAN/ADB Desktop Pairing (X-FinVault-Token)
 * Enforces HTTPS for all non-loopback hosts.
 */
object CompanionSyncClient {

    data class SyncResult(
        val ok: Boolean,
        val message: String,
        val snapshot: JSONObject? = null,
    )

    data class AuthSession(
        val ok: Boolean,
        val message: String,
        val accessToken: String = "",
        val refreshToken: String = "",
        val username: String = "",
        val displayName: String = "",
        val hasPin: Boolean = false,
    )

    fun validateUrl(baseUrl: String): String {
        val cleaned = baseUrl.trim().trimEnd('/')
        val url = URL(cleaned)
        val host = (url.host ?: "").lowercase()
        val isLoopback = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2"
        if (url.protocol == "http" && !isLoopback) {
            throw SecurityException("Non-loopback server connections must use HTTPS.")
        }
        require(url.protocol == "https" || url.protocol == "http") { "Invalid URL scheme." }
        return cleaned
    }

    private fun readResponse(conn: HttpURLConnection): Pair<Int, String> {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.let {
            BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use(BufferedReader::readText)
        } ?: ""
        conn.disconnect()
        return code to body
    }

    private fun parseError(body: String, fallback: String): String {
        return runCatching {
            val obj = JSONObject(body)
            obj.optString("error").ifBlank { fallback }
        }.getOrDefault(fallback)
    }

    fun serverLogin(baseUrl: String, username: String, password: String): AuthSession {
        return try {
            val safeBase = validateUrl(baseUrl)
            val conn = (URL("$safeBase/api/auth/login").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = 15000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-Client-Type", "ANDROID")
            }
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
                it.write(JSONObject().put("username", username.trim()).put("password", password).toString())
            }
            val (code, body) = readResponse(conn)
            if (code in 200..299) {
                val obj = JSONObject(body)
                val user = obj.optJSONObject("user") ?: JSONObject()
                AuthSession(
                    ok = true,
                    message = "Signed in as ${user.optString("displayName", username)}.",
                    accessToken = obj.optString("accessToken"),
                    refreshToken = obj.optString("refreshToken"),
                    username = user.optString("username", username),
                    displayName = user.optString("displayName", username),
                    hasPin = user.optBoolean("hasPin", false),
                )
            } else {
                AuthSession(ok = false, message = parseError(body, "Sign in failed (HTTP $code)."))
            }
        } catch (ex: Exception) {
            AuthSession(ok = false, message = ex.message ?: "Unable to reach FinVault server.")
        }
    }

    fun serverSignup(
        baseUrl: String,
        username: String,
        displayName: String,
        password: String,
        pin: String,
    ): AuthSession {
        return try {
            val safeBase = validateUrl(baseUrl)
            val conn = (URL("$safeBase/api/auth/signup").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = 20000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-Client-Type", "ANDROID")
            }
            val payload = JSONObject()
                .put("username", username.trim())
                .put("displayName", displayName.trim().ifBlank { username.trim() })
                .put("password", password)
                .put("retentionMode", "MINIMAL")
            if (pin.isNotBlank()) payload.put("pin", pin.trim())
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
                it.write(payload.toString())
            }
            val (code, body) = readResponse(conn)
            if (code in 200..299) {
                val obj = JSONObject(body)
                val user = obj.optJSONObject("user") ?: JSONObject()
                AuthSession(
                    ok = true,
                    message = "Account created for ${user.optString("displayName", username)} (DB-Only mode).",
                    accessToken = obj.optString("accessToken"),
                    refreshToken = obj.optString("refreshToken"),
                    username = user.optString("username", username),
                    displayName = user.optString("displayName", username),
                    hasPin = user.optBoolean("hasPin", false),
                )
            } else {
                AuthSession(ok = false, message = parseError(body, "Signup failed (HTTP $code)."))
            }
        } catch (ex: Exception) {
            AuthSession(ok = false, message = ex.message ?: "Unable to reach FinVault server.")
        }
    }

    fun serverPinUnlock(baseUrl: String, accessToken: String, pin: String): Pair<Boolean, String> {
        return try {
            val safeBase = validateUrl(baseUrl)
            val conn = (URL("$safeBase/api/auth/pin-unlock").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = 10000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("X-Client-Type", "ANDROID")
            }
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
                it.write(JSONObject().put("pin", pin.trim()).toString())
            }
            val (code, body) = readResponse(conn)
            if (code in 200..299) {
                true to "PIN verified."
            } else {
                false to parseError(body, "Invalid PIN (HTTP $code).")
            }
        } catch (ex: Exception) {
            false to (ex.message ?: "Unable to verify PIN.")
        }
    }

    fun fetchSnapshot(baseUrl: String, token: String, isBearerSession: Boolean = false): SyncResult {
        return try {
            val safeBase = validateUrl(baseUrl)
            val conn = (URL("$safeBase/api/companion/sync-snapshot").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 15000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Client-Type", "ANDROID")
                if (token.isNotBlank()) {
                    if (isBearerSession) {
                        setRequestProperty("Authorization", "Bearer ${token.trim()}")
                    } else {
                        setRequestProperty("X-FinVault-Token", token.trim())
                    }
                }
            }
            val (code, body) = readResponse(conn)
            if (code in 200..299) {
                val label = if (isBearerSession) "Synced with FinVault Server." else "Synced with Desktop FinVault."
                SyncResult(true, label, JSONObject(body))
            } else {
                SyncResult(false, parseError(body, "Server returned HTTP $code. Check credentials or token."))
            }
        } catch (ex: Exception) {
            SyncResult(false, ex.message ?: "Unable to reach FinVault.")
        }
    }

    fun askDesktopAgent(
        baseUrl: String,
        token: String,
        question: String,
        isBearerSession: Boolean = false,
    ): Pair<Boolean, String> {
        return try {
            val safeBase = validateUrl(baseUrl)
            val conn = (URL("$safeBase/api/agent/ask").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = 30000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("X-Client-Type", "ANDROID")
                if (token.isNotBlank()) {
                    if (isBearerSession) {
                        setRequestProperty("Authorization", "Bearer ${token.trim()}")
                    } else {
                        setRequestProperty("X-FinVault-Token", token.trim())
                    }
                }
            }
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
                it.write(JSONObject().put("question", question).toString())
            }
            val (code, body) = readResponse(conn)
            if (code in 200..299) {
                val obj = JSONObject(body)
                val grounded = obj.optBoolean("grounded", false)
                grounded to obj.optString("answer", "No response from Ollama.")
            } else {
                false to "Agent HTTP $code"
            }
        } catch (ex: Exception) {
            false to (ex.message ?: "Agent unreachable.")
        }
    }
}
