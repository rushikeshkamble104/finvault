package com.finvault.gmail;

import com.finvault.parser.EmailAlertParserService;
import com.finvault.parser.StatementIngestionService;
import com.finvault.worker.PythonWorkerClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class LocalMailboxSyncService {

    private final PythonWorkerClient workerClient;
    private final StatementIngestionService statementIngestion;
    private final EmailAlertParserService emailAlertParser;
    private final FinanceEmailSupport emailSupport;
    private final JdbcTemplate jdbc;
    private final ExecutorService importExecutor = Executors.newSingleThreadExecutor();

    public LocalMailboxSyncService(
            PythonWorkerClient workerClient,
            StatementIngestionService statementIngestion,
            EmailAlertParserService emailAlertParser,
            FinanceEmailSupport emailSupport,
            JdbcTemplate jdbc
    ) {
        this.workerClient = workerClient;
        this.statementIngestion = statementIngestion;
        this.emailAlertParser = emailAlertParser;
        this.emailSupport = emailSupport;
        this.jdbc = jdbc;
    }

    public Map<String, Object> discover() {
        return workerClient.discoverLocalMailboxes();
    }

    public Map<String, Object> startImportAsync(String sourcePath, String afterDate, int maxMessages) {
        return startImportAsync(sourcePath, afterDate, maxMessages, "ALL");
    }

    public Map<String, Object> startImportAsync(String sourcePath, String afterDate, int maxMessages, String focusScope) {
        if (sourcePath == null || sourcePath.isBlank()) {
            throw new IllegalArgumentException("sourcePath is required (provide a .mailcraft, .mbox, or .eml file/folder path).");
        }
        int boundedMax = maxMessages <= 0 ? 2000 : Math.min(maxMessages, 10000);
        String normalizedScope = (focusScope == null || focusScope.isBlank()) ? "ALL" : focusScope.trim().toUpperCase();
        Long jobId = jdbc.queryForObject(
                """
                INSERT INTO sync_jobs (account_id, sync_mode, status, current_stage, last_item)
                VALUES (NULL, 'LOCAL_IMPORT', 'RUNNING', 'Reading local mailbox via MailCraft/MBOX extractor...', ?)
                RETURNING id
                """,
                Long.class,
                sourcePath.trim() + " [" + normalizedScope + "]"
        );

        CompletableFuture.runAsync(
                () -> runImport(jobId, sourcePath.trim(), afterDate, boundedMax, normalizedScope),
                importExecutor
        );

        return Map.of(
                "jobId", jobId,
                "status", "RUNNING",
                "focusScope", normalizedScope,
                "currentStage", "Reading local mailbox via MailCraft/MBOX extractor..."
        );
    }

    @SuppressWarnings("unchecked")
    private void runImport(Long jobId, String sourcePath, String afterDate, int maxMessages, String focusScope) {
        int scanned = 0;
        int pdfsSaved = 0;
        int emailsParsed = 0;
        int txnsInserted = 0;

        try {
            Map<String, Object> extracted = workerClient.extractLocalMailbox(sourcePath, afterDate, maxMessages);
            Object totalObj = extracted != null ? extracted.get("totalScanned") : null;
            int sourceScanned = totalObj instanceof Number n ? n.intValue() : 0;
            String format = extracted != null && extracted.get("format") != null
                    ? extracted.get("format").toString()
                    : "local";

            List<Map<String, Object>> messages = extracted != null && extracted.get("messages") instanceof List<?> list
                    ? (List<Map<String, Object>>) list
                    : List.of();

            scanned = Math.max(sourceScanned, messages.size());
            updateProgress(
                    jobId,
                    "Processing " + messages.size() + " finance emails from " + format + "...",
                    sourcePath,
                    scanned,
                    pdfsSaved,
                    emailsParsed,
                    txnsInserted
            );

            for (int i = 0; i < messages.size(); i++) {
                Map<String, Object> msg = messages.get(i);
                String msgId = asStr(msg.get("messageId"));
                String subject = asStr(msg.get("subject"));
                String sender = asStr(msg.get("sender"));
                String bodyText = asStr(msg.get("bodyText"));
                if (!emailSupport.matchesFocusScope(focusScope, sender, subject, bodyText)) {
                    continue;
                }
                Instant receivedAt = parseInstant(asStr(msg.get("receivedAt")));
                LocalDate msgDate = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();
                String periodYm = String.format("%04d_%02d", msgDate.getYear(), msgDate.getMonthValue());
                String bankName = emailSupport.inferBankName(sender, subject);
                String productName = emailSupport.inferProductName(subject);

                List<Map<String, Object>> attachments = msg.get("attachments") instanceof List<?> attList
                        ? (List<Map<String, Object>>) attList
                        : List.of();

                String category = attachments.isEmpty() ? "TXN_ALERT" : "STATEMENT_EMAIL";
                emailSupport.archiveFinanceEmail(null, msgId, sender, subject, bodyText, receivedAt, bankName, category);
                emailsParsed++;

                if (!attachments.isEmpty()) {
                    String passwordHint = emailSupport.extractPasswordHint(bodyText);
                    for (Map<String, Object> att : attachments) {
                        String fileName = asStr(att.get("fileName"));
                        String b64 = asStr(att.get("dataBase64"));
                        if (b64.isBlank()) continue;
                        byte[] pdfBytes = Base64.getDecoder().decode(b64);
                        var res = statementIngestion.ingestPdfBytes(
                                null, msgId, bankName, productName, periodYm, fileName, pdfBytes, subject, passwordHint
                        );
                        pdfsSaved++;
                        txnsInserted += res.transactionsInserted();
                    }
                } else {
                    if (emailAlertParser.ingestAlertEmail(null, msgId, subject, bodyText, msgDate)) {
                        txnsInserted++;
                    }
                }

                if ((i + 1) % 10 == 0 || i + 1 == messages.size()) {
                    updateProgress(
                            jobId,
                            "Importing local emails (" + (i + 1) + "/" + messages.size() + ")",
                            subject,
                            scanned,
                            pdfsSaved,
                            emailsParsed,
                            txnsInserted
                    );
                }
            }

            jdbc.update(
                    """
                    UPDATE sync_jobs
                    SET status = 'COMPLETED', current_stage = 'Completed',
                        messages_scanned = ?, pdfs_saved = ?, emails_parsed = ?,
                        txns_inserted = ?, finished_at = NOW()
                    WHERE id = ?
                    """,
                    scanned, pdfsSaved, emailsParsed, txnsInserted, jobId
            );
        } catch (Exception ex) {
            jdbc.update(
                    """
                    UPDATE sync_jobs
                    SET status = 'FAILED', current_stage = 'Failed',
                        error_message = ?, messages_scanned = ?, pdfs_saved = ?,
                        emails_parsed = ?, txns_inserted = ?, finished_at = NOW()
                    WHERE id = ?
                    """,
                    ex.getMessage(), scanned, pdfsSaved, emailsParsed, txnsInserted, jobId
            );
        }
    }

    private void updateProgress(
            Long jobId,
            String stage,
            String lastItem,
            int scanned,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted
    ) {
        if (jobId == null) return;
        String safeItem = lastItem == null ? "" : (lastItem.length() > 240 ? lastItem.substring(0, 240) : lastItem);
        jdbc.update(
                """
                UPDATE sync_jobs
                SET current_stage = ?, last_item = ?, messages_scanned = ?,
                    pdfs_saved = ?, emails_parsed = ?, txns_inserted = ?
                WHERE id = ?
                """,
                stage, safeItem, scanned, pdfsSaved, emailsParsed, txnsInserted, jobId
        );
    }

    private String asStr(Object o) {
        return o == null ? "" : o.toString();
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
