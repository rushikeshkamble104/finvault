package com.finvault.gmail;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class FinanceEmailSupport {

    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(\\d+);");

    private final JdbcTemplate jdbc;

    public FinanceEmailSupport(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void archiveFinanceEmail(
            Long accountId,
            String msgId,
            String sender,
            String subject,
            String rawBody,
            Instant receivedAt,
            String bankName,
            String category
    ) {
        archiveFinanceEmail(accountId, null, msgId, sender, subject, rawBody, receivedAt, bankName, category);
    }

    public void archiveFinanceEmail(
            Long accountId,
            Long userId,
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
                INSERT INTO finance_emails (account_id, user_id, gmail_message_id, sender, subject, body_text, received_at, bank_name, category)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (gmail_message_id) DO UPDATE SET
                    sender = EXCLUDED.sender,
                    subject = EXCLUDED.subject,
                    body_text = EXCLUDED.body_text,
                    bank_name = EXCLUDED.bank_name
                """,
                accountId, userId, msgId, sender, subject, cleanBody,
                receivedAt != null ? Timestamp.from(receivedAt) : null,
                bankName, category
        );
    }

    public String stripHtmlAndCss(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) return "";
        String noHtml = rawBody
                .replaceAll("(?is)<head\\b[^>]*>.*?</head>", " ")
                .replaceAll("(?is)<style\\b[^>]*>.*?</style>", " ")
                .replaceAll("(?is)<script\\b[^>]*>.*?</script>", " ")
                .replaceAll("<[^>]+>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&bull;", "•")
                .replace("&quot;", "\"")
                .replace("&rarr;", "->")
                .replace("&larr;", "<-");

        Matcher m = NUMERIC_ENTITY.matcher(noHtml);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String rep;
            try {
                int code = Integer.parseInt(m.group(1));
                if (code == 8202 || code == 8203 || code == 160) {
                    rep = " ";
                } else if (code >= 0 && code <= Character.MAX_CODE_POINT) {
                    rep = new String(Character.toChars(code));
                } else {
                    rep = " ";
                }
            } catch (IllegalArgumentException ex) {
                rep = " ";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    public String extractPasswordHint(String rawBody) {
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

    public String inferBankName(String from, String subject) {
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

    public String inferProductName(String subject) {
        String s = (subject == null ? "" : subject).toUpperCase();
        if (s.contains("CREDIT CARD") || s.contains("CARD STATEMENT") || s.contains("HSBC PLATINUM")) {
            return "Credit_Card";
        }
        if (s.contains("CAS") || s.contains("CDSL") || s.contains("NSDL")) return "CAS_Portfolio";
        return "Bank_Account";
    }

    public boolean matchesFocusScope(String focusScope, String sender, String subject, String body) {
        if (focusScope == null || focusScope.isBlank() || "ALL".equalsIgnoreCase(focusScope.trim())) {
            return true;
        }
        if (!"SBI_HSBC".equalsIgnoreCase(focusScope.trim())) {
            return true;
        }
        String s = ((sender == null ? "" : sender) + " " + (subject == null ? "" : subject)).toLowerCase();
        String b = body == null ? "" : body.toLowerCase();

        boolean isSbiSenderOrSubj = s.contains("sbi") || s.contains("cbssbi");
        boolean isSbiExcluded = s.contains("mutual fund") || s.contains("sbimf")
                || s.contains("sbicard") || s.contains("sbi card") || s.contains("simplyclick")
                || s.contains("sbi loan") || s.contains("second car") || s.contains("don’t miss out")
                || s.contains("don't miss out") || s.contains("opened new possibilities")
                || s.contains("add your biller");
        boolean isSbiBankMatch = isSbiSenderOrSubj && !isSbiExcluded && (
                s.contains("e-account") || s.contains("account statement") || s.contains("cbssbi")
                        || b.contains("e-account statement") || b.contains("a/c") || b.contains("debited")
                        || b.contains("credited") || b.contains("available bal")
        );

        boolean isHsbc = s.contains("hsbc");
        boolean isHsbcExcluded = s.contains("investment weekly") || s.contains("investment monthly")
                || s.contains("special coverage") || s.contains("apply for an hsbc")
                || s.contains("scheduled downtime") || s.contains("global") || s.contains("lower rates")
                || s.contains("cash on emi") || s.contains("balance transfer")
                || s.contains("processing fee") || s.contains("cashback")
                || s.contains("voucher") || s.contains("limited period offer")
                || s.contains("special surprise") || s.contains("forex")
                || s.contains("seamless banking") || s.contains("manage your credit card transaction limits")
                || s.contains("missed it the first time");
        boolean isHsbcCardMatch = isHsbc && !isHsbcExcluded && (
                s.contains("credit card statement") || s.contains("statement ready")
                        || s.contains("purchase transaction") || s.contains("has been used")
                        || s.contains("payment options") || s.contains("hsbc platinum")
                        || b.contains("has been used for") || b.contains("card statement")
                        || b.contains("total amount due")
        );

        return isSbiBankMatch || isHsbcCardMatch;
    }
}
