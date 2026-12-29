package com.finvault.mobile.crypto

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure JVM/Android AES-256-GCM + PBKDF2-HMAC-SHA256 vault engine.
 * Wire-compatible with FinVault Desktop (Spring Boot) and standalone vault-service (fvault-v1).
 */
class VaultCryptoEngine(
    private val defaultIterations: Int = DEFAULT_KDF_ITERATIONS,
    private val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
) {
    data class VaultConfigData(
        val kdfAlgorithm: String,
        val kdfIterations: Int,
        val saltB64: String,
        val verifierCipherB64: String,
        val verifierIvB64: String,
    )

    data class EncryptedPayload(
        val cipherB64: String,
        val ivB64: String,
    )

    class VaultLockedException(message: String) : IllegalStateException(message)
    class VaultRateLimitException(val waitSeconds: Long) :
        IllegalStateException("Too many failed attempts. Try again in ${waitSeconds}s.")

    private val random = SecureRandom()

    @Volatile
    private var activeKeyBytes: ByteArray? = null

    @Volatile
    private var lastActivityMs: Long = 0L

    @Volatile
    private var failedAttempts: Int = 0

    @Volatile
    private var lockoutUntilMs: Long = 0L

    @Synchronized
    fun isUnlocked(): Boolean {
        checkIdleExpiry()
        return activeKeyBytes != null
    }

    @Synchronized
    fun lockoutSecondsRemaining(): Long {
        val diff = lockoutUntilMs - System.currentTimeMillis()
        return if (diff > 0L) (diff / 1000L) + 1L else 0L
    }

    @Synchronized
    fun createConfig(passphrase: String): VaultConfigData {
        require(passphrase.length >= 8) { "Master passphrase must be at least 8 characters." }
        val salt = ByteArray(16)
        random.nextBytes(salt)
        val keyBytes = deriveKeyBytes(passphrase, salt, defaultIterations)
        val verifier = encryptWithKeyBytes(keyBytes, VERIFIER_PLAINTEXT)
        clearActiveKey()
        activeKeyBytes = keyBytes
        lastActivityMs = System.currentTimeMillis()
        failedAttempts = 0
        lockoutUntilMs = 0L
        return VaultConfigData(
            kdfAlgorithm = KDF_ALGO,
            kdfIterations = defaultIterations,
            saltB64 = Base64.getEncoder().encodeToString(salt),
            verifierCipherB64 = verifier.cipherB64,
            verifierIvB64 = verifier.ivB64,
        )
    }

    @Synchronized
    fun unlock(passphrase: String, config: VaultConfigData): Boolean {
        val wait = lockoutSecondsRemaining()
        if (wait > 0L) {
            throw VaultRateLimitException(wait)
        }
        validateConfig(config)
        val salt = Base64.getDecoder().decode(config.saltB64)
        val candidate = deriveKeyBytes(passphrase, salt, config.kdfIterations)
        return try {
            val plain = decryptWithKeyBytes(candidate, config.verifierCipherB64, config.verifierIvB64)
            if (plain == VERIFIER_PLAINTEXT) {
                clearActiveKey()
                activeKeyBytes = candidate
                lastActivityMs = System.currentTimeMillis()
                failedAttempts = 0
                lockoutUntilMs = 0L
                true
            } else {
                Arrays.fill(candidate, 0.toByte())
                recordFailure()
                false
            }
        } catch (_: Exception) {
            Arrays.fill(candidate, 0.toByte())
            recordFailure()
            false
        }
    }

    @Synchronized
    fun lock() {
        clearActiveKey()
    }

    @Synchronized
    fun encrypt(plaintext: String): EncryptedPayload {
        val key = requireKeyBytes()
        return encryptWithKeyBytes(key, plaintext)
    }

    @Synchronized
    fun decrypt(cipherB64: String, ivB64: String): String {
        val key = requireKeyBytes()
        return decryptWithKeyBytes(key, cipherB64, ivB64)
    }

    /**
     * Stateless one-shot decrypt: derives key in a local buffer, decrypts one record,
     * and zeroizes the derived key immediately in `finally`. Nothing is kept in RAM.
     */
    fun decryptOnce(passphrase: String, config: VaultConfigData, cipherB64: String, ivB64: String): String {
        validateConfig(config)
        val salt = Base64.getDecoder().decode(config.saltB64)
        val key = deriveKeyBytes(passphrase, salt, config.kdfIterations)
        return try {
            val verified = decryptWithKeyBytes(key, config.verifierCipherB64, config.verifierIvB64)
            if (verified != VERIFIER_PLAINTEXT) throw SecurityException("Invalid master passphrase.")
            decryptWithKeyBytes(key, cipherB64, ivB64)
        } finally {
            Arrays.fill(key, 0.toByte())
        }
    }

    /**
     * Stateless one-shot encrypt: verifies master passphrase against config, encrypts one
     * record, and zeroizes the derived key immediately in `finally`. Nothing is kept in RAM.
     */
    fun encryptOnce(passphrase: String, config: VaultConfigData, plaintext: String): EncryptedPayload {
        validateConfig(config)
        val salt = Base64.getDecoder().decode(config.saltB64)
        val key = deriveKeyBytes(passphrase, salt, config.kdfIterations)
        return try {
            val verified = decryptWithKeyBytes(key, config.verifierCipherB64, config.verifierIvB64)
            if (verified != VERIFIER_PLAINTEXT) throw SecurityException("Invalid master passphrase.")
            encryptWithKeyBytes(key, plaintext)
        } finally {
            Arrays.fill(key, 0.toByte())
        }
    }

    /**
     * Creates a new vault config without caching the derived key in RAM.
     */
    fun createConfigStateless(passphrase: String): VaultConfigData {
        require(passphrase.length >= 8) { "Master passphrase must be at least 8 characters." }
        val salt = ByteArray(16)
        random.nextBytes(salt)
        val keyBytes = deriveKeyBytes(passphrase, salt, defaultIterations)
        return try {
            val verifier = encryptWithKeyBytes(keyBytes, VERIFIER_PLAINTEXT)
            VaultConfigData(
                kdfAlgorithm = KDF_ALGO,
                kdfIterations = defaultIterations,
                saltB64 = Base64.getEncoder().encodeToString(salt),
                verifierCipherB64 = verifier.cipherB64,
                verifierIvB64 = verifier.ivB64,
            )
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    fun validateConfig(config: VaultConfigData) {
        require(config.kdfAlgorithm == KDF_ALGO) { "Unsupported KDF algorithm: ${config.kdfAlgorithm}" }
        require(config.kdfIterations in MIN_KDF_ITERATIONS..MAX_KDF_ITERATIONS) {
            "KDF iterations must be between $MIN_KDF_ITERATIONS and $MAX_KDF_ITERATIONS"
        }
        val salt = Base64.getDecoder().decode(config.saltB64)
        require(salt.size >= 16) { "Salt must be at least 16 bytes." }
        val iv = Base64.getDecoder().decode(config.verifierIvB64)
        require(iv.size == GCM_IV_BYTES) { "Verifier IV must be $GCM_IV_BYTES bytes." }
    }

    private fun checkIdleExpiry() {
        if (activeKeyBytes != null && idleTimeoutMs > 0L && lastActivityMs > 0L) {
            if (System.currentTimeMillis() - lastActivityMs >= idleTimeoutMs) {
                clearActiveKey()
            }
        }
    }

    private fun requireKeyBytes(): ByteArray {
        checkIdleExpiry()
        val key = activeKeyBytes ?: throw VaultLockedException("Vault is locked. Unlock first.")
        lastActivityMs = System.currentTimeMillis()
        return key
    }

    private fun clearActiveKey() {
        activeKeyBytes?.let { Arrays.fill(it, 0.toByte()) }
        activeKeyBytes = null
        lastActivityMs = 0L
    }

    private fun recordFailure() {
        failedAttempts++
        if (failedAttempts >= MAX_FAILED_BEFORE_LOCKOUT) {
            val exp = (failedAttempts - MAX_FAILED_BEFORE_LOCKOUT).coerceAtMost(6)
            val delayMs = (BASE_LOCKOUT_MS * (1L shl exp)).coerceAtMost(MAX_LOCKOUT_MS)
            lockoutUntilMs = System.currentTimeMillis() + delayMs
        }
    }

    private fun deriveKeyBytes(passphrase: String, salt: ByteArray, iterations: Int): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGO)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            Arrays.fill(chars, '\u0000')
        }
    }

    private fun encryptWithKeyBytes(keyBytes: ByteArray, plaintext: String): EncryptedPayload {
        val iv = ByteArray(GCM_IV_BYTES)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return EncryptedPayload(
            cipherB64 = Base64.getEncoder().encodeToString(ct),
            ivB64 = Base64.getEncoder().encodeToString(iv),
        )
    }

    private fun decryptWithKeyBytes(keyBytes: ByteArray, cipherB64: String, ivB64: String): String {
        val iv = Base64.getDecoder().decode(ivB64)
        val ct = Base64.getDecoder().decode(cipherB64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val pt = cipher.doFinal(ct)
        return String(pt, StandardCharsets.UTF_8)
    }

    companion object {
        const val KDF_ALGO = "PBKDF2WithHmacSHA256"
        const val DEFAULT_KDF_ITERATIONS = 600_000
        const val MIN_KDF_ITERATIONS = 100_000
        const val MAX_KDF_ITERATIONS = 2_000_000
        const val KEY_BITS = 256
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val VERIFIER_PLAINTEXT = "FINVAULT_VERIFIED_V1"
        const val DEFAULT_IDLE_TIMEOUT_MS = 15 * 60 * 1000L
        const val MAX_FAILED_BEFORE_LOCKOUT = 5
        const val BASE_LOCKOUT_MS = 5_000L
        const val MAX_LOCKOUT_MS = 300_000L

        fun computeTxnDedupHash(
            txnDate: String,
            merchant: String,
            amount: Double,
            txnType: String,
            source: String,
        ): String {
            val normalizedAmt = java.math.BigDecimal.valueOf(amount).stripTrailingZeros().toPlainString()
            val canonical = "$txnDate|${merchant.trim().uppercase()}|$normalizedAmt|${txnType.trim().uppercase()}|${source.trim().uppercase()}"
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}
