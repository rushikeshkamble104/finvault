package com.finvault.security;

import com.finvault.config.AppProperties;
import com.finvault.vault.VaultCryptoService;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

@Component
public class ServerSecretCipher {

    private static final String PREFIX_ENV = "env:";
    private static final String PREFIX_VAULT = "vault:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKey serverKey;
    private final VaultCryptoService vaultCrypto;
    private final SecureRandom random = new SecureRandom();

    public ServerSecretCipher(AppProperties properties, VaultCryptoService vaultCrypto) {
        this.vaultCrypto = vaultCrypto;
        String raw = properties != null && properties.serverKey() != null ? properties.serverKey().trim() : "";
        if (!raw.isEmpty()) {
            byte[] decoded = Base64.getDecoder().decode(raw);
            if (decoded.length != 32) {
                throw new IllegalStateException("FINVAULT_SERVER_KEY must be a Base64-encoded 32-byte key");
            }
            this.serverKey = new SecretKeySpec(decoded, "AES");
        } else {
            this.serverKey = null;
        }
    }

    public boolean canPersistSecrets() {
        return serverKey != null || vaultCrypto.isUnlocked();
    }

    public EncryptedSecret encrypt(String plaintext) {
        if (plaintext == null || plaintext.isEmpty()) return new EncryptedSecret("", "");
        if (serverKey != null) {
            try {
                byte[] iv = new byte[IV_BYTES];
                random.nextBytes(iv);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, serverKey, new GCMParameterSpec(TAG_BITS, iv));
                byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
                return new EncryptedSecret(PREFIX_ENV + Base64.getEncoder().encodeToString(ct), Base64.getEncoder().encodeToString(iv));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Failed to encrypt IMAP credential", e);
            }
        }
        if (vaultCrypto.isUnlocked()) {
            VaultCryptoService.EncryptedPayload p = vaultCrypto.encrypt(plaintext);
            return new EncryptedSecret(PREFIX_VAULT + p.cipherB64(), p.ivB64());
        }
        throw new IllegalStateException("Unlock the local vault or set FINVAULT_SERVER_KEY to save IMAP app passwords.");
    }

    public String decrypt(String encryptedSecret, String ivB64) {
        if (encryptedSecret == null || encryptedSecret.isBlank() || ivB64 == null || ivB64.isBlank()) return "";
        if (encryptedSecret.startsWith(PREFIX_ENV)) {
            if (serverKey == null) throw new IllegalStateException("FINVAULT_SERVER_KEY is required.");
            try {
                byte[] iv = Base64.getDecoder().decode(ivB64);
                byte[] ct = Base64.getDecoder().decode(encryptedSecret.substring(PREFIX_ENV.length()));
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, serverKey, new GCMParameterSpec(TAG_BITS, iv));
                return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Failed to decrypt stored IMAP credential", e);
            }
        }
        if (encryptedSecret.startsWith(PREFIX_VAULT)) {
            return vaultCrypto.decrypt(encryptedSecret.substring(PREFIX_VAULT.length()), ivB64);
        }
        return vaultCrypto.decrypt(encryptedSecret, ivB64);
    }

    public record EncryptedSecret(String cipherText, String ivB64) {
    }
}
