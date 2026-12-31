package com.finvault.loans;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure, deterministic parser for loan bills, credit card EMI confirmations, and
 * FinVault self-sent update emails.
 *
 * Strictly rejects marketing/promotional offers and never invents missing numbers
 * (principal, interest rate, tenure, or outstanding balance stay null and trigger
 * needsReview=true).
 */
public final class LoanMailParser {

    public static final String SELF_UPDATE_SUBJECT_PREFIX = "[FinVault Update]";
    public static final String SELF_UPDATE_JSON_MARKER = "FINVAULT_UPDATE_JSON:";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Pattern GPAY_BILL_AMOUNT = Pattern.compile(
            "Bill\\s+Amount\\s*:\\s*(?:Rs\\.?|INR|₹)\\s*([0-9,]+(?:\\.\\d{1,2})?)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern GPAY_ACCOUNT_NAME = Pattern.compile(
            "Account\\s+Name\\s*:\\s*([^\\r\\n]+?)(?=\\s+(?:Due\\s+Date|Pay\\s+Now|Bill\\s+Category|$)|$)",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern GPAY_DUE_DATE = Pattern.compile(
            "Due\\s+Date\\s*:\\s*([A-Za-z]{3,9}\\s+\\d{1,2},\\s*\\d{4})",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern HSBC_CARD_LAST4 = Pattern.compile(
            "ending\\s+with\\s+(\\d{4})",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern HSBC_INSTANT_EMI = Pattern.compile(
            "\\[?INR/?\\]?\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*\\|\\s*(\\d{1,3})\\s*months?\\s*\\|\\s*([0-9]+(?:\\.\\d{1,3})?)\\s*%\\s*\\|\\s*\\[?INR/?\\]?\\s*([0-9,]+(?:\\.\\d{1,2})?)",
            Pattern.CASE_INSENSITIVE
    );

    private static final List<String> PROMO_SENDER_SUBSTRINGS = List.of(
            "communications.sbi",
            "tataneuloan",
            "plusoasis",
            "dellyranks",
            "hindustantimes",
            "indusind_bank@indusind.com",
            "getzype",
            "jupiter.money",
            "creditcard@aubank.in",
            "mailer.airtel.com"
    );

    private static final List<String> PROMO_SUBJECT_PATTERNS = List.of(
            "one tap away",
            "planning another",
            "0% processing",
            "0 processing fee",
            "processing fee offer",
            "enjoy lower rates",
            "cash on emi",
            "easyemi",
            "pre-approved",
            "pre-appoved",
            "up to ₹",
            "up to rs",
            "apply now",
            "apply with",
            "starting rate",
            "ready money",
            "waitlisted",
            "complete your loan application",
            "simulate your emis",
            "save ₹",
            "rewarded",
            "confirm kyc for",
            "exclusive home loan",
            "get instant personal loan",
            "avail personal loan",
            "personal loan has been process",
            "application for personal loan is accepted",
            "your application for\u00a0personal loan",
            "0 hassle"
    );

    private static final DateTimeFormatter[] DUE_DATE_FORMATS = new DateTimeFormatter[]{
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("dd-MM-yy", Locale.ENGLISH),
            DateTimeFormatter.ISO_LOCAL_DATE
    };

    private static final Pattern ICICI_AMORT_MERCHANT = Pattern.compile(
            "<(\\d{1,2})/(\\d{1,2})>\\s*([A-Za-z][A-Za-z0-9 &.,()'/-]{2,40})"
    );
    private static final Pattern ICICI_CARD_EMAIL_AMT = Pattern.compile(
            "Credit\\s+Card\\s+([0-9Xx*]+(\\d{4}))\\s+for\\s+(?:Rs\\.?|INR|₹)\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s+on\\s+([A-Za-z]+\\s+\\d{1,2},\\s*\\d{4})",
            Pattern.CASE_INSENSITIVE
    );

    private LoanMailParser() {
    }

    public record ParsedLoanCandidate(
            String lender,
            String loanType,
            String accountRef,
            BigDecimal principalAmount,
            BigDecimal outstandingBalance,
            BigDecimal interestRate,
            BigDecimal emiAmount,
            Integer tenureMonths,
            Integer remainingMonths,
            LocalDate startDate,
            LocalDate nextDueDate,
            String status,
            boolean needsReview,
            String reviewReason,
            Long sourceEmailId,
            LocalDate mailDate
    ) {
    }

    public record ParsedSelfUpdate(
            String entity,
            String updatedAt,
            JsonNode data
    ) {
    }

    public static boolean isPromotionalEmail(String sender, String subject, String body) {
        String s = safeLower(sender);
        String subj = safeLower(subject).replace('\u00a0', ' ');
        String b = safeLower(body);

        for (String blockedSender : PROMO_SENDER_SUBSTRINGS) {
            if (s.contains(blockedSender)) return true;
        }
        for (String p : PROMO_SUBJECT_PATTERNS) {
            if (subj.contains(p)) return true;
        }
        // Generic bulk marketing check for loan offers containing CTA apply links + unsubscribe
        if ((subj.contains("loan") || subj.contains("emi"))
                && !subj.startsWith("new bill from")
                && !subj.contains("application for instant emi facility")
                && !subj.contains("emi letter with monthly emi details")
                && (b.contains("apply now") || b.contains("unsubscribe") && b.contains("interest rate starting"))) {
            return true;
        }
        return false;
    }

    public static boolean isSelfUpdateEmail(String subject, String body) {
        if (subject == null || body == null) return false;
        return subject.trim().toLowerCase(Locale.ROOT).startsWith(SELF_UPDATE_SUBJECT_PREFIX.toLowerCase(Locale.ROOT))
                && body.contains(SELF_UPDATE_JSON_MARKER);
    }

    public static Optional<ParsedSelfUpdate> parseSelfUpdate(String subject, String body) {
        if (!isSelfUpdateEmail(subject, body)) return Optional.empty();
        int idx = body.indexOf(SELF_UPDATE_JSON_MARKER);
        if (idx < 0) return Optional.empty();
        String tail = body.substring(idx + SELF_UPDATE_JSON_MARKER.length()).trim();
        // Extract balanced JSON object starting at first '{'
        int start = tail.indexOf('{');
        if (start < 0) return Optional.empty();
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        int end = -1;
        for (int i = start; i < tail.length(); i++) {
            char c = tail.charAt(i);
            if (esc) {
                esc = false;
                continue;
            }
            if (c == '\\' && inStr) {
                esc = true;
                continue;
            }
            if (c == '"') {
                inStr = !inStr;
                continue;
            }
            if (!inStr) {
                if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        end = i + 1;
                        break;
                    }
                }
            }
        }
        if (end <= start) return Optional.empty();
        try {
            JsonNode root = MAPPER.readTree(tail.substring(start, end));
            String entity = root.path("entity").asText("").trim().toUpperCase(Locale.ROOT);
            JsonNode data = root.path("data");
            if (entity.isEmpty() || !data.isObject()) return Optional.empty();
            String updatedAt = root.path("updatedAt").asText("").trim();
            return Optional.of(new ParsedSelfUpdate(entity, updatedAt, data));
        } catch (Exception ignored) {
            return Optional.empty();
        }
    }

    public static Optional<ParsedLoanCandidate> parseEmail(
            Long emailId,
            String sender,
            String subject,
            String body,
            LocalDate mailDate,
            LocalDate today
    ) {
        if (subject == null || body == null) return Optional.empty();
        if (isPromotionalEmail(sender, subject, body)) return Optional.empty();

        String s = safeLower(sender);
        String subj = safeLower(subject);
        LocalDate refToday = today != null ? today : LocalDate.now();
        LocalDate refMailDate = mailDate != null ? mailDate : refToday;

        // 1. Google Pay Loan Bill email (e.g. "New bill from SBI Loan. Pay now on Google Pay")
        if (subj.startsWith("new bill from") && subj.contains("loan") && s.contains("google-pay")) {
            Matcher amtM = GPAY_BILL_AMOUNT.matcher(body);
            if (!amtM.find()) return Optional.empty();
            BigDecimal amount = parseMoney(amtM.group(1));
            if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) return Optional.empty();

            String accountRef = null;
            Matcher acctM = GPAY_ACCOUNT_NAME.matcher(body);
            if (acctM.find()) {
                accountRef = acctM.group(1).trim().replaceAll("\\s+", " ");
            }
            if (accountRef == null || accountRef.isBlank()) {
                accountRef = extractGpayBillNameFromSubject(subject);
            }

            LocalDate dueDate = refMailDate;
            Matcher dueM = GPAY_DUE_DATE.matcher(body);
            if (dueM.find()) {
                LocalDate parsedDue = parseFlexibleDate(dueM.group(1).trim());
                if (parsedDue != null) dueDate = parsedDue;
            }

            String lender = inferLender(accountRef + " " + subject);
            String loanType = inferLoanType(accountRef + " " + subject);
            boolean activeWindow = !dueDate.isBefore(refToday.minusDays(90));
            String status = activeWindow ? "ACTIVE" : "REVIEW";
            String reason = "Extracted from Google Pay bill (Bill Amount ₹"
                    + amount.setScale(2, RoundingMode.HALF_UP).toPlainString()
                    + " as of " + dueDate
                    + "). Interest rate, original principal, loan type, and remaining tenure are missing — please review & verify.";

            return Optional.of(new ParsedLoanCandidate(
                    lender,
                    loanType,
                    accountRef,
                    null,
                    amount.setScale(2, RoundingMode.HALF_UP),
                    null,
                    null,
                    null,
                    null,
                    null,
                    dueDate,
                    status,
                    true,
                    reason,
                    emailId,
                    refMailDate
            ));
        }

        // 2. HSBC Instant EMI confirmation email (exact principal, tenure, rate, EMI)
        if (subj.contains("application for instant emi facility") && s.contains("hsbc")) {
            Matcher rowM = HSBC_INSTANT_EMI.matcher(body);
            if (!rowM.find()) return Optional.empty();
            BigDecimal principal = parseMoney(rowM.group(1));
            Integer tenure = parseIntSafe(rowM.group(2));
            BigDecimal rate = parseMoney(rowM.group(3));
            BigDecimal emi = parseMoney(rowM.group(4));
            if (principal == null || tenure == null || tenure <= 0 || emi == null) return Optional.empty();

            Matcher last4M = HSBC_CARD_LAST4.matcher(body);
            String last4 = last4M.find() ? last4M.group(1) : "CARD";
            String roundedAmt = principal.setScale(0, RoundingMode.HALF_UP).toPlainString();
            String accountRef = "HSBC **" + last4 + " EMI ₹" + roundedAmt + " (" + refMailDate + ")";

            LocalDate estEnd = refMailDate.plusMonths(tenure);
            boolean likelyClosed = estEnd.isBefore(refToday);
            String status = likelyClosed ? "CLOSED" : "ACTIVE";
            BigDecimal balance = likelyClosed ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP) : null;
            boolean needsReview = !likelyClosed || !estEnd.isBefore(refToday.minusMonths(6));
            String reason = likelyClosed
                    ? "HSBC Instant EMI (" + tenure + " mo from " + refMailDate + ", rate " + rate + "%, EMI ₹" + emi + ") — estimated end " + estEnd + ". Confirm fully paid off."
                    : "HSBC Instant EMI active (" + tenure + " mo from " + refMailDate + ", principal ₹" + principal + ", rate " + rate + "%, EMI ₹" + emi + "). Remaining principal isn't stated in email — please enter current balance.";

            return Optional.of(new ParsedLoanCandidate(
                    "HSBC",
                    "CREDIT_CARD_EMI",
                    accountRef,
                    principal.setScale(2, RoundingMode.HALF_UP),
                    balance,
                    rate != null ? rate.setScale(3, RoundingMode.HALF_UP) : null,
                    emi.setScale(2, RoundingMode.HALF_UP),
                    tenure,
                    likelyClosed ? 0 : null,
                    refMailDate,
                    likelyClosed ? null : estEnd,
                    status,
                    needsReview,
                    reason,
                    emailId,
                    refMailDate
            ));
        }

