package com.finvault.documents;

import com.finvault.security.AuthController;
import com.finvault.gmail.GmailSyncService;
import com.finvault.parser.StatementIngestionService;
import com.finvault.vault.LockedRequirementService;
import com.finvault.vault.VaultCryptoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.*;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private final JdbcTemplate jdbc;
    private final StatementIngestionService ingestionService;
    private final GmailSyncService gmailSyncService;
    private final VaultCryptoService vaultCrypto;
    private final LockedRequirementService requirementService;

    public DocumentController(
            JdbcTemplate jdbc,
            StatementIngestionService ingestionService,
            GmailSyncService gmailSyncService,
            VaultCryptoService vaultCrypto,
            LockedRequirementService requirementService
    ) {
        this.jdbc = jdbc;
        this.ingestionService = ingestionService;
        this.gmailSyncService = gmailSyncService;
        this.vaultCrypto = vaultCrypto;
        this.requirementService = requirementService;
    }

    @GetMapping
    public List<Map<String, Object>> listDocuments(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        if (userId != null) {
            return jdbc.queryForList(
                    """
                    SELECT id, bank_name, product_name, period_ym, file_path_locked, file_path_unlocked,
                           sha256_hash, status, retention_state, source_subject, password_hint, created_at
                    FROM documents
                    WHERE user_id = ?
                    ORDER BY created_at DESC
                    LIMIT 300
                    """,
                    userId
            );
        }
        return jdbc.queryForList(
                """
                SELECT id, bank_name, product_name, period_ym, file_path_locked, file_path_unlocked,
                       sha256_hash, status, retention_state, source_subject, password_hint, created_at
                FROM documents
                ORDER BY created_at DESC
                LIMIT 300
                """
        );
    }

    @GetMapping("/locked")
    public List<Map<String, Object>> listLockedDocuments(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        List<Map<String, Object>> rows = userId != null
                ? jdbc.queryForList(
                """
                SELECT d.id, d.bank_name, d.product_name, d.period_ym, d.file_path_locked,
                       COALESCE(d.source_subject, fe.subject) AS source_subject,
                       COALESCE(d.password_hint, fe.body_text) AS stored_hint,
                       fe.sender AS email_sender,
                       d.created_at
                FROM documents d
                LEFT JOIN finance_emails fe ON fe.gmail_message_id = d.gmail_message_id
                WHERE d.status = 'NEEDS_PASSWORD' AND d.user_id = ?
                ORDER BY d.bank_name ASC, d.period_ym DESC, d.id DESC
                """, userId)
                : jdbc.queryForList(
                """
                SELECT d.id, d.bank_name, d.product_name, d.period_ym, d.file_path_locked,
                       COALESCE(d.source_subject, fe.subject) AS source_subject,
                       COALESCE(d.password_hint, fe.body_text) AS stored_hint,
                       fe.sender AS email_sender,
                       d.created_at
                FROM documents d
                LEFT JOIN finance_emails fe ON fe.gmail_message_id = d.gmail_message_id
                WHERE d.status = 'NEEDS_PASSWORD'
                ORDER BY d.bank_name ASC, d.period_ym DESC, d.id DESC
                """
        );

        List<Map<String, Object>> decryptedSecrets = requirementService.loadDecryptedSecretsIfUnlocked();

        return rows.stream().map(row -> {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            String filePath = String.valueOf(copy.get("file_path_locked"));
            String rawBank = String.valueOf(copy.get("bank_name"));
            String rawProduct = String.valueOf(copy.get("product_name"));
            String subject = copy.get("source_subject") != null ? String.valueOf(copy.get("source_subject")) : "";
            String sender = copy.get("email_sender") != null ? String.valueOf(copy.get("email_sender")) : "";
            String storedHint = (String) copy.get("stored_hint");

            Map<String, Object> req = requirementService.inspectDocumentRequirements(
                    rawBank, rawProduct, filePath, subject, sender, storedHint, decryptedSecrets
            );
            copy.put("issuerName", req.get("issuerName"));
            copy.put("cardOrAccountName", req.get("cardOrAccountName"));
            copy.put("last4", req.get("last4"));
            copy.put("password_hint", req.get("password_hint"));
            copy.put("targetSection", req.get("targetSection"));
            copy.put("askedFields", req.get("askedFields"));
            copy.put("vaultNote", req.get("vaultNote"));
            copy.remove("stored_hint");
            copy.put("vaultUnlocked", vaultCrypto.isUnlocked());

            Object matchesObj = req.get("vaultMatches");
            if (matchesObj instanceof Map<?, ?> m) {
                if (m.get("cardLast4") != null && copy.get("last4") == null) {
                    copy.put("last4", m.get("cardLast4").toString());
                }
                if (m.get("cardName") != null && !m.get("cardName").toString().isBlank()) {
                    copy.put("cardOrAccountName", m.get("cardName").toString());
                }
                if (m.get("cardNumber") != null && !m.get("cardNumber").toString().isBlank()) {
                    String digits = m.get("cardNumber").toString().replaceAll("[^0-9]", "");
                    if (digits.length() >= 4) {
                        copy.put("vaultCardMasked", "•••• •••• •••• " + digits.substring(digits.length() - 4));
                    }
                    copy.put("hasVaultCardNumber", true);
                }
                if (m.get("customerId") != null && !m.get("customerId").toString().isBlank()) {
                    copy.put("hasVaultCustomerId", true);
                }
                if (m.get("customPassword") != null && !m.get("customPassword").toString().isBlank()) {
                    copy.put("hasVaultCustomPassword", true);
                }
                if (m.get("_id") != null) {
                    copy.put("vaultSecretId", m.get("_id"));
                }
            }
            return copy;
        }).toList();
    }

    @PostMapping("/refresh-hints")
    public ResponseEntity<?> refreshLockedHints() {
        try {
            return ResponseEntity.ok(gmailSyncService.backfillLockedDocumentHints());
        } catch (IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", "Unable to fetch email hints from Gmail"));
        }
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        List<Map<String, Object>> breakdown = userId != null
                ? jdbc.queryForList(
                """
                SELECT bank_name, product_name, status, COUNT(*) AS count
                FROM documents WHERE user_id = ?
                GROUP BY bank_name, product_name, status
                ORDER BY count DESC
                """, userId)
                : jdbc.queryForList(
                """
                SELECT bank_name, product_name, status, COUNT(*) AS count
                FROM documents
                GROUP BY bank_name, product_name, status
                ORDER BY count DESC
                """
        );
        Map<String, Object> totals = userId != null
                ? jdbc.queryForMap(
                """
                SELECT
                    COUNT(*) AS total,
                    COUNT(*) FILTER (WHERE status = 'PARSED') AS parsed,
                    COUNT(*) FILTER (WHERE status = 'NEEDS_PASSWORD') AS needs_password
                FROM documents WHERE user_id = ?
                """, userId)
                : jdbc.queryForMap(
                """
                SELECT
                    COUNT(*) AS total,
                    COUNT(*) FILTER (WHERE status = 'PARSED') AS parsed,
                    COUNT(*) FILTER (WHERE status = 'NEEDS_PASSWORD') AS needs_password
                FROM documents
                """
        );
        return Map.of("totals", totals, "breakdown", breakdown);
    }

    @PostMapping("/analyze")
    public ResponseEntity<Map<String, Object>> analyzeAll(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        return ResponseEntity.accepted().body(ingestionService.startAnalysisAsync(userId));
    }

    @GetMapping("/analysis-status")
    public Map<String, Object> analysisStatus(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        List<Map<String, Object>> rows = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT id, status, current_step, total_files, processed_files, progress_pct,
                               newly_unlocked, still_locked, txns_inserted, logs_text, started_at, finished_at
                        FROM analysis_jobs
                        WHERE user_id = ?
                        ORDER BY id DESC
                        LIMIT 1
                        """,
                        userId
                )
                : jdbc.queryForList(
                        """
                        SELECT id, status, current_step, total_files, processed_files, progress_pct,
                               newly_unlocked, still_locked, txns_inserted, logs_text, started_at, finished_at
                        FROM analysis_jobs
                        ORDER BY id DESC
                        LIMIT 1
                        """
                );
        if (rows.isEmpty()) {
            return Map.of("status", "IDLE", "logs_text", "");
        }
        return rows.get(0);
    }

    @PostMapping("/{id}/unlock")
    public ResponseEntity<Map<String, Object>> unlockOne(
            @PathVariable Long id,
            @RequestBody Map<String, String> body
    ) {
        String password = body.getOrDefault("password", "").trim();
        if (password.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Password is required"));
        }
        try {
            return ResponseEntity.ok(ingestionService.unlockSingleDocument(id, password));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body(Map.of("unlocked", false, "error", "Incorrect password or unable to unlock PDF"));
        }
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> importLocalPdf(
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "GenericBank") String bankName,
            @RequestParam(defaultValue = "CreditCard") String productName,
            @RequestParam(defaultValue = "2026_12") String periodYm,
            HttpServletRequest httpReq
    ) throws IOException {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "PDF file is empty"));
        }
        byte[] bytes = file.getBytes();
        boolean isPdfMagic = bytes.length >= 5
                && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
        if (!isPdfMagic) {
            return ResponseEntity.badRequest().body(Map.of("error", "Uploaded file is not a valid PDF document"));
        }
        String originalName = file.getOriginalFilename();
        if (originalName != null && !originalName.isBlank() && !originalName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            return ResponseEntity.badRequest().body(Map.of("error", "Only .pdf files are supported"));
        }
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        StatementIngestionService.IngestionResult result = ingestionService.ingestPdfBytes(
                userId,
                null,
                null,
                bankName,
                productName,
                periodYm,
                originalName,
                bytes,
                null,
                null,
                null
        );
        return ResponseEntity.ok(result);
    }

    @PostMapping("/reparse-all")
    public ResponseEntity<Map<String, Object>> reparseAll() throws IOException {
        return ResponseEntity.ok(ingestionService.reparseAllStoredDocuments());
    }
}
