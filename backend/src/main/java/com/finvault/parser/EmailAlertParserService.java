package com.finvault.parser;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.transactions.TransactionIngestionService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Track B deterministic parser for genuine bank/card/UPI transaction alert emails.
 */
@Service
public class EmailAlertParserService {

    private static final List<String> NOISE_MARKERS = List.of(
            "failed", "unsuccessful", "declined", "vip entry", "gdp growth",
            "gst collection", "borrow rs", "you could earn", "wisor insights",
            "bill is here", "newsletter", "rrn update", "update or cancellation",
            "upcoming payment notification", "await", "apply now", "eligible for", "rocket blow-up"
    );

    private static final Pattern REAL_ALERT_SUBJECT_OR_BODY = Pattern.compile(
            "(?i)(transaction alert|upi txn|has been debited|debited from|has been credited|credited to|spent on|has been used for|purchase transaction|credit card payment|bill payment was successful|payment successful for)"
    );

    private static final Pattern AMOUNT_PAT = Pattern.compile(
            "(?i)(?:Rs\\.?|INR|₹)\\s*([0-9,]+(?:\\.\\d{1,2})?)"
    );
    private static final Pattern SUBJECT_PAYMENT_FOR_PAT = Pattern.compile(
            "(?i)(?:payment successful for|paid to|debited towards|purchase at)\\s+([A-Za-z0-9@._&\\-\\s]{2,55}?)(?:\\s+(?:on|via|using|for\\s+(?:rs|inr)|from|ref|utr)|[.,;\\r\\n]|$)"
    );
    private static final Pattern AXIS_MERCHANT_PAT = Pattern.compile(
            "(?i)Merchant\\s+Name\\s*:\\s*(.+?)\\s+(?:Axis\\s+Bank|Credit\\s+Card|Date\\s*&|Card\\s+No)"
    );
    private static final Pattern ICICI_INFO_PAT = Pattern.compile(
            "(?i)\\bInfo\\s*:\\s*([^.\\r\\n]+?)(?:\\.\\s*(?:The|If|Available|For|Note|Please)|\\.|$)"
    );
    private static final Pattern HDFC_VPA_MERCHANT_PAT = Pattern.compile(
            "(?i)\\bto\\s+[a-zA-Z0-9._*-]+@[a-zA-Z0-9]+\\s+([A-Za-z0-9&*./' -]{3,50}?)\\s+on\\s+\\d{1,2}[-/]"
    );
    private static final Pattern HDFC_PAID_TO_PAT = Pattern.compile(
            "(?i)\\bPaid\\s+to\\s+([^\\r\\n]+?)\\s+(?:Date\\s*:|on\\s+\\d)"
    );
    private static final Pattern HDFC_TOWARDS_PAT = Pattern.compile(
            "(?i)\\btowards\\s+(.+?)\\s+on\\s+\\d{1,2}\\s+[A-Za-z]{3}"
    );
    private static final Pattern AT_MERCHANT_DATE_PAT = Pattern.compile(
            "(?i)\\bat\\s+([A-Za-z0-9&*./' -]{2,55}?)\\s+(?:on|at)\\s+\\d{1,2}[-/]\\d{1,2}[-/]\\d{2,4}"
    );
    private static final Pattern SBM_INFOR_PAT = Pattern.compile(
            "(?i)\\binfor\\s*:\\s*\\d+/([^.\\r\\n]{3,60}?)(?:\\.|\\s+The\\s+curr|$)"
    );
    private static final Pattern FOR_MERCHANT_PAT = Pattern.compile(
            "(?i)(?:payment successful for|paid to|purchase at|spent on[^\\r\\n.,;]{0,60}?\\bat\\b|for payment to|to VPA|towards|debited towards|info:)\\s+([A-Za-z0-9@._&\\-\\s]{2,55}?)(?:\\s+(?:on|via|using|with|for\\s+(?:rs|inr)|from|ref|utr|avl|available|if\\s+not)|[.,;\\r\\n]|$)"
    );
    private static final Pattern VPA_OR_AT_PAT = Pattern.compile(
            "(?i)(?:at|towards)\\s+([A-Za-z0-9@._&\\-\\s]{2,50}?)(?:\\s+(?:on|via|using|with|from|ref|utr|avl|available|if\\s+not)|[.,;\\r\\n]|$)"
    );
    private static final Pattern SUBJECT_FUND_PAT = Pattern.compile(
            "(?i)^\\s*([A-Za-z0-9&\\s]{3,45}?)\\s*-\\s*(?:purchase|redemption|sip|switch|systematic|transaction)"
    );
    private static final Pattern PURE_DATE_PAT = Pattern.compile("^\\d{1,4}[/-]\\d{1,2}[/-]\\d{1,4}$");
    private static final Pattern NOISE_MERCHANT_PAT = Pattern.compile(
            "(?i)^(?:customer|dear\\s+customer|valued\\s+customer|cardmember|cardholder|user|sir|madam|you|us|me|bank|this|the|a|an|info|every\\s+step.*|our\\s+toll[-\\s]?free.*|toll[-\\s]?free.*|nav\\s+of.*|the\\s+nav.*|check\\s+details.*|view\\s+details.*|please.*|click.*|visit.*|call.*|know\\s+.*|report.*|dispute.*|login.*|alert|https?://.*|www\\..*)$"
    );
    private static final Pattern DATE_PAT = Pattern.compile(
            "(\\d{2}[/-]\\d{2}[/-]\\d{2,4}|\\d{4}-\\d{2}-\\d{2}|\\d{2}\\s+[A-Za-z]{3}\\s+\\d{4})"
    );

