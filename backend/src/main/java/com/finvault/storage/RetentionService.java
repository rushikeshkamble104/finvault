package com.finvault.storage;

import com.finvault.security.AuthController;
import com.finvault.security.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/storage")
public class RetentionService {

    private final JdbcTemplate jdbc;
    private final AuthService authService;
    private final VaultStorageService storageService;

    public RetentionService(
            JdbcTemplate jdbc,
            AuthService authService,
            VaultStorageService storageService
    ) {
        this.jdbc = jdbc;
        this.authService = authService;
        this.storageService = storageService;
    }

    @GetMapping("/stats")
    public Map<String, Object> stats(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        String mode = authService.getRetentionMode(userId);
        Map<String, Object> dbSizes = jdbc.queryForMap(
                """
                SELECT
                    (SELECT COUNT(*) FROM documents WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS total_docs,
                    (SELECT COUNT(*) FROM documents WHERE status = 'PARSED' AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS parsed_docs,
                    (SELECT COUNT(*) FROM documents WHERE status = 'NEEDS_PASSWORD' AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS locked_docs,
                    (SELECT COALESCE(SUM(pg_column_size(raw_extracted_json)), 0) FROM documents WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS raw_json_bytes,
                    (SELECT COUNT(*) FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS archived_emails,
                    (SELECT COALESCE(SUM(OCTET_LENGTH(COALESCE(body_text,''))), 0) FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS email_body_bytes,
                    (SELECT COUNT(*) FROM transactions WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS total_transactions,
                    (SELECT COUNT(*) FROM holdings WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)) AS total_holdings
                """,
                userId, userId, userId, userId, userId, userId, userId, userId,
                userId, userId, userId, userId, userId, userId, userId, userId
        );
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("retentionMode", mode);
        out.putAll(dbSizes);
        return out;
    }

    @PutMapping("/retention")
    public ResponseEntity<?> updateRetention(@RequestBody Map<String, String> body, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        String mode = body == null ? null : body.get("retentionMode");
        try {
            String normalized = AuthService.normalizeRetention(mode);
            authService.updateRetentionMode(userId, normalized);
            return ResponseEntity.ok(Map.of("retentionMode", normalized));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/cleanup")
    public Map<String, Object> cleanup(
            @RequestBody(required = false) Map<String, Object> body,
            HttpServletRequest req
    ) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        String mode = body != null && body.get("retentionMode") != null
                ? AuthService.normalizeRetention(String.valueOf(body.get("retentionMode")))
                : authService.getRetentionMode(userId);

        int deletedFiles = 0;
        int prunedJsonRows = 0;
        int prunedEmailRows = 0;

        if ("MINIMAL".equals(mode) || "BALANCED".equals(mode)) {
            List<Map<String, Object>> parsedDocs = jdbc.queryForList(
                    "SELECT id, file_path_locked, file_path_unlocked FROM documents WHERE status = 'PARSED' AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)",
                    userId, userId
            );
            for (Map<String, Object> row : parsedDocs) {
                Long docId = ((Number) row.get("id")).longValue();
                deletedFiles += safeDeleteInsideVault((String) row.get("file_path_locked"));
                String newLocked = null;
                String newUnlocked = (String) row.get("file_path_unlocked");
                if ("MINIMAL".equals(mode)) {
                    deletedFiles += safeDeleteInsideVault(newUnlocked);
                    newUnlocked = null;
                }
                jdbc.update(
                        "UPDATE documents SET file_path_locked = ?, file_path_unlocked = ?, retention_state = ? WHERE id = ?",
                        newLocked, newUnlocked, "MINIMAL".equals(mode) ? "DB_ONLY" : "UNLOCKED_ONLY", docId
                );
            }
        }

        if ("MINIMAL".equals(mode)) {
            prunedJsonRows = jdbc.update(
                    "UPDATE documents SET raw_extracted_json = NULL WHERE status = 'PARSED' AND raw_extracted_json IS NOT NULL AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)",
                    userId, userId
            );
            prunedEmailRows = jdbc.update(
                    """
                    DELETE FROM finance_emails
                    WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)
                      AND (category = 'TXN_ALERT' OR gmail_message_id IN (
                        SELECT gmail_message_id FROM documents WHERE status = 'PARSED' AND gmail_message_id IS NOT NULL
                      ))
                    """,
                    userId, userId
            );
        }

        return Map.of(
                "retentionMode", mode,
                "deletedPdfFiles", deletedFiles,
                "prunedRawJsonRows", prunedJsonRows,
                "prunedArchivedEmails", prunedEmailRows
        );
    }

    private int safeDeleteInsideVault(String pathStr) {
        if (pathStr == null || pathStr.isBlank()) return 0;
        try {
            Path p = storageService.assertInsideRoot(Path.of(pathStr));
            if (Files.isRegularFile(p)) {
                Files.deleteIfExists(p);
                return 1;
            }
        } catch (Exception ignored) {
        }
        return 0;
    }
}
