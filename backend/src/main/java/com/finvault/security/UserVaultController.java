package com.finvault.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Per-user E2EE record vault (diy-tools 016-user-data-keys-and-vault schema).
 */
@RestController
@RequestMapping("/api/v1/vault")
public class UserVaultController {

    private static final Pattern RECORD_TYPE = Pattern.compile("^[a-z][a-z0-9-]{1,39}$");
    private static final int MAX_PAYLOAD_CHARS = 400_000;
    private static final int MAX_KEY_BLOB_CHARS = 8_000;

    private final JdbcTemplate jdbc;

    public UserVaultController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/key")
    public ResponseEntity<Map<String, Object>> getDataKey(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        if (userId == null) return unauthorized();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT wrapped_key, kdf_params FROM user_data_keys WHERE user_id = ?", userId
        );
        if (rows.isEmpty()) return ResponseEntity.ok(Map.of("exists", false));
        Map<String, Object> r = rows.get(0);
        return ResponseEntity.ok(Map.of(
                "exists", true,
                "wrappedKey", String.valueOf(r.get("wrapped_key")),
                "kdfParams", String.valueOf(r.get("kdf_params"))
        ));
    }

    @PutMapping("/key")
    public ResponseEntity<Map<String, Object>> putDataKey(@RequestBody Map<String, String> body, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        if (userId == null) return unauthorized();
        String wrappedKey = body == null ? null : body.get("wrappedKey");
        String kdfParams = body == null ? null : body.get("kdfParams");
        if (wrappedKey == null || wrappedKey.isBlank() || wrappedKey.length() > MAX_KEY_BLOB_CHARS
                || kdfParams == null || kdfParams.isBlank() || kdfParams.length() > MAX_KEY_BLOB_CHARS) {
            return ResponseEntity.badRequest().body(Map.of("error", "A wrapped key and KDF parameters are required."));
        }
        jdbc.update(
                """
                INSERT INTO user_data_keys (user_id, wrapped_key, kdf_params, updated_at)
                VALUES (?, ?, ?, NOW())
                ON CONFLICT (user_id) DO UPDATE SET
                    wrapped_key = EXCLUDED.wrapped_key,
                    kdf_params = EXCLUDED.kdf_params,
                    updated_at = NOW()
                """,
                userId, wrappedKey, kdfParams
        );
        return ResponseEntity.ok(Map.of("success", true));
    }

    @GetMapping("/{recordType}")
    public ResponseEntity<?> listRecords(@PathVariable String recordType, HttpServletRequest req) {
        validateRecordType(recordType);
        Long userId = AuthController.extractUserId(req).orElse(null);
        if (userId == null) return unauthorized();
        return ResponseEntity.ok(jdbc.queryForList(
                """
                SELECT id, record_uid AS "recordUid", payload, created_at AS "createdAt", updated_at AS "updatedAt"
                FROM user_vault_records
                WHERE user_id = ? AND record_type = ?
                ORDER BY created_at ASC
                """,
                userId, recordType
        ));
    }

    @PostMapping("/{recordType}")
    public ResponseEntity<?> saveRecord(
            @PathVariable String recordType,
            @RequestBody Map<String, String> body,
            HttpServletRequest req
    ) {
        validateRecordType(recordType);
        Long userId = AuthController.extractUserId(req).orElse(null);
        if (userId == null) return unauthorized();
        String recordUid = body == null ? null : body.get("recordUid");
        String payload = body == null ? null : body.get("payload");
        if (recordUid == null || recordUid.isBlank() || recordUid.length() > 128
                || payload == null || payload.isBlank() || payload.length() > MAX_PAYLOAD_CHARS) {
            return ResponseEntity.badRequest().body(Map.of("error", "A record UID and encrypted payload are required."));
        }
        Map<String, Object> saved = jdbc.queryForMap(
                """
                INSERT INTO user_vault_records (user_id, record_type, record_uid, payload, updated_at)
                VALUES (?, ?, ?, ?, NOW())
                ON CONFLICT (user_id, record_type, record_uid) DO UPDATE SET
                    payload = EXCLUDED.payload,
                    updated_at = NOW()
                RETURNING id, record_uid AS "recordUid", payload, created_at AS "createdAt", updated_at AS "updatedAt"
                """,
                userId, recordType, recordUid, payload
        );
        return ResponseEntity.ok(new LinkedHashMap<>(saved));
    }

    @DeleteMapping("/{recordType}/{id}")
    public ResponseEntity<?> deleteRecord(@PathVariable String recordType, @PathVariable Long id, HttpServletRequest req) {
        validateRecordType(recordType);
        Long userId = AuthController.extractUserId(req).orElse(null);
        if (userId == null) return unauthorized();
        int deleted = jdbc.update("DELETE FROM user_vault_records WHERE id = ? AND user_id = ? AND record_type = ?", id, userId, recordType);
        return deleted == 0
                ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Record not found."))
                : ResponseEntity.ok(Map.of("success", true));
    }

    static void validateRecordType(String recordType) {
        if (recordType == null || !RECORD_TYPE.matcher(recordType).matches()) {
            throw new IllegalArgumentException("Unsupported record type.");
        }
    }

    private ResponseEntity<Map<String, Object>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
    }
}