    private final TransactionIngestionService txnIngestion;
    private final ObjectMapper objectMapper;

    public EmailAlertParserService(TransactionIngestionService txnIngestion, ObjectMapper objectMapper) {
        this.txnIngestion = txnIngestion;
        this.objectMapper = objectMapper;
    }

    public Optional<ParsedAlert> parseAlertText(String subject, String bodyText, LocalDate fallbackDate) {
        String sub = subject == null ? "" : subject;
        String plain = stripHtml(sub + " " + (bodyText == null ? "" : bodyText));
        String lower = plain.toLowerCase();

        for (String noise : NOISE_MARKERS) {
            if (lower.contains(noise)) {
                return Optional.empty();
            }
        }
        if (!REAL_ALERT_SUBJECT_OR_BODY.matcher(plain).find()) {
            return Optional.empty();
        }

        boolean isDebit = lower.contains("debited") || lower.contains("spent") || lower.contains("upi txn")
                || lower.contains("has been used for") || lower.contains("purchase transaction")
                || lower.contains("payment successful") || lower.contains("withdrawn");
        boolean isCredit = lower.contains("credited") || lower.contains("refund");
        if (!isDebit && !isCredit) {
            return Optional.empty();
        }
        String txnType = isCredit && !isDebit ? "CREDIT" : "DEBIT";

        Matcher amtMatcher = AMOUNT_PAT.matcher(plain);
        if (!amtMatcher.find()) {
            return Optional.empty();
        }
        BigDecimal amount = ParserSupport.parseAmount(amtMatcher.group(1));
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            return Optional.empty();
        }

        String merchant = inferMerchant(sub, plain);
        LocalDate txnDate = fallbackDate != null ? fallbackDate : LocalDate.now();
        Matcher dMatcher = DATE_PAT.matcher(plain);
        if (dMatcher.find()) {
            LocalDate parsed = ParserSupport.parseFlexibleDate(dMatcher.group(1));
            if (parsed != null) {
                txnDate = parsed;
            }
        }

