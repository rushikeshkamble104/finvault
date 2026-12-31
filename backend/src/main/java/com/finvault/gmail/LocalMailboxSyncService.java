package com.finvault.gmail;

import com.finvault.ai.PortfolioBackgroundAiService;
import com.finvault.loans.LoanMailParser;
import com.finvault.loans.LoanService;
import com.finvault.parser.EmailAlertParserService;
import com.finvault.parser.StatementIngestionService;
import com.finvault.security.AuthService;
import com.finvault.worker.PythonWorkerClient;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class LocalMailboxSyncService {

    private static final int BATCH_SIZE = 1;
    private static final java.util.regex.Pattern PCT_PATTERN = java.util.regex.Pattern.compile("(\\d{1,3})%");

    private final PythonWorkerClient workerClient;
    private final StatementIngestionService statementIngestion;
    private final EmailAlertParserService emailAlertParser;
    private final FinanceEmailSupport emailSupport;
    private final AuthService authService;
    private final PortfolioBackgroundAiService backgroundAi;
    private final LoanService loanService;
    private final JdbcTemplate jdbc;
    private final ExecutorService importExecutor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService progressPoller = Executors.newSingleThreadScheduledExecutor();
    private final ConcurrentHashMap<Long, AtomicBoolean> cancelledJobs = new ConcurrentHashMap<>();

    public LocalMailboxSyncService(
            PythonWorkerClient workerClient,
            StatementIngestionService statementIngestion,
            EmailAlertParserService emailAlertParser,
            FinanceEmailSupport emailSupport,
            AuthService authService,
            PortfolioBackgroundAiService backgroundAi,
            LoanService loanService,
            JdbcTemplate jdbc
    ) {
        this.workerClient = workerClient;
        this.statementIngestion = statementIngestion;
        this.emailAlertParser = emailAlertParser;
        this.emailSupport = emailSupport;
        this.authService = authService;
        this.backgroundAi = backgroundAi;
        this.loanService = loanService;
        this.jdbc = jdbc;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cleanupStaleSyncJobs() {
        jdbc.update(
                """
                UPDATE sync_jobs
                SET status = 'TIMED_OUT',
                    current_stage = 'Stale after restart',
                    error_message = COALESCE(error_message, 'Previous sync was interrupted or timed out after server restart. Click Rerun to start fresh.'),
                    finished_at = NOW()
                WHERE status = 'RUNNING'
                """
        );
    }

    public Map<String, Object> discover() {
        return workerClient.discoverLocalMailboxes();
    }

    public Map<String, Object> stopJob(Long jobId) {
        return stopJob(null, jobId);
    }

    public Map<String, Object> stopJob(Long userId, Long jobId) {
        int updated = userId != null
                ? jdbc.update(
                """
                UPDATE sync_jobs
                SET status = 'STOPPED',
                    current_stage = 'Stopped by user',
                    error_message = 'Stopped by user.',
                    finished_at = NOW()
                WHERE id = ? AND user_id = ? AND status = 'RUNNING'
                """,
                jobId, userId
        )
                : jdbc.update(
                """
                UPDATE sync_jobs
                SET status = 'STOPPED',
                    current_stage = 'Stopped by user',
                    error_message = 'Stopped by user.',
                    finished_at = NOW()
                WHERE id = ? AND status = 'RUNNING'
                """,
                jobId
        );
        if (updated > 0 || userId == null) {
            cancelledJobs.computeIfAbsent(jobId, k -> new AtomicBoolean(false)).set(true);
            try {
                workerClient.closeMailboxSession();
            } catch (Exception ignored) {
                // Worker may already be idle
            }
        }
        return Map.of("jobId", jobId, "stopped", updated > 0, "status", "STOPPED");
    }

    public Map<String, Object> startImportAsync(String sourcePath, String afterDate, int maxMessages) {
        return startImportAsync(null, sourcePath, afterDate, maxMessages, "ALL");
    }

    public Map<String, Object> startImportAsync(String sourcePath, String afterDate, int maxMessages, String focusScope) {
        return startImportAsync(null, sourcePath, afterDate, maxMessages, focusScope);
    }

    public Map<String, Object> startImportAsync(Long userId, String sourcePath, String afterDate, int maxMessages, String focusScope) {
        if (sourcePath == null || sourcePath.isBlank()) {
            throw new IllegalArgumentException("sourcePath is required (provide a .mailcraft, .mbox, or .eml file/folder path).");
        }
        int boundedMax = maxMessages <= 0 ? 200000 : Math.min(maxMessages, 200000);
        String normalizedScope = (focusScope == null || focusScope.isBlank()) ? "ALL" : focusScope.trim().toUpperCase();
        Long jobId = jdbc.queryForObject(
                """
                INSERT INTO sync_jobs (user_id, account_id, sync_mode, status, current_stage, last_item)
                VALUES (?, NULL, 'LOCAL_IMPORT', 'RUNNING', 'Opening MailCraft index...', ?)
                RETURNING id
                """,
                Long.class,
                userId,
                truncate(sourcePath.trim() + " [" + normalizedScope + "]", 240)
        );
        cancelledJobs.put(jobId, new AtomicBoolean(false));

        CompletableFuture.runAsync(
                () -> runImport(userId, jobId, sourcePath.trim(), afterDate, boundedMax, normalizedScope),
                importExecutor
        );

        return Map.of(
                "jobId", jobId,
                "status", "RUNNING",
                "focusScope", normalizedScope,
                "currentStage", "Opening MailCraft index..."
        );
    }

    @SuppressWarnings("unchecked")
    private void runImport(Long userId, Long jobId, String sourcePath, String afterDate, int maxMessages, String focusScope) {
        int scanned = 0;
        int pdfsSaved = 0;
        int emailsParsed = 0;
        int txnsInserted = 0;
        AtomicBoolean cancelled = cancelledJobs.computeIfAbsent(jobId, k -> new AtomicBoolean(false));

        // Poll worker progress frequently while the binary index is opening so 1%-step % updates live
        ScheduledFuture<?> pollerTask = progressPoller.scheduleAtFixedRate(() -> {
            if (cancelled.get()) {
                return;
            }
            try {
                Map<String, Object> p = workerClient.getMailboxProgress();
                if (p != null && Boolean.TRUE.equals(p.get("active"))) {
                    String stage = asStr(p.get("stage"));
                    int pScanned = p.get("messagesScanned") instanceof Number n ? n.intValue() : 0;
                    String lastItem = asStr(p.get("lastItem"));
                    int idxPct = extractPercent(stage);
                    jdbc.update(
                            """
                            UPDATE sync_jobs
                            SET current_stage = ?, last_item = ?, messages_scanned = ?, progress_pct = ?
                            WHERE id = ? AND status = 'RUNNING'
                            """,
                            truncate(stage, 120),
                            truncate(lastItem, 240),
                            pScanned,
                            idxPct,
                            jobId
                    );
                }
            } catch (Exception ignored) {
                // Worker temporarily busy
            }
        }, 150, 300, TimeUnit.MILLISECONDS);

        boolean sessionOpened = false;
        try {
            List<String> knownPdfHashes = userId != null
                    ? jdbc.queryForList(
                            "SELECT sha256_hash FROM documents WHERE sha256_hash IS NOT NULL AND user_id = ?",
                            String.class,
                            userId
                    )
                    : jdbc.queryForList(
                            "SELECT sha256_hash FROM documents WHERE sha256_hash IS NOT NULL AND user_id IS NULL",
                            String.class
                    );
            List<String> knownMsgIds = userId != null
                    ? jdbc.queryForList(
                            "SELECT gmail_message_id FROM finance_emails WHERE gmail_message_id IS NOT NULL AND user_id = ?",
                            String.class,
                            userId
                    )
                    : jdbc.queryForList(
                            "SELECT gmail_message_id FROM finance_emails WHERE gmail_message_id IS NOT NULL AND user_id IS NULL",
                            String.class
                    );
            Map<String, Object> opened = workerClient.openMailboxSession(sourcePath, afterDate, knownPdfHashes, knownMsgIds);
            pollerTask.cancel(false);

            if (isCancelled(jobId, cancelled)) {
                return;
            }

            String mode = asStr(opened != null ? opened.get("mode") : "batched");
            int totalMessages = opened != null && opened.get("totalMessages") instanceof Number n ? n.intValue() : 0;

            if ("direct".equals(mode)) {
                List<Map<String, Object>> directMsgs = opened != null && opened.get("messages") instanceof List<?> l
                        ? (List<Map<String, Object>>) l
                        : List.of();
                int directTotal = Math.max(totalMessages, directMsgs.size());
                for (int idx = 0; idx < directMsgs.size(); idx++) {
                    if (isCancelled(jobId, cancelled)) {
                        return;
                    }
                    scanned = idx + 1;
                    int[] counts = ingestMessageBatch(userId, jobId, List.of(directMsgs.get(idx)), focusScope, scanned, directTotal, pdfsSaved, emailsParsed, txnsInserted, cancelled);
                    pdfsSaved = counts[0];
                    emailsParsed = counts[1];
                    txnsInserted = counts[2];
                    int pct = calcPct(scanned, directTotal);
                    updateProgress(
                            jobId,
                            "Syncing " + scanned + "/" + directTotal + " (" + pct + "%)",
                            asStr(directMsgs.get(idx).get("subject")),
                            scanned, directTotal, pct,
                            pdfsSaved, emailsParsed, txnsInserted
                    );
                }
                if (scanned < directTotal) {
                    scanned = directTotal;
                }
            } else {
                sessionOpened = true;
                int effectiveTotal = Math.min(totalMessages, maxMessages);
                int offset = 0;

                updateProgress(
                        jobId,
                        "Syncing 0/" + effectiveTotal + " (0%)",
                        sourcePath,
                        0, effectiveTotal, 0,
                        pdfsSaved, emailsParsed, txnsInserted
                );

                while (offset < effectiveTotal) {
                    if (isCancelled(jobId, cancelled)) {
                        return;
                    }
                    int limit = Math.min(BATCH_SIZE, effectiveTotal - offset);
                    Map<String, Object> batch = workerClient.readMailboxBatch(offset, limit);
                    if (batch == null) {
                        break;
                    }
                    int nextOffset = batch.get("nextOffset") instanceof Number n ? n.intValue() : (offset + limit);
                    boolean done = Boolean.TRUE.equals(batch.get("done"));
                    List<Map<String, Object>> batchMsgs = batch.get("messages") instanceof List<?> l
                            ? (List<Map<String, Object>>) l
                            : List.of();

                    scanned = nextOffset;
                    int pct = calcPct(scanned, effectiveTotal);
                    int[] counts = ingestMessageBatch(userId, jobId, batchMsgs, focusScope, scanned, effectiveTotal, pdfsSaved, emailsParsed, txnsInserted, cancelled);
                    pdfsSaved = counts[0];
                    emailsParsed = counts[1];
                    txnsInserted = counts[2];

                    updateProgress(
                            jobId,
                            "Syncing " + scanned + "/" + effectiveTotal + " (" + pct + "%)",
                            batchMsgs.isEmpty() ? ("Scanned #" + scanned) : asStr(batchMsgs.get(batchMsgs.size() - 1).get("subject")),
                            scanned, effectiveTotal, pct,
                            pdfsSaved, emailsParsed, txnsInserted
                    );

                    if (done || nextOffset <= offset) {
                        break;
                    }
                    offset = nextOffset;
                }
            }

            if (!isCancelled(jobId, cancelled)) {
                int finalTotal = Math.max(scanned, 1);
                jdbc.update(
                        """
                        UPDATE sync_jobs
                        SET status = 'COMPLETED', current_stage = 'Completed (100%)',
                            messages_scanned = ?, total_messages = ?, progress_pct = 100,
                            pdfs_saved = ?, emails_parsed = ?, txns_inserted = ?, finished_at = NOW()
                        WHERE id = ? AND status = 'RUNNING'
                        """,
                        scanned, Math.max(scanned, finalTotal == 1 && scanned == 0 ? 0 : finalTotal),
                        pdfsSaved, emailsParsed, txnsInserted, jobId
                );
                if (userId != null && (txnsInserted > 0 || pdfsSaved > 0)) {
                    backgroundAi.triggerAsync(userId);
                }
            }
        } catch (Exception ex) {
            pollerTask.cancel(false);
            if (!isCancelled(jobId, cancelled)) {
                jdbc.update(
                        """
                        UPDATE sync_jobs
                        SET status = 'FAILED', current_stage = 'Failed',
                            error_message = ?, messages_scanned = ?, pdfs_saved = ?,
                            emails_parsed = ?, txns_inserted = ?, finished_at = NOW()
                        WHERE id = ? AND status = 'RUNNING'
                        """,
                        truncate(ex.getMessage(), 1000), scanned, pdfsSaved, emailsParsed, txnsInserted, jobId
                );
            }
        } finally {
            pollerTask.cancel(false);
            if (sessionOpened) {
                try {
                    workerClient.closeMailboxSession();
                } catch (Exception ignored) {
                    // Best-effort cleanup
                }
            }
            cancelledJobs.remove(jobId);
        }
    }

    @SuppressWarnings("unchecked")
    private int[] ingestMessageBatch(
            Long userId,
            Long jobId,
            List<Map<String, Object>> messages,
            String focusScope,
            int scanned,
            int totalTarget,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted,
            AtomicBoolean cancelled
    ) {
        int batchCount = messages.size();
        for (int idx = 0; idx < batchCount; idx++) {
            Map<String, Object> msg = messages.get(idx);
            int itemNum = idx + 1;
            if (isCancelled(jobId, cancelled)) {
                break;
            }
            String msgId = asStr(msg.get("messageId"));
            String subject = asStr(msg.get("subject"));
            String sender = asStr(msg.get("sender"));
            String bodyText = asStr(msg.get("bodyText"));
            Instant receivedAt = parseInstant(asStr(msg.get("receivedAt")));
            if (userId != null && LoanMailParser.isSelfUpdateEmail(subject, bodyText)) {
                try {
                    String userEmail = lookupUserEmail(userId);
                    loanService.tryApplySelfUpdateEmail(userId, userEmail, sender, subject, bodyText, receivedAt);
                } catch (Exception ignored) {
                    // Never abort mail sync over a malformed self-update note
                }
            }
            if (!emailSupport.matchesFocusScope(focusScope, sender, subject, bodyText)) {
                continue;
            }
            LocalDate msgDate = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();
            String periodYm = String.format("%04d_%02d", msgDate.getYear(), msgDate.getMonthValue());
            String bankName = emailSupport.inferBankName(sender, subject);
            String productName = emailSupport.inferProductName(subject);

            List<Map<String, Object>> attachments = msg.get("attachments") instanceof List<?> attList
                    ? (List<Map<String, Object>>) attList
                    : List.of();

            String category = attachments.isEmpty() ? "TXN_ALERT" : "STATEMENT_EMAIL";
            String retentionMode = authService.getRetentionMode(userId);
            boolean minimalMode = "MINIMAL".equals(retentionMode);
            try {
                if (!minimalMode) {
                    emailSupport.archiveFinanceEmail(null, userId, msgId, sender, subject, bodyText, receivedAt, bankName, category);
                }
                emailsParsed++;
            } catch (Exception ignored) {
                continue;
            }

            if (!attachments.isEmpty()) {
                String passwordHint = emailSupport.extractPasswordHint(bodyText);
                for (Map<String, Object> att : attachments) {
                    if (isCancelled(jobId, cancelled)) {
                        break;
                    }
                    String fileName = asStr(att.get("fileName"));
                    String b64 = asStr(att.get("dataBase64"));
                    if (b64.isBlank()) continue;
                    try {
                        byte[] pdfBytes = Base64.getDecoder().decode(b64);
                        var res = statementIngestion.ingestPdfBytes(
                                userId, null, msgId, bankName, productName, periodYm, fileName, pdfBytes, subject, passwordHint, null
                        );
                        pdfsSaved++;
                        txnsInserted += res.transactionsInserted();
                        int pct = calcPct(scanned, totalTarget);
                        updateProgress(
                                jobId,
                                "Syncing " + scanned + "/" + totalTarget + " (" + pct + "%) · " + fileName,
                                subject,
                                scanned, totalTarget, pct,
                                pdfsSaved,
                                emailsParsed,
                                txnsInserted
                        );
                    } catch (Exception ignored) {
                        // Skip corrupted single PDF without aborting sync
                    }
                }
            } else {
                try {
                    if (emailAlertParser.ingestAlertEmail(userId, null, msgId, subject, bodyText, msgDate)) {
                        txnsInserted++;
                    }
                } catch (Exception ignored) {
                    // Skip malformed single alert
                }
                int pct = calcPct(scanned, totalTarget);
                updateProgress(
                        jobId,
                        "Syncing " + scanned + "/" + totalTarget + " (" + pct + "%)",
                        subject,
                        scanned, totalTarget, pct,
                        pdfsSaved,
                        emailsParsed,
                        txnsInserted
                );
            }
        }
        return new int[]{pdfsSaved, emailsParsed, txnsInserted};
    }

    private boolean isCancelled(Long jobId, AtomicBoolean flag) {
        if (flag.get()) {
            return true;
        }
        try {
            String status = jdbc.queryForObject("SELECT status FROM sync_jobs WHERE id = ?", String.class, jobId);
            return status != null && !"RUNNING".equals(status);
        } catch (Exception ignored) {
            return false;
        }
    }

    private void updateProgress(
            Long jobId,
            String stage,
            String lastItem,
            int scanned,
            int totalMessages,
            int progressPct,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted
    ) {
        if (jobId == null) return;
        int boundedPct = Math.max(0, Math.min(100, progressPct));
        jdbc.update(
                """
                UPDATE sync_jobs
                SET current_stage = ?, last_item = ?, messages_scanned = ?, total_messages = ?,
                    progress_pct = ?, pdfs_saved = ?, emails_parsed = ?, txns_inserted = ?
                WHERE id = ? AND status = 'RUNNING'
                """,
                truncate(stage, 120), truncate(lastItem, 240), scanned, totalMessages, boundedPct,
                pdfsSaved, emailsParsed, txnsInserted, jobId
        );
    }

    private int calcPct(int done, int total) {
        if (total <= 0) return 0;
        return Math.max(0, Math.min(100, (int) Math.floor((done * 100.0) / total)));
    }

    private int extractPercent(String stage) {
        if (stage == null || stage.isBlank()) return 0;
        java.util.regex.Matcher m = PCT_PATTERN.matcher(stage);
        if (m.find()) {
            try {
                return Math.max(0, Math.min(100, Integer.parseInt(m.group(1))));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }

    private String asStr(Object o) {
        return o == null ? "" : o.toString();
    }

    private String lookupUserEmail(Long userId) {
        try {
            List<String> rows = jdbc.queryForList("SELECT email FROM app_users WHERE id = ?", String.class, userId);
            return rows.isEmpty() ? "" : rows.get(0);
        } catch (Exception ignored) {
            return "";
        }
    }

    private Instant parseInstant(String iso) {
        if (iso == null || iso.isBlank()) return Instant.now();
        try {
            return Instant.parse(iso);
        } catch (Exception e) {
            return Instant.now();
        }
    }
}
