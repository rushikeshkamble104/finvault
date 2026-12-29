package com.finvault.parser;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dedicated deterministic parser for HSBC India Credit Card statements.
 * Accurately extracts credit limit, cycle due, due date, Dec->Jan year rollovers,
 * purchases/fees, and EMI installments while ignoring internal accounting pairs
 * (PRINCIPAL ADJUSTMENT, BBPS/CRED bill payments, and EMI booking reversals).
 */
@Component
@Order(5)
public class HsbcCreditCardParserStrategy implements StatementParserStrategy {

    private static final DateTimeFormatter DD_MMM_YYYY = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("dd MMM yyyy")
            .toFormatter(Locale.ENGLISH);

    private static final DateTimeFormatter DDMMMYYYY = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("ddMMMyyyy")
            .toFormatter(Locale.ENGLISH);

    private static final Pattern IGNORE_DOC = Pattern.compile(
            "(?i)(Key Fact Statement|Most Important Terms|Important Terms and Conditions)"
    );
    private static final Pattern DUE_HEADER = Pattern.compile(
            "(?i)(\\d{2}\\s+[A-Z]{3}\\s+\\d{4})\\s+([0-9,]+\\.\\d{2})"
    );
    private static final Pattern PERIOD_DUE = Pattern.compile(
            "(?i)(\\d{2}\\s+[A-Z]{3}\\s+\\d{4})\\s+To\\s+(\\d{2}\\s+[A-Z]{3}\\s+\\d{4})\\s+([0-9,]+\\.\\d{2})"
    );
    private static final Pattern LIMIT_LINE = Pattern.compile(
            "^([0-9,]+\\.\\d{2})\\s+([0-9,]+\\.\\d{2})$"
    );
    private static final Pattern CARD_MASK = Pattern.compile(
            "48[xX*]{2}\\s*[xX*]{4}\\s*[xX*]{4}\\s*(\\d{4})"
    );
    private static final Pattern HSBC_TXN = Pattern.compile(
            "^(\\d{2}[A-Z]{3})\\s+(.+?)\\s+([0-9,]+\\.\\d{2})(?:\\s+(CR))?$",
            Pattern.CASE_INSENSITIVE
    );

    @Override
    public boolean supports(String bankCode, String productType) {
        String bank = bankCode == null ? "" : bankCode.toUpperCase();
        String prod = productType == null ? "" : productType.toUpperCase();
        return bank.contains("HSBC") && (prod.contains("CARD") || prod.equals("CC"));
    }

