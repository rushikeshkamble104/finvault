package com.finvault.vault;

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
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Manages the in-memory AES-256-GCM vault key derived from the user's master passphrase.
 * The derived key never touches disk.
 */
@Service
public class VaultCryptoService {

    private static final String KDF_ALGO = "PBKDF2WithHmacSHA256";
    private static final int KDF_ITERATIONS = 310_000;
    private static final int KEY_BITS = 256;
    private static final int GCM_IV_BYTES = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final String VERIFIER_PLAINTEXT = "FINVAULT_VERIFIED_V1";

    private final JdbcTemplate jdbc;
    private final VaultServiceClient remoteClient;
    private final SecureRandom secureRandom = new SecureRandom();
    private volatile SecretKey activeKey;

    public VaultCryptoService(JdbcTemplate jdbc) {
        this(jdbc, null);
    }

    @Autowired
    public VaultCryptoService(JdbcTemplate jdbc, VaultServiceClient remoteClient) {
        this.jdbc = jdbc;
        this.remoteClient = remoteClient;
    }

    public boolean usingRemoteService() {
        return remoteClient != null && remoteClient.isAvailable();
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
        return activeKey != null;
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
    }

    public synchronized boolean unlockVault(String masterPassphrase) {
        if (usingRemoteService()) {
            ensureLegacyMigratedToRemote();
            try {
                return remoteClient.unlock(masterPassphrase);
            } catch (org.springframework.web.client.HttpClientErrorException.Unauthorized e) {
                return false;
            } catch (org.springframework.web.client.HttpClientErrorException.BadRequest e) {
                throw new IllegalStateException("Vault is not initialized yet");
            }
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT kdf_iterations, salt_b64, verifier_cipher_b64, verifier_iv_b64 FROM vault_config WHERE id = 1"
        );
        if (rows.isEmpty()) {
            throw new IllegalStateException("Vault is not initialized yet");
        }
        Map<String, Object> cfg = rows.get(0);
        int iterations = ((Number) cfg.get("kdf_iterations")).intValue();
        byte[] salt = Base64.getDecoder().decode((String) cfg.get("salt_b64"));
        String cipherB64 = (String) cfg.get("verifier_cipher_b64");
        String ivB64 = (String) cfg.get("verifier_iv_b64");

        SecretKey candidate = deriveKey(masterPassphrase, salt, iterations);
        try {
            String decrypted = decryptWithKey(candidate, cipherB64, ivB64);
            if (!VERIFIER_PLAINTEXT.equals(decrypted)) {
                return false;
            }
            this.activeKey = candidate;
            return true;
        } catch (IllegalStateException ex) {
            return false;
        }
    }

    public synchronized void lockVault() {
        if (usingRemoteService()) {
            remoteClient.lock();
        }
        this.activeKey = null;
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
        SecretKey key = this.activeKey;
        if (key == null) {
            throw new IllegalStateException("Vault is locked. Unlock with your master passphrase first.");
        }
        return key;
    }

    private SecretKey deriveKey(String passphrase, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(passphrase.toCharArray(), salt, iterations, KEY_BITS);
            SecretKeyFactory factory = SecretKeyFactory.getInstance(KDF_ALGO);
            byte[] encoded = factory.generateSecret(spec).getEncoded();
            spec.clearPassword();
            return new SecretKeySpec(encoded, "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Failed to derive vault key", e);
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
