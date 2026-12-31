package com.finvault.mailcraft;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.loans.LoanMailParser;
import com.finvault.loans.LoanService;
import com.finvault.security.ServerSecretCipher;
import com.finvault.worker.PythonWorkerClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Generates and dispatches structured "[FinVault Update]" self-emails so future
 * Mail Sync runs preserve user-verified loan and holding updates.
 *
 * Never fakes delivery: sends via user-configured encrypted SMTP when available,
 * otherwise imports via official mailcraft-cli if installed or returns a ready-to-send
 * mailto: link and RFC 5322 .eml payload.
 * Never includes PAN, CVV, PIN, passwords, tokens, or full account/card numbers.
 */
@Service
public class SelfMailSyncService {

    private static final Set<String> FORBIDDEN_KEY_FRAGMENTS = Set.of(
            "pan", "cvv", "pin", "password", "passphrase", "secret", "token",
            "cardnumber", "card_number", "accountnumber", "account_number", "iban"
    );

    private final JdbcTemplate jdbc;
    private final ServerSecretCipher secretCipher;
    private final PythonWorkerClient workerClient;
    private final LoanService loanService;
    private final ObjectMapper objectMapper;

    public SelfMailSyncService(
            JdbcTemplate jdbc,
            ServerSecretCipher secretCipher,
            PythonWorkerClient workerClient,
            LoanService loanService,
            ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.secretCipher = secretCipher;
        this.workerClient = workerClient;
        this.loanService = loanService;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> getConfigStatus(Long userId, String fallbackEmail) {
        String prefix = keyPrefix(userId);
        String host = getSetting(prefix + "host");
        String portStr = getSetting(prefix + "port");
        String smtpUser = getSetting(prefix + "user");
        String enc = getSetting(prefix + "pass_enc");
        String iv = getSetting(prefix + "pass_iv");
        String recipient = getSetting(prefix + "recipient");
        if (recipient.isBlank()) recipient = fallbackEmail == null ? "" : fallbackEmail;

        boolean configured = !host.isBlank() && !smtpUser.isBlank() && !enc.isBlank() && !iv.isBlank();
        int port = parsePort(portStr, 465);

        boolean cliInstalled = false;
        boolean mailboxFound = false;
        try {
            Map<String, Object> status = workerClient.getMailCraftStatus();
            if (status != null) {
                cliInstalled = Boolean.TRUE.equals(status.get("cliInstalled"));
                mailboxFound = Boolean.TRUE.equals(status.get("mailboxFound"));
            }
        } catch (Exception ignored) {
            // Worker unavailable; still return config status
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("smtpConfigured", configured);
        out.put("smtpHost", host);
        out.put("smtpPort", port);
        out.put("smtpUser", smtpUser);
        out.put("recipientEmail", recipient);
        out.put("canSaveCredentials", secretCipher.canPersistSecrets());
        out.put("mailcraftCliInstalled", cliInstalled);
        out.put("mailcraftMailboxFound", mailboxFound);
        return out;
    }

    public Map<String, Object> saveConfig(Long userId, SmtpConfigRequest req, String fallbackEmail) {
        if (!secretCipher.canPersistSecrets()) {
            throw new IllegalStateException("Server encryption key is unavailable; unlock Vault or set FINVAULT_SERVER_KEY before saving SMTP credentials.");
        }
        String host = req.smtpHost() == null ? "" : req.smtpHost().trim();
        String user = req.smtpUser() == null ? "" : req.smtpUser().trim();
        int port = req.smtpPort() != null && req.smtpPort() > 0 && req.smtpPort() <= 65535 ? req.smtpPort() : 465;
        String recipient = req.recipientEmail() == null || req.recipientEmail().isBlank()
                ? (fallbackEmail == null ? user : fallbackEmail.trim())
                : req.recipientEmail().trim();

        if (host.isBlank() || user.isBlank() || !user.contains("@")) {
            throw new IllegalArgumentException("Valid SMTP host and sender email are required.");
        }

        String prefix = keyPrefix(userId);
        upsertSetting(prefix + "host", host);
        upsertSetting(prefix + "port", String.valueOf(port));
        upsertSetting(prefix + "user", user);
        upsertSetting(prefix + "recipient", recipient);

        if (req.smtpPassword() != null && !req.smtpPassword().isBlank()) {
            ServerSecretCipher.EncryptedSecret enc = secretCipher.encrypt(req.smtpPassword().trim());
            upsertSetting(prefix + "pass_enc", enc.cipherText());
            upsertSetting(prefix + "pass_iv", enc.ivB64());
        }
        return getConfigStatus(userId, fallbackEmail);
    }

    public void clearConfig(Long userId) {
        String prefix = keyPrefix(userId);
        jdbc.update("DELETE FROM app_settings WHERE setting_key LIKE ?", prefix + "%");
    }

    public Map<String, Object> sendTestEmail(Long userId, String userEmail) {
        String recipient = resolveRecipient(userId, userEmail);
        String subject = LoanMailParser.SELF_UPDATE_SUBJECT_PREFIX + " TEST — Self-Mail Sync Check (" + LocalDate.now() + ")";
        String body = "This is a test email from FinVault confirming self-update email delivery is working.\n"
                + "No financial secrets or account numbers are included in this message.\n";
        return dispatch(userId, recipient, subject, body);
    }

    public Map<String, Object> sendSelfUpdate(
            Long userId,
            String userEmail,
            String entity,
            Long entityId,
            Map<String, Object> rawData
    ) {
        String cleanEntity = (entity == null || entity.isBlank()) ? "LOAN" : entity.trim().toUpperCase(Locale.ROOT);
        Map<String, Object> data = sanitizeData(rawData);

        if ("LOAN".equals(cleanEntity) && entityId != null) {
            Optional<Map<String, Object>> loanOpt = loanService.getLoan(userId, entityId);
            if (loanOpt.isEmpty()) {
                throw new IllegalArgumentException("Loan not found for self-update email.");
            }
            Map<String, Object> l = loanOpt.get();
            data = new LinkedHashMap<>();
            putIfNotNull(data, "lender", l.get("lender"));
            putIfNotNull(data, "loanType", l.get("loan_type"));
            putIfNotNull(data, "accountRef", l.get("account_ref"));
            putIfNotNull(data, "principalAmount", l.get("principal_amount"));
            putIfNotNull(data, "outstandingBalance", l.get("outstanding_balance"));
            putIfNotNull(data, "interestRate", l.get("interest_rate"));
            putIfNotNull(data, "emiAmount", l.get("emi_amount"));
            putIfNotNull(data, "tenureMonths", l.get("tenure_months"));
            putIfNotNull(data, "remainingMonths", l.get("remaining_months"));
            putIfNotNull(data, "startDate", l.get("start_date") == null ? null : String.valueOf(l.get("start_date")));
            putIfNotNull(data, "nextDueDate", l.get("next_due_date") == null ? null : String.valueOf(l.get("next_due_date")));
            putIfNotNull(data, "status", l.get("status"));
            putIfNotNull(data, "notes", l.get("notes"));
        }

        String label = String.valueOf(
                data.getOrDefault("accountRef",
                        data.getOrDefault("name", data.getOrDefault("lender", cleanEntity)))
        );
        String today = LocalDate.now().toString();
        String subject = LoanMailParser.SELF_UPDATE_SUBJECT_PREFIX + " " + cleanEntity + " — " + label + " (" + today + ")";

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("version", 1);
        envelope.put("entity", cleanEntity);
        envelope.put("updatedAt", Instant.now().toString());
        envelope.put("data", data);

        String jsonPayload;
        try {
            jsonPayload = objectMapper.writeValueAsString(envelope);
        } catch (Exception ex) {
            throw new IllegalStateException("Could not serialize self-update payload.", ex);
        }

        StringBuilder body = new StringBuilder();
        body.append("FinVault recorded a verified update so future Mail Sync runs keep these values:\n\n");
        body.append("Type: ").append(cleanEntity).append("\n");
        body.append("Item: ").append(label).append("\n");
        body.append("Updated: ").append(today).append("\n\n");
        for (Map.Entry<String, Object> e : data.entrySet()) {
            if (e.getValue() != null && !String.valueOf(e.getValue()).isBlank()) {
                body.append("  - ").append(e.getKey()).append(": ").append(e.getValue()).append("\n");
            }
        }
        body.append("\nKeep this email in your inbox/archive. FinVault reads the block below during future Mail Syncs ");
        body.append("(only when sent from your own email address).\n\n");
        body.append(LoanMailParser.SELF_UPDATE_JSON_MARKER).append("\n");
        body.append(jsonPayload).append("\n");

        String recipient = resolveRecipient(userId, userEmail);
        Map<String, Object> outcome = dispatch(userId, recipient, subject, body.toString());

        if ("LOAN".equals(cleanEntity) && entityId != null) {
            loanService.recordSelfMailOutcome(
                    userId,
                    entityId,
                    Boolean.TRUE.equals(outcome.get("sent")),
                    String.valueOf(outcome.getOrDefault("channel", "MANUAL_DRAFT"))
            );
        }
        return outcome;
    }

    public Map<String, Object> sendUnlockedDocumentsEmail(
            Long userId,
            String userEmail,
            List<Map<String, String>> attachments,
            List<String> summaryLines
    ) {
        if (attachments == null || attachments.isEmpty()) {
            return Map.of("sent", false, "channel", "SKIPPED", "message", "No unlocked PDFs to email.");
        }
        String recipient = resolveRecipient(userId, userEmail);
        int count = attachments.size();
        String today = LocalDate.now().toString();
        String subject = "[FinVault Unlocked PDF] " + count + (count == 1 ? " Document" : " Documents") + " (" + today + ")";
        StringBuilder body = new StringBuilder();
        body.append("Attached ").append(count == 1 ? "is the unlocked PDF" : "are the " + count + " unlocked PDFs")
                .append(" processed and added to your FinVault on ").append(today).append(":\n\n");
        for (String line : summaryLines) {
            body.append("  - ").append(line).append("\n");
        }
        body.append("\nKeep this email in your archive so future Mail Sync runs can reuse the unlocked PDFs without asking for passwords again.\n");
        return dispatch(userId, recipient, subject, body.toString(), attachments);
    }

    private Map<String, Object> dispatch(Long userId, String recipient, String subject, String bodyText) {
        return dispatch(userId, recipient, subject, bodyText, List.of());
    }

    private Map<String, Object> dispatch(
            Long userId,
            String recipient,
            String subject,
            String bodyText,
            List<Map<String, String>> attachments
    ) {
        String safeFileSlug = subject.replaceAll("[^a-zA-Z0-9]+", "-").replaceAll("^-+|-+$", "").toLowerCase(Locale.ROOT);
        if (safeFileSlug.length() > 60) safeFileSlug = safeFileSlug.substring(0, 60);
        String emlFileName = safeFileSlug + ".eml";
        String emlContent = buildEmlPreview(recipient, recipient, subject, bodyText);
        String mailtoUrl = "mailto:" + encodeUri(recipient)
                + "?subject=" + encodeUri(subject)
                + "&body=" + encodeUri(bodyText);

        String prefix = keyPrefix(userId);
        String host = getSetting(prefix + "host");
        String smtpUser = getSetting(prefix + "user");
        String enc = getSetting(prefix + "pass_enc");
        String iv = getSetting(prefix + "pass_iv");
        int port = parsePort(getSetting(prefix + "port"), 465);

        if (!host.isBlank() && !smtpUser.isBlank() && !enc.isBlank() && !iv.isBlank() && !recipient.isBlank()) {
            try {
                String password = secretCipher.decrypt(enc, iv);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("smtp_host", host);
                payload.put("smtp_port", port);
                payload.put("smtp_user", smtpUser);
                payload.put("smtp_password", password);
                payload.put("from_email", smtpUser);
                payload.put("to_email", recipient);
                payload.put("subject", subject);
                payload.put("body_text", bodyText);
                if (attachments != null && !attachments.isEmpty()) payload.put("attachments", attachments);
                Map<String, Object> resp = workerClient.sendSelfMail(payload);
                boolean sent = resp != null && Boolean.TRUE.equals(resp.get("sent"));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("sent", sent);
                out.put("channel", "SMTP");
                out.put("recipient", recipient);
                out.put("subject", subject);
                out.put("mailtoUrl", mailtoUrl);
                out.put("emlFileName", emlFileName);
                out.put("emlContent", emlContent);
                out.put("message", sent
                        ? "Sent [FinVault Update] email to " + recipient + " via SMTP (" + host + ":" + port + ")."
                        : String.valueOf(resp != null ? resp.getOrDefault("message", "SMTP did not confirm send.") : "SMTP send failed."));
                return out;
            } catch (Exception ex) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("sent", false);
                out.put("channel", "MANUAL_DRAFT");
                out.put("recipient", recipient);
                out.put("subject", subject);
                out.put("mailtoUrl", mailtoUrl);
                out.put("emlFileName", emlFileName);
                out.put("emlContent", emlContent);
                out.put("error", ex.getMessage());
                out.put("message", "SMTP send failed (" + ex.getMessage() + "). Use 'Open in MailCraft / Mail App' or download the .eml below to send it to yourself.");
                return out;
            }
        }

        // No SMTP configured — send directly via official MailCraft CLI (zero App Password needed!)
        try {
            Map<String, Object> mc = workerClient.getMailCraftStatus();
            String mailboxPath = mc != null && mc.get("mailboxPath") != null ? String.valueOf(mc.get("mailboxPath")) : "";
            Map<String, Object> mcPayload = new LinkedHashMap<>();
            mcPayload.put("from_email", recipient.isBlank() ? "me@localhost" : recipient);
            mcPayload.put("to_email", recipient.isBlank() ? "me@localhost" : recipient);
            mcPayload.put("subject", subject);
            mcPayload.put("body_text", bodyText);
            mcPayload.put("use_mailcraft_cli", true);
            mcPayload.put("mailbox_path", mailboxPath);
            if (attachments != null && !attachments.isEmpty()) mcPayload.put("attachments", attachments);

            Map<String, Object> resp = workerClient.sendSelfMail(mcPayload);
            if (resp != null) {
                boolean sent = Boolean.TRUE.equals(resp.get("sent"));
                String channel = String.valueOf(resp.getOrDefault("channel", "MANUAL_DRAFT"));
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("sent", sent);
                out.put("queued", Boolean.TRUE.equals(resp.get("queued")));
                out.put("needsCliInstall", Boolean.TRUE.equals(resp.get("needsCliInstall")));
                out.put("mailcraftOpen", Boolean.TRUE.equals(resp.get("mailcraftOpen")));
                out.put("channel", channel);
                out.put("recipient", recipient);
                out.put("subject", subject);
                out.put("mailtoUrl", mailtoUrl);
                out.put("emlFileName", emlFileName);
                out.put("emlContent", emlContent);
                if (resp.get("error") != null) out.put("error", resp.get("error"));
                out.put("message", String.valueOf(resp.getOrDefault(
                        "message",
                        sent ? "Sent to " + recipient + " via MailCraft." : "Could not send via MailCraft."
                )));
                return out;
            }
        } catch (Exception ex) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("sent", false);
            out.put("channel", "MAILCRAFT_ERROR");
            out.put("recipient", recipient);
            out.put("subject", subject);
            out.put("mailtoUrl", mailtoUrl);
            out.put("emlFileName", emlFileName);
            out.put("emlContent", emlContent);
            out.put("error", ex.getMessage());
            out.put("message", "MailCraft could not send right now (" + ex.getMessage() + "). Download the .eml below or try again.");
            return out;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sent", false);
        out.put("channel", "MANUAL_DRAFT");
        out.put("recipient", recipient);
        out.put("subject", subject);
        out.put("mailtoUrl", mailtoUrl);
        out.put("emlFileName", emlFileName);
        out.put("emlContent", emlContent);
        out.put("message", "MailCraft CLI isn't ready yet. Open Self-Mail Setup to install MailCraft CLI (no App Password needed).");
        return out;
    }

    private Map<String, Object> sanitizeData(Map<String, Object> raw) {
        Map<String, Object> clean = new LinkedHashMap<>();
        if (raw == null) return clean;
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String k = e.getKey() == null ? "" : e.getKey();
            String lk = k.toLowerCase(Locale.ROOT);
            boolean forbidden = FORBIDDEN_KEY_FRAGMENTS.stream().anyMatch(lk::contains);
            if (!forbidden) {
                clean.put(k, e.getValue());
            }
        }
        return clean;
    }