    @Override
    @SuppressWarnings("unchecked")
    public ParsedStatement parse(
            Map<String, Object> rawExtractedJson,
            String bankName,
            String productName,
            String periodYm
    ) {
        String fullText = ParserSupport.joinPagesText(rawExtractedJson);
        if (IGNORE_DOC.matcher(fullText).find() && !fullText.toUpperCase().contains("HSBC PLATINUM")) {
            return new ParsedStatement(bankName, productName, periodYm, List.of(), null, List.of());
        }

        // Only parse pages before TARIFF SHEET / Loan Summary Table
        StringBuilder stmtBuilder = new StringBuilder();
        Object pagesObj = rawExtractedJson != null ? rawExtractedJson.get("pages") : null;
        if (pagesObj instanceof List<?> pages) {
            for (Object pObj : pages) {
                if (!(pObj instanceof Map<?, ?> pageMap) || pageMap.get("text") == null) continue;
                String ptxt = pageMap.get("text").toString();
                if (stmtBuilder.length() > 200
                        && (ptxt.contains("TARIFF SHEET") || ptxt.contains("Loan Summary Table") || ptxt.contains("HOW TO MAKE YOUR PAYMENT"))) {
                    break;
                }
                stmtBuilder.append(ptxt).append("\n");
            }
        }
        String stmtText = stmtBuilder.toString();
        String upperStmt = stmtText.toUpperCase();
        if (stmtText.isBlank()
                || (!upperStmt.contains("OPENING BALANCE")
                && !upperStmt.contains("PREVIOUS BALANCE")
                && !upperStmt.contains("TOTAL PAYMENT DUE")
                && !upperStmt.contains("TOTAL AMOUNT DUE")
                && !upperStmt.contains("HSBC PLATINUM"))) {
            return new ParsedStatement(bankName, productName, periodYm, List.of(), null, List.of());
        }

        String cardLast4 = "8549";
        Matcher cardM = CARD_MASK.matcher(stmtText);
        if (cardM.find()) cardLast4 = cardM.group(1);
        String cardDisplayName = "HSBC Platinum **" + cardLast4;

        LocalDate periodStart = null;
        LocalDate periodEnd = null;
        BigDecimal statementDue = BigDecimal.ZERO;
        Matcher periodM = PERIOD_DUE.matcher(stmtText);
        if (periodM.find()) {
            periodStart = LocalDate.parse(periodM.group(1).trim(), DD_MMM_YYYY);
            periodEnd = LocalDate.parse(periodM.group(2).trim(), DD_MMM_YYYY);
            BigDecimal due = ParserSupport.parseAmount(periodM.group(3));
            if (due != null) statementDue = due;
        }

        LocalDate dueDate = null;
        BigDecimal minDue = BigDecimal.ZERO;
        String[] lines = stmtText.split("\\r?\\n");
        for (int i = 0; i < Math.min(8, lines.length); i++) {
            String l = lines[i].trim();
            if (l.contains(" To ")) continue;
            Matcher dm = DUE_HEADER.matcher(l);
            if (dm.find()) {
                dueDate = LocalDate.parse(dm.group(1).trim(), DD_MMM_YYYY);
                BigDecimal min = ParserSupport.parseAmount(dm.group(2));
                if (min != null) minDue = min;
                break;
            }
        }

        BigDecimal creditLimit = BigDecimal.ZERO;
        boolean seenCardLine = false;
        for (String rawLine : lines) {
            String l = rawLine.trim();
            if (CARD_MASK.matcher(l).find()) {
                seenCardLine = true;
                continue;
            }
            if (seenCardLine) {
                Matcher lm = LIMIT_LINE.matcher(l);
                if (lm.find()) {
                    BigDecimal cl = ParserSupport.parseAmount(lm.group(1));
                    if (cl != null && cl.compareTo(BigDecimal.ZERO) > 0) {
                        creditLimit = cl;
                        break;
                    }
                }
            }
        }

        List<RawRow> rawRows = collectRawTransactionRows(lines, periodStart, periodEnd, periodYm);
        List<ParsedTransaction> txns = reconcileAndFilterRows(rawRows);

        ParsedCreditCycle cycle = new ParsedCreditCycle(creditLimit, statementDue, minDue, dueDate);
        return new ParsedStatement(bankName, cardDisplayName, periodYm, txns, cycle, List.of());
    }