        return Optional.of(new ParsedAlert(txnDate, merchant, sub.isBlank() ? "Email Alert" : sub, amount, txnType));
    }

    private String inferMerchant(String subject, String plain) {
        String sClean = subject == null ? "" : subject.trim();
        Matcher subFund = SUBJECT_FUND_PAT.matcher(sClean);
        if (subFund.find()) {
            String candidate = subFund.group(1).trim();
            if (!isInvalidMerchantCandidate(candidate)) {
                return candidate;
            }
        }
        Matcher subFor = SUBJECT_PAYMENT_FOR_PAT.matcher(sClean);
        if (subFor.find()) {
            String candidate = cleanCandidate(subFor.group(1));
            if (!isInvalidMerchantCandidate(candidate)) {
                return candidate;
            }
        }
        // High-precision bank-specific templates first (prevents falling back to generic "customer"/"Bank/Card Alert")
        for (Pattern pat : List.of(
                AXIS_MERCHANT_PAT,
                ICICI_INFO_PAT,
                HDFC_VPA_MERCHANT_PAT,
                HDFC_PAID_TO_PAT,
                HDFC_TOWARDS_PAT,
                AT_MERCHANT_DATE_PAT,
                SBM_INFOR_PAT
        )) {
            Matcher bm = pat.matcher(plain);
            if (bm.find()) {
                String candidate = cleanCandidate(bm.group(1));
                if (!isInvalidMerchantCandidate(candidate)) {
                    return candidate;
                }
            }
        }
        Matcher primary = FOR_MERCHANT_PAT.matcher(plain);
        while (primary.find()) {
            String candidate = cleanCandidate(primary.group(1));
            if (!isInvalidMerchantCandidate(candidate)) {
                return candidate;
            }
        }
        Matcher mMatcher = VPA_OR_AT_PAT.matcher(plain);
        while (mMatcher.find()) {
            String candidate = cleanCandidate(mMatcher.group(1));
            if (!isInvalidMerchantCandidate(candidate)) {
                return candidate;
            }
        }
        String sLower = sClean.toLowerCase();
        if (sLower.contains("upi txn")) return "UPI Transfer";
        if (sLower.contains("au bank")) return "AU Bank Card";
        if (sLower.contains("icici bank credit card")) return "ICICI Bank Card";
        if (sLower.contains("idfc")) return "IDFC FIRST Bank";
        if (sLower.contains("bill payment")) return "Credit Card Bill Payment";
        return "Bank/Card Alert";
    }

    private String cleanCandidate(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("\\s+", " ")
                .replaceAll("^[-:\\s]+|[-:\\s]+$", "")
                .trim();
    }

    private boolean isInvalidMerchantCandidate(String candidate) {
        if (candidate == null || candidate.length() < 3) return true;
        String lower = candidate.toLowerCase();
        if (NOISE_MERCHANT_PAT.matcher(candidate).matches()) return true;
        if (PURE_DATE_PAT.matcher(candidate).matches()) return true;
        if (lower.matches("^[0-9.,\\s]+$")) return true;
        if (lower.contains("generated e-mail") || lower.contains("your ") || lower.contains("registered mobile")
                || lower.contains("bank account") || lower.contains("credit card no") || lower.contains("ending with")
                || lower.contains("toll-free") || lower.contains("every step") || lower.contains("nav of")) {
            return true;
        }
        return false;
    }

    public boolean ingestAlertEmail(
            Long accountId,
            String gmailMsgId,
            String subject,
            String bodyText,
            LocalDate emailDate
    ) {
        return ingestAlertEmail(null, accountId, gmailMsgId, subject, bodyText, emailDate);
    }

    public boolean ingestAlertEmail(
            Long userId,
            Long accountId,
            String gmailMsgId,
            String subject,
            String bodyText,
            LocalDate emailDate
    ) {
        Optional<ParsedAlert> parsedOpt = parseAlertText(subject, bodyText, emailDate);
        if (parsedOpt.isEmpty()) {
            return false;
        }
        ParsedAlert alert = parsedOpt.get();
        String rawJson;
        try {
            rawJson = objectMapper.writeValueAsString(Map.of(
                    "subject", subject == null ? "" : subject,
                    "gmailMsgId", gmailMsgId == null ? "" : gmailMsgId
            ));
        } catch (Exception e) {
            rawJson = "{}";
        }
        return txnIngestion.insertIfAbsent(
                userId,
                null,
                accountId,
                gmailMsgId,
                alert.txnDate(),
                alert.merchant(),
                alert.description(),
                alert.amount(),
                alert.txnType(),
                "EMAIL_BODY",
                rawJson
        );
    }

    private String stripHtml(String html) {
        return html.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    public record ParsedAlert(
            LocalDate txnDate,
            String merchant,
            String description,
            BigDecimal amount,
            String txnType
    ) {
    }
}