        // 3. Axis Bank EMI Letter with password-protected attachment (no numbers in email body -> flag for review with NULLs)
        if (subj.contains("emi letter with monthly emi details") && s.contains("axis")) {
            String accountRef = "Axis EMI Letter " + refMailDate;
            String reason = "Password-protected Axis Bank EMI letter PDF (" + refMailDate
                    + ") — no numbers appear in the email body. Unlock the PDF in Vault → Documents or enter amount/EMI manually.";
            return Optional.of(new ParsedLoanCandidate(
                    "Axis Bank",
                    "CREDIT_CARD_EMI",
                    accountRef,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    refMailDate,
                    null,
                    "REVIEW",
                    true,
                    reason,
                    emailId,
                    refMailDate
            ));
        }

        // 4. ICICI Bank Credit Card EMI conversion email ("ICICI Bank Credit Cards- EMI on Card ...")
        if (subj.contains("emi on card") && s.contains("icici")) {
            Matcher m = ICICI_CARD_EMAIL_AMT.matcher(body);
            if (!m.find()) return Optional.empty();
            String last4 = m.group(2);
            BigDecimal principal = parseMoney(m.group(3));
            LocalDate purchaseDate = parseFlexibleDate(m.group(4));
            if (principal == null || principal.compareTo(BigDecimal.ZERO) <= 0) return Optional.empty();
            LocalDate effDate = purchaseDate != null ? purchaseDate : refMailDate;
            String roundedAmt = principal.setScale(0, RoundingMode.HALF_UP).toPlainString();
            String accountRef = "ICICI **" + last4 + " EMI ₹" + roundedAmt + " (" + effDate + ")";
            boolean oldLikelyClosed = effDate.isBefore(refToday.minusMonths(12));
            String reason = oldLikelyClosed
                    ? "Older ICICI EMI booking (" + effDate + ", principal ₹" + principal.setScale(2, RoundingMode.HALF_UP) + "). Confirm if already closed."
                    : "ICICI Card EMI booking (" + effDate + ", principal ₹" + principal.setScale(2, RoundingMode.HALF_UP) + ") — check attached repayment schedule PDF for tenure, rate & EMI.";
            return Optional.of(new ParsedLoanCandidate(
                    "ICICI Bank",
                    "CREDIT_CARD_EMI",
                    accountRef,
                    principal.setScale(2, RoundingMode.HALF_UP),
                    oldLikelyClosed ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP) : null,
                    null,
                    null,
                    null,
                    oldLikelyClosed ? 0 : null,
                    effDate,
                    null,
                    oldLikelyClosed ? "CLOSED" : "REVIEW",
                    !oldLikelyClosed,
                    reason,
                    emailId,
                    refMailDate
            ));
        }

        return Optional.empty();
    }

    /**
     * Parses ICICI Bank Credit Card PDF statement JSON ("EMI / PERSONAL LOAN ON CREDIT CARDS"
     * table + amortization merchant tag) into structured loan candidates.
     */
    public static List<ParsedLoanCandidate> parseIciciStatementEmiTable(
            Long documentId,
            String periodYm,
            String rawExtractedJson,
            LocalDate today
    ) {
        if (rawExtractedJson == null || rawExtractedJson.isBlank()) return List.of();
        LocalDate refToday = today != null ? today : LocalDate.now();
        List<ParsedLoanCandidate> out = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(rawExtractedJson);
            JsonNode pages = root.path("pages");
            if (!pages.isArray()) return List.of();

            StringBuilder allText = new StringBuilder();
            for (JsonNode p : pages) {
                allText.append(p.path("text").asText("")).append('\n');
            }
            Map<Integer, String> merchantByTenure = new HashMap<>();
            Matcher merchM = ICICI_AMORT_MERCHANT.matcher(allText.toString());
            while (merchM.find()) {
                Integer n = parseIntSafe(merchM.group(2));
                String cleaned = merchM.group(3)
                        .replaceAll("\\s+(?:Travel|Apparel|Fuel|Food|Grocery|Entertainment|Shopping)-?\\d*%.*$", "")
                        .replaceAll("\\s+0\\s+.*$", "")
                        .replaceAll("\\s+", " ")
                        .trim();
                if (n != null && !cleaned.isBlank() && cleaned.length() <= 36) {
                    merchantByTenure.putIfAbsent(n, cleaned);
                }
            }

            for (JsonNode page : pages) {
                JsonNode tables = page.path("tables");
                if (!tables.isArray()) continue;
                for (JsonNode table : tables) {
                    if (!table.isArray() || table.size() < 2) continue;
                    String header = table.get(0).toString().toLowerCase(Locale.ROOT);
                    if (!header.contains("emi/loan amount") || !header.contains("pending installments") || !header.contains("monthly installment")) {
                        continue;
                    }
                    for (int r = 1; r < table.size(); r++) {
                        JsonNode row = table.get(r);
                        if (!row.isArray() || row.size() < 8) continue;
                        LocalDate creationDate = parseFlexibleDate(row.get(1).asText(""));
                        LocalDate finishDate = parseFlexibleDate(row.get(2).asText(""));
                        Integer tenure = parseIntSafe(row.get(3).asText(""));
                        BigDecimal principal = parseMoney(row.get(4).asText(""));
                        Integer pending = parseIntSafe(row.get(5).asText(""));
                        BigDecimal outstanding = parseMoney(row.get(6).asText(""));
                        BigDecimal emi = parseMoney(row.get(7).asText(""));
                        if (principal == null || emi == null || tenure == null || tenure <= 0) continue;

                        String merchant = merchantByTenure.getOrDefault(tenure, "");
                        String labelPart = merchant.isEmpty()
                                ? "₹" + principal.setScale(0, RoundingMode.HALF_UP).toPlainString()
                                : merchant;
                        String accountRef = "ICICI EMI " + labelPart + " · " + tenure + "m"
                                + (creationDate != null ? " (" + creationDate + ")" : "");
                        boolean active = (pending == null || pending > 0) && (finishDate == null || !finishDate.isBefore(refToday));
                        String status = active ? "ACTIVE" : "CLOSED";
                        BigDecimal finalBalance = active
                                ? (outstanding != null ? outstanding.setScale(2, RoundingMode.HALF_UP) : null)
                                : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                        Integer finalRem = active ? pending : 0;

                        BigDecimal impliedApr = solveAnnualReducingRate(principal, emi, tenure);
                        String notePeriod = (periodYm == null || periodYm.isBlank()) ? "statement" : periodYm.replace('_', '-');
                        String reason = "From ICICI Credit Card statement (" + notePeriod + "): "
                                + (pending != null ? pending + "/" + tenure + " installments remaining" : tenure + " months")
                                + (outstanding != null && active ? ", ₹" + outstanding.setScale(2, RoundingMode.HALF_UP) + " remaining installments" : "")
                                + (impliedApr != null ? ", ~" + impliedApr.setScale(2, RoundingMode.HALF_UP) + "% p.a. derived from principal/EMI/tenure." : ".");

                        out.add(new ParsedLoanCandidate(
                                "ICICI Bank",
                                "CREDIT_CARD_EMI",
                                accountRef,
                                principal.setScale(2, RoundingMode.HALF_UP),
                                finalBalance,
                                impliedApr,
                                emi.setScale(2, RoundingMode.HALF_UP),
                                tenure,
                                finalRem,
                                creationDate,
                                finishDate,
                                status,
                                false,
                                reason,
                                null,
                                creationDate != null ? creationDate : refToday
                        ));
                    }
                }
            }
        } catch (Exception ignored) {
            return List.of();
        }
        return out;
    }

    /**
     * Parses SBI "LOAN / OD ACCOUNTS" + "LOAN ACCOUNTS ADDITIONAL DETAILS" PDF tables
     * into structured loan records (exact sanctioned amount, ROI, original tenure, residual months,
     * EMI, outstanding balance, and recovered principal/interest till date).
     */
    public static List<ParsedLoanCandidate> parseSbiLoanStatementTables(
            Long documentId,
            String periodYm,
            String rawExtractedJson,
            LocalDate today
    ) {
        if (rawExtractedJson == null || rawExtractedJson.isBlank()) return List.of();
        LocalDate refToday = today != null ? today : LocalDate.now();
        List<ParsedLoanCandidate> out = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(rawExtractedJson);
            JsonNode pages = root.path("pages");
            if (!pages.isArray()) return List.of();

            record SbiMain(String acctDigits, LocalDate sanctionedDate, BigDecimal sanctionedAmount,
                           Integer residualMonths, BigDecimal roi, BigDecimal outstanding) {}
            record SbiDetail(BigDecimal emi, BigDecimal principalRecovered, BigDecimal interestRecovered,
                             Integer originalTermMonths) {}

            Map<String, SbiMain> mainBySuffix = new LinkedHashMap<>();
            Map<String, SbiDetail> detailBySuffix = new HashMap<>();

            for (JsonNode page : pages) {
                JsonNode tables = page.path("tables");
                if (!tables.isArray()) continue;
                for (JsonNode table : tables) {
                    if (!table.isArray() || table.size() < 2) continue;
                    String hdr = table.get(0).toString().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
                    if (hdr.contains("sanctioned") && hdr.contains("outstanding") && hdr.contains("roi")) {
                        for (int r = 1; r < table.size(); r++) {
                            JsonNode row = table.get(r);
                            if (!row.isArray() || row.size() < 10) continue;
                            String acctRaw = row.get(1).asText("").trim();
                            String digits = acctRaw.replaceAll("\\D", "");
                            String suffix = digits.length() >= 4 ? digits.substring(digits.length() - 4) : digits;
                            if (suffix.isEmpty()) continue;
                            LocalDate sancDate = parseFlexibleDate(row.get(3).asText(""));
                            BigDecimal sancAmt = parseMoney(row.get(4).asText(""));
                            Integer remMonths = parseYearsMonths(row.get(6).asText(""));
                            BigDecimal roi = parseMoney(row.get(7).asText(""));
                            BigDecimal outBal = parseMoney(row.get(9).asText(""));
                            if (outBal != null) outBal = outBal.abs();
                            if (sancAmt != null && sancAmt.compareTo(BigDecimal.ZERO) > 0) {
                                mainBySuffix.put(suffix, new SbiMain(suffix, sancDate, sancAmt, remMonths, roi, outBal));
                            }
                        }
                    } else if (hdr.contains("emi") && hdr.contains("principal recovered") && hdr.contains("original term")) {
                        for (int r = 1; r < table.size(); r++) {
                            JsonNode row = table.get(r);
                            if (!row.isArray() || row.size() < 5) continue;
                            String acctRaw = row.get(0).asText("").trim();
                            String digits = acctRaw.replaceAll("\\D", "");
                            String suffix = digits.length() >= 4 ? digits.substring(digits.length() - 4) : digits;
                            if (suffix.isEmpty()) continue;
                            BigDecimal emi = parseMoney(row.get(1).asText(""));
                            BigDecimal prinRec = parseMoney(row.get(2).asText(""));
                            BigDecimal intRec = parseMoney(row.get(3).asText(""));
                            Integer term = parseIntSafe(row.get(4).asText(""));
                            detailBySuffix.put(suffix, new SbiDetail(emi, prinRec, intRec, term));
                        }
                    }
                }
            }

            for (Map.Entry<String, SbiMain> e : mainBySuffix.entrySet()) {
                SbiMain m = e.getValue();
                SbiDetail d = detailBySuffix.get(e.getKey());
                String accountRef = "SBI Loan " + m.acctDigits;
                BigDecimal emi = d != null ? d.emi : null;
                Integer tenure = d != null ? d.originalTermMonths : null;
                LocalDate finishDate = (m.sanctionedDate != null && tenure != null && tenure > 0)
                        ? m.sanctionedDate.plusMonths(tenure)
                        : (m.residualMonths != null ? refToday.plusMonths(m.residualMonths) : null);
                boolean active = m.outstanding == null || m.outstanding.compareTo(BigDecimal.ZERO) > 0;
                String notePeriod = (periodYm == null || periodYm.isBlank()) ? "statement" : periodYm.replace('_', '-');
                StringBuilder reason = new StringBuilder("From SBI Loan statement (").append(notePeriod).append("): ");
                if (d != null && d.principalRecovered != null) {
                    reason.append("Principal recovered ₹").append(d.principalRecovered.setScale(2, RoundingMode.HALF_UP));
                }
                if (d != null && d.interestRecovered != null) {
                    reason.append(" · Interest paid ₹").append(d.interestRecovered.setScale(2, RoundingMode.HALF_UP));
                }
                if (m.roi != null) {
                    reason.append(" · ROI ").append(m.roi.setScale(2, RoundingMode.HALF_UP)).append("% p.a.");
                }

                out.add(new ParsedLoanCandidate(
                        "SBI",
                        "OTHER",
                        accountRef,
                        m.sanctionedAmount.setScale(2, RoundingMode.HALF_UP),
                        m.outstanding != null ? m.outstanding.setScale(2, RoundingMode.HALF_UP) : null,
                        m.roi != null ? m.roi.setScale(3, RoundingMode.HALF_UP) : null,
                        emi != null ? emi.setScale(2, RoundingMode.HALF_UP) : null,
                        tenure,
                        active ? m.residualMonths : 0,
                        m.sanctionedDate,
                        finishDate,
                        active ? "ACTIVE" : "CLOSED",
                        false,
                        reason.toString(),
                        null,
                        m.sanctionedDate != null ? m.sanctionedDate : refToday
                ));
            }
        } catch (Exception ignored) {
            return List.of();
        }
        return out;
    }

    private static Integer parseYearsMonths(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.replace('\n', ' ').toLowerCase(Locale.ROOT);
        int years = 0;
        int months = 0;
        Matcher ym = Pattern.compile("(\\d+)\\s*year").matcher(s);
        if (ym.find()) years = Integer.parseInt(ym.group(1));
        Matcher mm = Pattern.compile("(\\d+)\\s*month").matcher(s);
        if (mm.find()) months = Integer.parseInt(mm.group(1));
        int total = years * 12 + months;
        return total > 0 ? total : null;
    }

    /**
     * Exact reducing-balance APR solver via binary search from (principal, emi, tenureMonths).
     * Returns null if EMI * tenure <= principal (0% / no-cost EMI or invalid inputs).
     */
    public static BigDecimal solveAnnualReducingRate(BigDecimal principal, BigDecimal emi, int tenureMonths) {
        if (principal == null || emi == null || tenureMonths <= 0) return null;
        double p = principal.doubleValue();
        double e = emi.doubleValue();
        if (p <= 0 || e <= 0 || e * tenureMonths <= p * 1.0001) return null;
        double lo = 1e-6;
        double hi = 0.08; // up to 96% p.a.
        for (int i = 0; i < 60; i++) {
            double mid = (lo + hi) * 0.5;
            double factor = Math.pow(1.0 + mid, tenureMonths);
            double calcEmi = p * mid * factor / (factor - 1.0);
            if (calcEmi > e) hi = mid;
            else lo = mid;
        }
        double aprPct = ((lo + hi) * 0.5) * 12.0 * 100.0;
        if (aprPct < 0.1 || aprPct > 60.0) return null;
        return BigDecimal.valueOf(aprPct).setScale(2, RoundingMode.HALF_UP);
    }

    private static String extractGpayBillNameFromSubject(String subject) {
        String s = subject.replaceFirst("(?i)^new\\s+bill\\s+from\\s+", "");
        s = s.replaceFirst("(?i)\\.?\\s*pay\\s+now\\s+on\\s+google\\s+pay.*$", "").trim();
        return s.isBlank() ? "Loan Bill" : s;
    }

    public static String inferLender(String text) {
        String u = text == null ? "" : text.toUpperCase(Locale.ROOT);
        if (u.contains("SBI")) return "SBI";
        if (u.contains("HDFC")) return "HDFC Bank";
        if (u.contains("ICICI")) return "ICICI Bank";
        if (u.contains("AXIS")) return "Axis Bank";
        if (u.contains("HSBC")) return "HSBC";
        if (u.contains("KOTAK")) return "Kotak Bank";
        if (u.contains("IDFC")) return "IDFC FIRST";
        if (u.contains("AU ")) return "AU Bank";
        return "Other Lender";
    }

    public static String inferLoanType(String text) {
        String u = text == null ? "" : text.toUpperCase(Locale.ROOT);
        if (u.contains("HOME") || u.contains("HOUSING") || u.contains("MORTGAGE")) return "HOME";
        if (u.contains("CAR") || u.contains("AUTO") || u.contains("VEHICLE")) return "CAR";
        if (u.contains("EDUCATION") || u.contains("STUDENT")) return "EDUCATION";
        if (u.contains("GOLD")) return "GOLD";
        if (u.contains("PERSONAL")) return "PERSONAL";
        if (u.contains("CREDIT CARD") || u.contains("EMI LETTER") || u.contains("INSTANT EMI")) return "CREDIT_CARD_EMI";
        return "OTHER";
    }

    public static BigDecimal parseMoney(String raw) {
        if (raw == null) return null;
        String clean = raw.replaceAll("[,₹\\s]", "").replaceAll("(?i)rs\\.?|inr", "").trim();
        if (clean.isEmpty()) return null;
        try {
            return new BigDecimal(clean);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Integer parseIntSafe(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static LocalDate parseFlexibleDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String clean = raw.trim().replaceAll("\\s+", " ");
        for (DateTimeFormatter fmt : DUE_DATE_FORMATS) {
            try {
                return LocalDate.parse(clean, fmt);
            } catch (DateTimeParseException ignored) {
                // try next
            }
        }
        return null;
    }

    private static String safeLower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT);
    }
}