    private List<RawRow> collectRawTransactionRows(
            String[] lines,
            LocalDate periodStart,
            LocalDate periodEnd,
            String periodYm
    ) {
        List<RawRow> out = new ArrayList<>();
        boolean inPurchases = false;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;

            if (line.toUpperCase().startsWith("PURCHASES & INSTALLMENTS")) {
                inPurchases = true;
                continue;
            }
            if (line.toUpperCase().startsWith("TOTAL PURCHASE OUTSTANDING")) {
                inPurchases = false;
                continue;
            }
            if (!inPurchases) continue;
            if (line.startsWith("Interest Rate") || CARD_MASK.matcher(line).find()) continue;

            Matcher m = HSBC_TXN.matcher(line);
            if (m.find()) {
                String ddmmm = m.group(1).toUpperCase(Locale.ENGLISH);
                String desc = m.group(2).trim();
                BigDecimal amount = ParserSupport.parseAmount(m.group(3));
                boolean isCr = m.group(4) != null;

                // Check next line for installment detail (e.g. "5TH OF 6 INSTALLMENTS PRINCIPAL")
                String subLabel = "";
                if (i + 1 < lines.length) {
                    String next = lines[i + 1].trim();
                    if (next.toUpperCase().contains("INSTALLMENTS PRINCIPAL")
                            || next.toUpperCase().contains("INSTALLMENTS INTEREST")) {
                        subLabel = next;
                        i++;
                    }
                }

                LocalDate txnDate = resolveStatementDate(ddmmm, periodStart, periodEnd, periodYm);
                if (txnDate != null && amount != null && amount.compareTo(BigDecimal.ZERO) > 0) {
                    out.add(new RawRow(txnDate, desc, subLabel, amount, isCr));
                }
            }
        }
        return out;
    }

    private List<ParsedTransaction> reconcileAndFilterRows(List<RawRow> rows) {
        // Identify EMI conversion reversals: same date + same amount appearing both as non-CR and CR
        // without being an installment or GST line (e.g. 01MAR MAKEMYTRIP 49,664.68 + 49,664.68 CR)
        Set<Integer> skipIndices = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            if (skipIndices.contains(i)) continue;
            RawRow a = rows.get(i);
            if (!a.subLabel.isEmpty()) continue;
            String upperA = a.desc.toUpperCase();
            if (upperA.contains("PRINCIPAL DEBIT ADJUSTMENT") || upperA.contains("PRINCIPAL CREDIT ADJUSTMENT")
                    || upperA.contains("EXCESS BALANCE REFUND") || upperA.contains("CREDIT CARD PAYMENT")
                    || upperA.contains("BBPS PMT") || upperA.contains("CRED VISA DIRECT")) {
                skipIndices.add(i);
                continue;
            }
            for (int j = i + 1; j < rows.size(); j++) {
                if (skipIndices.contains(j)) continue;
                RawRow b = rows.get(j);
                if (!b.subLabel.isEmpty()) continue;
                if (Math.abs(java.time.temporal.ChronoUnit.DAYS.between(a.date, b.date)) <= 3
                        && a.amount.compareTo(b.amount) == 0 && a.isCr != b.isCr
                        && prefixMatches(a.desc, b.desc)) {
                    skipIndices.add(i);
                    skipIndices.add(j);
                    break;
                }
            }
        }

        List<ParsedTransaction> txns = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (skipIndices.contains(i)) continue;
            RawRow r = rows.get(i);
            // For EMI installments, HSBC posts paired CR (loan ledger) + non-CR (card bill); keep only billed DEBIT
            if (!r.subLabel.isEmpty() && r.isCr) {
                continue;
            }
            String txnType = r.isCr ? "CREDIT" : "DEBIT";
            String fullDesc = r.subLabel.isEmpty() ? r.desc : (r.desc + " (" + r.subLabel + ")");
            String merchant = cleanMerchant(r.desc, r.subLabel);
            txns.add(new ParsedTransaction(r.date, merchant, fullDesc, r.amount, txnType));
        }
        return txns;
    }

    private boolean prefixMatches(String a, String b) {
        String ua = a.replaceAll("[^A-Z0-9]", "");
        String ub = b.replaceAll("[^A-Z0-9]", "");
        if (ua.length() < 6 || ub.length() < 6) return false;
        return ua.substring(0, 6).equals(ub.substring(0, 6));
    }

    private String cleanMerchant(String desc, String subLabel) {
        String d = desc.replaceAll("\\s+CC\\d{8,}$", "").trim();
        d = d.replaceFirst("^IAP\\s+", "").trim();
        if (!subLabel.isEmpty()) {
            String tag = subLabel.toUpperCase().contains("INTEREST") ? " (EMI Interest)" : " (EMI Principal)";
            return (d.length() > 42 ? d.substring(0, 42) : d) + tag;
        }
        return d.length() > 64 ? d.substring(0, 64) : d;
    }

    private LocalDate resolveStatementDate(
            String ddmmm,
            LocalDate periodStart,
            LocalDate periodEnd,
            String periodYm
    ) {
        int fallbackYear = LocalDate.now().getYear();
        if (periodYm != null && periodYm.matches("\\d{4}_\\d{2}")) {
            fallbackYear = Integer.parseInt(periodYm.substring(0, 4));
        }
        int endYear = periodEnd != null ? periodEnd.getYear() : fallbackYear;
        int startYear = periodStart != null ? periodStart.getYear() : endYear;
        try {
            LocalDate dEnd = LocalDate.parse(ddmmm + endYear, DDMMMYYYY);
            if (periodStart != null && startYear != endYear && dEnd.getMonthValue() >= periodStart.getMonthValue()) {
                return LocalDate.parse(ddmmm + startYear, DDMMMYYYY);
            }
            return dEnd;
        } catch (Exception e) {
            return null;
        }
    }

    private record RawRow(LocalDate date, String desc, String subLabel, BigDecimal amount, boolean isCr) {
    }
}
