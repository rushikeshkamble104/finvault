package com.finvault.mobile.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * Hardware-backed Android Keystore (AES-256-GCM) credential & device-pairing store,
 * plus salted PBKDF2-HMAC-SHA256 (120k rounds) Quick PIN verifier with 5-attempt lockout.
 *
 * Scopes keep FinVault and DIY Tools PINs / refresh tokens strictly isolated.
 */
class DeviceSecurityStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val rng = SecureRandom()

    data class PairedDeviceConfig(
        val deviceId: String,
        val deviceKeyB64: String,
        val lanIp: String,
        val lanPort: Int,
        val deviceName: String,
    )

    // ---- Android Keystore AES-256-GCM wrapping ----

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun putSecret(key: String, value: String) {
        if (value.isEmpty()) {
            prefs.edit().remove("sec_ct_$key").remove("sec_iv_$key").apply()
            return
        }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(value.toByteArray(StandardCharsets.UTF_8))
        val iv = cipher.iv
        prefs.edit()
            .putString("sec_ct_$key", Base64.getEncoder().encodeToString(ct))
            .putString("sec_iv_$key", Base64.getEncoder().encodeToString(iv))
            .apply()
    }

    fun getSecret(key: String): String {
        val ctB64 = prefs.getString("sec_ct_$key", null) ?: return ""
        val ivB64 = prefs.getString("sec_iv_$key", null) ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance(AES_GCM)
            cipher.init(
                Cipher.DECRYPT_MODE,
                getOrCreateKey(),
                GCMParameterSpec(128, Base64.getDecoder().decode(ivB64))
            )
            String(cipher.doFinal(Base64.getDecoder().decode(ctB64)), StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    fun removeSecret(key: String) {
        prefs.edit().remove("sec_ct_$key").remove("sec_iv_$key").apply()
    }

    // ---- Remembered non-secret usernames ----

    fun saveRememberedUser(scope: String, username: String, displayName: String = "") {
        val cleaned = username.trim()
        if (cleaned.isEmpty()) return
        val editor = prefs.edit().putString("rem_user_$scope", cleaned)
        if (displayName.isNotBlank()) {
            editor.putString("rem_name_$scope", displayName.trim())
        }
        editor.apply()
    }

    fun getRememberedUser(scope: String): String =
        prefs.getString("rem_user_$scope", "") ?: ""

    fun getRememberedDisplayName(scope: String): String =
        prefs.getString("rem_name_$scope", "") ?: ""

    // ---- Paired Mac Device Config (encrypted) ----

    fun savePairedDevice(cfg: PairedDeviceConfig) {
        putSecret("pair_device_id", cfg.deviceId)
        putSecret("pair_device_key", cfg.deviceKeyB64)
        prefs.edit()
            .putString("pair_lan_ip", cfg.lanIp.trim())
            .putInt("pair_lan_port", cfg.lanPort)
            .putString("pair_device_name", cfg.deviceName.trim())
            .apply()
    }

    fun loadPairedDevice(): PairedDeviceConfig? {
        val id = getSecret("pair_device_id")
        val key = getSecret("pair_device_key")
        val ip = prefs.getString("pair_lan_ip", "") ?: ""
        val port = prefs.getInt("pair_lan_port", 8086)
        val name = prefs.getString("pair_device_name", "") ?: ""
        if (id.isBlank() || key.isBlank() || ip.isBlank()) return null
        return PairedDeviceConfig(id, key, ip, port, name)
    }

    fun clearPairedDevice() {
        removeSecret("pair_device_id")
        removeSecret("pair_device_key")
        prefs.edit()
            .remove("pair_lan_ip")
            .remove("pair_lan_port")
            .remove("pair_device_name")
            .apply()
    }

    fun saveLastHost(ip: String, port: Int) {
        prefs.edit()
            .putString("last_lan_ip", ip.trim())
            .putInt("last_lan_port", port)
            .apply()
    }

    fun getLastLanIp(): String = prefs.getString("last_lan_ip", "192.168.0.107") ?: "192.168.0.107"
    fun getLastLanPort(): Int = prefs.getInt("last_lan_port", 8086)

    // ---- DIY Tools & FinVault Refresh Token helpers ----

    fun setRefreshToken(scope: String, token: String) = putSecret("refresh_$scope", token)
    fun getRefreshToken(scope: String): String = getSecret("refresh_$scope")

    // ---- Optional read-only GitHub token for private-repo APK updates ----

    fun setUpdateToken(token: String) = putSecret("github_update_token", token.trim())
    fun getUpdateToken(): String = getSecret("github_update_token")
    fun hasUpdateToken(): Boolean = getSecret("github_update_token").isNotBlank()
    fun clearSessionSecrets(scope: String) {
        removeSecret("refresh_$scope")
        removeSecret("access_$scope")
    }

    fun noteActivity(scope: String) {
        prefs.edit().putLong("last_act_$scope", System.currentTimeMillis()).apply()
    }

    // ---- Quick PIN (4–8 digits, PBKDF2-HMAC-SHA256 120,000 rounds, 5-attempt 60s lockout) ----

    fun isPinConfigured(scope: String): Boolean =
        !prefs.getString("pin_hash_$scope", null).isNullOrBlank() &&
            !prefs.getString("pin_salt_$scope", null).isNullOrBlank()

    fun isPinSyncedFromMac(scope: String): Boolean =
        prefs.getBoolean("pin_synced_$scope", false)

    fun importPinVerifier(scope: String, hashB64: String, saltB64: String, iterations: Int): Boolean {
        if (hashB64.isBlank() || saltB64.isBlank() || iterations !in 100_000..2_000_000) return false
        prefs.edit()
            .putString("pin_hash_$scope", hashB64.trim())
            .putString("pin_salt_$scope", saltB64.trim())
            .putInt("pin_iters_$scope", iterations)
            .putBoolean("pin_synced_$scope", true)
            .putInt("pin_fails_$scope", 0)
            .putLong("pin_lock_until_$scope", 0L)
            .apply()
        return true
    }

    fun setPin(scope: String, pin: String): Boolean {
        val cleaned = pin.trim()
        if (!PIN_REGEX.matches(cleaned)) return false
        val salt = ByteArray(16)
        rng.nextBytes(salt)
        val hash = pbkdf2(cleaned, salt, PIN_ITERS)
        prefs.edit()
            .putString("pin_hash_$scope", Base64.getEncoder().encodeToString(hash))
            .putString("pin_salt_$scope", Base64.getEncoder().encodeToString(salt))
            .putInt("pin_iters_$scope", PIN_ITERS)
            .putBoolean("pin_synced_$scope", false)
            .putInt("pin_fails_$scope", 0)
            .putLong("pin_lock_until_$scope", 0L)
            .apply()
        Arrays.fill(hash, 0.toByte())
        return true
    }

    fun clearPin(scope: String) {
        prefs.edit()
            .remove("pin_hash_$scope")
            .remove("pin_salt_$scope")
            .remove("pin_iters_$scope")
            .putBoolean("pin_synced_$scope", false)
            .putInt("pin_fails_$scope", 0)
            .putLong("pin_lock_until_$scope", 0L)
            .apply()
    }

    fun pinLockoutSecondsRemaining(scope: String): Long {
        val until = prefs.getLong("pin_lock_until_$scope", 0L)
        val left = until - System.currentTimeMillis()
        return if (left > 0L) (left / 1000L) + 1L else 0L
    }

    /**
     * Returns:
     *   1  -> PIN verified
     *   0  -> incorrect / malformed PIN
     *  -1  -> locked out (5 failed attempts -> 60s cooldown)
     * Matches DIY Tools `window.RKAndroid.verifyPin(pin)` contract directly.
     */
    fun verifyPin(scope: String, pin: String): Int {
        if (pinLockoutSecondsRemaining(scope) > 0L) return -1
        val storedHashB64 = prefs.getString("pin_hash_$scope", null) ?: return 0
        val saltB64 = prefs.getString("pin_salt_$scope", null) ?: return 0
        val iters = prefs.getInt("pin_iters_$scope", PIN_ITERS)
        val cleaned = pin.trim()
        if (!PIN_REGEX.matches(cleaned)) return recordPinFailure(scope)

        val salt = Base64.getDecoder().decode(saltB64)
        val expected = Base64.getDecoder().decode(storedHashB64)
        val actual = pbkdf2(cleaned, salt, iters)
        val match = MessageDigest.isEqual(expected, actual)
        Arrays.fill(actual, 0.toByte())
        Arrays.fill(expected, 0.toByte())

        return if (match) {
            prefs.edit()
                .putInt("pin_fails_$scope", 0)
                .putLong("pin_lock_until_$scope", 0L)
                .apply()
            noteActivity(scope)
            1
        } else {
            recordPinFailure(scope)
        }
    }

    private fun recordPinFailure(scope: String): Int {
        val fails = prefs.getInt("pin_fails_$scope", 0) + 1
        return if (fails >= MAX_PIN_ATTEMPTS) {
            prefs.edit()
                .putInt("pin_fails_$scope", 0)
                .putLong("pin_lock_until_$scope", System.currentTimeMillis() + LOCKOUT_MS)
                .apply()
            -1
        } else {
            prefs.edit().putInt("pin_fails_$scope", fails).apply()
            0
        }
    }

    private fun pbkdf2(secret: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = secret.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            Arrays.fill(chars, '\u0000')
        }
    }

    companion object {
        const val SCOPE_FINVAULT = "fv"
        const val SCOPE_DIY = "diy"
        private const val PREFS_NAME = "finvault_secure_prefs"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "finvault_device_store_key"
        private const val AES_GCM = "AES/GCM/NoPadding"
        private const val PIN_ITERS = 120_000
        private const val MAX_PIN_ATTEMPTS = 5
        private const val LOCKOUT_MS = 60_000L
        private val PIN_REGEX = Regex("^\\d{4,8}$")
    }
}
