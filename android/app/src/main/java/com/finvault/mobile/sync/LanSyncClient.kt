package com.finvault.mobile.sync

import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * End-to-end AES-256-GCM encrypted Wi-Fi sync client (`finvault-sync-v1`).
 * Matches `LanDeviceSyncService.java` directly without requiring TLS certificates or weakening
 * Android's network_security_config.xml cleartext HTTP block.
 */
object LanSyncClient {

    const val PROTOCOL_VERSION = "finvault-sync-v1"
    private val rng = SecureRandom()

    data class PairResult(
        val ok: Boolean,
        val message: String,
        val deviceId: String = "",
        val deviceKeyB64: String = "",
        val accountEmail: String = "",
        val accountDisplayName: String = "",
        val snapshot: JSONObject? = null,
    )

    data class SyncResult(
        val ok: Boolean,
        val message: String,
        val snapshot: JSONObject? = null,
    )

    fun pairOverWifi(host: String, port: Int, pairingCode: String, deviceName: String): PairResult {
        val cleanHost = host.trim()
        val cleanCode = pairingCode.trim()
        if (cleanHost.isEmpty()) return PairResult(false, "Enter your Mac's Wi-Fi IP address.")
        if (!cleanCode.matches(Regex("^\\d{6}$"))) return PairResult(false, "Enter the 6-digit pairing code shown in FinVault Settings.")
        return try {
            val hello = sendTcp(cleanHost, port, JSONObject().put("cmd", "PAIR_HELLO"))
            if (!hello.optBoolean("ok", false)) {
                return PairResult(false, hello.optString("error", "No active pairing code on Mac."))
            }
            val salt = Base64.getDecoder().decode(hello.getString("saltB64"))
            val iters = hello.optInt("iterations", 100_000)
            val pairKey = derivePairKey(cleanCode, salt, iters)

            val payload = JSONObject()
                .put("deviceName", deviceName.ifBlank { "Android Phone" })
                .put("platform", "ANDROID")
            val (ivB64, ctB64) = aesGcmEncrypt(pairKey, payload.toString())

            val fin = sendTcp(
                cleanHost,
                port,
                JSONObject()
                    .put("cmd", "PAIR_FINISH")
                    .put("ivB64", ivB64)
                    .put("ctB64", ctB64)
            )
            if (!fin.optBoolean("ok", false)) {
                return PairResult(false, fin.optString("error", "Pairing failed. Check the 6-digit code."))
            }

            val body = JSONObject(aesGcmDecrypt(pairKey, fin.getString("ivB64"), fin.getString("ctB64")))
            val account = body.optJSONObject("account") ?: JSONObject()
            val email = account.optString("email").ifBlank { account.optString("username") }
            PairResult(
                ok = true,
                message = "Connected & synced with Mac ($cleanHost:$port).",
                deviceId = body.getString("deviceId"),
                deviceKeyB64 = body.getString("deviceKeyB64"),
                accountEmail = email,
                accountDisplayName = account.optString("displayName", email),
                snapshot = body.optJSONObject("snapshot"),
            )
        } catch (ex: Exception) {
            PairResult(false, "Wi-Fi pairing error: ${ex.message ?: "Unable to reach $cleanHost:$port"}")
        }
    }

    fun syncOverWifi(host: String, port: Int, deviceId: String, deviceKeyB64: String): SyncResult {
        return try {
            val deviceKey = Base64.getDecoder().decode(deviceKeyB64)
            val (ivB64, ctB64) = aesGcmEncrypt(
                deviceKey,
                JSONObject().put("ts", System.currentTimeMillis()).toString()
            )
            val resp = sendTcp(
                host.trim(),
                port,
                JSONObject()
                    .put("cmd", "SYNC")
                    .put("deviceId", deviceId)
                    .put("ivB64", ivB64)
                    .put("ctB64", ctB64)
            )
            if (!resp.optBoolean("ok", false)) {
                return SyncResult(false, resp.optString("error", "Sync rejected by Mac."))
            }
            val snap = JSONObject(aesGcmDecrypt(deviceKey, resp.getString("ivB64"), resp.getString("ctB64")))
            SyncResult(true, "Wi-Fi sync complete.", snap)
        } catch (ex: Exception) {
            SyncResult(false, "Wi-Fi sync failed: ${ex.message ?: "Check same Wi-Fi network."}")
        }
    }

    fun unpairOverWifi(host: String, port: Int, deviceId: String, deviceKeyB64: String): Boolean {
        return runCatching {
            val deviceKey = Base64.getDecoder().decode(deviceKeyB64)
            val (ivB64, ctB64) = aesGcmEncrypt(
                deviceKey,
                JSONObject().put("ts", System.currentTimeMillis()).toString()
            )
            val resp = sendTcp(
                host.trim(),
                port,
                JSONObject()
                    .put("cmd", "UNPAIR")
                    .put("deviceId", deviceId)
                    .put("ivB64", ivB64)
                    .put("ctB64", ctB64)
            )
            resp.optBoolean("ok", false)
        }.getOrDefault(false)
    }

    private fun sendTcp(host: String, port: Int, req: JSONObject): JSONObject {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 8_000)
            socket.soTimeout = 25_000
            val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            writer.write(req.toString())
            writer.write('\n'.code)
            writer.flush()
            val line = reader.readLine() ?: error("Empty response from $host:$port")
            return JSONObject(line)
        }
    }

    internal fun derivePairKey(code: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(code.toCharArray(), salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    internal fun aesGcmEncrypt(key: ByteArray, plaintext: String): Pair<String, String> {
        val iv = ByteArray(12)
        rng.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv) to Base64.getEncoder().encodeToString(ct)
    }

    internal fun aesGcmDecrypt(key: ByteArray, ivB64: String, ctB64: String): String {
        val iv = Base64.getDecoder().decode(ivB64)
        val ct = Base64.getDecoder().decode(ctB64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ct), StandardCharsets.UTF_8)
    }
}
