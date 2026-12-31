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
    private final java.util.concurrent.ConcurrentHashMap<Long, java.util.concurrent.atomic.AtomicBoolean> cancelledAnalysisJobs =
            new java.util.concurrent.ConcurrentHashMap<>();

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

        List<String> candidates = passwordCandidates.buildCandidates(userId, bankName, productName);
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

        cancelledAnalysisJobs.put(jobId, new java.util.concurrent.atomic.AtomicBoolean(false));
        CompletableFuture.runAsync(() -> runAnalysisJob(jobId, userId), analysisExecutor);
        return Map.of("jobId", jobId, "status", "RUNNING", "totalFiles", totalFiles);
    }

    public Map<String, Object> stopAnalysis(Long userId) {
        List<Long> runningIds = userId != null
                ? jdbc.queryForList(
                        "SELECT id FROM analysis_jobs WHERE status = 'RUNNING' AND user_id = ?",
                        Long.class, userId)
                : jdbc.queryForList(
                        "SELECT id FROM analysis_jobs WHERE status = 'RUNNING'",
                        Long.class);
        for (Long id : runningIds) {
            cancelledAnalysisJobs.computeIfAbsent(id, k -> new java.util.concurrent.atomic.AtomicBoolean(false)).set(true);
        }
        int updated = userId != null
                ? jdbc.update(
                        """
                        UPDATE analysis_jobs
                        SET status = 'STOPPED', current_step = 'Stopped by user.', finished_at = NOW()
                        WHERE status = 'RUNNING' AND user_id = ?
                        """,
                        userId)
                : jdbc.update(
                        """
                        UPDATE analysis_jobs
                        SET status = 'STOPPED', current_step = 'Stopped by user.', finished_at = NOW()
                        WHERE status = 'RUNNING'
                        """);
        return Map.of("stopped", updated > 0 || !runningIds.isEmpty(), "status", "STOPPED");
    }

    private boolean isAnalysisCancelled(Long jobId) {
        java.util.concurrent.atomic.AtomicBoolean flag = cancelledAnalysisJobs.get(jobId);
        if (flag != null && flag.get()) return true;
        try {
            String st = jdbc.queryForObject("SELECT status FROM analysis_jobs WHERE id = ?", String.class, jobId);
            return st != null && !"RUNNING".equals(st);
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Non-destructive unlock scan: attempts saved Vault password candidates strictly on
     * NEEDS_PASSWORD PDFs and parses only newly unlocked PDFs without touching existing
     * transactions or AI categories.
     */
    public Map<String, Object> startAutoUnlockAsync(Long userId, String bankFilter) {
        String cleanBank = (bankFilter == null || bankFilter.isBlank() || "ALL".equalsIgnoreCase(bankFilter))
                ? null : bankFilter.trim();
        StringBuilder countSql = new StringBuilder("SELECT COUNT(*) FROM documents WHERE status = 'NEEDS_PASSWORD'");
        java.util.List<Object> params = new java.util.ArrayList<>();
        if (userId != null) {
            countSql.append(" AND user_id = ?");
            params.add(userId);
        }
        if (cleanBank != null) {
            countSql.append(" AND bank_name = ?");
            params.add(cleanBank);
        }
        Integer lockedCount = jdbc.queryForObject(countSql.toString(), Integer.class, params.toArray());
        int totalFiles = lockedCount != null ? lockedCount : 0;

        Long jobId = jdbc.queryForObject(
                """
                INSERT INTO analysis_jobs (user_id, status, current_step, total_files, logs_text)
                VALUES (?, 'RUNNING', 'Unlocking locked PDFs...', ?, '')
                RETURNING id
                """,
                Long.class,
                userId,
                totalFiles
        );

        cancelledAnalysisJobs.put(jobId, new java.util.concurrent.atomic.AtomicBoolean(false));
        CompletableFuture.runAsync(() -> runAutoUnlockOnlyJob(jobId, userId, cleanBank), analysisExecutor);
        return Map.of("jobId", jobId, "status", "RUNNING", "totalFiles", totalFiles, "mode", "UNLOCK_ONLY");
    }

    @SuppressWarnings("unchecked")
    private void runAutoUnlockOnlyJob(Long jobId, Long userId, String bankFilter) {
        StringBuilder logs = new StringBuilder();
        int processed = 0;
        int newlyUnlocked = 0;
        int stillLocked = 0;
        int txnsAdded = 0;
        String retentionMode = authService.getRetentionMode(userId);

        try {
            StringBuilder sql = new StringBuilder("""
                    SELECT id, user_id, account_id, gmail_message_id, bank_name, product_name, period_ym, file_path_locked
                    FROM documents
                    WHERE status = 'NEEDS_PASSWORD' AND file_path_locked IS NOT NULL
                    """);
            java.util.List<Object> params = new java.util.ArrayList<>();
            if (userId != null) {
                sql.append(" AND user_id = ?");
                params.add(userId);
            }
            if (bankFilter != null) {
                sql.append(" AND bank_name = ?");
                params.add(bankFilter);
            }
            sql.append(" ORDER BY CASE WHEN bank_name = 'AU_Bank' THEN 0 WHEN product_name = 'Credit_Card' THEN 1 ELSE 2 END, period_ym DESC, id DESC");

            List<Map<String, Object>> lockedDocs = jdbc.queryForList(sql.toString(), params.toArray());
            int total = lockedDocs.size();
            Map<String, List<String>> candidateCache = new java.util.HashMap<>();

            for (int i = 0; i < total; i++) {
                if (isAnalysisCancelled(jobId)) {
                    appendLog(jobId, logs, "Stopped by user.", "Stopped", processed, total,
                            total > 0 ? Math.min(100, (int) Math.floor((processed * 100.0) / total)) : 0,
                            newlyUnlocked, stillLocked, txnsAdded);
                    return;
                }
                Map<String, Object> row = lockedDocs.get(i);
                processed = i + 1;
                int pct = total > 0 ? Math.min(100, (int) Math.floor((processed * 100.0) / total)) : 100;
                String step = "Unlocking " + processed + "/" + total + " (" + pct + "%)";

                Long docId = ((Number) row.get("id")).longValue();
                Long docUserId = row.get("user_id") instanceof Number n ? n.longValue() : userId;
                Long accountId = row.get("account_id") instanceof Number n ? n.longValue() : null;
                String gmailMsgId = row.get("gmail_message_id") != null ? String.valueOf(row.get("gmail_message_id")) : null;
                String bankName = String.valueOf(row.get("bank_name"));
                String productName = String.valueOf(row.get("product_name"));
                String periodYm = String.valueOf(row.get("period_ym"));

                Path lockedPath;
                try {
                    lockedPath = storageService.assertInsideRoot(Path.of(String.valueOf(row.get("file_path_locked"))));
                } catch (Exception ex) {
                    stillLocked++;
                    continue;
                }
                if (!Files.exists(lockedPath)) {
                    stillLocked++;
                    continue;
                }

                String cacheKey = (docUserId == null ? "0" : docUserId) + "|" + bankName + "|" + productName;
                List<String> candidates = candidateCache.computeIfAbsent(
                        cacheKey, k -> passwordCandidates.buildCandidates(docUserId, bankName, productName)
                );
                if (candidates.isEmpty()) {
                    stillLocked++;
                    if (i == 0) {
                        appendLog(jobId, logs, "Vault locked or empty.", step, processed, total, pct, newlyUnlocked, stillLocked, txnsAdded);
                    }
                    break;
                }

                try {
                    Path unlockedDir = storageService.resolveStatementDir(bankName, productName, periodYm);
                    Path unlockedPath = unlockedDir.resolve(lockedPath.getFileName());
                    Map<String, Object> workerResp = workerClient.unlockAndExtract(lockedPath, unlockedPath, candidates);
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
                    int[] counts = applyParsedStatement(docUserId, docId, accountId, gmailMsgId, bankName, productName, periodYm, extracted);
                    txnsAdded += counts[0];
                    applyPostParseRetention(docId, lockedPath, unlockedPath, retentionMode);
                    newlyUnlocked++;
                    appendLog(jobId, logs, "UNLOCKED: " + bankName + " · " + lockedPath.getFileName(), step, processed, total, pct, newlyUnlocked, stillLocked, txnsAdded);
                } catch (Exception ex) {
                    stillLocked++;
                }

                if (processed % 15 == 0 || processed == total) {
                    jdbc.update(
                            """
                            UPDATE analysis_jobs
                            SET current_step = ?, processed_files = ?, total_files = ?, progress_pct = ?,
                                newly_unlocked = ?, still_locked = ?, txns_inserted = ?
                            WHERE id = ?
                            """,
                            step, processed, total, pct, newlyUnlocked, stillLocked, txnsAdded, jobId
                    );
                }
            }

            if (isAnalysisCancelled(jobId)) {
                return;
            }
            jdbc.update(
                    """
                    UPDATE analysis_jobs
                    SET status = 'COMPLETED', current_step = 'Done',
                        processed_files = ?, total_files = ?, progress_pct = 100,
                        newly_unlocked = ?, still_locked = ?, txns_inserted = ?,
                        logs_text = ?, finished_at = NOW()
                    WHERE id = ? AND status = 'RUNNING'
                    """,
                    processed, Math.max(processed, total), newlyUnlocked, stillLocked, txnsAdded,
                    truncateLogs(logs), jobId
            );
        } catch (Exception ex) {
            if (isAnalysisCancelled(jobId)) {
                return;
            }
            log.warn("Auto-unlock job #{} failed: {}", jobId, ex.getMessage());
            jdbc.update(
                    """
                    UPDATE analysis_jobs
                    SET status = 'FAILED', current_step = 'Failed',
                        newly_unlocked = ?, still_locked = ?, txns_inserted = ?,
                        logs_text = ?, finished_at = NOW()
                    WHERE id = ? AND status = 'RUNNING'
                    """,
                    newlyUnlocked, stillLocked, txnsAdded, truncateLogs(logs), jobId
            );
        } finally {
            cancelledAnalysisJobs.remove(jobId);
        }
    }

    private String truncateLogs(StringBuilder logs) {
        String s = logs.toString();
        return s.length() > 30000 ? s.substring(s.length() - 30000) : s;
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
                if (isAnalysisCancelled(jobId)) {
                    cancelledAnalysisJobs.remove(jobId);
                    return;
                }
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
                List<String> candidates = passwordCandidates.buildCandidates(userId, bankName, productName);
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

        boolean savedToVault = passwordCandidates.saveLearnedPdfPassword(docUserId, bankName, productName, password);

        // Immediately reuse the verified password on sibling locked PDFs from the same bank & product
        int totalTxns = counts[0];
        int totalHoldings = counts[1];
        int siblingUnlocked = 0;
        String retentionMode = authService.getRetentionMode(docUserId);
        List<Map<String, Object>> siblings = docUserId != null
                ? jdbc.queryForList(
                        """
                        SELECT id, account_id, gmail_message_id, period_ym, file_path_locked
                        FROM documents
                        WHERE user_id = ? AND bank_name = ? AND product_name = ?
                          AND status = 'NEEDS_PASSWORD' AND id <> ? AND file_path_locked IS NOT NULL
                        ORDER BY period_ym DESC, id DESC
                        """,
                        docUserId, bankName, productName, docId
                )
                : jdbc.queryForList(
                        """
                        SELECT id, account_id, gmail_message_id, period_ym, file_path_locked
                        FROM documents
                        WHERE bank_name = ? AND product_name = ?
                          AND status = 'NEEDS_PASSWORD' AND id <> ? AND file_path_locked IS NOT NULL
                        ORDER BY period_ym DESC, id DESC
                        """,
                        bankName, productName, docId
                );

        for (Map<String, Object> sib : siblings) {
            Long sibId = ((Number) sib.get("id")).longValue();
            String sibLockedStr = (String) sib.get("file_path_locked");
            if (sibLockedStr == null || sibLockedStr.isBlank()) continue;
            try {
                Path sibLockedPath = storageService.assertInsideRoot(Path.of(sibLockedStr));
                if (!Files.exists(sibLockedPath)) continue;
                String sibPeriod = String.valueOf(sib.get("period_ym"));
                Path sibUnlockedDir = storageService.resolveStatementDir(bankName, productName, sibPeriod);
                Path sibUnlockedPath = sibUnlockedDir.resolve(sibLockedPath.getFileName());
                Map<String, Object> sibResp = workerClient.unlockAndExtract(sibLockedPath, sibUnlockedPath, List.of(password));
                Map<String, Object> sibExtracted = (Map<String, Object>) sibResp.get("extracted");
                String sibRawJson = objectMapper.writeValueAsString(sibExtracted).replace("\\u0000", "").replace("\u0000", "");
                jdbc.update(
                        """
                        UPDATE documents
                        SET file_path_unlocked = ?, raw_extracted_json = CAST(? AS jsonb), status = 'PARSED'
                        WHERE id = ?
                        """,
                        sibUnlockedPath.toString(), sibRawJson, sibId
                );
                Long sibAcctId = sib.get("account_id") instanceof Number n ? n.longValue() : null;
                String sibMsgId = sib.get("gmail_message_id") != null ? String.valueOf(sib.get("gmail_message_id")) : null;
                int[] sibCounts = applyParsedStatement(docUserId, sibId, sibAcctId, sibMsgId, bankName, productName, sibPeriod, sibExtracted);
                totalTxns += sibCounts[0];
                totalHoldings += sibCounts[1];
                applyPostParseRetention(sibId, sibLockedPath, sibUnlockedPath, retentionMode);
                siblingUnlocked++;
            } catch (Exception ignored) {
                // Sibling PDF uses a different password — leave locked for review
            }
        }

        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("unlocked", true);
        out.put("documentId", docId);
        out.put("transactionsInserted", totalTxns);
        out.put("holdingsInserted", totalHoldings);
        out.put("siblingUnlocked", siblingUnlocked);
        out.put("savedToVault", savedToVault);
        return out;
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
            String safePeriodClean = safePeriod.replaceAll("[^0-9_-]", "");
            String metaJson = "{\"periodYm\":\"" + safePeriodClean + "\"}";
            for (StatementParserStrategy.ParsedHolding h : parsed.holdings()) {
                String acctRef = (h.accountRef() != null && !h.accountRef().isBlank()) ? h.accountRef() : h.name();
                List<Map<String, Object>> existingRows = jdbc.queryForList(
                        """
                        SELECT id, current_value, source, name,
                               COALESCE(metadata->>'periodYm', '') AS period_ym,
                               COALESCE(metadata->>'manualEditedAt', '') AS manual_edited_at
                        FROM holdings
                        WHERE COALESCE(user_id, 0) = COALESCE(?, 0)
                          AND asset_type = ?
                          AND UPPER(institution) = UPPER(?)
                          AND COALESCE(NULLIF(TRIM(account_ref), ''), UPPER(name)) = UPPER(?)
                        ORDER BY CASE WHEN source IN ('CAS_PDF', 'BANK_PDF') THEN 0 ELSE 1 END, id ASC
                        LIMIT 1
                        """,
                        userId, h.assetType(), h.institution(), acctRef
                );
                if (!existingRows.isEmpty()) {
                    Map<String, Object> ex = existingRows.get(0);
                    Long existingId = ((Number) ex.get("id")).longValue();
                    String existingPeriod = String.valueOf(ex.get("period_ym"));
                    if (!isCas && !safePeriod.isBlank() && !existingPeriod.isBlank()
                            && safePeriod.compareTo(existingPeriod) < 0) {
                        continue;
                    }
                    String existingSource = String.valueOf(ex.get("source"));
                    boolean hadManualEdit = "MANUAL".equalsIgnoreCase(existingSource)
                            || (ex.get("manual_edited_at") != null && !String.valueOf(ex.get("manual_edited_at")).isBlank());
                    java.math.BigDecimal oldVal = ex.get("current_value") instanceof java.math.BigDecimal bd
                            ? bd
                            : new java.math.BigDecimal(String.valueOf(ex.get("current_value")));
                    java.math.BigDecimal newVal = h.currentValue();
                    boolean valueChanged = oldVal.subtract(newVal).abs().compareTo(new java.math.BigDecimal("0.50")) > 0;

                    if (hadManualEdit && valueChanged) {
                        String reviewJson;
                        try {
                            reviewJson = objectMapper.writeValueAsString(Map.of(
                                    "mailReview", Map.of(
                                            "previousValue", oldVal,
                                            "newValue", newVal,
                                            "periodYm", safePeriodClean,
                                            "source", holdingSource,
                                            "reason", "Updated from mail statement (" + safePeriodClean + "): ₹"
                                                    + oldVal.toPlainString() + " → ₹" + newVal.toPlainString()
                                                    + ". Review to confirm or revert your manual edit.",
                                            "detectedAt", java.time.Instant.now().toString()
                                    )
                            ));
                        } catch (Exception ignored) {
                            reviewJson = "{}";
                        }
                        // Update value from mail while preserving user's name, interest_rate, and maturity_date, and flag for review
                        jdbc.update(
                                """
                                UPDATE holdings
                                SET current_value = ?, invested_value = CASE WHEN asset_type IN ('BANK','FD','RD') THEN ? ELSE invested_value END,
                                    metadata = COALESCE(metadata, '{}'::jsonb) || CAST(? AS jsonb) || CAST(? AS jsonb),
                                    updated_at = NOW()
                                WHERE id = ?
                                """,
                                h.currentValue(), h.investedValue(), metaJson, reviewJson, existingId
                        );
                    } else {
                        String keepName = hadManualEdit ? String.valueOf(ex.get("name")) : h.name();
                        jdbc.update(
                                """
                                UPDATE holdings
                                SET name = ?, current_value = ?, invested_value = ?, source = ?,
                                    metadata = COALESCE(metadata, '{}'::jsonb) || CAST(? AS jsonb),
                                    updated_at = NOW()
                                WHERE id = ?
                                """,
                                keepName, h.currentValue(), h.investedValue(),
                                hadManualEdit ? existingSource : holdingSource,
                                metaJson, existingId
                        );
                    }
                } else {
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

    @SuppressWarnings("unchecked")
    public BulkFileResult ingestPdfForBulk(
            Long userId,
            String bankName,
            String productName,
            String periodYm,
            String originalName,
            byte[] pdfBytes,
            String explicitPassword,
            Path tempUnlockedDir
    ) throws IOException {
        String safeFileName = (originalName == null || originalName.isBlank())
                ? "statement.pdf"
                : originalName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!safeFileName.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) {
            safeFileName += ".pdf";
        }
        String sha256 = sha256Hex(pdfBytes);

        // If this exact PDF already exists and is still locked, try unlocking it now instead of skipping.
        List<Map<String, Object>> existingRows = jdbc.queryForList(
                "SELECT id, status FROM documents WHERE COALESCE(user_id, 0) = COALESCE(?, 0) AND sha256_hash = ? LIMIT 1",
                userId, sha256
        );
        if (!existingRows.isEmpty()) {
            Long exId = ((Number) existingRows.get(0).get("id")).longValue();
            String exStatus = String.valueOf(existingRows.get(0).get("status"));
            if ("NEEDS_PASSWORD".equalsIgnoreCase(exStatus) && explicitPassword != null && !explicitPassword.isBlank()) {
                try {
                    Map<String, Object> unlocked = unlockSingleDocument(exId, explicitPassword.trim());
                    Path tempCopy = null;
                    if (tempUnlockedDir != null) {
                        String uniqueName = java.util.UUID.randomUUID().toString().substring(0, 8) + "_" + safeFileName;
                        Path lockedTmp = tempUnlockedDir.resolve("src_" + exId + "_" + uniqueName);
                        Path unlockedTmp = tempUnlockedDir.resolve(uniqueName);
                        Files.write(lockedTmp, pdfBytes);
                        try {
                            workerClient.unlockAndExtract(lockedTmp, unlockedTmp, List.of(explicitPassword.trim()));
                            if (Files.isRegularFile(unlockedTmp)) tempCopy = unlockedTmp;
                        } finally {
                            Files.deleteIfExists(lockedTmp);
                        }
                    }
                    int txns = unlocked.get("transactionsInserted") instanceof Number n ? n.intValue() : 0;
                    int hlds = unlocked.get("holdingsInserted") instanceof Number n ? n.intValue() : 0;
                    return new BulkFileResult(originalName, exId, "PARSED", txns, hlds, tempCopy, "Previously locked PDF unlocked & added.");
                } catch (Exception ignored) {
                    return new BulkFileResult(originalName, exId, "NEEDS_PASSWORD", 0, 0, null, "Incorrect password for PDF.");
                }
            }
            return new BulkFileResult(originalName, exId, "DUPLICATE_SKIPPED", 0, 0, null, "Already uploaded (" + exStatus + ").");
        }

        String retentionMode = authService.getRetentionMode(userId);
        String resolvedBank = (bankName == null || bankName.isBlank()) ? "General" : bankName.trim();
        String resolvedProduct = (productName == null || productName.isBlank()) ? "FD" : productName.trim();
        String resolvedPeriod = (periodYm == null || periodYm.isBlank())
                ? java.time.YearMonth.now().toString().replace("-", "_")
                : periodYm.trim();

        Path lockedDir = storageService.resolveLockedStagingDir(resolvedBank, resolvedProduct, resolvedPeriod);
        Path unlockedDir = storageService.resolveStatementDir(resolvedBank, resolvedProduct, resolvedPeriod);
        Path lockedPath = lockedDir.resolve(safeFileName);
        Path unlockedPath = unlockedDir.resolve(safeFileName);
        Files.write(lockedPath, pdfBytes);

        java.util.List<String> candidates = new java.util.ArrayList<>();
        if (explicitPassword != null && !explicitPassword.isBlank()) {
            candidates.add(explicitPassword.trim());
        }
        candidates.addAll(passwordCandidates.buildCandidates(userId, resolvedBank, resolvedProduct));

        Map<String, Object> workerResp;
        try {
            workerResp = workerClient.unlockAndExtract(lockedPath, unlockedPath, candidates);
        } catch (Exception unlockEx) {
            Long lockedDocId = jdbc.queryForObject(
                    """
                    INSERT INTO documents (
                        user_id, account_id, gmail_message_id, bank_name, product_name, period_ym,
                        file_path_locked, file_path_unlocked, sha256_hash, status, source_subject, password_hint, retention_state
                    ) VALUES (?, NULL, NULL, ?, ?, ?, ?, NULL, ?, 'NEEDS_PASSWORD', ?, ?, 'PENDING_UNLOCK')
                    RETURNING id
                    """,
                    Long.class,
                    userId, resolvedBank, resolvedProduct, resolvedPeriod,
                    lockedPath.toString(), sha256, originalName,
                    defaultBankPasswordHint(resolvedBank, resolvedProduct)
            );
            return new BulkFileResult(originalName, lockedDocId, "NEEDS_PASSWORD", 0, 0, null,
                    explicitPassword != null && !explicitPassword.isBlank()
                            ? "Incorrect password — saved in Locked PDFs."
                            : "Password required — enter password or saved in Locked PDFs.");
        }

        // Preserve a clean unlocked temp copy for the single batch self-email before retention cleanup
        Path tempCopy = null;
        if (tempUnlockedDir != null && Files.isRegularFile(unlockedPath)) {
            tempCopy = tempUnlockedDir.resolve(java.util.UUID.randomUUID().toString().substring(0, 8) + "_" + safeFileName);
            Files.copy(unlockedPath, tempCopy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }

        Map<String, Object> extracted = (Map<String, Object>) workerResp.get("extracted");
        String rawJson = objectMapper.writeValueAsString(extracted).replace("\\u0000", "").replace("\u0000", "");
        Long docId = jdbc.queryForObject(
                """
                INSERT INTO documents (
                    user_id, account_id, gmail_message_id, bank_name, product_name, period_ym,
                    file_path_locked, file_path_unlocked, sha256_hash, raw_extracted_json, status,
                    source_subject, password_hint, retention_state
                ) VALUES (?, NULL, NULL, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), 'EXTRACTED', ?, ?, 'ARCHIVED')
                RETURNING id
                """,
                Long.class,
                userId, resolvedBank, resolvedProduct, resolvedPeriod,
                lockedPath.toString(), unlockedPath.toString(), sha256, rawJson,
                originalName, defaultBankPasswordHint(resolvedBank, resolvedProduct)
        );

        int[] counts = applyParsedStatement(userId, docId, null, null, resolvedBank, resolvedProduct, resolvedPeriod, extracted);
        if (docId != null) {
            jdbc.update("UPDATE documents SET status = 'PARSED' WHERE id = ?", docId);
            applyPostParseRetention(docId, lockedPath, unlockedPath, retentionMode);
        }
        if (explicitPassword != null && !explicitPassword.isBlank()) {
            passwordCandidates.saveLearnedPdfPassword(userId, resolvedBank, resolvedProduct, explicitPassword.trim());
        }
        return new BulkFileResult(originalName, docId, "PARSED", counts[0], counts[1], tempCopy, "Unlocked & added.");
    }

    public record BulkFileResult(
            String fileName,
            Long documentId,
            String status,
            int transactionsInserted,
            int holdingsInserted,
            Path tempUnlockedPath,
            String message
    ) {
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
