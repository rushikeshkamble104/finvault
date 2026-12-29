package com.finvault.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(prefix = "finvault")
public record AppProperties(
        String storageRoot,
        String workerUrl,
        String vaultServiceUrl,
        String ollamaUrl,
        String ollamaModel,
        String ollamaKeepAlive,
        GmailOAuthProperties gmail,
        String workerToken,
        String vaultToken,
        String apiToken,
        String allowedOrigins,
        Integer vaultIdleTimeoutSeconds,
        Boolean authRequired,
        Boolean allowSignup,
        String retentionMode,
        String serverKey,
        GoldProperties gold
) {
    @ConstructorBinding
    public AppProperties {
    }

    public AppProperties(
            String storageRoot,
            String workerUrl,
            String vaultServiceUrl,
            String ollamaUrl,
            String ollamaModel,
            String ollamaKeepAlive,
            GmailOAuthProperties gmail
    ) {
        this(storageRoot, workerUrl, vaultServiceUrl, ollamaUrl, ollamaModel, ollamaKeepAlive, gmail,
                "", "", "", "http://localhost:5173,http://127.0.0.1:5173", 900,
                true, true, "MINIMAL", "", new GoldProperties(""));
    }

    public int effectiveVaultIdleTimeoutSeconds() {
        return vaultIdleTimeoutSeconds == null ? 900 : Math.max(0, vaultIdleTimeoutSeconds);
    }

    public boolean isAuthRequired() {
        return authRequired == null || Boolean.TRUE.equals(authRequired);
    }

    public boolean isAllowSignup() {
        return allowSignup == null || Boolean.TRUE.equals(allowSignup);
    }

    public String effectiveRetentionMode() {
        if (retentionMode == null || retentionMode.isBlank()) return "MINIMAL";
        String up = retentionMode.trim().toUpperCase();
        return switch (up) {
            case "BALANCED", "FULL_ARCHIVE" -> up;
            default -> "MINIMAL";
        };
    }

    public record GmailOAuthProperties(
            String clientId,
            String clientSecret,
            String redirectUri
    ) {
    }

    public record GoldProperties(String priceApiUrl) {
    }
}
