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

    private static final Pattern CAS_WORD_PATTERN = Pattern.compile("\\bCAS\\b|\\bECAS\\b|\\bCDSL\\b|\\bNSDL\\b", Pattern.CASE_INSENSITIVE);

    private static final String[] HINT_STRONG_KEYWORDS = {
            "default password is", "your default password", "password format", "password is",
            "enter your password", "use your password", "your password:", "combination of",
            "first 4 letters", "first four letters", "first 4 characters", "first four characters",
            "11 digit account", "8-character password", "8 character password", "10-character",
            "customer id", "crn", "cif", "date of birth", "ddmmyy", "ddmm", "last 4", "last 6",
            "last four", "last six", "pan number", "pan in capital", "pan in upper", "mobile number"
    };

    private static final String[] HINT_SKIP_PHRASES = {
            "in order to maintain confidentiality",
            "we have password protected the attachment",
            "adobe acrobat",
            "www.adobe.com",
            "never ask for any confidential",
            "never share your",
            "do not share internet banking",
            "system generated",
            "strict security standards",
            "copyright "
    };

    public String extractPasswordHint(String rawBody) {
        String plain = stripHtmlAndCss(rawBody);
        if (plain.isBlank()) return null;

        // Also handle heading-style labels without trailing period (e.g., "About Your Password ...")
        String normalized = plain
                .replaceAll("(?i)(About Your Password|How to open[^:]*:|How to access[^:]*:)", ". $1 ")
                .replaceAll("\\s+", " ")
                .trim();

        String[] sentences = normalized.split("(?<=[.!?])\\s+");
        int bestIdx = -1;
        int bestScore = 0;

        for (int i = 0; i < sentences.length; i++) {
            String s = sentences[i].trim();
            if (s.length() < 8) continue;
            String lower = s.toLowerCase(java.util.Locale.ROOT);
            boolean skip = false;
            for (String bad : HINT_SKIP_PHRASES) {
                if (lower.contains(bad)) {
                    skip = true;
                    break;
                }
            }
            if (skip) continue;

            int score = 0;
            if (lower.contains("password")) score += 3;
            for (String kw : HINT_STRONG_KEYWORDS) {
                if (lower.contains(kw)) score += 6;
            }
            if (lower.contains("example") || lower.contains("e.g.")) score += 2;
            if (score > bestScore) {
                bestScore = score;
                bestIdx = i;
            }
        }

        if (bestIdx >= 0) {
            StringBuilder matched = new StringBuilder(sentences[bestIdx].trim());
            for (int j = bestIdx + 1; j < Math.min(sentences.length, bestIdx + 3) && matched.length() < 360; j++) {
                String next = sentences[j].trim();
                String nl = next.toLowerCase(java.util.Locale.ROOT);
                if (nl.isEmpty() || nl.contains("click here to download") || nl.contains("unsubscribe")
                        || nl.contains("never ask for any confidential") || nl.contains("system generated")) {
                    break;
                }
                boolean looksUseful = nl.contains("example") || nl.contains("password") || nl.contains("digit")
                        || nl.contains("birth") || nl.contains("dob") || nl.contains("name") || nl.contains("pan")
                        || nl.contains("mobile") || nl.contains("account") || nl.contains("option 2") || nl.contains("card");
                if (j == bestIdx + 1 || looksUseful) {
                    matched.append(" ").append(next);
                } else {
                    break;
                }
            }
            String out = matched.toString().trim();
            return out.length() > 480 ? out.substring(0, 480) + "..." : out;
        }
        return plain.length() > 300 ? plain.substring(0, 300) + "..." : plain;
    }

    public String inferBankName(String from, String subject) {
        String s = ((from == null ? "" : from) + " " + (subject == null ? "" : subject)).toUpperCase();
        if (s.contains("SCAPIA") || s.contains("FEDERAL")) return "Federal_Bank_Scapia";
        if (s.contains("EXPERIAN")) return "Experian";
        if (s.contains("@SC.COM") || s.contains("STANDARD CHARTERED") || s.contains("IN-CASA-E-")) return "Standard_Chartered";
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
        if (CAS_WORD_PATTERN.matcher(s).find()) return "CDSL_NSDL";
        return "Other_Bank";
    }

    public String inferProductName(String subject) {
        String s = (subject == null ? "" : subject).toUpperCase();
        if (s.contains("CREDIT CARD") || s.contains("CARD STATEMENT") || s.contains("HSBC PLATINUM")) {
            return "Credit_Card";
        }
        if (CAS_WORD_PATTERN.matcher(s).find() && !s.contains("CASA") && !s.contains("SAVINGS ACCOUNT")) {
            return "CAS_Portfolio";
        }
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
