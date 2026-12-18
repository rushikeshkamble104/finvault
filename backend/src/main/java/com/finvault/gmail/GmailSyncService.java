package com.finvault.gmail;

import com.finvault.parser.EmailAlertParserService;
import com.finvault.parser.StatementIngestionService;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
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
    private final JdbcTemplate jdbc;
    private final RestClient restClient;
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor();

    public GmailSyncService(
            GmailOAuthService oauthService,
            StatementIngestionService statementIngestion,
            EmailAlertParserService emailAlertParser,
            JdbcTemplate jdbc,
            RestClient.Builder restClientBuilder
    ) {
        this.oauthService = oauthService;
        this.statementIngestion = statementIngestion;
        this.emailAlertParser = emailAlertParser;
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
        String accessToken = oauthService.mintAccessToken(accountId);
        int boundedYears = Math.max(1, Math.min(yearsBack, 5));

        Long jobId = jdbc.queryForObject(
                """
                INSERT INTO sync_jobs (account_id, sync_mode, status, current_stage, last_item)
                VALUES (?, ?, 'RUNNING', 'Starting Gmail query...', '')
                RETURNING id
                """,
                Long.class,
                accountId,
                boundedYears >= 5 ? "FULL_5Y" : "INCREMENTAL"
        );

        CompletableFuture.runAsync(
                () -> runSync(jobId, accountId, accessToken, boundedYears, includeEmailBodies),
                syncExecutor
        );

        return Map.of(
                "jobId", jobId,
                "status", "RUNNING",
                "currentStage", "Starting Gmail query..."
        );
    }

    private void runSync(Long jobId, Long accountId, String accessToken, int boundedYears, boolean includeEmailBodies) {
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

            updateProgress(jobId, "Searching PDF statement emails...", "", scanned, pdfsSaved, emailsParsed, txnsInserted);
            String pdfQuery = "has:attachment filename:pdf after:" + afterDate
                    + " (statement OR bill OR \"credit card\" OR bank OR CAS OR NSDL OR CDSL)";
            List<String> pdfMsgIds = listMessageIds(jobId, accessToken, pdfQuery, maxMessages, scanned, pdfsSaved, emailsParsed, txnsInserted);

            for (int i = 0; i < pdfMsgIds.size(); i++) {
                String msgId = pdfMsgIds.get(i);
                scanned++;
                if (latestMessageId == null) latestMessageId = msgId;
                if (alreadyProcessedDocs.contains(msgId)) {
                    if ((i + 1) % 20 == 0 || i + 1 == pdfMsgIds.size()) {
                        updateProgress(
                                jobId,
                                "Skipping already-synced PDFs (" + (i + 1) + "/" + pdfMsgIds.size() + ")",
                                "",
                                scanned, pdfsSaved, emailsParsed, txnsInserted
                        );
                    }
                    continue;
                }

                Map<String, Object> msg = fetchMessage(jobId, accessToken, msgId, scanned, pdfsSaved, emailsParsed, txnsInserted);
                String subject = extractSubject(msg);
                updateProgress(
                        jobId,
                        "Processing PDF emails (" + (i + 1) + "/" + pdfMsgIds.size() + ")",
                        subject,
                        scanned, pdfsSaved, emailsParsed, txnsInserted
                );
                int[] counts = processPdfAttachments(jobId, accountId, accessToken, msgId, msg, scanned, pdfsSaved, emailsParsed, txnsInserted);
                pdfsSaved += counts[0];
                txnsInserted += counts[1];
                alreadyProcessedDocs.add(msgId);
                updateProgress(
                        jobId,
                        "Processing PDF emails (" + (i + 1) + "/" + pdfMsgIds.size() + ")",
                        subject,
                        scanned, pdfsSaved, emailsParsed, txnsInserted
                );
                sleepQuietly(MESSAGE_PACE_MS);
            }

            if (includeEmailBodies) {
                updateProgress(jobId, "Searching transaction alert emails...", "", scanned, pdfsSaved, emailsParsed, txnsInserted);
                String alertQuery = "after:" + afterDate
                        + " (debited OR credited OR \"spent on\" OR \"transaction alert\" OR UPI)";
                List<String> alertMsgIds = listMessageIds(jobId, accessToken, alertQuery, maxMessages, scanned, pdfsSaved, emailsParsed, txnsInserted);

                for (int i = 0; i < alertMsgIds.size(); i++) {
                    String msgId = alertMsgIds.get(i);
                    scanned++;
                    if (latestMessageId == null) latestMessageId = msgId;
                    if (alreadyProcessedTxns.contains(msgId)) {
                        if ((i + 1) % 20 == 0 || i + 1 == alertMsgIds.size()) {
                            updateProgress(
                                    jobId,
                                    "Skipping already-synced alerts (" + (i + 1) + "/" + alertMsgIds.size() + ")",
                                    "",
                                    scanned, pdfsSaved, emailsParsed, txnsInserted
                            );
                        }
                        continue;
                    }

                    Map<String, Object> msg = fetchMessage(jobId, accessToken, msgId, scanned, pdfsSaved, emailsParsed, txnsInserted);
                    emailsParsed++;
                    if (processEmailAlert(accountId, msgId, msg)) {
                        txnsInserted++;
                    }
                    alreadyProcessedTxns.add(msgId);
                    if ((i + 1) % 5 == 0 || i + 1 == alertMsgIds.size()) {
                        updateProgress(
                                jobId,
                                "Parsing alert emails (" + (i + 1) + "/" + alertMsgIds.size() + ")",
                                extractSubject(msg),
                                scanned, pdfsSaved, emailsParsed, txnsInserted
                        );
                    }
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
                        SET status = 'COMPLETED', current_stage = 'Completed',
                            messages_scanned = ?, pdfs_saved = ?, emails_parsed = ?,
                            txns_inserted = ?, finished_at = NOW()
                        WHERE id = ?
                        """,
                        scanned, pdfsSaved, emailsParsed, txnsInserted, jobId
                );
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
            Long accountId,
            String token,
            String msgId,
            Map<String, Object> msg,
            int scanned,
            int pdfsSaved,
            int emailsParsed,
            int txnsInserted
    ) throws Exception {
        int pdfs = 0;
        int txns = 0;
        if (msg == null || !(msg.get("payload") instanceof Map<?, ?> payload)) {
            return new int[]{0, 0};
        }
        String subject = extractHeader((Map<String, Object>) payload, "Subject");
        String from = extractHeader((Map<String, Object>) payload, "From");
        String bodyText = extractPlainText((Map<String, Object>) payload);
        String passwordHint = extractPasswordHint(bodyText);
        Instant receivedAt = extractMessageInstant(msg);
        LocalDate msgDate = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();
        String periodYm = String.format("%04d_%02d", msgDate.getYear(), msgDate.getMonthValue());
        String bankName = inferBankName(from, subject);
        String productName = inferProductName(subject);

        archiveFinanceEmail(accountId, msgId, from, subject, bodyText, receivedAt, bankName, "STATEMENT_EMAIL");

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
                    accountId, msgId, bankName, productName, periodYm, filename, pdfBytes, subject, passwordHint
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
                SELECT d.id, d.account_id, d.gmail_message_id, d.bank_name,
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
                inferredBank = inferBankName(from, subject);
                archiveFinanceEmail(acctId, msgId, from, subject, rawForHint, receivedAt, inferredBank, "STATEMENT_EMAIL");
                sleepQuietly(120);
            }

            String hint = extractPasswordHint(rawForHint);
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

    private void archiveFinanceEmail(
            Long accountId,
            String msgId,
            String sender,
            String subject,
            String rawBody,
            Instant receivedAt,
            String bankName,
            String category
    ) {
        if (msgId == null || msgId.isBlank()) return;
        String cleanBody = stripHtmlAndCss(rawBody);
        if (cleanBody.length() > 15000) {
            cleanBody = cleanBody.substring(0, 15000);
        }
        jdbc.update(
                """
                INSERT INTO finance_emails (account_id, gmail_message_id, sender, subject, body_text, received_at, bank_name, category)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (gmail_message_id) DO UPDATE SET
                    sender = EXCLUDED.sender,
                    subject = EXCLUDED.subject,
                    body_text = EXCLUDED.body_text,
                    bank_name = EXCLUDED.bank_name
                """,
                accountId, msgId, sender, subject, cleanBody,
                receivedAt != null ? Timestamp.from(receivedAt) : null,
                bankName, category
        );
    }

    private String stripHtmlAndCss(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) return "";
        return rawBody
                .replaceAll("(?is)<head\\b[^>]*>.*?</head>", " ")
                .replaceAll("(?is)<style\\b[^>]*>.*?</style>", " ")
                .replaceAll("(?is)<script\\b[^>]*>.*?</script>", " ")
                .replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&bull;", "•")
                .replace("&quot;", "\"")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private String extractPasswordHint(String rawBody) {
        String plain = stripHtmlAndCss(rawBody);
        if (plain.isBlank()) return null;

        String[] sentences = plain.split("(?<=[.!?])\\s+");
        StringBuilder matched = new StringBuilder();
        for (int i = 0; i < sentences.length; i++) {
            String lower = sentences[i].toLowerCase();
            if (lower.contains("password") || lower.contains("protected")) {
                matched.append(sentences[i]);
                if (i + 1 < sentences.length && matched.length() < 340) {
                    String next = sentences[i + 1];
                    if (!next.toLowerCase().contains("never ask for any confidential")) {
                        matched.append(" ").append(next);
                    }
                }
                break;
            }
        }
        if (matched.length() > 0) {
            String s = matched.toString().trim();
            return s.length() > 450 ? s.substring(0, 450) + "..." : s;
        }
        return plain.length() > 300 ? plain.substring(0, 300) + "..." : plain;
    }

    @SuppressWarnings("unchecked")
    private boolean processEmailAlert(Long accountId, String msgId, Map<String, Object> msg) {
        if (msg == null || !(msg.get("payload") instanceof Map<?, ?> payload)) return false;
        String subject = extractHeader((Map<String, Object>) payload, "Subject");
        String from = extractHeader((Map<String, Object>) payload, "From");
        String bodyText = extractPlainText((Map<String, Object>) payload);
        Instant receivedAt = extractMessageInstant(msg);
        LocalDate msgDate = receivedAt.atZone(ZoneOffset.UTC).toLocalDate();
        archiveFinanceEmail(accountId, msgId, from, subject, bodyText, receivedAt, inferBankName(from, subject), "TXN_ALERT");
        return emailAlertParser.ingestAlertEmail(accountId, msgId, subject, bodyText, msgDate);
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

    private String inferBankName(String from, String subject) {
        String s = ((from == null ? "" : from) + " " + (subject == null ? "" : subject)).toUpperCase();
        if (s.contains("SCAPIA") || s.contains("FEDERAL")) return "Federal_Bank_Scapia";
        if (s.contains("EXPERIAN")) return "Experian";
        if (s.contains("HDFC")) return "HDFC_Bank";
        if (s.contains("ICICI")) return "ICICI_Bank";
        if (s.contains("SBI")) return "SBI";
        if (s.contains("AXIS")) return "Axis_Bank";
        if (s.contains("KOTAK")) return "Kotak_Bank";
        if (s.contains("INDUSIND")) return "IndusInd_Bank";
        if (s.contains("IDFC")) return "IDFC_FIRST";
        if (s.contains("AU ") || s.contains("AUBANK")) return "AU_Bank";
        if (s.contains("HSBC")) return "HSBC";
        if (s.contains("SBM") || s.contains("STCB")) return "SBM_Bank";
        if (s.contains("CDSL") || s.contains("NSDL") || s.contains("CAS")) return "CDSL_NSDL";
        return "Other_Bank";
    }

    private String inferProductName(String subject) {
        String s = (subject == null ? "" : subject).toUpperCase();
        if (s.contains("CREDIT CARD") || s.contains("CARD STATEMENT")) return "Credit_Card";
        if (s.contains("CAS") || s.contains("CDSL") || s.contains("NSDL")) return "CAS_Portfolio";
        return "Bank_Account";
    }
}
