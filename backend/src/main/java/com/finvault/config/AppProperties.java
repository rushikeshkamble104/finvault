package com.finvault.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "finvault")
public record AppProperties(
        String storageRoot,
        String workerUrl,
        String vaultServiceUrl,
        String ollamaUrl,
        String ollamaModel,
        String ollamaKeepAlive,
        GmailOAuthProperties gmail
) {
    public record GmailOAuthProperties(
            String clientId,
            String clientSecret,
            String redirectUri
    ) {
    }
}
