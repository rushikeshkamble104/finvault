package com.finvault.vault;

import com.finvault.config.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages the in-memory AES-256-GCM vault key derived from the user's master passphrase.
 * The derived key never touches disk and auto-locks after inactivity.
 */
@Service
public class VaultCryptoService {

    private static final String KDF_ALGO = "PBKDF2WithHmacSHA256";
    private static final int KDF_ITERATIONS = 600_000;
    private static final int MIN_KDF_ITERATIONS = 100_000;
    private static final int MAX_KDF_ITERATIONS = 2_000_000;
    private static final int KEY_BITS = 256;
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String VERIFIER_PLAINTEXT = "FINVAULT_VERIFIED_V1";
    private static final long HEALTH_CACHE_TTL_MS = 5_000L;
    private static final int MAX_FAILED_BEFORE_LOCKOUT = 5;
    private static final long BASE_LOCKOUT_MS = 5_000L;
    private static final long MAX_LOCKOUT_MS = 300_000L;

    private final JdbcTemplate jdbc;
    private final VaultServiceClient remoteClient;
    private final long idleTimeoutMs;
    private final SecureRandom secureRandom = new SecureRandom();
    private volatile SecretKey activeKey;
    private volatile long lastActivityMs;
    private volatile int failedAttempts;
    private volatile long lockoutUntilMs;
    private volatile long lastHealthCheckMs;
    private volatile boolean lastRemoteAvailable;
    private final ConcurrentHashMap<Long, UserVaultState> userStates = new ConcurrentHashMap<>();

    private static final class UserVaultState {
        volatile SecretKey activeKey;
        volatile long lastActivityMs;
        volatile int failedAttempts;
        volatile long lockoutUntilMs;
    }

    public VaultCryptoService(JdbcTemplate jdbc) {
        this(jdbc, null, 900_000L);
    }

    public VaultCryptoService(JdbcTemplate jdbc, VaultServiceClient remoteClient) {
        this(jdbc, remoteClient, 900_000L);
    }

    @Autowired
    public VaultCryptoService(JdbcTemplate jdbc, VaultServiceClient remoteClient, AppProperties properties) {
        this(jdbc, remoteClient, properties != null ? properties.effectiveVaultIdleTimeoutSeconds() * 1000L : 900_000L);
    }

    public VaultCryptoService(JdbcTemplate jdbc, VaultServiceClient remoteClient, long idleTimeoutMs) {
        this.jdbc = jdbc;
        this.remoteClient = remoteClient;
        this.idleTimeoutMs = Math.max(0L, idleTimeoutMs);
    }

    public boolean usingRemoteService() {
        if (remoteClient == null) return false;
        long now = System.currentTimeMillis();
        if (now - lastHealthCheckMs > HEALTH_CACHE_TTL_MS) {
            lastRemoteAvailable = remoteClient.isAvailable();
            lastHealthCheckMs = now;
        }
        return lastRemoteAvailable;
    }

    /**
     * Primary owner (lowest app_users.id) keeps seamless compatibility with the standalone
     * ~/.personal-vault/vault.db microservice and legacy singleton tables.
     * Every secondary user gets fully isolated per-user PostgreSQL vault config/secrets
     * and an independent in-memory AES-256-GCM key.
     */
    public boolean isPrimaryUser(Long userId) {
        if (userId == null) return true;
        Long minId = jdbc.queryForObject("SELECT MIN(id) FROM app_users", Long.class);
        return minId == null || Objects.equals(userId, minId);
    }

    public boolean usingRemoteService(Long userId) {
        return isPrimaryUser(userId) && usingRemoteService();
    }

    private UserVaultState stateFor(Long userId) {
        return userStates.computeIfAbsent(userId, k -> new UserVaultState());
    }

    private void checkIdleExpiry(UserVaultState st) {
        if (st.activeKey != null && idleTimeoutMs > 0 && st.lastActivityMs > 0
                && (System.currentTimeMillis() - st.lastActivityMs) >= idleTimeoutMs) {
            st.activeKey = null;
            st.lastActivityMs = 0L;
        }
    }

