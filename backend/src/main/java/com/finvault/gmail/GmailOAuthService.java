package com.finvault.gmail;

import com.finvault.config.AppProperties;
import com.finvault.security.ServerSecretCipher;
import com.finvault.vault.VaultCryptoService;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class GmailOAuthService {

    private static final String GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
    private static final int MAX_PENDING_STATES = 50;

    private static final String KEY_CLIENT_ID = "gmail_oauth_client_id";
    private static final String KEY_CLIENT_SECRET_ENC = "gmail_oauth_client_secret_enc";
    private static final String KEY_CLIENT_SECRET_IV = "gmail_oauth_client_secret_iv";
    private static final String KEY_REDIRECT_URI = "gmail_oauth_redirect_uri";

    private final AppProperties properties;
    private final VaultCryptoService vaultCrypto;
    private final ServerSecretCipher secretCipher;
    private final JdbcTemplate jdbc;
    private final RestClient restClient;
    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, PendingOAuthState> pendingStates = new ConcurrentHashMap<>();

    private record PendingOAuthState(String codeVerifier, String redirectUri, Instant expiresAt) {
    }

    private record OAuthCredentials(String clientId, String clientSecret, String redirectUri, String source) {
        boolean isComplete() {
            return clientId != null && !clientId.isBlank();
        }
    }

    public GmailOAuthService(
            AppProperties properties,
            VaultCryptoService vaultCrypto,
            ServerSecretCipher secretCipher,
            JdbcTemplate jdbc,
            RestClient.Builder restClientBuilder
    ) {
        this.properties = properties;
        this.vaultCrypto = vaultCrypto;
        this.secretCipher = secretCipher;
        this.jdbc = jdbc;
        this.restClient = restClientBuilder.build();
    }

    public boolean isConfigured() {
        return resolveCredentials(null).isComplete();
    }

    public Map<String, Object> getStatus() {
        OAuthCredentials creds = resolveCredentials(null);
        return Map.of(
                "configured", creds.isComplete(),
                "redirectUri", creds.redirectUri(),
                "source", creds.source(),
                "canSaveCredentials", secretCipher.canPersistSecrets()
        );
    }

    public void configureOAuth(String clientId, String clientSecret, String redirectUri) {
        String cleanId = clientId == null ? "" : clientId.trim();
        String cleanSecret = clientSecret == null ? "" : clientSecret.trim();
        if (cleanId.isBlank()) {
            throw new IllegalArgumentException("Google OAuth Client ID is required.");
        }
        String cleanRedirect = (redirectUri == null || redirectUri.isBlank())
                ? defaultRedirectUri()
                : redirectUri.trim();
        validateRedirectUri(cleanRedirect);

        if (!secretCipher.canPersistSecrets()) {
            throw new IllegalStateException("Set FINVAULT_SERVER_KEY or unlock the vault before saving Google OAuth credentials.");
        }

        upsertSetting(KEY_CLIENT_ID, cleanId);
        if (!cleanSecret.isBlank()) {
            ServerSecretCipher.EncryptedSecret encryptedSecret = secretCipher.encrypt(cleanSecret);
            upsertSetting(KEY_CLIENT_SECRET_ENC, encryptedSecret.cipherText());
            upsertSetting(KEY_CLIENT_SECRET_IV, encryptedSecret.ivB64());
        } else {
            upsertSetting(KEY_CLIENT_SECRET_ENC, "");
            upsertSetting(KEY_CLIENT_SECRET_IV, "");
        }
        upsertSetting(KEY_REDIRECT_URI, cleanRedirect);
    }

    public String buildAuthorizationUrl(String emailHint) {
        OAuthCredentials creds = resolveCredentials(null);
        if (!creds.isComplete()) {
            throw new IllegalStateException("Google OAuth is not configured yet. Add a Google OAuth Client ID & Secret or use a Gmail App Password.");
        }
        validateRedirectUri(creds.redirectUri());
        pruneExpiredStates();
        if (pendingStates.size() >= MAX_PENDING_STATES) {
            pendingStates.clear();
        }
        String state = randomUrlSafeToken(32);
        String codeVerifier = randomUrlSafeToken(48);
        String codeChallenge = s256Challenge(codeVerifier);
        pendingStates.put(state, new PendingOAuthState(codeVerifier, creds.redirectUri(), Instant.now().plusSeconds(900)));

        UriComponentsBuilder builder = UriComponentsBuilder
                .fromUriString("https://accounts.google.com/o/oauth2/v2/auth")
                .queryParam("client_id", creds.clientId())
                .queryParam("redirect_uri", creds.redirectUri())
                .queryParam("response_type", "code")
                .queryParam("scope", GMAIL_READONLY_SCOPE)
                .queryParam("access_type", "offline")
                .queryParam("prompt", "consent")
                .queryParam("code_challenge", codeChallenge)
                .queryParam("code_challenge_method", "S256")
                .queryParam("state", state);

        if (emailHint != null && !emailHint.isBlank()) {
            builder.queryParam("login_hint", emailHint.trim());
        }
        return builder.build().toUriString();
    }

    public String handleCallback(String code, String state) {
        pruneExpiredStates();
        PendingOAuthState pending = state == null ? null : pendingStates.remove(state);
        if (pending == null || pending.expiresAt().isBefore(Instant.now())) {
            throw new IllegalArgumentException("Invalid or expired OAuth state");
        }
        OAuthCredentials creds = resolveCredentials(pending.redirectUri());
        if (!creds.isComplete()) {
            throw new IllegalStateException("Google OAuth client credentials are missing.");
        }
        if (!secretCipher.canPersistSecrets()) {
            throw new IllegalStateException("Unlock the master vault or set FINVAULT_SERVER_KEY before connecting Gmail.");
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", code);
        form.add("client_id", creds.clientId());
        if (creds.clientSecret() != null && !creds.clientSecret().isBlank()) {
            form.add("client_secret", creds.clientSecret());
        }
        form.add("redirect_uri", pending.redirectUri());
        form.add("code_verifier", pending.codeVerifier());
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
            ServerSecretCipher.EncryptedSecret enc = secretCipher.encrypt(refreshToken);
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
                    email, enc.cipherText(), enc.ivB64()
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
        OAuthCredentials creds = resolveCredentials(null);
        if (!creds.isComplete()) {
            throw new IllegalStateException("Google OAuth client credentials are not configured.");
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
        String refreshToken = decryptSecretCompat(encToken, iv);

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("client_id", creds.clientId());
        if (creds.clientSecret() != null && !creds.clientSecret().isBlank()) {
            form.add("client_secret", creds.clientSecret());
        }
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

    private void pruneExpiredStates() {
        Instant now = Instant.now();
        pendingStates.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
    }

    private String randomUrlSafeToken(int byteCount) {
        byte[] bytes = new byte[byteCount];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String s256Challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private OAuthCredentials resolveCredentials(String explicitRedirect) {
        String dbClientId = findSetting(KEY_CLIENT_ID);
        String dbSecretEnc = findSetting(KEY_CLIENT_SECRET_ENC);
        String dbSecretIv = findSetting(KEY_CLIENT_SECRET_IV);
        String dbRedirect = findSetting(KEY_REDIRECT_URI);

        String redirect = (explicitRedirect != null && !explicitRedirect.isBlank())
                ? explicitRedirect.trim()
                : (dbRedirect != null && !dbRedirect.isBlank() ? dbRedirect.trim() : defaultRedirectUri());

        if (dbClientId != null && !dbClientId.isBlank()) {
            String plainSecret = "";
            if (dbSecretEnc != null && !dbSecretEnc.isBlank() && dbSecretIv != null && !dbSecretIv.isBlank()) {
                plainSecret = decryptSecretCompat(dbSecretEnc, dbSecretIv);
            }
            return new OAuthCredentials(dbClientId.trim(), plainSecret, redirect, "database");
        }

        var g = properties.gmail();
        if (g != null && g.clientId() != null && !g.clientId().isBlank()) {
            String envSecret = g.clientSecret() == null ? "" : g.clientSecret().trim();
            return new OAuthCredentials(g.clientId().trim(), envSecret, redirect, "env");
        }
        return new OAuthCredentials("", "", redirect, "none");
    }

    private String defaultRedirectUri() {
        var g = properties.gmail();
        if (g != null && g.redirectUri() != null && !g.redirectUri().isBlank()) {
            return g.redirectUri().trim();
        }
        return "http://localhost:8085/api/gmail/oauth/callback";
    }

    private String decryptSecretCompat(String encValue, String ivB64) {
        if (encValue.startsWith("env:") || encValue.startsWith("vault:")) {
            return secretCipher.decrypt(encValue, ivB64);
        }
        return vaultCrypto.decrypt(encValue, ivB64);
    }

    private String findSetting(String key) {
        var rows = jdbc.query(
                "SELECT setting_value FROM app_settings WHERE setting_key = ?",
                (rs, i) -> rs.getString("setting_value"),
                key
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void upsertSetting(String key, String value) {
        jdbc.update(
                """
                INSERT INTO app_settings (setting_key, setting_value, updated_at)
                VALUES (?, ?, NOW())
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = NOW()
                """,
                key, value
        );
    }

    private void validateRedirectUri(String redirectUri) {
        if (redirectUri == null || redirectUri.isBlank()) {
            throw new IllegalStateException("Gmail OAuth redirect URI is required");
        }
        URI uri = URI.create(redirectUri.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host);
        if ("http".equals(scheme) && loopback) {
            return;
        }
        if ("https".equals(scheme) && !host.isBlank()) {
            return;
        }
        throw new IllegalStateException("Gmail OAuth redirect URI must use https or loopback http (localhost / 127.0.0.1)");
    }
}
