package com.finvault.gmail;

import com.finvault.config.AppProperties;
import com.finvault.vault.VaultCryptoService;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class GmailOAuthService {

    private static final String GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly";

    private final AppProperties properties;
    private final VaultCryptoService vaultCrypto;
    private final JdbcTemplate jdbc;
    private final RestClient restClient;
    private final Map<String, Instant> pendingStates = new ConcurrentHashMap<>();

    public GmailOAuthService(
            AppProperties properties,
            VaultCryptoService vaultCrypto,
            JdbcTemplate jdbc,
            RestClient.Builder restClientBuilder
    ) {
        this.properties = properties;
        this.vaultCrypto = vaultCrypto;
        this.jdbc = jdbc;
        this.restClient = restClientBuilder.build();
    }

    public boolean isConfigured() {
        var g = properties.gmail();
        return g != null && g.clientId() != null && !g.clientId().isBlank()
                && g.clientSecret() != null && !g.clientSecret().isBlank();
    }

    public String buildAuthorizationUrl(String emailHint) {
        if (!isConfigured()) {
            throw new IllegalStateException("FINVAULT_GMAIL_CLIENT_ID and FINVAULT_GMAIL_CLIENT_SECRET must be set.");
        }
        String state = UUID.randomUUID().toString();
        pendingStates.put(state, Instant.now().plusSeconds(900));

        UriComponentsBuilder builder = UriComponentsBuilder
                .fromUriString("https://accounts.google.com/o/oauth2/v2/auth")
                .queryParam("client_id", properties.gmail().clientId())
                .queryParam("redirect_uri", properties.gmail().redirectUri())
                .queryParam("response_type", "code")
                .queryParam("scope", GMAIL_READONLY_SCOPE)
                .queryParam("access_type", "offline")
                .queryParam("prompt", "consent")
                .queryParam("state", state);

        if (emailHint != null && !emailHint.isBlank()) {
            builder.queryParam("login_hint", emailHint.trim());
        }
        return builder.build().toUriString();
    }

    public String handleCallback(String code, String state) {
        Instant expiry = pendingStates.remove(state);
        if (expiry == null || expiry.isBefore(Instant.now())) {
            throw new IllegalArgumentException("Invalid or expired OAuth state");
        }
        if (!vaultCrypto.isUnlocked()) {
            throw new IllegalStateException("Unlock the master vault before connecting Gmail.");
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("client_id", properties.gmail().clientId());
        form.add("client_secret", properties.gmail().clientSecret());
        form.add("redirect_uri", properties.gmail().redirectUri());
        form.add("grant_type", "authorization_code");

        Map<String, Object> tokenResp = restClient.post()
                .uri("https://oauth2.googleapis.com/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        if (tokenResp == null || tokenResp.get("access_token") == null) {
            throw new IllegalStateException("Failed to exchange OAuth code for tokens");
        }

        String accessToken = tokenResp.get("access_token").toString();
        String refreshToken = tokenResp.get("refresh_token") != null ? tokenResp.get("refresh_token").toString() : null;

        Map<String, Object> profile = restClient.get()
                .uri("https://gmail.googleapis.com/gmail/v1/users/me/profile")
                .header("Authorization", "Bearer " + accessToken)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        String email = profile != null && profile.get("emailAddress") != null
                ? profile.get("emailAddress").toString().toLowerCase()
                : null;
        if (email == null) {
            throw new IllegalStateException("Unable to read Gmail email address from profile");
        }

        if (refreshToken != null) {
            VaultCryptoService.EncryptedPayload enc = vaultCrypto.encrypt(refreshToken);
            jdbc.update(
                    """
                    INSERT INTO gmail_accounts (email, encrypted_refresh_token, token_iv_b64, sync_status)
                    VALUES (?, ?, ?, 'CONNECTED')
                    ON CONFLICT (email) DO UPDATE SET
                        encrypted_refresh_token = EXCLUDED.encrypted_refresh_token,
                        token_iv_b64 = EXCLUDED.token_iv_b64,
                        sync_status = 'CONNECTED',
                        updated_at = NOW()
                    """,
                    email, enc.cipherB64(), enc.ivB64()
            );
        } else {
            jdbc.update(
                    """
                    INSERT INTO gmail_accounts (email, sync_status)
                    VALUES (?, 'CONNECTED')
                    ON CONFLICT (email) DO UPDATE SET sync_status = 'CONNECTED', updated_at = NOW()
                    """,
                    email
            );
        }
        return email;
    }

    public String mintAccessToken(Long accountId) {
        if (!vaultCrypto.isUnlocked()) {
            throw new IllegalStateException("Vault must be unlocked to refresh Gmail access token.");
        }
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT encrypted_refresh_token, token_iv_b64 FROM gmail_accounts WHERE id = ?",
                accountId
        );
        String encToken = (String) row.get("encrypted_refresh_token");
        String iv = (String) row.get("token_iv_b64");
        if (encToken == null || iv == null) {
            throw new IllegalStateException("Gmail account has no stored refresh token; reconnect via OAuth.");
        }
        String refreshToken = vaultCrypto.decrypt(encToken, iv);

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", properties.gmail().clientId());
        form.add("client_secret", properties.gmail().clientSecret());
        form.add("refresh_token", refreshToken);
        form.add("grant_type", "refresh_token");

        Map<String, Object> resp = restClient.post()
                .uri("https://oauth2.googleapis.com/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});

        if (resp == null || resp.get("access_token") == null) {
            throw new IllegalStateException("Refresh token expired or revoked; reconnect Gmail account.");
        }
        return resp.get("access_token").toString();
    }
}
