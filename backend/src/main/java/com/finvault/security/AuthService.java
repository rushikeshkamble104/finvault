package com.finvault.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Owner/multi-user authentication service using PBKDF2-HMAC-SHA256 (600k),
 * 5-attempt exponential PIN lockout, and SHA-256-hashed rotating opaque tokens.
 */
@Service
public class AuthService {

    private static final Pattern EMAIL_OR_USER_RE = Pattern.compile("^[a-zA-Z0-9._%+\\-@]{3,120}$");
    private static final Pattern PIN_RE = Pattern.compile("^\\d{4,8}$");
    private static final Set<String> VALID_RETENTION = Set.of("MINIMAL", "BALANCED", "FULL_ARCHIVE");
    private static final Duration ACCESS_TTL = Duration.ofHours(24);
    private static final Duration REFRESH_TTL = Duration.ofDays(30);
    private static final int IDLE_TIMEOUT_SECONDS = 900;
    private static final int MAX_PIN_ATTEMPTS = 5;
    private static final long BASE_PIN_LOCK_SEC = 15L;

    private final JdbcTemplate jdbc;
    private final SecurityAuditService audit;

    public AuthService(JdbcTemplate jdbc, SecurityAuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record SessionPrincipal(
            Long userId,
            String username,
            String email,
            String displayName,
            String clientMode,
            String preferredMailSource,
            boolean hasPin
    ) {
    }

    public record AuthResult(
            String accessToken,
            String refreshToken,
            SessionPrincipal principal
    ) {
    }

    public record DeleteAccountResult(
            boolean deleted,
            boolean isLastUser,
            List<String> filePathsToDelete
    ) {
    }

    public boolean hasAnyAccount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM app_users", Integer.class);
        return count != null && count > 0;
    }

    @Transactional
    public AuthResult registerOwner(
            String rawEmail,
            String rawDisplayName,
            String password,
            String pin,
            String preferredMailSource,
            String clientMode,
            String wrappedKey,
            String kdfParams
    ) {
        String email = normalizeIdentifier(rawEmail);
        if (!EMAIL_OR_USER_RE.matcher(email).matches()) {
            throw new IllegalArgumentException("Enter a valid email or username (3–120 chars).");
        }
        if (password == null || password.length() < 8) {
            throw new IllegalArgumentException("Password must be at least 8 characters.");
        }
        if (pin != null && !pin.isBlank() && !PIN_RE.matcher(pin.trim()).matches()) {
            throw new IllegalArgumentException("PIN must be 4 to 8 digits.");
        }
        String displayName = (rawDisplayName == null || rawDisplayName.isBlank()) ? email : rawDisplayName.trim();
        if (displayName.length() > 120) displayName = displayName.substring(0, 120);

        String mailPref = "GMAIL_OAUTH".equalsIgnoreCase(preferredMailSource) ? "GMAIL_OAUTH" : "MAILCRAFT";
        String mode = normalizeClientMode(clientMode);

        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM app_users WHERE LOWER(email) = LOWER(?) OR LOWER(username) = LOWER(?)",
                Integer.class, email, email
        );
        if (existing != null && existing > 0) {
            throw new IllegalStateException("An account with that email or username already exists.");
        }

        PasswordPinHasher.HashedSecret pw = PasswordPinHasher.hash(password);
        PasswordPinHasher.HashedSecret pinHash = (pin != null && !pin.isBlank())
                ? PasswordPinHasher.hash(pin.trim())
                : null;

        Long userId = jdbc.queryForObject(
                """
                INSERT INTO app_users (
                    username, email, display_name, password_hash, password_salt_b64, password_iterations,
                    pin_hash, pin_salt_b64, pin_iterations, preferred_mail_source, client_mode
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """,
                Long.class,
                email, email, displayName, pw.hashB64(), pw.saltB64(), pw.iterations(),
                pinHash != null ? pinHash.hashB64() : null,
                pinHash != null ? pinHash.saltB64() : null,
                pinHash != null ? pinHash.iterations() : PasswordPinHasher.DEFAULT_ITERATIONS,
                mailPref, mode
        );

