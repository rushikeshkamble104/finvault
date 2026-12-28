package com.finvault.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Pure-JDK PBKDF2-HMAC-SHA256 (600,000 iterations) hasher and CSPRNG token generator.
 */
public final class PasswordPinHasher {

    public static final int DEFAULT_ITERATIONS = 600_000;
    private static final int KEY_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordPinHasher() {
    }

    public record HashedSecret(String hashB64, String saltB64, int iterations) {
    }

    public static HashedSecret hash(String secret) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] derived = derive(secret, salt, DEFAULT_ITERATIONS);
        try {
            return new HashedSecret(
                    Base64.getEncoder().encodeToString(derived),
                    Base64.getEncoder().encodeToString(salt),
                    DEFAULT_ITERATIONS
            );
        } finally {
            Arrays.fill(derived, (byte) 0);
        }
    }

    public static boolean verify(String secret, String expectedHashB64, String saltB64, int iterations) {
        if (secret == null || expectedHashB64 == null || saltB64 == null || iterations < 100_000) {
            return false;
        }
        byte[] salt = Base64.getDecoder().decode(saltB64);
        byte[] expected = Base64.getDecoder().decode(expectedHashB64);
        byte[] actual = derive(secret, salt, iterations);
        try {
            return MessageDigest.isEqual(actual, expected);
        } finally {
            Arrays.fill(actual, (byte) 0);
            Arrays.fill(expected, (byte) 0);
        }
    }

    public static String randomOpaqueToken() {
        byte[] bytes = new byte[48];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String sha256Hex(String raw) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static byte[] derive(String secret, byte[] salt, int iterations) {
        char[] chars = secret.toCharArray();
        PBEKeySpec spec = new PBEKeySpec(chars, salt, iterations, KEY_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 unavailable", e);
        } finally {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
        }
    }
}