    private void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) map.put(key, value);
    }

    private String buildEmlPreview(String from, String to, String subject, String bodyText) {
        String dateHeader = DateTimeFormatter.RFC_1123_DATE_TIME
                .format(java.time.ZonedDateTime.now());
        String cleanFrom = from.replaceAll("[\\r\\n]+", " ").trim();
        String cleanTo = to.replaceAll("[\\r\\n]+", " ").trim();
        String cleanSubj = subject.replaceAll("[\\r\\n]+", " ").trim();
        return "From: " + cleanFrom + "\r\n"
                + "To: " + cleanTo + "\r\n"
                + "Subject: " + cleanSubj + "\r\n"
                + "Date: " + dateHeader + "\r\n"
                + "MIME-Version: 1.0\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\n"
                + "X-FinVault-Self-Update: 1\r\n"
                + "\r\n"
                + bodyText.replace("\r\n", "\n").replace("\n", "\r\n");
    }

    private String encodeUri(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String keyPrefix(Long userId) {
        return "self_mail_u" + (userId == null ? 0 : userId) + "_";
    }

    private String resolveRecipient(Long userId, String fallbackEmail) {
        String configured = getSetting(keyPrefix(userId) + "recipient");
        if (!configured.isBlank()) return configured;
        return fallbackEmail == null ? "" : fallbackEmail.trim();
    }

    private String getSetting(String key) {
        List<String> rows = jdbc.queryForList(
                "SELECT setting_value FROM app_settings WHERE setting_key = ?",
                String.class,
                key
        );
        return rows.isEmpty() || rows.get(0) == null ? "" : rows.get(0);
    }

    private void upsertSetting(String key, String value) {
        jdbc.update(
                """
                INSERT INTO app_settings (setting_key, setting_value, updated_at)
                VALUES (?, ?, NOW())
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = NOW()
                """,
                key, value
        );
    }

    private int parsePort(String raw, int fallback) {
        try {
            int p = Integer.parseInt(raw.trim());
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    public record SmtpConfigRequest(
            String smtpHost,
            Integer smtpPort,
            String smtpUser,
            String smtpPassword,
            String recipientEmail
    ) {
    }
}
