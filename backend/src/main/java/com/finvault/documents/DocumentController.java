package com.finvault.documents;

import com.finvault.security.AuthController;
import com.finvault.gmail.GmailSyncService;
import com.finvault.mailcraft.SelfMailSyncService;
import com.finvault.parser.StatementIngestionService;
import com.finvault.storage.VaultStorageService;
import com.finvault.vault.LockedRequirementService;
import com.finvault.vault.VaultCryptoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private static final Pattern PDF_ENCRYPT_DICT = Pattern.compile("/Encrypt\\s+(?:\\d+\\s+\\d+\\s+R|<<)");

    private final JdbcTemplate jdbc;
    private final StatementIngestionService ingestionService;
    private final GmailSyncService gmailSyncService;
    private final VaultCryptoService vaultCrypto;
    private final LockedRequirementService requirementService;
    private final SelfMailSyncService selfMailSyncService;
    private final VaultStorageService storageService;

    public DocumentController(
            JdbcTemplate jdbc,
            StatementIngestionService ingestionService,
            GmailSyncService gmailSyncService,
            VaultCryptoService vaultCrypto,
            LockedRequirementService requirementService,
            SelfMailSyncService selfMailSyncService,
            VaultStorageService storageService
    ) {
        this.jdbc = jdbc;
        this.ingestionService = ingestionService;
        this.gmailSyncService = gmailSyncService;
        this.vaultCrypto = vaultCrypto;
        this.requirementService = requirementService;
        this.selfMailSyncService = selfMailSyncService;
        this.storageService = storageService;
    }

    @GetMapping
    public List<Map<String, Object>> listDocuments(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String product,
            @RequestParam(required = false) String bank,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "500") int limit,
            HttpServletRequest httpReq
    ) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        int safeLimit = Math.max(1, Math.min(limit, 2000));
        StringBuilder sql = new StringBuilder("""
                SELECT id, bank_name, product_name, period_ym, file_path_locked, file_path_unlocked,
                       sha256_hash, status, retention_state, source_subject, password_hint, created_at
                FROM documents
                WHERE 1=1
                """);
        List<Object> params = new ArrayList<>();
        if (userId != null) {
            sql.append(" AND user_id = ?");
            params.add(userId);
        }
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            sql.append(" AND status = ?");
            params.add(status.trim().toUpperCase(Locale.ROOT));
        }
        if (product != null && !product.isBlank() && !"ALL".equalsIgnoreCase(product)) {
            sql.append(" AND product_name = ?");
            params.add(product.trim());
        }
        if (bank != null && !bank.isBlank() && !"ALL".equalsIgnoreCase(bank)) {
            sql.append(" AND bank_name = ?");
            params.add(bank.trim());
        }
        if (q != null && !q.isBlank()) {
            String pattern = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
            sql.append(" AND (LOWER(COALESCE(bank_name,'')) LIKE ? OR LOWER(COALESCE(product_name,'')) LIKE ? OR LOWER(COALESCE(period_ym,'')) LIKE ? OR LOWER(COALESCE(source_subject,'')) LIKE ? OR LOWER(COALESCE(file_path_locked,'')) LIKE ? OR LOWER(COALESCE(file_path_unlocked,'')) LIKE ?)");
            for (int i = 0; i < 6; i++) params.add(pattern);
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT ?");
        params.add(safeLimit);

        List<Map<String, Object>> rows = jdbc.queryForList(sql.toString(), params.toArray());
        return rows.stream().map(this::withSafeFileName).toList();
    }

    private Map<String, Object> withSafeFileName(Map<String, Object> row) {
        Map<String, Object> copy = new LinkedHashMap<>(row);
        String locked = copy.get("file_path_locked") != null ? String.valueOf(copy.get("file_path_locked")) : "";
        String unlocked = copy.get("file_path_unlocked") != null ? String.valueOf(copy.get("file_path_unlocked")) : "";
        String chosen = !unlocked.isBlank() ? unlocked : locked;
        copy.put("file_name", extractBaseName(chosen));
        copy.put("has_locked_file", !locked.isBlank());
        copy.remove("file_path_locked");
        copy.remove("file_path_unlocked");
        return copy;
    }

    private String extractBaseName(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) return "";
        int slash = Math.max(rawPath.lastIndexOf('/'), rawPath.lastIndexOf('\\'));
        return slash >= 0 ? rawPath.substring(slash + 1) : rawPath;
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
                LEFT JOIN finance_emails fe ON fe.gmail_message_id = d.gmail_message_id AND fe.user_id = d.user_id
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

        List<Map<String, Object>> decryptedSecrets = requirementService.loadDecryptedSecretsIfUnlocked(userId);
        boolean unlocked = vaultCrypto.isUnlocked(userId);

        return rows.stream().map(row -> {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            String filePath = copy.get("file_path_locked") != null ? String.valueOf(copy.get("file_path_locked")) : "";
            String rawBank = String.valueOf(copy.get("bank_name"));
            String rawProduct = String.valueOf(copy.get("product_name"));
            String subject = copy.get("source_subject") != null ? String.valueOf(copy.get("source_subject")) : "";
            String sender = copy.get("email_sender") != null ? String.valueOf(copy.get("email_sender")) : "";
            String storedHint = (String) copy.get("stored_hint");

            Map<String, Object> req = requirementService.inspectDocumentRequirements(
                    rawBank, rawProduct, filePath, subject, sender, storedHint, decryptedSecrets
            );
            copy.put("file_name", extractBaseName(filePath));
            copy.put("has_locked_file", !filePath.isBlank());
            copy.remove("file_path_locked");
            copy.put("issuerName", req.get("issuerName"));
            copy.put("cardOrAccountName", req.get("cardOrAccountName"));
            copy.put("last4", req.get("last4"));
            copy.put("password_hint", req.get("password_hint"));
            copy.put("targetSection", req.get("targetSection"));
            copy.put("askedFields", req.get("askedFields"));
            copy.put("vaultNote", req.get("vaultNote"));
            copy.remove("stored_hint");
            copy.put("vaultUnlocked", unlocked);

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

    @PostMapping("/auto-unlock")
    public ResponseEntity<Map<String, Object>> autoUnlock(
            @RequestBody(required = false) Map<String, String> body,
            HttpServletRequest httpReq
    ) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        String bank = body == null ? null : body.get("bank");
        return ResponseEntity.accepted().body(ingestionService.startAutoUnlockAsync(userId, bank));
    }

    @PostMapping("/analysis-stop")
    public ResponseEntity<Map<String, Object>> stopAnalysis(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        return ResponseEntity.ok(ingestionService.stopAnalysis(userId));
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

    @GetMapping("/{id}/view")
    public ResponseEntity<?> viewDocumentPdf(@PathVariable Long id, HttpServletRequest httpReq) throws IOException {
        Optional<Long> userIdOpt = AuthController.extractUserId(httpReq);
        if (userIdOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Authentication required."));
        }
        Long userId = userIdOpt.get();
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT file_path_unlocked, file_path_locked, status, password_hint, bank_name, product_name, period_ym, source_subject
                FROM documents
                WHERE id = ? AND user_id = ?
                """,
                id, userId
        );
        if (rows.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Document not found."));
        }
        Map<String, Object> d = rows.get(0);
        String unlockedStr = d.get("file_path_unlocked") != null ? String.valueOf(d.get("file_path_unlocked")) : "";
        String lockedStr = d.get("file_path_locked") != null ? String.valueOf(d.get("file_path_locked")) : "";

        Path target = null;
        if (!unlockedStr.isBlank()) {
            Path p = storageService.assertInsideRoot(Path.of(unlockedStr));
            if (Files.isRegularFile(p)) target = p;
        }
        if (target == null) {
            boolean hasLocked = false;
            if (!lockedStr.isBlank()) {
                try {
                    Path lp = storageService.assertInsideRoot(Path.of(lockedStr));
                    hasLocked = Files.isRegularFile(lp);
                } catch (Exception ignored) {
                }
            }
            if (hasLocked || "NEEDS_PASSWORD".equals(String.valueOf(d.get("status")))) {
                return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of(
                        "locked", true,
                        "documentId", id,
                        "passwordHint", d.get("password_hint") == null ? "" : String.valueOf(d.get("password_hint")),
                        "error", "This PDF is password-protected. Enter the password to unlock and view it."
                ));
            }
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "No PDF file is kept on disk for this record (DB-only retention or file removed)."));
        }

        byte[] pdfBytes = Files.readAllBytes(target);
        if (isPdfEncrypted(pdfBytes)) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of(
                    "locked", true,
                    "documentId", id,
                    "passwordHint", d.get("password_hint") == null ? "" : String.valueOf(d.get("password_hint")),
                    "error", "This PDF is password-protected. Enter the password to unlock and view it."
            ));
        }
        String fileName = target.getFileName().toString().replaceAll("[^a-zA-Z0-9._-]", "_");
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .contentLength(pdfBytes.length)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + fileName + "\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(pdfBytes);
    }

    static boolean isPdfEncrypted(byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) return false;
        String raw = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        return PDF_ENCRYPT_DICT.matcher(raw).find();
    }

    @PostMapping("/{id}/unlock")
    public ResponseEntity<Map<String, Object>> unlockOne(
            @PathVariable Long id,
            @RequestBody Map<String, String> body,
            HttpServletRequest httpReq
    ) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        if (userId != null) {
            Integer owns = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM documents WHERE id = ? AND user_id = ?",
                    Integer.class, id, userId
            );
            if (owns == null || owns == 0) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("unlocked", false, "error", "Document not found."));
            }
        }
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

    @PostMapping(value = "/bulk-upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> bulkUploadPdfs(
            @RequestParam("files") List<MultipartFile> files,
            @RequestParam(defaultValue = "General") String bankName,
            @RequestParam(defaultValue = "FD") String productName,
            @RequestParam(required = false) String periodYm,
            @RequestParam(required = false) String password,
            @RequestParam(defaultValue = "true") boolean sendEmail,
            HttpServletRequest httpReq
    ) throws IOException {
        Long userId = AuthController.extractUserId(httpReq)
                .orElseThrow(() -> new SecurityException("Authentication required."));
        if (files == null || files.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Choose at least one PDF file."));
        }
        if (files.size() > 25) {
            return ResponseEntity.badRequest().body(Map.of("error", "Upload up to 25 PDFs per batch."));
        }

        Path tempDir = Files.createTempDirectory("fv-bulk-unlocked-");
        List<Map<String, Object>> results = new ArrayList<>();
        List<Map<String, String>> attachments = new ArrayList<>();
        List<String> summaryLines = new ArrayList<>();
        int unlockedCount = 0;
        int lockedCount = 0;
        int duplicateCount = 0;
        int errorCount = 0;
        int totalTxns = 0;
        int totalHoldings = 0;

        try {
            for (MultipartFile file : files) {
                String origName = file.getOriginalFilename() == null ? "document.pdf" : file.getOriginalFilename().trim();
                if (file.isEmpty()) {
                    errorCount++;
                    results.add(Map.of("fileName", origName, "status", "ERROR", "message", "File is empty."));
                    continue;
                }
                byte[] bytes = file.getBytes();
                boolean isPdfMagic = bytes.length >= 5
                        && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
                if (!isPdfMagic || !origName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                    errorCount++;
                    results.add(Map.of("fileName", origName, "status", "ERROR", "message", "Not a valid .pdf file."));
                    continue;
                }
                try {
                    StatementIngestionService.BulkFileResult r = ingestionService.ingestPdfForBulk(
                            userId, bankName, productName, periodYm, origName, bytes, password, tempDir
                    );
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("fileName", origName);
                    if (r.documentId() != null) item.put("documentId", r.documentId());
                    item.put("status", r.status());
                    item.put("transactionsInserted", r.transactionsInserted());
                    item.put("holdingsInserted", r.holdingsInserted());
                    item.put("message", r.message());
                    results.add(item);

                    totalTxns += r.transactionsInserted();
                    totalHoldings += r.holdingsInserted();
                    if ("PARSED".equals(r.status())) {
                        unlockedCount++;
                        if (r.tempUnlockedPath() != null && Files.isRegularFile(r.tempUnlockedPath())) {
                            attachments.add(Map.of(
                                    "path", r.tempUnlockedPath().toAbsolutePath().toString(),
                                    "filename", origName
                            ));
                        }
                        summaryLines.add(origName + " (" + bankName + " · " + productName + ") — "
                                + r.transactionsInserted() + " txn(s), " + r.holdingsInserted() + " holding(s)");
                    } else if ("NEEDS_PASSWORD".equals(r.status())) {
                        lockedCount++;
                    } else if ("DUPLICATE_SKIPPED".equals(r.status())) {
                        duplicateCount++;
                    } else {
                        errorCount++;
                    }
                } catch (Exception ex) {
                    errorCount++;
                    results.add(Map.of("fileName", origName, "status", "ERROR",
                            "message", ex.getMessage() == null ? "Failed to process PDF." : ex.getMessage()));
                }
            }

            Map<String, Object> emailResult = Map.of("sent", false, "channel", "SKIPPED", "message", "Email skipped.");
            if (sendEmail && !attachments.isEmpty()) {
                List<String> emails = jdbc.queryForList("SELECT email FROM app_users WHERE id = ?", String.class, userId);
                String userEmail = emails.isEmpty() ? "" : emails.get(0);
                emailResult = selfMailSyncService.sendUnlockedDocumentsEmail(userId, userEmail, attachments, summaryLines);
            } else if (sendEmail && attachments.isEmpty()) {
                emailResult = Map.of("sent", false, "channel", "SKIPPED", "message", "No newly unlocked PDFs to email.");
            }

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("total", files.size());
            response.put("unlockedCount", unlockedCount);
            response.put("lockedCount", lockedCount);
            response.put("duplicateCount", duplicateCount);
            response.put("errorCount", errorCount);
            response.put("transactionsInserted", totalTxns);
            response.put("holdingsInserted", totalHoldings);
            response.put("results", results);
            response.put("email", emailResult);
            return ResponseEntity.ok(response);
        } finally {
            try (var walk = Files.walk(tempDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                });
            } catch (IOException ignored) {
            }
        }
    }

    @PostMapping("/reparse-all")
    public ResponseEntity<Map<String, Object>> reparseAll() throws IOException {
        return ResponseEntity.ok(ingestionService.reparseAllStoredDocuments());
    }
}
