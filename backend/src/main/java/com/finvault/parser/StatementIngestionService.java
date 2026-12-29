package com.finvault.parser;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.security.AuthService;
import com.finvault.storage.VaultStorageService;
import com.finvault.transactions.TransactionIngestionService;
import com.finvault.vault.PdfPasswordCandidateService;
import com.finvault.vault.VaultController;
import com.finvault.worker.PythonWorkerClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class StatementIngestionService {

    private static final Logger log = LoggerFactory.getLogger(StatementIngestionService.class);
    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final VaultStorageService storageService;
    private final PdfPasswordCandidateService passwordCandidates;
    private final PythonWorkerClient workerClient;
    private final StatementParserFactory parserFactory;
    private final TransactionIngestionService txnIngestion;
    private final EmailAlertParserService emailAlertParser;
    private final VaultController vaultController;
    private final AuthService authService;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final ExecutorService analysisExecutor = Executors.newSingleThreadExecutor();

    public StatementIngestionService(
            VaultStorageService storageService,
            PdfPasswordCandidateService passwordCandidates,
            PythonWorkerClient workerClient,
            StatementParserFactory parserFactory,
            TransactionIngestionService txnIngestion,
            EmailAlertParserService emailAlertParser,
            VaultController vaultController,
            AuthService authService,
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.storageService = storageService;
        this.passwordCandidates = passwordCandidates;
        this.workerClient = workerClient;
        this.parserFactory = parserFactory;
        this.txnIngestion = txnIngestion;
        this.emailAlertParser = emailAlertParser;
        this.vaultController = vaultController;
        this.authService = authService;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cleanupStaleAnalysisJobs() {
        jdbc.update(
                """
                UPDATE analysis_jobs
                SET status = 'FAILED', current_step = 'Interrupted by server restart', finished_at = NOW()
                WHERE status = 'RUNNING'
                """
        );
    }

    public IngestionResult ingestPdfBytes(
            Long accountId,
            String gmailMessageId,
            String bankName,
            String productName,
            String periodYm,
            String fileName,
            byte[] pdfBytes
    ) throws IOException {
        return ingestPdfBytes(accountId, gmailMessageId, bankName, productName, periodYm, fileName, pdfBytes, null, null);
    }

    public IngestionResult ingestPdfBytes(
            Long accountId,
            String gmailMessageId,
            String bankName,
            String productName,
            String periodYm,
            String fileName,
            byte[] pdfBytes,
            String sourceSubject,
            String passwordHint
    ) throws IOException {
        return ingestPdfBytes(null, accountId, gmailMessageId, bankName, productName, periodYm, fileName, pdfBytes, sourceSubject, passwordHint, null);
    }

    @SuppressWarnings("unchecked")
    public IngestionResult ingestPdfBytes(
            Long userId,
            Long accountId,
            String gmailMessageId,
            String bankName,
            String productName,
            String periodYm,
            String fileName,
            byte[] pdfBytes,
            String sourceSubject,
            String passwordHint,
            String retentionModeOverride
    ) throws IOException {
        if (pdfBytes == null || pdfBytes.length < 5 || pdfBytes.length > 50 * 1024 * 1024) {
            throw new IllegalArgumentException("PDF file must be between 5 bytes and 50 MB");
        }
        String retentionMode = (retentionModeOverride == null || retentionModeOverride.isBlank())
                ? authService.getRetentionMode(userId)
                : AuthService.normalizeRetention(retentionModeOverride);

        String sha256 = sha256Hex(pdfBytes);
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM documents WHERE COALESCE(user_id, 0) = COALESCE(?, 0) AND sha256_hash = ?",
                Integer.class,
                userId, sha256
        );
        if (existing != null && existing > 0) {
            return new IngestionResult(null, sha256, "DUPLICATE_SKIPPED", 0, 0);
        }

        String safeFileName = (fileName == null || fileName.isBlank()) ? "statement.pdf" : fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
        Path lockedDir = storageService.resolveLockedStagingDir(bankName, productName, periodYm);
        Path unlockedDir = storageService.resolveStatementDir(bankName, productName, periodYm);
        Path lockedPath = lockedDir.resolve(safeFileName);
        Path unlockedPath = unlockedDir.resolve(safeFileName);
        Files.write(lockedPath, pdfBytes);

        String resolvedHint = (passwordHint != null && !passwordHint.isBlank())
                ? passwordHint
                : defaultBankPasswordHint(bankName, productName);

        List<String> candidates = passwordCandidates.buildCandidates(bankName, productName);
        Map<String, Object> workerResp;
        try {
            workerResp = workerClient.unlockAndExtract(lockedPath, unlockedPath, candidates);
        } catch (Exception unlockEx) {
            Long lockedDocId = jdbc.queryForObject(
                    """
                    INSERT INTO documents (
                        user_id, account_id, gmail_message_id, bank_name, product_name, period_ym,
                        file_path_locked, file_path_unlocked, sha256_hash, status, source_subject, password_hint, retention_state
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?, 'NEEDS_PASSWORD', ?, ?, 'PENDING_UNLOCK')
                    RETURNING id
                    """,
                    Long.class,
                    userId, accountId, gmailMessageId, bankName, productName, periodYm,
                    lockedPath.toString(), sha256, sourceSubject, resolvedHint
            );
            return new IngestionResult(lockedDocId, sha256, "NEEDS_PASSWORD", 0, 0);
        }
        Map<String, Object> extracted = (Map<String, Object>) workerResp.get("extracted");
        String rawJson = objectMapper.writeValueAsString(extracted).replace("\\u0000", "").replace("\u0000", "");

        Long docId = jdbc.queryForObject(
                """
                INSERT INTO documents (
                    user_id, account_id, gmail_message_id, bank_name, product_name, period_ym,
                    file_path_locked, file_path_unlocked, sha256_hash, raw_extracted_json, status,
                    source_subject, password_hint, retention_state
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), 'EXTRACTED', ?, ?, 'ARCHIVED')
                RETURNING id
                """,
                Long.class,
                userId, accountId, gmailMessageId, bankName, productName, periodYm,
                lockedPath.toString(), unlockedPath.toString(), sha256, rawJson,
                sourceSubject, resolvedHint
        );

        int[] counts = applyParsedStatement(userId, docId, accountId, gmailMessageId, bankName, productName, periodYm, extracted);

        if (docId != null) {
            jdbc.update("UPDATE documents SET status = 'PARSED' WHERE id = ?", docId);
            applyPostParseRetention(docId, lockedPath, unlockedPath, retentionMode);
        }
        return new IngestionResult(docId, sha256, "PARSED", counts[0], counts[1]);
    }

    private void applyPostParseRetention(Long docId, Path lockedPath, Path unlockedPath, String retentionMode) {
        if ("FULL_ARCHIVE".equals(retentionMode)) {
            jdbc.update("UPDATE documents SET retention_state = 'ARCHIVED' WHERE id = ?", docId);
            return;
        }
        // BALANCED & MINIMAL always remove the duplicate _locked copy once unlocked
        safeDeleteFile(lockedPath);
        if ("MINIMAL".equals(retentionMode)) {
            safeDeleteFile(unlockedPath);
            jdbc.update(
                    "UPDATE documents SET file_path_locked = NULL, file_path_unlocked = NULL, raw_extracted_json = NULL, retention_state = 'DB_ONLY' WHERE id = ?",
                    docId
            );
        } else {
            jdbc.update(
                    "UPDATE documents SET file_path_locked = NULL, retention_state = 'UNLOCKED_ONLY' WHERE id = ?",
                    docId
            );
        }
    }

    private void safeDeleteFile(Path path) {
        if (path == null) return;
        try {
            Path safe = storageService.assertInsideRoot(path);
            Files.deleteIfExists(safe);
        } catch (Exception ignored) {
        }
    }

    public Map<String, Object> startAnalysisAsync() {
        return startAnalysisAsync(null);
    }

    public Map<String, Object> startAnalysisAsync(Long userId) {
        Integer lockedCount = userId != null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE status = 'NEEDS_PASSWORD' AND user_id = ?", Integer.class, userId)
                : jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE status = 'NEEDS_PASSWORD'", Integer.class);
        Integer parsedCount = userId != null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE raw_extracted_json IS NOT NULL AND user_id = ?", Integer.class, userId)
                : jdbc.queryForObject("SELECT COUNT(*) FROM documents WHERE raw_extracted_json IS NOT NULL", Integer.class);
        int totalFiles = (lockedCount != null ? lockedCount : 0) + (parsedCount != null ? parsedCount : 0);

        Long jobId = jdbc.queryForObject(
                """
                INSERT INTO analysis_jobs (user_id, status, current_step, total_files, logs_text)
                VALUES (?, 'RUNNING', 'Initializing statement analysis...', ?, '')
                RETURNING id
                """,
                Long.class,
                userId,
                totalFiles
        );

        CompletableFuture.runAsync(() -> runAnalysisJob(jobId, userId), analysisExecutor);
        return Map.of("jobId", jobId, "status", "RUNNING", "totalFiles", totalFiles);
    }

    private void runAnalysisJob(Long jobId, Long userId) {
        StringBuilder logs = new StringBuilder();
        int processed = 0;
        int newlyUnlocked = 0;
        int stillLocked = 0;
        int txnsAdded = 0;

        try {
            appendLog(jobId, logs, "Starting analysis over received PDFs...", "Checking locked PDFs against Vault PII", processed, newlyUnlocked, stillLocked, txnsAdded);

            List<Map<String, Object>> lockedDocs = userId != null
                    ? jdbc.queryForList(
                            """
                            SELECT id, bank_name, product_name, period_ym, file_path_locked
                            FROM documents
                            WHERE status = 'NEEDS_PASSWORD' AND file_path_locked IS NOT NULL AND user_id = ?
                            ORDER BY id ASC
                            """,
                            userId
                    )
                    : jdbc.queryForList(
                            """
                            SELECT id, bank_name, product_name, period_ym, file_path_locked
                            FROM documents
                            WHERE status = 'NEEDS_PASSWORD' AND file_path_locked IS NOT NULL
                            ORDER BY id ASC
                            """
                    );

            int lockedTotal = lockedDocs.size();
            for (int lockIdx = 0; lockIdx < lockedTotal; lockIdx++) {
                Map<String, Object> row = lockedDocs.get(lockIdx);
                processed = lockIdx + 1;
                int unlockPct = lockedTotal > 0 ? Math.min(100, (int) Math.floor((processed * 100.0) / lockedTotal)) : 100;
                String unlockStep = "Unlocking PDF " + processed + "/" + lockedTotal + " (" + unlockPct + "%)";
                Long docId = ((Number) row.get("id")).longValue();
                String bankName = (String) row.get("bank_name");
                String productName = (String) row.get("product_name");
                String periodYm = (String) row.get("period_ym");
                Path lockedPath;
                try {
                    lockedPath = storageService.assertInsideRoot(Path.of((String) row.get("file_path_locked")));
                } catch (Exception pathEx) {
                    stillLocked++;
                    appendLog(jobId, logs, "Skipped unsafe locked path for doc #" + docId, unlockStep, processed, lockedTotal, unlockPct, newlyUnlocked, stillLocked, txnsAdded);
                    continue;
                }
                String fileLabel = lockedPath.getFileName().toString();

                if (!Files.exists(lockedPath)) {
                    stillLocked++;
                    appendLog(jobId, logs, "Missing locked file on disk: " + fileLabel, unlockStep, processed, lockedTotal, unlockPct, newlyUnlocked, stillLocked, txnsAdded);
                    continue;
                }
                List<String> candidates = passwordCandidates.buildCandidates(bankName, productName);
                if (candidates.isEmpty()) {
                    stillLocked++;
                    appendLog(jobId, logs, "Needs password (Vault locked or empty): " + fileLabel, unlockStep, processed, lockedTotal, unlockPct, newlyUnlocked, stillLocked, txnsAdded);
                    continue;
                }
                try {
                    Path unlockedDir = storageService.resolveStatementDir(bankName, productName, periodYm);
                    Path unlockedPath = unlockedDir.resolve(lockedPath.getFileName());
                    Map<String, Object> workerResp = workerClient.unlockAndExtract(lockedPath, unlockedPath, candidates);
                    @SuppressWarnings("unchecked")
                    Map<String, Object> extracted = (Map<String, Object>) workerResp.get("extracted");
                    String rawJson = objectMapper.writeValueAsString(extracted).replace("\\u0000", "").replace("\u0000", "");
                    jdbc.update(
                            """
                            UPDATE documents
                            SET file_path_unlocked = ?, raw_extracted_json = CAST(? AS jsonb), status = 'PARSED'
                            WHERE id = ?
                            """,
                            unlockedPath.toString(), rawJson, docId
                    );
                    newlyUnlocked++;
                    appendLog(jobId, logs, "UNLOCKED: " + bankName + " · " + fileLabel, unlockStep, processed, lockedTotal, unlockPct, newlyUnlocked, stillLocked, txnsAdded);
                } catch (Exception ex) {
                    stillLocked++;
                    appendLog(jobId, logs, "LOCKED (hint needed): " + bankName + " · " + fileLabel, unlockStep, processed, lockedTotal, unlockPct, newlyUnlocked, stillLocked, txnsAdded);
                }
            }

            appendLog(jobId, logs, "Re-parsing extracted statements & updating Portfolio/Trends (atomic transaction)...", "Parsing statements", processed, newlyUnlocked, stillLocked, txnsAdded);
            int[] atomicResult = transactionTemplate.execute(status -> {
                int localTxns = 0;
                // Preserve rows belonging to DB_ONLY documents whose raw_extracted_json was intentionally pruned
                if (userId != null) {
                    jdbc.update(
                            """
                            DELETE FROM transactions
                            WHERE user_id = ?
                              AND ((source = 'PDF' AND document_id IN (SELECT id FROM documents WHERE user_id = ? AND raw_extracted_json IS NOT NULL))
                                OR (source = 'EMAIL_BODY' AND gmail_msg_id IN (SELECT gmail_message_id FROM finance_emails WHERE user_id = ? AND category = 'TXN_ALERT')))
                            """,
                            userId, userId, userId
                    );
                    jdbc.update(
                            "DELETE FROM credit_card_cycles WHERE user_id = ? AND document_id IN (SELECT id FROM documents WHERE user_id = ? AND raw_extracted_json IS NOT NULL)",
                            userId, userId
                    );
                    Integer dbOnlyDocs = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM documents WHERE user_id = ? AND status = 'PARSED' AND raw_extracted_json IS NULL",
                            Integer.class,
                            userId
                    );
                    if (dbOnlyDocs == null || dbOnlyDocs == 0) {
                        jdbc.update("DELETE FROM holdings WHERE user_id = ? AND source IN ('CAS_PDF', 'BANK_PDF')", userId);
                    }
                } else {
                    jdbc.update(
                            """
                            DELETE FROM transactions
                            WHERE (source = 'PDF' AND document_id IN (SELECT id FROM documents WHERE raw_extracted_json IS NOT NULL))
                               OR (source = 'EMAIL_BODY' AND gmail_msg_id IN (SELECT gmail_message_id FROM finance_emails WHERE category = 'TXN_ALERT'))
                            """
                    );
                    jdbc.update(
                            "DELETE FROM credit_card_cycles WHERE document_id IN (SELECT id FROM documents WHERE raw_extracted_json IS NOT NULL)"
                    );
                    Integer dbOnlyDocs = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM documents WHERE status = 'PARSED' AND raw_extracted_json IS NULL",
                            Integer.class
                    );
                    if (dbOnlyDocs == null || dbOnlyDocs == 0) {
                        jdbc.update("DELETE FROM holdings WHERE source IN ('CAS_PDF', 'BANK_PDF')");
                    }
                }

                List<Map<String, Object>> docs = userId != null
                        ? jdbc.queryForList(
                                """
                                SELECT id, user_id, account_id, gmail_message_id, bank_name, product_name, period_ym, file_path_unlocked, raw_extracted_json::text AS raw_json
                                FROM documents
                                WHERE user_id = ? AND raw_extracted_json IS NOT NULL
                                ORDER BY period_ym ASC, id ASC
                                """,
                                userId
                        )
                        : jdbc.queryForList(
                                """
                                SELECT id, user_id, account_id, gmail_message_id, bank_name, product_name, period_ym, file_path_unlocked, raw_extracted_json::text AS raw_json
                                FROM documents
                                WHERE raw_extracted_json IS NOT NULL
                                ORDER BY period_ym ASC, id ASC
                                """
                        );

                int docsTotal = docs.size();
                for (int i = 0; i < docsTotal; i++) {
                    Map<String, Object> doc = docs.get(i);
                    int done = i + 1;
                    int docPct = docsTotal > 0 ? Math.min(100, (int) Math.floor((done * 100.0) / docsTotal)) : 100;
                    jdbc.update(
                            "UPDATE analysis_jobs SET current_step = ?, processed_files = ?, total_files = ?, progress_pct = ? WHERE id = ?",
                            "Parsing statement " + done + "/" + docsTotal + " (" + docPct + "%)",
                            done, docsTotal, docPct, jobId
                    );
                    Long docId = ((Number) doc.get("id")).longValue();
                    Long docUserId = doc.get("user_id") != null ? ((Number) doc.get("user_id")).longValue() : null;
                    Long accountId = doc.get("account_id") != null ? ((Number) doc.get("account_id")).longValue() : null;
                    String gmailMsgId = (String) doc.get("gmail_message_id");
                    String bankName = (String) doc.get("bank_name");
                    String productName = (String) doc.get("product_name");
                    String periodYm = (String) doc.get("period_ym");
                    String rawJson = (String) doc.get("raw_json");
                    Map<String, Object> extracted;
                    try {
                        extracted = objectMapper.readValue(rawJson, new TypeReference<>() {});
                    } catch (Exception jsonEx) {
                        log.warn("Skipping unreadable extracted JSON for doc #{}", docId);
                        continue;
                    }

                    int[] counts = applyParsedStatement(docUserId, docId, accountId, gmailMsgId, bankName, productName, periodYm, extracted);
                    localTxns += counts[0];
                }

                // Also re-run deterministic alert parser on archived TXN_ALERT emails,
                // skipping HSBC alerts whose date is already covered by parsed HSBC PDF statements.
                java.time.LocalDate hsbcCoveredUntil = jdbc.queryForObject(
                        """
                        SELECT MAX(
                            make_date(
                                SUBSTRING(period_ym, 1, 4)::INT,
                                SUBSTRING(period_ym, 6, 2)::INT,
                                23
                            )
                        )
                        FROM documents
                        WHERE bank_name = 'HSBC' AND product_name = 'Credit_Card'
                          AND status = 'PARSED' AND raw_extracted_json::text LIKE '%HSBC PLATINUM%'
                        """,
                        java.time.LocalDate.class
                );

                List<Map<String, Object>> alerts = jdbc.queryForList(
                        """
                        SELECT user_id, account_id, gmail_message_id, bank_name, subject, body_text, received_at
                        FROM finance_emails
                        WHERE category = 'TXN_ALERT'
                        ORDER BY received_at DESC NULLS LAST
                        """
                );
                int alertTxns = 0;
                int alertsTotal = alerts.size();
                for (int aIdx = 0; aIdx < alertsTotal; aIdx++) {
                    Map<String, Object> a = alerts.get(aIdx);
                    int aDone = aIdx + 1;
                    int aPct = alertsTotal > 0 ? Math.min(100, (int) Math.floor((aDone * 100.0) / alertsTotal)) : 100;
                    jdbc.update(
                            "UPDATE analysis_jobs SET current_step = ?, processed_files = ?, total_files = ?, progress_pct = ? WHERE id = ?",
                            "Checking alert " + aDone + "/" + alertsTotal + " (" + aPct + "%)",
                            aDone, alertsTotal, aPct, jobId
                    );
                    Long emailUserId = a.get("user_id") != null ? ((Number) a.get("user_id")).longValue() : null;
                    Long acctId = a.get("account_id") != null ? ((Number) a.get("account_id")).longValue() : null;
                    String msgId = (String) a.get("gmail_message_id");
                    String bank = (String) a.get("bank_name");
                    String subject = (String) a.get("subject");
                    String body = (String) a.get("body_text");
                    java.sql.Timestamp ts = (java.sql.Timestamp) a.get("received_at");
                    java.time.LocalDate emailDate = ts != null ? ts.toInstant().atZone(java.time.ZoneOffset.UTC).toLocalDate() : java.time.LocalDate.now();
                    if ("HSBC".equalsIgnoreCase(bank) && hsbcCoveredUntil != null && !emailDate.isAfter(hsbcCoveredUntil)) {
                        continue;
                    }
                    if (emailAlertParser.ingestAlertEmail(emailUserId, acctId, msgId, subject, body, emailDate)) {
                        alertTxns++;
                    }
                }
                return new int[]{docs.size(), localTxns + alertTxns, alertTxns};
            });

            int totalParsedDocs = atomicResult != null ? atomicResult[0] : 0;
            txnsAdded = atomicResult != null ? atomicResult[1] : 0;
            int alertTxns = atomicResult != null ? atomicResult[2] : 0;

            // Auto-detect & persist discovered card last-4 digits into Vault automatically during analysis
            try {
                var detectedCards = vaultController.detectedCardsFromStatements();
                if (!detectedCards.isEmpty()) {
                    appendLog(jobId, logs, "Detected & synced " + detectedCards.size() + " card(s) to Vault.", "Syncing detected cards", totalParsedDocs, newlyUnlocked, stillLocked, txnsAdded);
                }
            } catch (Exception ex) {
                log.warn("Card auto-detection skipped ({})", ex.getClass().getSimpleName());
            }

            appendLog(
                    jobId,
                    logs,
                    "DONE: " + totalParsedDocs + " PDFs parsed, " + newlyUnlocked + " unlocked, " + stillLocked + " still locked, " + txnsAdded + " txns (" + alertTxns + " from alerts).",
                    "Completed (100%)",
                    totalParsedDocs, totalParsedDocs, 100, newlyUnlocked, stillLocked, txnsAdded
            );
            jdbc.update(
                    "UPDATE analysis_jobs SET status = 'COMPLETED', progress_pct = 100, finished_at = NOW() WHERE id = ?",
                    jobId
            );
        } catch (Exception ex) {
            appendLog(jobId, logs, "ERROR: " + ex.getMessage(), "Failed", processed, newlyUnlocked, stillLocked, txnsAdded);
            jdbc.update(
                    "UPDATE analysis_jobs SET status = 'FAILED', finished_at = NOW() WHERE id = ?",
                    jobId
            );
        }
    }

    private void appendLog(
            Long jobId,
            StringBuilder logs,
            String line,
            String step,
            int processed,
            int newlyUnlocked,
            int stillLocked,
            int txnsAdded
    ) {
        appendLog(jobId, logs, line, step, processed, 0, 0, newlyUnlocked, stillLocked, txnsAdded);
    }

    private void appendLog(
            Long jobId,
            StringBuilder logs,
            String line,
            String step,
            int processed,
            int totalFiles,
            int progressPct,
            int newlyUnlocked,
            int stillLocked,
            int txnsAdded
    ) {
        if (logs.length() > 0) logs.append('\n');
        logs.append('[').append(LocalTime.now().format(LOG_TIME_FMT)).append("] ").append(line);
        // Keep latest 120 lines to avoid oversized text payloads
        String full = logs.toString();
        String[] lines = full.split("\\n");
        if (lines.length > 120) {
            full = String.join("\n", java.util.Arrays.copyOfRange(lines, lines.length - 120, lines.length));
        }
        int boundedPct = Math.max(0, Math.min(100, progressPct));
        if (totalFiles > 0) {
            jdbc.update(
                    """
                    UPDATE analysis_jobs
                    SET current_step = ?, processed_files = ?, total_files = ?, progress_pct = ?,
                        newly_unlocked = ?, still_locked = ?, txns_inserted = ?, logs_text = ?
                    WHERE id = ?
                    """,
                    step, processed, totalFiles, boundedPct, newlyUnlocked, stillLocked, txnsAdded, full, jobId
            );
        } else {
            jdbc.update(
                    """
                    UPDATE analysis_jobs
                    SET current_step = ?, processed_files = ?, newly_unlocked = ?, still_locked = ?, txns_inserted = ?, logs_text = ?
                    WHERE id = ?
                    """,
                    step, processed, newlyUnlocked, stillLocked, txnsAdded, full, jobId
            );
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> unlockSingleDocument(Long docId, String password) throws IOException {
        Map<String, Object> doc = jdbc.queryForMap(
                "SELECT id, user_id, account_id, gmail_message_id, bank_name, product_name, period_ym, file_path_locked FROM documents WHERE id = ?",
                docId
        );
        String lockedStr = (String) doc.get("file_path_locked");
        if (lockedStr == null || lockedStr.isBlank()) {
            throw new IllegalStateException("No locked PDF path stored for document #" + docId);
        }
        Path lockedPath = storageService.assertInsideRoot(Path.of(lockedStr));
        String bankName = (String) doc.get("bank_name");
        String productName = (String) doc.get("product_name");
        String periodYm = (String) doc.get("period_ym");
        Path unlockedDir = storageService.resolveStatementDir(bankName, productName, periodYm);
        Path unlockedPath = unlockedDir.resolve(lockedPath.getFileName());

        Map<String, Object> workerResp = workerClient.unlockAndExtract(lockedPath, unlockedPath, List.of(password));
        Map<String, Object> extracted = (Map<String, Object>) workerResp.get("extracted");
        String rawJson = objectMapper.writeValueAsString(extracted).replace("\\u0000", "").replace("\u0000", "");

        jdbc.update(
                """
                UPDATE documents
                SET file_path_unlocked = ?, raw_extracted_json = CAST(? AS jsonb), status = 'PARSED'
                WHERE id = ?
                """,
                unlockedPath.toString(), rawJson, docId
        );

        Long docUserId = doc.get("user_id") != null ? ((Number) doc.get("user_id")).longValue() : null;
        Long accountId = doc.get("account_id") != null ? ((Number) doc.get("account_id")).longValue() : null;
        String gmailMsgId = (String) doc.get("gmail_message_id");
        int[] counts = applyParsedStatement(docUserId, docId, accountId, gmailMsgId, bankName, productName, periodYm, extracted);
        applyPostParseRetention(docId, lockedPath, unlockedPath, authService.getRetentionMode(docUserId));

        return Map.of(
                "unlocked", true,
                "documentId", docId,
                "transactionsInserted", counts[0],
                "holdingsInserted", counts[1]
        );
    }

    @Transactional
    public Map<String, Object> reparseAllStoredDocuments() throws IOException {
        jdbc.update(
                "DELETE FROM transactions WHERE source = 'PDF' AND document_id IN (SELECT id FROM documents WHERE raw_extracted_json IS NOT NULL)"
        );
        jdbc.update(
                "DELETE FROM credit_card_cycles WHERE document_id IN (SELECT id FROM documents WHERE raw_extracted_json IS NOT NULL)"
        );
        Integer dbOnlyDocs = jdbc.queryForObject(
                "SELECT COUNT(*) FROM documents WHERE status = 'PARSED' AND raw_extracted_json IS NULL",
                Integer.class
        );
        if (dbOnlyDocs == null || dbOnlyDocs == 0) {
            jdbc.update("DELETE FROM holdings WHERE source IN ('CAS_PDF', 'BANK_PDF')");
        }

        List<Map<String, Object>> docs = jdbc.queryForList(
                """
                SELECT id, user_id, account_id, gmail_message_id, bank_name, product_name, period_ym, raw_extracted_json::text AS raw_json
                FROM documents
                WHERE raw_extracted_json IS NOT NULL
                ORDER BY period_ym ASC, id ASC
                """
        );

        int docsReparsed = 0;
        int txnsInserted = 0;
        int holdingsSet = 0;

        for (Map<String, Object> doc : docs) {
            Long docId = ((Number) doc.get("id")).longValue();
            Long docUserId = doc.get("user_id") != null ? ((Number) doc.get("user_id")).longValue() : null;
            Long accountId = doc.get("account_id") != null ? ((Number) doc.get("account_id")).longValue() : null;
            String gmailMsgId = (String) doc.get("gmail_message_id");
            String bankName = (String) doc.get("bank_name");
            String productName = (String) doc.get("product_name");
            String periodYm = (String) doc.get("period_ym");
            String rawJson = (String) doc.get("raw_json");
            Map<String, Object> extracted = objectMapper.readValue(rawJson, new TypeReference<>() {});

            int[] counts = applyParsedStatement(docUserId, docId, accountId, gmailMsgId, bankName, productName, periodYm, extracted);
            docsReparsed++;
            txnsInserted += counts[0];
            holdingsSet += counts[1];
        }
        return Map.of(
                "documentsReparsed", docsReparsed,
                "transactionsInserted", txnsInserted,
                "holdingsInserted", holdingsSet
        );
    }

    private int[] applyParsedStatement(
            Long userId,
            Long docId,
            Long accountId,
            String gmailMessageId,
            String bankName,
            String productName,
            String periodYm,
            Map<String, Object> extracted
    ) {
        int txnsAdded = 0;
        int holdingsAdded = 0;

        StatementParserStrategy strategy = parserFactory.resolve(bankName, productName)
                .orElseThrow(() -> new IllegalStateException("No parser strategy available"));
        StatementParserStrategy.ParsedStatement parsed = strategy.parse(extracted, bankName, productName, periodYm);

        for (StatementParserStrategy.ParsedTransaction t : parsed.transactions()) {
            boolean inserted = txnIngestion.insertIfAbsent(
                    userId,
                    docId,
                    accountId,
                    gmailMessageId,
                    t.txnDate(),
                    t.merchant(),
                    t.description(),
                    t.amount(),
                    t.txnType(),
                    "PDF",
                    "{}"
            );
            if (inserted) txnsAdded++;
        }

        if (parsed.creditCycle() != null) {
            var cc = parsed.creditCycle();
            jdbc.update(
                    """
                    INSERT INTO credit_card_cycles (
                        user_id, document_id, bank_name, card_name, period_ym, credit_limit, statement_due, minimum_due, due_date
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT ((COALESCE(user_id, 0)), bank_name, card_name, period_ym) DO UPDATE SET
                        credit_limit = EXCLUDED.credit_limit,
                        statement_due = EXCLUDED.statement_due,
                        minimum_due = EXCLUDED.minimum_due,
                        due_date = EXCLUDED.due_date
                    """,
                    userId, docId, bankName, parsed.productName(), periodYm,
                    cc.creditLimit(), cc.statementDue(), cc.minimumDue(), cc.dueDate()
            );
        }

        if (!parsed.holdings().isEmpty()) {
            log.info("Doc {} ({}/{}/{} via {}): {} holdings extracted", docId, bankName, productName, periodYm, strategy.getClass().getSimpleName(), parsed.holdings().size());
            String safePeriod = periodYm == null ? "" : periodYm.trim();
            boolean isCas = strategy instanceof CasPortfolioParserStrategy;
            if (isCas) {
                // Only replace CAS holdings when this statement is at least as new as what is already stored
                String existingCasPeriod = userId != null
                        ? jdbc.queryForObject(
                                "SELECT COALESCE(MAX(metadata->>'periodYm'), '') FROM holdings WHERE user_id = ? AND source = 'CAS_PDF'",
                                String.class, userId)
                        : jdbc.queryForObject(
                                "SELECT COALESCE(MAX(metadata->>'periodYm'), '') FROM holdings WHERE user_id IS NULL AND source = 'CAS_PDF'",
                                String.class);
                if (existingCasPeriod != null && !existingCasPeriod.isBlank() && !safePeriod.isBlank()
                        && safePeriod.compareTo(existingCasPeriod) < 0) {
                    log.info("Skipping older CAS statement ({}) because newer period ({}) is already loaded", safePeriod, existingCasPeriod);
                    return new int[]{txnsAdded, 0};
                }
                if (userId != null) {
                    jdbc.update("DELETE FROM holdings WHERE user_id = ? AND source = 'CAS_PDF'", userId);
                } else {
                    jdbc.update("DELETE FROM holdings WHERE user_id IS NULL AND source = 'CAS_PDF'");
                }
            }
            String holdingSource = isCas ? "CAS_PDF" : "BANK_PDF";
            String metaJson = "{\"periodYm\":\"" + safePeriod.replaceAll("[^0-9_-]", "") + "\"}";
            for (StatementParserStrategy.ParsedHolding h : parsed.holdings()) {
                String acctRef = (h.accountRef() != null && !h.accountRef().isBlank()) ? h.accountRef() : h.name();
                if (!isCas && !safePeriod.isBlank()) {
                    String existingPeriod = jdbc.query(
                            """
                            SELECT COALESCE(metadata->>'periodYm', '') AS p
                            FROM holdings
                            WHERE COALESCE(user_id, 0) = COALESCE(?, 0)
                              AND asset_type = ? AND institution = ? AND COALESCE(account_ref, '') = ?
                              AND source IN ('CAS_PDF', 'BANK_PDF')
                            LIMIT 1
                            """,
                            rs -> rs.next() ? rs.getString("p") : "",
                            userId, h.assetType(), h.institution(), acctRef
                    );
                    if (existingPeriod != null && !existingPeriod.isBlank() && safePeriod.compareTo(existingPeriod) < 0) {
                        continue;
                    }
                }
                int updated = jdbc.update(
                        """
                        UPDATE holdings
                        SET name = ?, current_value = ?, invested_value = ?, source = ?,
                            metadata = COALESCE(metadata, '{}'::jsonb) || CAST(? AS jsonb),
                            updated_at = NOW()
                        WHERE COALESCE(user_id, 0) = COALESCE(?, 0)
                          AND asset_type = ? AND institution = ? AND COALESCE(account_ref, '') = ? AND source IN ('CAS_PDF', 'BANK_PDF')
                        """,
                        h.name(), h.currentValue(), h.investedValue(), holdingSource, metaJson,
                        userId, h.assetType(), h.institution(), acctRef
                );
                if (updated == 0) {
                    jdbc.update(
                            """
                            INSERT INTO holdings (user_id, asset_type, institution, name, account_ref, current_value, invested_value, source, metadata)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                            """,
                            userId, h.assetType(), h.institution(), h.name(), acctRef, h.currentValue(), h.investedValue(), holdingSource, metaJson
                    );
                    holdingsAdded++;
                }
            }
        }
        return new int[]{txnsAdded, holdingsAdded};
    }

    public static String defaultBankPasswordHint(String bankName, String productName) {
        String combined = ((bankName == null ? "" : bankName) + " " + (productName == null ? "" : productName)).toUpperCase();
        if (combined.contains("CAS") || combined.contains("CDSL") || combined.contains("NSDL")) {
            return "Usually your 10-character PAN in UPPERCASE (or PAN + DDMMYYYY).";
        }
        if (combined.contains("HDFC")) {
            return "HDFC Cards: usually FIRST 4 letters of Name (UPPERCASE) + DDMM or Card last 4 digits. Bank: Customer ID.";
        }
        if (combined.contains("ICICI")) {
            return "ICICI: usually first 4 letters of Name (lowercase) + DDMM (e.g. rush1508).";
        }
        if (combined.contains("AXIS")) {
            return "Axis Bank: usually FIRST 4 letters of Name (UPPERCASE) + DDMM or Customer ID.";
        }
        if (combined.contains("SBI")) {
            return "SBI Bank: usually last 5 or 11 digits of registered Mobile Number, or DOB (DDMMYY/DDMMYYYY).";
        }
        if (combined.contains("SCAPIA") || combined.contains("FEDERAL")) {
            return "Scapia (Federal Bank): usually FIRST 4 letters of Name (UPPERCASE) + DDMM or DDMMYY.";
        }
        if (combined.contains("EXPERIAN")) {
            return "Experian Credit Report: usually first 4 letters of Name + DOB or registered Mobile digits (click Fetch Email Hints for exact mail rule).";
        }
        if (combined.contains("AU ") || combined.contains("AU_BANK") || combined.contains("AU SMALL")) {
            return "AU Bank Card: usually FIRST 4 letters of Name (UPPERCASE) + DDMM or DOB (DDMMYYYY).";
        }
        return "Check the statement email body: usually Name prefix + DDMM, DOB, PAN, Customer ID, or Card last 4 digits.";
    }

    private String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record IngestionResult(
            Long documentId,
            String sha256,
            String status,
            int transactionsInserted,
            int holdingsInserted
    ) {
    }
}