    private void recordFailedAttempt(UserVaultState st) {
        st.failedAttempts++;
        if (st.failedAttempts >= MAX_FAILED_BEFORE_LOCKOUT) {
            int exp = Math.min(6, st.failedAttempts - MAX_FAILED_BEFORE_LOCKOUT);
            long delay = Math.min(MAX_LOCKOUT_MS, BASE_LOCKOUT_MS * (1L << exp));
            st.lockoutUntilMs = System.currentTimeMillis() + delay;
        }
    }

    public boolean isInitialized(Long userId) {
        if (isPrimaryUser(userId)) return isInitialized();
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM user_vault_configs WHERE user_id = ?",
                Integer.class,
                userId
        );
        return count != null && count > 0;
    }

    public boolean isUnlocked(Long userId) {
        if (isPrimaryUser(userId)) return isUnlocked();
        UserVaultState st = userStates.get(userId);
        if (st == null) return false;
        checkIdleExpiry(st);
        return st.activeKey != null;
    }

    public void initializeVault(Long userId, String masterPassphrase) {
        if (isPrimaryUser(userId)) {
            initializeVault(masterPassphrase);
            return;
        }
        if (masterPassphrase == null || masterPassphrase.length() < 8) {
            throw new IllegalArgumentException("Master passphrase must be at least 8 characters");
        }
        UserVaultState st = stateFor(userId);
        synchronized (st) {
            if (isInitialized(userId)) {
                throw new IllegalStateException("Vault is already initialized");
            }
            byte[] salt = new byte[16];
            secureRandom.nextBytes(salt);
            SecretKey key = deriveKey(masterPassphrase, salt, KDF_ITERATIONS);
            EncryptedPayload verifier = encryptWithKey(key, VERIFIER_PLAINTEXT);
            jdbc.update(
                    """
                    INSERT INTO user_vault_configs (user_id, kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    userId,
                    KDF_ALGO,
                    KDF_ITERATIONS,
                    Base64.getEncoder().encodeToString(salt),
                    verifier.cipherB64(),
                    verifier.ivB64()
            );
            st.activeKey = key;
            st.lastActivityMs = System.currentTimeMillis();
            st.failedAttempts = 0;
            st.lockoutUntilMs = 0L;
        }
    }

    public boolean unlockVault(Long userId, String masterPassphrase) {
        if (isPrimaryUser(userId)) {
            return unlockVault(masterPassphrase);
        }
        UserVaultState st = stateFor(userId);
        synchronized (st) {
            long now = System.currentTimeMillis();
            if (now < st.lockoutUntilMs) {
                long waitSec = Math.max(1L, (st.lockoutUntilMs - now) / 1000L);
                throw new IllegalStateException("Too many failed attempts. Try again in " + waitSec + " seconds.");
            }
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM user_vault_configs WHERE user_id = ?",
                    userId
            );
            if (rows.isEmpty()) {
                throw new IllegalStateException("Vault is not initialized yet");
            }
            Map<String, Object> cfg = rows.get(0);
            int iterations = ((Number) cfg.get("kdf_iterations")).intValue();
            if (iterations < MIN_KDF_ITERATIONS || iterations > MAX_KDF_ITERATIONS) {
                throw new IllegalStateException("Stored KDF iteration count is outside allowed bounds");
            }
            byte[] salt = Base64.getDecoder().decode((String) cfg.get("salt_b64"));
            String cipherB64 = (String) cfg.get("verifier_cipher_b64");
            String ivB64 = (String) cfg.get("verifier_iv_b64");

            SecretKey candidate = deriveKey(masterPassphrase, salt, iterations);
            try {
                String decrypted = decryptWithKey(candidate, cipherB64, ivB64);
                if (!VERIFIER_PLAINTEXT.equals(decrypted)) {
                    recordFailedAttempt(st);
                    return false;
                }
                st.activeKey = candidate;
                st.lastActivityMs = System.currentTimeMillis();
                st.failedAttempts = 0;
                st.lockoutUntilMs = 0L;
                return true;
            } catch (IllegalStateException ex) {
                recordFailedAttempt(st);
                return false;
            }
        }
    }

    public void lockVault(Long userId) {
        if (isPrimaryUser(userId)) {
            lockVault();
            return;
        }
        UserVaultState st = userStates.remove(userId);
        if (st != null) {
            st.activeKey = null;
            st.lastActivityMs = 0L;
        }
    }

    public boolean wipeVaultForUser(Long userId) {
        if (isPrimaryUser(userId)) {
            return wipeVault();
        }
        userStates.remove(userId);
        jdbc.update("DELETE FROM user_vault_secrets WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM user_vault_configs WHERE user_id = ?", userId);
        return true;
    }

    public Map<String, Object> exportEncryptedBundle(Long userId) {
        if (isPrimaryUser(userId)) {
            return exportEncryptedBundle();
        }
        List<Map<String, Object>> cfgRows = jdbc.queryForList(
                "SELECT kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM user_vault_configs WHERE user_id = ?",
                userId
        );
        if (cfgRows.isEmpty()) {
            throw new IllegalStateException("Vault is not initialized yet");
        }
        Map<String, Object> cfg = cfgRows.get(0);
        List<Map<String, Object>> secrets = jdbc.queryForList(
                "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM user_vault_secrets WHERE user_id = ? ORDER BY label",
                userId
        );
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("format", "fvault-v1");
        bundle.put("kdf_algorithm", cfg.get("kdf_algorithm"));
        bundle.put("kdf_iterations", cfg.get("kdf_iterations"));
        bundle.put("salt_b64", cfg.get("salt_b64"));
        bundle.put("verifier_cipher_b64", cfg.get("verifier_cipher_b64"));
        bundle.put("verifier_iv_b64", cfg.get("verifier_iv_b64"));
        bundle.put("secrets", secrets);
        return bundle;
    }

    public EncryptedPayload encrypt(Long userId, String plaintext) {
        if (isPrimaryUser(userId)) {
            return encrypt(plaintext);
        }
        return encryptWithKey(requireKey(userId), plaintext);
    }

    public String decrypt(Long userId, String cipherB64, String ivB64) {
        if (isPrimaryUser(userId)) {
            return decrypt(cipherB64, ivB64);
        }
        return decryptWithKey(requireKey(userId), cipherB64, ivB64);
    }

    private SecretKey requireKey(Long userId) {
        UserVaultState st = userStates.get(userId);
        if (st == null) {
            throw new IllegalStateException("Vault is locked. Unlock with your master passphrase first.");
        }
        checkIdleExpiry(st);
        SecretKey key = st.activeKey;
        if (key == null) {
            throw new IllegalStateException("Vault is locked. Unlock with your master passphrase first.");
        }
        st.lastActivityMs = System.currentTimeMillis();
        return key;
    }

    private void ensureLegacyMigratedToRemote() {
        if (!usingRemoteService()) return;
        Map<String, Object> st = remoteClient.status();
        if (st != null && Boolean.TRUE.equals(st.get("initialized"))) {
            return;
        }
        List<Map<String, Object>> cfgRows = jdbc.queryForList(
                "SELECT kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM vault_config WHERE id = 1"
        );
        if (cfgRows.isEmpty()) return;
        Map<String, Object> cfg = cfgRows.get(0);
        List<Map<String, Object>> secretRows = jdbc.queryForList(
                "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets ORDER BY id"
        );
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("kdf_algorithm", cfg.get("kdf_algorithm"));
        payload.put("kdf_iterations", cfg.get("kdf_iterations"));
        payload.put("salt_b64", cfg.get("salt_b64"));
        payload.put("verifier_cipher_b64", cfg.get("verifier_cipher_b64"));
        payload.put("verifier_iv_b64", cfg.get("verifier_iv_b64"));
        payload.put("secrets", secretRows);
        remoteClient.migrateFromLegacy(payload);
    }

    public boolean isInitialized() {
        if (usingRemoteService()) {
            ensureLegacyMigratedToRemote();
            Map<String, Object> st = remoteClient.status();
            return st != null && Boolean.TRUE.equals(st.get("initialized"));
        }
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM vault_config WHERE id = 1", Integer.class);
        return count != null && count > 0;
    }

    public boolean isUnlocked() {
        if (usingRemoteService()) {
            Map<String, Object> st = remoteClient.status();
            return st != null && Boolean.TRUE.equals(st.get("unlocked"));
        }
        checkIdleExpiry();
        return activeKey != null;
    }

    private void checkIdleExpiry() {
        if (activeKey != null && idleTimeoutMs > 0 && lastActivityMs > 0
                && (System.currentTimeMillis() - lastActivityMs) >= idleTimeoutMs) {
            this.activeKey = null;
            this.lastActivityMs = 0L;
        }
    }

    public synchronized void initializeVault(String masterPassphrase) {
        if (masterPassphrase == null || masterPassphrase.length() < 8) {
            throw new IllegalArgumentException("Master passphrase must be at least 8 characters");
        }
        if (usingRemoteService()) {
            ensureLegacyMigratedToRemote();
            remoteClient.init(masterPassphrase);
            return;
        }
        if (isInitialized()) {
            throw new IllegalStateException("Vault is already initialized");
        }
        byte[] salt = new byte[16];
        secureRandom.nextBytes(salt);
        SecretKey key = deriveKey(masterPassphrase, salt, KDF_ITERATIONS);
        EncryptedPayload verifier = encryptWithKey(key, VERIFIER_PLAINTEXT);

        jdbc.update(
                """
                INSERT INTO vault_config (id, kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64)
                VALUES (1, ?, ?, ?, ?, ?)
                """,
                KDF_ALGO,
                KDF_ITERATIONS,
                Base64.getEncoder().encodeToString(salt),
                verifier.cipherB64(),
                verifier.ivB64()
        );
        this.activeKey = key;
        this.lastActivityMs = System.currentTimeMillis();
        this.failedAttempts = 0;
        this.lockoutUntilMs = 0L;
    }

    public synchronized boolean unlockVault(String masterPassphrase) {
        if (usingRemoteService()) {
            ensureLegacyMigratedToRemote();
            try {
                return remoteClient.unlock(masterPassphrase);
            } catch (org.springframework.web.client.HttpClientErrorException.Unauthorized e) {
                return false;
            } catch (org.springframework.web.client.HttpClientErrorException.TooManyRequests e) {
                throw new IllegalStateException("Too many failed attempts. Please wait before trying again.");
            } catch (org.springframework.web.client.HttpClientErrorException.BadRequest e) {
                throw new IllegalStateException("Vault is not initialized yet");
            }
        }
        long now = System.currentTimeMillis();
        if (now < lockoutUntilMs) {
            long waitSec = Math.max(1L, (lockoutUntilMs - now) / 1000L);
            throw new IllegalStateException("Too many failed attempts. Try again in " + waitSec + " seconds.");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM vault_config WHERE id = 1"
        );
        if (rows.isEmpty()) {
            throw new IllegalStateException("Vault is not initialized yet");
        }
        Map<String, Object> cfg = rows.get(0);
        int iterations = ((Number) cfg.get("kdf_iterations")).intValue();
        if (iterations < MIN_KDF_ITERATIONS || iterations > MAX_KDF_ITERATIONS) {
            throw new IllegalStateException("Stored KDF iteration count is outside allowed bounds");
        }
        byte[] salt = Base64.getDecoder().decode((String) cfg.get("salt_b64"));
        String cipherB64 = (String) cfg.get("verifier_cipher_b64");
        String ivB64 = (String) cfg.get("verifier_iv_b64");

        SecretKey candidate = deriveKey(masterPassphrase, salt, iterations);
        try {
            String decrypted = decryptWithKey(candidate, cipherB64, ivB64);
            if (!VERIFIER_PLAINTEXT.equals(decrypted)) {
                recordFailedAttempt();
                return false;
            }
            this.activeKey = candidate;
            this.lastActivityMs = System.currentTimeMillis();
            this.failedAttempts = 0;
            this.lockoutUntilMs = 0L;
            return true;
        } catch (IllegalStateException ex) {
            recordFailedAttempt();
            return false;
        }
    }

    private void recordFailedAttempt() {
        this.failedAttempts++;
        if (this.failedAttempts >= MAX_FAILED_BEFORE_LOCKOUT) {
            int exp = Math.min(6, this.failedAttempts - MAX_FAILED_BEFORE_LOCKOUT);
            long delay = Math.min(MAX_LOCKOUT_MS, BASE_LOCKOUT_MS * (1L << exp));
            this.lockoutUntilMs = System.currentTimeMillis() + delay;
        }
    }

    public synchronized void lockVault() {
        if (usingRemoteService()) {
            remoteClient.lock();
        }
        this.activeKey = null;
        this.lastActivityMs = 0L;
    }

    public synchronized boolean wipeVault() {
        this.activeKey = null;
        this.lastActivityMs = 0L;
        this.failedAttempts = 0;
        this.lockoutUntilMs = 0L;
        jdbc.update("DELETE FROM vault_secrets");
        jdbc.update("DELETE FROM vault_config");
        if (usingRemoteService()) {
            try {
                remoteClient.wipe();
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
        return true;
    }

    public Map<String, Object> exportEncryptedBundle() {
        if (usingRemoteService()) {
            return remoteClient.exportEncryptedBundle();
        }
        List<Map<String, Object>> cfgRows = jdbc.queryForList(
                "SELECT kdf_algorithm, kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM vault_config WHERE id = 1"
        );
        if (cfgRows.isEmpty()) {
            throw new IllegalStateException("Vault is not initialized yet");
        }
        Map<String, Object> cfg = cfgRows.get(0);
        List<Map<String, Object>> secrets = jdbc.queryForList(
                "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets ORDER BY label"
        );
        Map<String, Object> bundle = new LinkedHashMap<>();
        bundle.put("format", "fvault-v1");
        bundle.put("kdf_algorithm", cfg.get("kdf_algorithm"));
        bundle.put("kdf_iterations", cfg.get("kdf_iterations"));
        bundle.put("salt_b64", cfg.get("salt_b64"));
        bundle.put("verifier_cipher_b64", cfg.get("verifier_cipher_b64"));
        bundle.put("verifier_iv_b64", cfg.get("verifier_iv_b64"));
        bundle.put("secrets", secrets);
        return bundle;
    }

    public EncryptedPayload encrypt(String plaintext) {
        if (usingRemoteService()) {
            Map<String, Object> res = remoteClient.encrypt(plaintext);
            return new EncryptedPayload(String.valueOf(res.get("cipherB64")), String.valueOf(res.get("ivB64")));
        }
        SecretKey key = requireKey();
        return encryptWithKey(key, plaintext);
    }

    public String decrypt(String cipherB64, String ivB64) {
        if (usingRemoteService()) {
            return remoteClient.decrypt(cipherB64, ivB64);
        }
        SecretKey key = requireKey();
        return decryptWithKey(key, cipherB64, ivB64);
    }

    private SecretKey requireKey() {
        checkIdleExpiry();
        SecretKey key = this.activeKey;
        if (key == null) {
            throw new IllegalStateException("Vault is locked. Unlock with your master passphrase first.");
        }
        this.lastActivityMs = System.currentTimeMillis();
        return key;
    }

    private SecretKey deriveKey(String passphrase, byte[] salt, int iterations) {
        char[] chars = passphrase.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, salt, iterations, KEY_BITS);
        byte[] encoded = null;
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(KDF_ALGO);
            encoded = factory.generateSecret(spec).getEncoded();
            return new SecretKeySpec(encoded, "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to derive vault key", e);
        } finally {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
            if (encoded != null) {
                Arrays.fill(encoded, (byte) 0);
            }
        }
    }

    private EncryptedPayload encryptWithKey(SecretKey key, String plaintext) {
        try {
            byte[] iv = new byte[GCM_IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new EncryptedPayload(
                    Base64.getEncoder().encodeToString(ciphertext),
                    Base64.getEncoder().encodeToString(iv)
            );
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    private String decryptWithKey(SecretKey key, String cipherB64, String ivB64) {
        try {
            byte[] iv = Base64.getDecoder().decode(ivB64);
            byte[] ciphertext = Base64.getDecoder().decode(cipherB64);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plain = cipher.doFinal(ciphertext);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Decryption failed", e);
        }
    }

    public record EncryptedPayload(String cipherB64, String ivB64) {
    }
}
