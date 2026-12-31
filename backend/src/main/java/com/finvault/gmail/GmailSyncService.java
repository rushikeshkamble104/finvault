package com.finvault.gmail;

import com.finvault.ai.PortfolioBackgroundAiService;
import com.finvault.loans.LoanMailParser;
import com.finvault.loans.LoanService;
import com.finvault.parser.EmailAlertParserService;
import com.finvault.parser.StatementIngestionService;
import com.finvault.security.AuthService;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

@Service
public class GmailSyncService {

    private static final DateTimeFormatter GMAIL_DATE_FMT = DateTimeFormatter.ofPattern("yyyy/MM/dd");
    private static final long MESSAGE_PACE_MS = 160L;
    private static final long QUOTA_COOLDOWN_MS = 65_000L;

    private final GmailOAuthService oauthService;
    private final StatementIngestionService statementIngestion;
    private final EmailAlertParserService emailAlertParser;
    private final FinanceEmailSupport emailSupport;
    private final AuthService authService;
    private final PortfolioBackgroundAiService backgroundAi;
    private final LoanService loanService;
    private final JdbcTemplate jdbc;
    private final RestClient restClient;
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor();

    public GmailSyncService(
            GmailOAuthService oauthService,
            StatementIngestionService statementIngestion,
            EmailAlertParserService emailAlertParser,
            FinanceEmailSupport emailSupport,
            AuthService authService,
            PortfolioBackgroundAiService backgroundAi,
            LoanService loanService,
            JdbcTemplate jdbc,
            RestClient.Builder restClientBuilder
    ) {
        this.oauthService = oauthService;
        this.statementIngestion = statementIngestion;
        this.emailAlertParser = emailAlertParser;
        this.emailSupport = emailSupport;
        this.authService = authService;
        this.backgroundAi = backgroundAi;
        this.loanService = loanService;
        this.jdbc = jdbc;
        this.restClient = restClientBuilder.build();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void cleanupStaleRunningJobs() {
        jdbc.update(
                """
                UPDATE sync_jobs
                SET status = 'FAILED', current_stage = 'Interrupted',
                    error_message = 'Interrupted by server restart', finished_at = NOW()
                WHERE status = 'RUNNING'
                """
        );
    }

    public Map<String, Object> startSyncAsync(Long accountId, int yearsBack, boolean includeEmailBodies) {
        return startSyncAsync(null, accountId, yearsBack, includeEmailBodies, "ALL");
    }

    public Map<String, Object> startSyncAsync(Long accountId, int yearsBack, boolean includeEmailBodies, String focusScope) {
        return startSyncAsync(null, accountId, yearsBack, includeEmailBodies, focusScope);
    }

    public Map<String, Object> startSyncAsync(Long userId, Long accountId, int yearsBack, boolean includeEmailBodies, String focusScope) {
        String accessToken = oauthService.mintAccessToken(accountId);
        int boundedYears = Math.max(1, Math.min(yearsBack, 5));
        String normalizedScope = (focusScope == null || focusScope.isBlank()) ? "ALL" : focusScope.trim().toUpperCase();
        String retentionMode = authService.getRetentionMode(userId);

        Long jobId = jdbc.queryForObject(
                """
                INSERT INTO sync_jobs (account_id, user_id, sync_mode, status, current_stage, last_item)
                VALUES (?, ?, ?, 'RUNNING', 'Fetching emails in background...', ?)
                RETURNING id
                """,
                Long.class,
                accountId,
                userId,
                boundedYears >= 5 ? "FULL_5Y" : "INCREMENTAL",
                "Scope: " + normalizedScope + " [" + retentionMode + "]"
        );

        CompletableFuture.runAsync(
                () -> runSync(jobId, userId, accountId, accessToken, boundedYears, includeEmailBodies, normalizedScope, retentionMode),
                syncExecutor
        );

        return Map.of(
                "jobId", jobId,
                "status", "RUNNING",
                "focusScope", normalizedScope,
                "retentionMode", retentionMode,
                "currentStage", "Fetching emails in background..."
        );
    }

    private void runSync(
            Long jobId,
            Long userId,
            Long accountId,
            String accessToken,
            int boundedYears,
            boolean includeEmailBodies,
            String focusScope,
            String retentionMode
    ) {
        String afterDate = LocalDate.now().minusYears(boundedYears).format(GMAIL_DATE_FMT);
        int maxMessages = boundedYears >= 5 ? 1000 : 300;
        int scanned = 0;
        int pdfsSaved = 0;
        int emailsParsed = 0;
        int txnsInserted = 0;
        String latestMessageId = null;

        try {
            Set<String> alreadyProcessedDocs = loadProcessedDocMessageIds();
            Set<String> alreadyProcessedTxns = loadProcessedTxnMessageIds();

            updateProgress(jobId, "Searching PDF statement emails (" + focusScope + ")...", "", scanned, pdfsSaved, emailsParsed, txnsInserted);
            String pdfQuery = "SBI_HSBC".equals(focusScope)
                    ? "has:attachment filename:pdf after:" + afterDate + " ((SBI (\"e-account\" OR \"account statement\" OR statement)) OR (HSBC (\"credit card\" OR statement)))"
                    : "has:attachment filename:pdf after:" + afterDate + " (statement OR bill OR \"credit card\" OR bank OR CAS OR NSDL OR CDSL)";
            List<String> pdfMsgIds = listMessageIds(jobId, accessToken, pdfQuery, maxMessages, scanned, pdfsSaved, emailsParsed, txnsInserted);

            for (int i = 0; i < pdfMsgIds.size(); i++) {
                String msgId = pdfMsgIds.get(i);
                scanned++;
                int pdfTotal = pdfMsgIds.size();
                int pdfPct = calcPct(i + 1, pdfTotal);
                if (latestMessageId == null) latestMessageId = msgId;
                if (alreadyProcessedDocs.contains(msgId)) {
                    updateProgress(
                            jobId,
                            "PDFs " + (i + 1) + "/" + pdfTotal + " (" + pdfPct + "%) · already synced",
                            "",
                            scanned, pdfTotal, pdfPct, pdfsSaved, emailsParsed, txnsInserted
                    );
                    continue;
                }

                Map<String, Object> msg = fetchMessage(jobId, accessToken, msgId, scanned, pdfsSaved, emailsParsed, txnsInserted);
                String subject = extractSubject(msg);
                updateProgress(
                        jobId,
                        "Processing PDF " + (i + 1) + "/" + pdfTotal + " (" + pdfPct + "%)",
                        subject,
                        scanned, pdfTotal, pdfPct, pdfsSaved, emailsParsed, txnsInserted
                );
                int[] counts = processPdfAttachments(jobId, userId, accountId, accessToken, msgId, msg, scanned, pdfsSaved, emailsParsed, txnsInserted, focusScope, retentionMode);
                pdfsSaved += counts[0];
                txnsInserted += counts[1];
                alreadyProcessedDocs.add(msgId);
                updateProgress(
                        jobId,
                        "Processed PDF " + (i + 1) + "/" + pdfTotal + " (" + pdfPct + "%)",
                        subject,
                        scanned, pdfTotal, pdfPct, pdfsSaved, emailsParsed, txnsInserted
                );
                sleepQuietly(MESSAGE_PACE_MS);
            }

            if (includeEmailBodies) {
                updateProgress(jobId, "Searching transaction alert emails (" + focusScope + ")...", "", scanned, pdfsSaved, emailsParsed, txnsInserted);
                String alertQuery = "SBI_HSBC".equals(focusScope)
                        ? "after:" + afterDate + " ((cbssbi OR (SBI (debited OR credited OR \"A/c\" OR \"e-account\"))) OR (HSBC (\"credit card\" OR spent OR debited OR transaction OR statement)))"
                        : "after:" + afterDate + " (debited OR credited OR \"spent on\" OR \"transaction alert\" OR UPI)";
                List<String> alertMsgIds = listMessageIds(jobId, accessToken, alertQuery, maxMessages, scanned, pdfsSaved, emailsParsed, txnsInserted);
                int totalAll = pdfMsgIds.size() + alertMsgIds.size();

                for (int i = 0; i < alertMsgIds.size(); i++) {
                    String msgId = alertMsgIds.get(i);
                    scanned++;
                    int overallPct = calcPct(scanned, totalAll);
                    if (latestMessageId == null) latestMessageId = msgId;
                    if (alreadyProcessedTxns.contains(msgId)) {
                        updateProgress(
                                jobId,
                                "Alerts " + (i + 1) + "/" + alertMsgIds.size() + " (" + overallPct + "%) · already synced",
                                "",
                                scanned, totalAll, overallPct, pdfsSaved, emailsParsed, txnsInserted
                        );
                        continue;
                    }

                    Map<String, Object> msg = fetchMessage(jobId, accessToken, msgId, scanned, pdfsSaved, emailsParsed, txnsInserted);
                    emailsParsed++;
                    if (processEmailAlert(userId, accountId, msgId, msg, focusScope, retentionMode)) {
                        txnsInserted++;
                    }
                    alreadyProcessedTxns.add(msgId);
                    updateProgress(
                            jobId,
                            "Parsing alert " + (i + 1) + "/" + alertMsgIds.size() + " (" + overallPct + "%)",
                            extractSubject(msg),
                            scanned, totalAll, overallPct, pdfsSaved, emailsParsed, txnsInserted
                    );
                    sleepQuietly(MESSAGE_PACE_MS);
                }
            }

            jdbc.update(
                    """
                    UPDATE gmail_accounts
                    SET last_synced_at = NOW(), last_message_id = COALESCE(?, last_message_id),
                        sync_status = 'SYNCED', updated_at = NOW()
                    WHERE id = ?
                    """,
                    latestMessageId, accountId
            );
            if (jobId != null) {
                jdbc.update(
                        """
                        UPDATE sync_jobs
                        SET status = 'COMPLETED', current_stage = 'Completed (100%)',
                            messages_scanned = ?, total_messages = ?, progress_pct = 100,
                            pdfs_saved = ?, emails_parsed = ?, txns_inserted = ?, finished_at = NOW()
                        WHERE id = ?
                        """,
                        scanned, scanned, pdfsSaved, emailsParsed, txnsInserted, jobId
                );
            }
            if (userId != null && (txnsInserted > 0 || pdfsSaved > 0)) {
                backgroundAi.triggerAsync(userId);
            }
        } catch (Exception ex) {
            if (jobId != null) {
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
    }

    private Set<String> loadProcessedDocMessageIds() {
        List<String> rows = jdbc.queryForList(
                "SELECT DISTINCT gmail_message_id FROM documents WHERE gmail_message_id IS NOT NULL",
                String.class
        );
        return new HashSet<>(rows);
    }

    private Set<String> loadProcessedTxnMessageIds() {
        List<String> rows = jdbc.queryForList(
                "SELECT DISTINCT gmail_msg_id FROM transactions WHERE gmail_msg_id IS NOT NULL",
                String.class
        );
        return new HashSet<>(rows);
    }

    private <T> T callWithQuotaRetry(
            Long jobId,
            int scanned,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted,
            Supplier<T> call
    ) {
        int maxAttempts = 5;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return call.get();
            } catch (HttpClientErrorException ex) {
                String body = ex.getResponseBodyAsString();
                int code = ex.getStatusCode().value();
                boolean isRateLimit = code == 429
                        || (code == 403 && (body.contains("rateLimitExceeded") || body.contains("RATE_LIMIT_EXCEEDED")));
                if (!isRateLimit || attempt == maxAttempts) {
                    throw ex;
                }
                updateProgress(
                        jobId,
                        "Gmail rate limit hit — waiting 65s to resume (attempt " + attempt + "/" + maxAttempts + ")",
                        "Respecting Gmail 6,000 units/min quota",
                        scanned, pdfsSaved, emailsParsed, txnsInserted
                );
                sleepQuietly(QUOTA_COOLDOWN_MS);
            }
        }
        throw new IllegalStateException("Unreachable");
    }

    private void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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
        updateProgress(jobId, stage, lastItem, scanned, 0, 0, pdfsSaved, emailsParsed, txnsInserted);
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
        String safeItem = lastItem == null ? "" : (lastItem.length() > 240 ? lastItem.substring(0, 240) : lastItem);
        int boundedPct = Math.max(0, Math.min(100, progressPct));
        jdbc.update(
                """
                UPDATE sync_jobs
                SET current_stage = ?, last_item = ?, messages_scanned = ?, total_messages = ?,
                    progress_pct = ?, pdfs_saved = ?, emails_parsed = ?, txns_inserted = ?
                WHERE id = ?
                """,
                stage, safeItem, scanned, totalMessages, boundedPct, pdfsSaved, emailsParsed, txnsInserted, jobId
        );
    }

