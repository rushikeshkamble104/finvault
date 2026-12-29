package com.finvault.companion;

import com.finvault.config.AppProperties;
import com.finvault.security.AuthController;
import com.finvault.vault.VaultCryptoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
public class CompanionController {

    private final AppProperties properties;
    private final VaultCryptoService vaultCrypto;
    private final LanDeviceSyncService lanSync;
    private final JdbcTemplate jdbc;

    public CompanionController(
            AppProperties properties,
            VaultCryptoService vaultCrypto,
            LanDeviceSyncService lanSync,
            JdbcTemplate jdbc
    ) {
        this.properties = properties;
        this.vaultCrypto = vaultCrypto;
        this.lanSync = lanSync;
        this.jdbc = jdbc;
    }

    @GetMapping("/companion/info")
    public Map<String, Object> info(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        boolean tokenEnabled = properties.apiToken() != null && !properties.apiToken().isBlank();
        return Map.of(
                "app", "FinVault",
                "apiVersion", "1.0",
                "bundleFormat", "fvault-v1",
                "syncProtocol", LanDeviceSyncService.PROTOCOL_VERSION,
                "lanIp", lanSync.detectLanIp(),
                "lanSyncPort", lanSync.getLanPort(),
                "tokenAuthRequired", tokenEnabled,
                "vaultInitialized", vaultCrypto.isInitialized(userId),
                "vaultUnlocked", vaultCrypto.isUnlocked(userId)
        );
    }

    @GetMapping("/companion/export-vault")
    public ResponseEntity<?> exportEncryptedVault(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        try {
            return ResponseEntity.ok(vaultCrypto.exportEncryptedBundle(userId));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/companion/sync-snapshot")
    public Map<String, Object> syncSnapshot(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        return lanSync.buildUserSnapshot(userId);
    }

    @GetMapping("/companion/settings")
    public Map<String, Object> getSettings() {
        return lanSync.getSettings();
    }

    @PutMapping("/companion/settings")
    public ResponseEntity<?> updateSettings(@RequestBody CompanionSettingsRequest body) {
        try {
            return ResponseEntity.ok(lanSync.updateSettings(body.enabled(), body.lanPort()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/companion/pairing-session")
    public ResponseEntity<?> createPairingSession(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
        }
        try {
            return ResponseEntity.ok(lanSync.createPairingSession(userId));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/companion/devices")
    public ResponseEntity<?> listDevices(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
        }
        return ResponseEntity.ok(Map.of(
                "enabled", lanSync.isEnabled(),
                "lanIp", lanSync.detectLanIp(),
                "syncPort", lanSync.getLanPort(),
                "devices", lanSync.listPairedDevices(userId)
        ));
    }

    public record CompanionSettingsRequest(Boolean enabled, Integer lanPort) {}

    @DeleteMapping("/companion/devices/{id}")
    public ResponseEntity<?> revokeDevice(@PathVariable long id, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
        }
        boolean ok = lanSync.revokeDevice(userId, id);
        return ok ? ResponseEntity.ok(Map.of("revoked", true)) : ResponseEntity.notFound().build();
    }

    @GetMapping("/mail/summary")
    public Map<String, Object> mailSummary(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ?)",
                Integer.class, userId, userId
        );
        List<Map<String, Object>> byBank = jdbc.queryForList(
                "SELECT COALESCE(bank_name,'Other') AS bank_name, COUNT(*) AS count FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ?) GROUP BY bank_name ORDER BY count DESC",
                userId, userId
        );
        List<Map<String, Object>> byCategory = jdbc.queryForList(
                "SELECT COALESCE(category,'OTHER') AS category, COUNT(*) AS count FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ?) GROUP BY category ORDER BY count DESC",
                userId, userId
        );
        return Map.of("total", total != null ? total : 0, "byBank", byBank, "byCategory", byCategory);
    }

    @GetMapping("/mail/emails")
    public List<Map<String, Object>> listSyncedEmails(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String bank,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "200") int limit,
            HttpServletRequest req
    ) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        StringBuilder sql = new StringBuilder(
                "SELECT id, gmail_message_id, sender, subject, LEFT(COALESCE(body_text,''), 260) AS snippet, received_at, bank_name, category FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ?) "
        );
        List<Object> params = new ArrayList<>();
        params.add(userId);
        params.add(userId);
        if (bank != null && !bank.isBlank()) {
            sql.append(" AND LOWER(COALESCE(bank_name,'')) = ?");
            params.add(bank.trim().toLowerCase());
        }
        if (category != null && !category.isBlank()) {
            sql.append(" AND LOWER(COALESCE(category,'')) = ?");
            params.add(category.trim().toLowerCase());
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (LOWER(COALESCE(subject,'')) LIKE ? OR LOWER(COALESCE(sender,'')) LIKE ?)");
            String like = "%" + search.trim().toLowerCase() + "%";
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY received_at DESC NULLS LAST LIMIT ?");
        params.add(Math.max(1, Math.min(limit, 500)));
        return jdbc.queryForList(sql.toString(), params.toArray());
    }
}