        if (wrappedKey != null && !wrappedKey.isBlank() && kdfParams != null && !kdfParams.isBlank()) {
            jdbc.update(
                    """
                    INSERT INTO user_data_keys (user_id, wrapped_key, kdf_params)
                    VALUES (?, ?, ?)
                    ON CONFLICT (user_id) DO NOTHING
                    """,
                    userId, wrappedKey, kdfParams
            );
        }

        audit.log("AUTH_REGISTER", email, mode, "Account registered");
        return issueSession(userId, mode);
    }

    @Transactional
    public AuthResult loginWithPassword(String rawIdentifier, String password, String clientMode) {
        String id = normalizeIdentifier(rawIdentifier);
        if (id.isBlank() || password == null || password.isBlank()) {
            throw new IllegalArgumentException("Email/username and password are required.");
        }
        String mode = normalizeClientMode(clientMode);
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT id, email, password_hash, password_salt_b64, password_iterations
                FROM app_users
                WHERE LOWER(email) = LOWER(?) OR LOWER(username) = LOWER(?)
                """,
                id, id
        );
        if (rows.isEmpty()) {
            audit.log("AUTH_LOGIN_FAIL", id, mode, "Unknown account");
            throw new SecurityException("Invalid email/username or password.");
        }
        Map<String, Object> row = rows.get(0);
        boolean ok = PasswordPinHasher.verify(
                password,
                (String) row.get("password_hash"),
                (String) row.get("password_salt_b64"),
                ((Number) row.get("password_iterations")).intValue()
        );
        if (!ok) {
            audit.log("AUTH_LOGIN_FAIL", id, mode, "Incorrect password");
            throw new SecurityException("Invalid email/username or password.");
        }
        Long userId = ((Number) row.get("id")).longValue();
        audit.log("AUTH_LOGIN_OK", String.valueOf(row.get("email")), mode, "Password sign-in");
        return issueSession(userId, mode);
    }

    @Transactional(noRollbackFor = {SecurityException.class, IllegalStateException.class})
    public AuthResult loginWithPin(String rawIdentifier, String pin, String clientMode) {
        if (pin == null || !PIN_RE.matcher(pin.trim()).matches()) {
            throw new IllegalArgumentException("PIN must be 4 to 8 digits.");
        }
        String id = normalizeIdentifier(rawIdentifier);
        String mode = normalizeClientMode(clientMode);
        List<Map<String, Object>> rows;
        if (id.isBlank()) {
            // Single-owner convenience: if only 1 account exists and email wasn't typed, check that single account
            rows = jdbc.queryForList(
                    "SELECT id, email, pin_hash, pin_salt_b64, pin_iterations, pin_failed_attempts, pin_locked_until FROM app_users ORDER BY id ASC LIMIT 2"
            );
            if (rows.size() != 1) {
                throw new IllegalArgumentException("Enter your email or username for PIN login.");
            }
        } else {
            rows = jdbc.queryForList(
                    """
                    SELECT id, email, pin_hash, pin_salt_b64, pin_iterations, pin_failed_attempts, pin_locked_until
                    FROM app_users
                    WHERE LOWER(email) = LOWER(?) OR LOWER(username) = LOWER(?)
                    """,
                    id, id
            );
        }
        if (rows.isEmpty()) {
            throw new SecurityException("Invalid account or PIN.");
        }
        Map<String, Object> row = rows.get(0);
        Long userId = ((Number) row.get("id")).longValue();
        String actor = String.valueOf(row.get("email"));
        String pinHash = (String) row.get("pin_hash");
        if (pinHash == null || pinHash.isBlank()) {
            throw new IllegalStateException("No PIN is configured for this account. Sign in with password.");
        }

        Timestamp lockedUntilTs = (Timestamp) row.get("pin_locked_until");
        Instant now = Instant.now();
        if (lockedUntilTs != null && lockedUntilTs.toInstant().isAfter(now)) {
            long waitSec = Math.max(1L, Duration.between(now, lockedUntilTs.toInstant()).getSeconds());
            audit.log("AUTH_PIN_LOCKED", actor, mode, "Rejected during PIN cooldown (" + waitSec + "s)");
            throw new IllegalStateException("PIN locked due to failed attempts. Try again in " + waitSec + "s.");
        }

        boolean ok = PasswordPinHasher.verify(
                pin.trim(),
                pinHash,
                (String) row.get("pin_salt_b64"),
                ((Number) row.get("pin_iterations")).intValue()
        );
        if (!ok) {
            int attempts = ((Number) row.get("pin_failed_attempts")).intValue() + 1;
            Timestamp nextLock = null;
            String msg = "Incorrect PIN (" + Math.max(0, MAX_PIN_ATTEMPTS - attempts) + " attempt(s) left before cooldown).";
            if (attempts >= MAX_PIN_ATTEMPTS) {
                int exp = Math.min(5, attempts - MAX_PIN_ATTEMPTS);
                long lockSeconds = Math.min(300L, BASE_PIN_LOCK_SEC * (1L << exp));
                nextLock = Timestamp.from(now.plusSeconds(lockSeconds));
                msg = "PIN locked for " + lockSeconds + "s after repeated failed attempts.";
            }
            jdbc.update(
                    "UPDATE app_users SET pin_failed_attempts = ?, pin_locked_until = ?, updated_at = NOW() WHERE id = ?",
                    attempts, nextLock, userId
            );
            audit.log("AUTH_PIN_FAIL", actor, mode, "Failed attempt #" + attempts);
            if (nextLock != null) {
                throw new IllegalStateException(msg);
            }
            throw new SecurityException(msg);
        }

        jdbc.update(
                "UPDATE app_users SET pin_failed_attempts = 0, pin_locked_until = NULL, updated_at = NOW() WHERE id = ?",
                userId
        );
        audit.log("AUTH_PIN_OK", actor, mode, "PIN quick-unlock");
        return issueSession(userId, mode);
    }

    @Transactional
    public void updatePin(Long userId, String currentPassword, String newPin) {
        if (newPin != null && !newPin.isBlank() && !PIN_RE.matcher(newPin.trim()).matches()) {
            throw new IllegalArgumentException("PIN must be 4 to 8 digits.");
        }
        Map<String, Object> row = verifyCurrentPasswordRow(userId, currentPassword);
        if (newPin == null || newPin.isBlank()) {
            jdbc.update(
                    "UPDATE app_users SET pin_hash = NULL, pin_salt_b64 = NULL, pin_failed_attempts = 0, pin_locked_until = NULL, updated_at = NOW() WHERE id = ?",
                    userId
            );
            audit.log("SECURITY_PIN_CLEARED", String.valueOf(row.get("email")), "", "PIN removed");
        } else {
            PasswordPinHasher.HashedSecret hashed = PasswordPinHasher.hash(newPin.trim());
            jdbc.update(
                    """
                    UPDATE app_users
                    SET pin_hash = ?, pin_salt_b64 = ?, pin_iterations = ?,
                        pin_failed_attempts = 0, pin_locked_until = NULL, updated_at = NOW()
                    WHERE id = ?
                    """,
                    hashed.hashB64(), hashed.saltB64(), hashed.iterations(), userId
            );
            audit.log("SECURITY_PIN_UPDATED", String.valueOf(row.get("email")), "", "PIN updated");
        }
    }

    @Transactional
    public void changePassword(Long userId, String currentPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 8) {
            throw new IllegalArgumentException("New password must be at least 8 characters.");
        }
        Map<String, Object> row = verifyCurrentPasswordRow(userId, currentPassword);
        PasswordPinHasher.HashedSecret hashed = PasswordPinHasher.hash(newPassword);
        jdbc.update(
                "UPDATE app_users SET password_hash = ?, password_salt_b64 = ?, password_iterations = ?, updated_at = NOW() WHERE id = ?",
                hashed.hashB64(), hashed.saltB64(), hashed.iterations(), userId
        );
        // Revoke all existing sessions on password rotation
        jdbc.update("UPDATE user_sessions SET revoked_at = NOW() WHERE user_id = ? AND revoked_at IS NULL", userId);
        audit.log("SECURITY_PASSWORD_CHANGED", String.valueOf(row.get("email")), "", "Password rotated; all sessions revoked");
    }

    @Transactional
    public void emergencyLockdown(Long userId, String actor) {
        if (userId != null) {
            jdbc.update("UPDATE user_sessions SET revoked_at = NOW() WHERE user_id = ? AND revoked_at IS NULL", userId);
        } else {
            jdbc.update("UPDATE user_sessions SET revoked_at = NOW() WHERE revoked_at IS NULL");
        }
        audit.log("SECURITY_LOCKDOWN", actor, "", "Emergency session lockdown triggered");
    }

    /**
     * Permanently deletes a user account and all associated financial records after
     * constant-time password verification and explicit "DELETE" confirmation.
     * When deleting the final account in the database, also clears shared vault/settings
     * tables and audit history so no personal metadata remains.
     */
    @Transactional
    public DeleteAccountResult deleteAccount(Long userId, String currentPassword, String confirmation) {
        if (userId == null) {
            throw new SecurityException("Sign in required.");
        }
        if (confirmation == null || !"DELETE".equalsIgnoreCase(confirmation.trim())) {
            throw new IllegalArgumentException("Type DELETE to confirm permanent account deletion.");
        }
        verifyCurrentPasswordRow(userId, currentPassword);

        Map<String, Object> userRow = jdbc.queryForMap(
                "SELECT username, email FROM app_users WHERE id = ?",
                userId
        );
        String username = String.valueOf(userRow.get("username"));
        String email = String.valueOf(userRow.get("email"));

        List<String> filePaths = new ArrayList<>();
        List<Map<String, Object>> docPaths = jdbc.queryForList(
                "SELECT file_path_locked, file_path_unlocked FROM documents WHERE user_id = ?",
                userId
        );
        Set<String> seenPaths = new LinkedHashSet<>();
        for (Map<String, Object> r : docPaths) {
            Object locked = r.get("file_path_locked");
            Object unlocked = r.get("file_path_unlocked");
            if (locked != null && !locked.toString().isBlank()) seenPaths.add(locked.toString().trim());
            if (unlocked != null && !unlocked.toString().isBlank()) seenPaths.add(unlocked.toString().trim());
        }
        filePaths.addAll(seenPaths);

        jdbc.update(
                "DELETE FROM budget_line_items WHERE plan_id IN (SELECT id FROM budget_plans WHERE user_id = ?)",
                userId
        );
        String[] userScopedTables = {
                "budget_plans",
                "gold_holdings",
                "portfolio_ai_insights",
                "transactions",
                "credit_card_cycles",
                "holdings",
                "documents",
                "finance_emails",
                "sync_jobs",
                "analysis_jobs",
                "imap_accounts",
                "gmail_accounts",
                "paired_sync_devices",
                "user_vault_secrets",
                "user_vault_configs",
                "user_vault_records",
                "user_data_keys",
                "user_sessions"
        };
        for (String table : userScopedTables) {
            jdbc.update("DELETE FROM " + table + " WHERE user_id = ?", userId);
        }

        jdbc.update("DELETE FROM app_users WHERE id = ?", userId);

        Integer remainingUsers = jdbc.queryForObject("SELECT COUNT(*) FROM app_users", Integer.class);
        boolean isLastUser = remainingUsers == null || remainingUsers == 0;
        if (isLastUser) {
            jdbc.update("DELETE FROM vault_secrets");
            jdbc.update("DELETE FROM vault_config");
            jdbc.update("DELETE FROM app_settings");
            jdbc.update("DELETE FROM security_audit_logs");
        } else {
            jdbc.update(
                    "DELETE FROM security_audit_logs WHERE LOWER(actor) = LOWER(?) OR LOWER(actor) = LOWER(?)",
                    email, username
            );
        }

        return new DeleteAccountResult(true, isLastUser, filePaths);
    }

    @Transactional
    public void revokeAccessToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) return;
        String hash = PasswordPinHasher.sha256Hex(rawToken.trim());
        jdbc.update("UPDATE user_sessions SET revoked_at = NOW() WHERE token_hash = ? AND revoked_at IS NULL", hash);
    }

    public Optional<SessionPrincipal> resolveAccessToken(String rawToken) {
        if (rawToken == null || rawToken.length() < 32) return Optional.empty();
        String hash = PasswordPinHasher.sha256Hex(rawToken.trim());
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT s.user_id, s.client_mode, s.expires_at,
                       u.username, u.email, u.display_name, u.preferred_mail_source,
                       (u.pin_hash IS NOT NULL AND u.pin_hash <> '') AS has_pin
                FROM user_sessions s
                JOIN app_users u ON u.id = s.user_id
                WHERE s.token_hash = ? AND s.revoked_at IS NULL
                """,
                hash
        );
        if (rows.isEmpty()) return Optional.empty();
        Map<String, Object> r = rows.get(0);
        Timestamp exp = (Timestamp) r.get("expires_at");
        if (exp == null || !exp.toInstant().isAfter(Instant.now())) {
            return Optional.empty();
        }
        return Optional.of(new SessionPrincipal(
                ((Number) r.get("user_id")).longValue(),
                String.valueOf(r.get("username")),
                String.valueOf(r.get("email")),
                String.valueOf(r.get("display_name")),
                String.valueOf(r.get("client_mode")),
                String.valueOf(r.get("preferred_mail_source")),
                Boolean.TRUE.equals(r.get("has_pin"))
        ));
    }

    public Map<String, Object> toAuthStatus(SessionPrincipal p, boolean hasAccount) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hasAccount", hasAccount);
        out.put("hasUsers", hasAccount);
        out.put("authenticated", p != null);
        out.put("idleTimeoutSeconds", IDLE_TIMEOUT_SECONDS);
        if (p != null) {
            out.put("id", p.userId());
            out.put("username", p.username());
            out.put("email", p.email());
            out.put("displayName", p.displayName());
            out.put("clientMode", p.clientMode());
            out.put("preferredMailSource", p.preferredMailSource());
            out.put("hasPin", p.hasPin());
            out.put("retentionMode", getRetentionMode(p.userId()));
        } else if (hasAccount) {
            // Expose non-secret quick-unlock hint for single-owner UI without leaking multi-user directories
            List<Map<String, Object>> single = jdbc.queryForList(
                    "SELECT email, username, display_name, (pin_hash IS NOT NULL AND pin_hash <> '') AS has_pin FROM app_users ORDER BY id ASC LIMIT 2"
            );
            if (single.size() == 1) {
                Map<String, Object> only = single.get(0);
                out.put("hasPin", Boolean.TRUE.equals(only.get("has_pin")));
                out.put("email", only.get("email"));
                out.put("username", only.get("username"));
                out.put("displayName", only.get("display_name"));
            }
        }
        return out;
    }

    @Transactional
    public AuthResult refreshSession(String rawRefreshToken, String clientMode) {
        if (rawRefreshToken == null || rawRefreshToken.length() < 32 || rawRefreshToken.length() > 200) {
            throw new SecurityException("Invalid refresh token.");
        }
        String hash = PasswordPinHasher.sha256Hex(rawRefreshToken);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, user_id, refresh_expires_at FROM user_sessions WHERE refresh_token_hash = ? AND revoked_at IS NULL",
                hash
        );
        if (rows.isEmpty()) {
            throw new SecurityException("Session expired. Please sign in again.");
        }
        Map<String, Object> row = rows.get(0);
        Timestamp exp = (Timestamp) row.get("refresh_expires_at");
        if (exp == null || !exp.toInstant().isAfter(Instant.now())) {
            jdbc.update("UPDATE user_sessions SET revoked_at = NOW() WHERE id = ?", row.get("id"));
            throw new SecurityException("Session expired. Please sign in again.");
        }
        jdbc.update("UPDATE user_sessions SET revoked_at = NOW() WHERE id = ?", row.get("id"));
        return issueSession(((Number) row.get("user_id")).longValue(), normalizeClientMode(clientMode));
    }

    @Transactional(noRollbackFor = {SecurityException.class, IllegalStateException.class})
    public boolean verifyPinForUser(Long userId, String pin) {
        if (pin == null || !PIN_RE.matcher(pin.trim()).matches()) {
            throw new IllegalArgumentException("PIN must be 4 to 8 digits.");
        }
        Map<String, Object> row = jdbc.queryForMap("SELECT email FROM app_users WHERE id = ?", userId);
        loginWithPin(String.valueOf(row.get("email")), pin, "APP");
        return true;
    }

    public String getRetentionMode(Long userId) {
        if (userId != null) {
            List<String> modes = jdbc.queryForList("SELECT retention_mode FROM app_users WHERE id = ?", String.class, userId);
            if (!modes.isEmpty() && modes.get(0) != null) return modes.get(0);
        }
        List<String> global = jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = 'retention_mode'", String.class);
        return (!global.isEmpty() && global.get(0) != null) ? global.get(0) : "MINIMAL";
    }

    public void updateRetentionMode(Long userId, String mode) {
        String norm = normalizeRetention(mode);
        if (userId != null) {
            jdbc.update("UPDATE app_users SET retention_mode = ?, updated_at = NOW() WHERE id = ?", norm, userId);
        } else {
            jdbc.update(
                    """
                    INSERT INTO app_settings (setting_key, setting_value, updated_at)
                    VALUES ('retention_mode', ?, NOW())
                    ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = NOW()
                    """,
                    norm
            );
        }
    }

    public static String normalizeRetention(String raw) {
        if (raw == null || raw.isBlank()) return "MINIMAL";
        String up = raw.trim().toUpperCase(Locale.ROOT);
        if (!VALID_RETENTION.contains(up)) {
            throw new IllegalArgumentException("retentionMode must be one of MINIMAL, BALANCED, or FULL_ARCHIVE");
        }
        return up;
    }

    private Map<String, Object> verifyCurrentPasswordRow(Long userId, String currentPassword) {
        if (currentPassword == null || currentPassword.isBlank()) {
            throw new SecurityException("Current password is required.");
        }
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT email, password_hash, password_salt_b64, password_iterations FROM app_users WHERE id = ?",
                userId
        );
        boolean ok = PasswordPinHasher.verify(
                currentPassword,
                (String) row.get("password_hash"),
                (String) row.get("password_salt_b64"),
                ((Number) row.get("password_iterations")).intValue()
        );
        if (!ok) {
            throw new SecurityException("Current password is incorrect.");
        }
        return row;
    }

    private AuthResult issueSession(Long userId, String clientMode) {
        String access = PasswordPinHasher.randomOpaqueToken();
        String refresh = PasswordPinHasher.randomOpaqueToken();
        Instant now = Instant.now();
        jdbc.update(
                """
                INSERT INTO user_sessions (user_id, token_hash, refresh_token_hash, client_mode, expires_at, refresh_expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                userId,
                PasswordPinHasher.sha256Hex(access),
                PasswordPinHasher.sha256Hex(refresh),
                clientMode,
                Timestamp.from(now.plus(ACCESS_TTL)),
                Timestamp.from(now.plus(REFRESH_TTL))
        );
        SessionPrincipal principal = resolveAccessToken(access).orElseThrow();
        return new AuthResult(access, refresh, principal);
    }

    private String normalizeIdentifier(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeClientMode(String mode) {
        return "PORTAL".equalsIgnoreCase(mode) ? "PORTAL" : "APP";
    }
}