    private int calcPct(int done, int total) {
        if (total <= 0) return 0;
        return Math.max(0, Math.min(100, (int) Math.floor((done * 100.0) / total)));
    }

    @SuppressWarnings("unchecked")
    private String extractSubject(Map<String, Object> msg) {
        if (msg != null && msg.get("payload") instanceof Map<?, ?> payload) {
            return extractHeader((Map<String, Object>) payload, "Subject");
        }
        return "";
    }

    @SuppressWarnings("unchecked")
    private List<String> listMessageIds(
            Long jobId,
            String token,
            String query,
            int maxTotal,
            int scanned,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted
    ) {
        java.util.ArrayList<String> ids = new java.util.ArrayList<>();
        String pageToken = null;
        do {
            var builder = UriComponentsBuilder
                    .fromUriString("https://gmail.googleapis.com/gmail/v1/users/me/messages")
                    .queryParam("q", query)
                    .queryParam("maxResults", 50);
            if (pageToken != null) {
                builder.queryParam("pageToken", pageToken);
            }
            var uri = builder.build().toUri();
            Map<String, Object> resp = callWithQuotaRetry(
                    jobId, scanned, pdfsSaved, emailsParsed, txnsInserted,
                    () -> restClient.get()
                            .uri(uri)
                            .header("Authorization", "Bearer " + token)
                            .retrieve()
                            .body(new ParameterizedTypeReference<>() {})
            );

            if (resp != null && resp.get("messages") instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> m && m.get("id") != null) {
                        ids.add(m.get("id").toString());
                        if (ids.size() >= maxTotal) return ids;
                    }
                }
            }
            pageToken = resp != null && resp.get("nextPageToken") != null ? resp.get("nextPageToken").toString() : null;
        } while (pageToken != null);
        return ids;
    }

    private Map<String, Object> fetchMessage(
            Long jobId,
            String token,
            String msgId,
            int scanned,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted
    ) {
        return callWithQuotaRetry(
                jobId, scanned, pdfsSaved, emailsParsed, txnsInserted,
                () -> restClient.get()
                        .uri("https://gmail.googleapis.com/gmail/v1/users/me/messages/{id}?format=full", msgId)
                        .header("Authorization", "Bearer " + token)
                        .retrieve()
                        .body(new ParameterizedTypeReference<>() {})
        );
    }

    @SuppressWarnings("unchecked")
    private int[] processPdfAttachments(
            Long jobId,
            Long userId,
            Long accountId,
            String token,
            String msgId,
            Map<String, Object> msg,
            int scanned,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted,
            String focusScope,
            String retentionMode
    ) throws Exception {
        int pdfs = 0;
        int txns = 0;
        if (msg == null || !(msg.get("payload") instanceof Map<?, ?> payload)) {
            return new int[]{0, 0};
        }
        String subject = extractHeader((Map<String, Object>) payload, "Subject");
        String from = extractHeader((Map<String, Object>) payload, "From");
        String bodyText = extractPlainText((Map<String, Object>) payload);
        if (userId != null && LoanMailParser.isSelfUpdateEmail(subject, bodyText)) {
            try {
                List<String> rows = jdbc.queryForList("SELECT email FROM app_users WHERE id = ?", String.class, userId);
                String userEmail = rows.isEmpty() ? "" : rows.get(0);
                loanService.tryApplySelfUpdateEmail(userId, userEmail, from, subject, bodyText, extractMessageInstant(msg));
            } catch (Exception ignored) {
                // Never abort sync on malformed self-update email
            }
        }
        if (!emailSupport.matchesFocusScope(focusScope, from, subject, bodyText)) {
            return new int[]{0, 0};
        }
        String passwordHint = emailSupport.extractPasswordHint(bodyText);
        Instant receivedAt = extractMessageInstant(msg);
        LocalDate msgDate = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();
        String periodYm = String.format("%04d_%02d", msgDate.getYear(), msgDate.getMonthValue());
        String bankName = emailSupport.inferBankName(from, subject);
        String productName = emailSupport.inferProductName(subject);

        if (!"MINIMAL".equals(retentionMode)) {
            emailSupport.archiveFinanceEmail(accountId, userId, msgId, from, subject, bodyText, receivedAt, bankName, "STATEMENT_EMAIL");
        }

        List<Map<String, Object>> parts = new java.util.ArrayList<>();
        collectParts((Map<String, Object>) payload, parts);
        for (Map<String, Object> part : parts) {
            String filename = part.get("filename") != null ? part.get("filename").toString() : "";
            if (!filename.toLowerCase().endsWith(".pdf")) continue;
            Map<String, Object> body = (Map<String, Object>) part.get("body");
            if (body == null || body.get("attachmentId") == null) continue;

            String attId = body.get("attachmentId").toString();
            Map<String, Object> att = callWithQuotaRetry(
                    jobId, scanned, pdfsSaved + pdfs, emailsParsed, txnsInserted + txns,
                    () -> restClient.get()
                            .uri("https://gmail.googleapis.com/gmail/v1/users/me/messages/{id}/attachments/{attId}", msgId, attId)
                            .header("Authorization", "Bearer " + token)
                            .retrieve()
                            .body(new ParameterizedTypeReference<>() {})
            );
            if (att == null || att.get("data") == null) continue;
            byte[] pdfBytes = Base64.getUrlDecoder().decode(att.get("data").toString());
            var res = statementIngestion.ingestPdfBytes(
                    userId, accountId, msgId, bankName, productName, periodYm, filename, pdfBytes, subject, passwordHint, retentionMode
            );
            pdfs++;
            txns += res.transactionsInserted();
        }
        return new int[]{pdfs, txns};
    }

    public Map<String, Object> backfillLockedDocumentHints() {
        List<Map<String, Object>> accounts = jdbc.queryForList(
                "SELECT id FROM gmail_accounts WHERE encrypted_refresh_token IS NOT NULL ORDER BY id"
        );
        if (accounts.isEmpty()) {
            throw new IllegalStateException("No connected Gmail account available.");
        }
        Long defaultAccountId = ((Number) accounts.get(0).get("id")).longValue();

        List<Map<String, Object>> locked = jdbc.queryForList(
                """
                SELECT d.id, d.user_id, d.account_id, d.gmail_message_id, d.bank_name,
                       fe.subject AS archived_subject, fe.body_text AS archived_body
                FROM documents d
                LEFT JOIN finance_emails fe ON fe.gmail_message_id = d.gmail_message_id
                WHERE d.status = 'NEEDS_PASSWORD' AND d.gmail_message_id IS NOT NULL
                ORDER BY d.id DESC
                """
        );

        int updated = 0;
        Map<Long, String> tokensByAccount = new java.util.HashMap<>();
        for (Map<String, Object> row : locked) {
            Long docId = ((Number) row.get("id")).longValue();
            Long docUserId = row.get("user_id") != null ? ((Number) row.get("user_id")).longValue() : null;
            Long acctId = row.get("account_id") != null ? ((Number) row.get("account_id")).longValue() : defaultAccountId;
            String msgId = (String) row.get("gmail_message_id");
            String archivedBody = (String) row.get("archived_body");
            String archivedSubject = (String) row.get("archived_subject");

            String subject = archivedSubject;
            String inferredBank = (String) row.get("bank_name");
            String rawForHint = archivedBody;

            // If not yet archived or archived text still contains CSS noise, re-fetch clean from Gmail
            if (archivedBody == null || archivedBody.contains("font-family")) {
                String token = tokensByAccount.computeIfAbsent(acctId, oauthService::mintAccessToken);
                Map<String, Object> msg = fetchMessage(null, token, msgId, 0, 0, 0, 0);
                if (msg == null || !(msg.get("payload") instanceof Map<?, ?> payloadObj)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) payloadObj;
                subject = extractHeader(payload, "Subject");
                String from = extractHeader(payload, "From");
                rawForHint = extractPlainText(payload);
                Instant receivedAt = extractMessageInstant(msg);
                inferredBank = emailSupport.inferBankName(from, subject);
                emailSupport.archiveFinanceEmail(acctId, docUserId, msgId, from, subject, rawForHint, receivedAt, inferredBank, "STATEMENT_EMAIL");
                sleepQuietly(120);
            }

            String hint = emailSupport.extractPasswordHint(rawForHint);
            jdbc.update(
                    """
                    UPDATE documents
                    SET source_subject = COALESCE(?, source_subject),
                        password_hint = COALESCE(?, password_hint),
                        bank_name = CASE WHEN bank_name = 'Other_Bank' AND ? <> 'Other_Bank' THEN ? ELSE bank_name END
                    WHERE id = ?
                    """,
                    subject, hint, inferredBank, inferredBank, docId
            );
            updated++;
        }
        return Map.of("updatedDocuments", updated);
    }

    @SuppressWarnings("unchecked")
    private boolean processEmailAlert(Long userId, Long accountId, String msgId, Map<String, Object> msg, String focusScope, String retentionMode) {
        if (msg == null || !(msg.get("payload") instanceof Map<?, ?> payload)) return false;
        String subject = extractHeader((Map<String, Object>) payload, "Subject");
        String from = extractHeader((Map<String, Object>) payload, "From");
        String bodyText = extractPlainText((Map<String, Object>) payload);
        if (userId != null && LoanMailParser.isSelfUpdateEmail(subject, bodyText)) {
            try {
                List<String> rows = jdbc.queryForList("SELECT email FROM app_users WHERE id = ?", String.class, userId);
                String userEmail = rows.isEmpty() ? "" : rows.get(0);
                loanService.tryApplySelfUpdateEmail(userId, userEmail, from, subject, bodyText, extractMessageInstant(msg));
            } catch (Exception ignored) {
                // Never abort sync on malformed self-update email
            }
        }
        if (!emailSupport.matchesFocusScope(focusScope, from, subject, bodyText)) {
            return false;
        }
        Instant receivedAt = extractMessageInstant(msg);
        LocalDate msgDate = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();
        if (!"MINIMAL".equals(retentionMode)) {
            emailSupport.archiveFinanceEmail(accountId, userId, msgId, from, subject, bodyText, receivedAt, emailSupport.inferBankName(from, subject), "TXN_ALERT");
        }
        return emailAlertParser.ingestAlertEmail(userId, accountId, msgId, subject, bodyText, msgDate);
    }

    @SuppressWarnings("unchecked")
    private void collectParts(Map<String, Object> part, List<Map<String, Object>> out) {
        out.add(part);
        if (part.get("parts") instanceof List<?> children) {
            for (Object c : children) {
                if (c instanceof Map<?, ?> m) collectParts((Map<String, Object>) m, out);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private String extractPlainText(Map<String, Object> payload) {
        List<Map<String, Object>> parts = new java.util.ArrayList<>();
        collectParts(payload, parts);
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> p : parts) {
            String mime = p.get("mimeType") != null ? p.get("mimeType").toString() : "";
            if ((mime.startsWith("text/plain") || mime.startsWith("text/html"))
                    && p.get("body") instanceof Map<?, ?> b && b.get("data") != null) {
                byte[] decoded = Base64.getUrlDecoder().decode(b.get("data").toString());
                sb.append(new String(decoded, StandardCharsets.UTF_8)).append("\n");
            }
        }
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private String extractHeader(Map<String, Object> payload, String name) {
        if (payload.get("headers") instanceof List<?> headers) {
            for (Object h : headers) {
                if (h instanceof Map<?, ?> m && name.equalsIgnoreCase(String.valueOf(m.get("name")))) {
                    return String.valueOf(m.get("value"));
                }
            }
        }
        return "";
    }

    private Instant extractMessageInstant(Map<String, Object> msg) {
        Object internalDate = msg.get("internalDate");
        if (internalDate != null) {
            try {
                return Instant.ofEpochMilli(Long.parseLong(internalDate.toString()));
            } catch (NumberFormatException ignored) {
            }
        }
        return Instant.now();
    }
}
