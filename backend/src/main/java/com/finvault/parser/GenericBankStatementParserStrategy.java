package com.finvault.parser;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@Order(100)
public class GenericBankStatementParserStrategy implements StatementParserStrategy {

    private static final Pattern NON_BANK_DOC = Pattern.compile(
            "(?i)(INDSTOCKS PRIVATE LIMITED|BILL OF SUPPLY|Stock Brokers are required|NSE/INSP|CONSOLIDATED ACCOUNT STATEMENT|Key Fact Statement|quarter 1 fy|performance of the bank|Non Transferable Statement|\\(Non-Transferable\\)|NAV Dt:|Gross Lateral Shift|Folio No\\s*:|TAX INVOICE|TERMS AND CONDITIONS FOR ONLINE BOND|unable to process your credit card application)"
    );
    private static final Pattern BANK_STMT_MARKER = Pattern.compile(
            "(?i)(STATEMENT OF ACCOUNT|ACCOUNT STATEMENT|OPENING BALANCE|CLOSING BALANCE|WITHDRAWALS|DEPOSITS|STATEMENT OF TRANSACTIONS|SUMMARY OF YOUR RELATIONSHIP|Portfolio Summary as on|Available Balance)"
    );

    private static final Pattern BF_LINE = Pattern.compile(
            "(?i)(?:B/F|Opening\\s+Balance)\\s+([0-9,]+\\.\\d{2})$"
    );

    private static final Pattern NO_DESC_BANK_LINE = Pattern.compile(
            "^(\\d{2}[/-]\\d{2}[/-]\\d{2,4})\\s+(?:(DR|CR)\\s+)?([0-9,]+\\.\\d{2})(?:\\s+(DR|CR))?(?:\\s+([0-9,]+\\.\\d{2}))?$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern WITH_DESC_BANK_LINE = Pattern.compile(
            "^(\\d{2}[/-]\\d{2}[/-]\\d{2,4})\\s+(.+?)\\s+(?:(DR|CR)\\s+)?([0-9,]+\\.\\d{2})(?:\\s+(DR|CR))?(?:\\s+([0-9,]+\\.\\d{2}))?$",
            Pattern.CASE_INSENSITIVE
    );

    @Override
    public boolean supports(String bankCode, String productType) {
        return true;
    }

    @Override
    public ParsedStatement parse(
            Map<String, Object> rawExtractedJson,
            String bankName,
            String productName,
            String periodYm
    ) {
        String text = ParserSupport.joinPagesText(rawExtractedJson);
        String upperText = text.toUpperCase();
        boolean isConfirmedBankSummary = upperText.contains("SUMMARY OF YOUR RELATIONSHIP WITH US")
                || upperText.contains("STATEMENT OF TRANSACTIONS")
                || upperText.contains("SAVINGS A/C")
                || upperText.contains("AVAILABLE BALANCE")
                || upperText.contains("PORTFOLIO SUMMARY AS ON");
        if ((!isConfirmedBankSummary && NON_BANK_DOC.matcher(text).find()) || !BANK_STMT_MARKER.matcher(text).find()) {
            return new ParsedStatement(bankName, productName, periodYm, List.of(), null, List.of());
        }

        List<ParsedTransaction> txns = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");
        BigDecimal prevBalance = null;
        String pendingNarration = "";

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            Matcher bf = BF_LINE.matcher(line);
            if (bf.find()) {
                prevBalance = ParserSupport.parseAmount(bf.group(1));
                pendingNarration = "";
                continue;
            }

            Matcher noDesc = NO_DESC_BANK_LINE.matcher(line);
            Matcher withDesc = !noDesc.matches() ? WITH_DESC_BANK_LINE.matcher(line) : null;
            if (noDesc.matches() || (withDesc != null && withDesc.matches())) {
                LocalDate date;
                String inlineDesc;
                String dir;
                BigDecimal amount;
                BigDecimal newBalance;
                if (noDesc.matches()) {
                    date = ParserSupport.parseFlexibleDate(noDesc.group(1));
                    inlineDesc = "";
                    dir = noDesc.group(2) != null ? noDesc.group(2) : noDesc.group(4);
                    amount = ParserSupport.parseAmount(noDesc.group(3));
                    newBalance = noDesc.group(5) != null ? ParserSupport.parseAmount(noDesc.group(5)) : null;
                } else {
                    date = ParserSupport.parseFlexibleDate(withDesc.group(1));
                    inlineDesc = withDesc.group(2).trim();
                    dir = withDesc.group(3) != null ? withDesc.group(3) : withDesc.group(5);
                    amount = ParserSupport.parseAmount(withDesc.group(4));
                    newBalance = withDesc.group(6) != null ? ParserSupport.parseAmount(withDesc.group(6)) : null;
                }
                if (date == null || amount == null) continue;

                String desc = !inlineDesc.isBlank() ? inlineDesc : pendingNarration;
                if (desc.isBlank()) desc = "Bank Transaction";
                pendingNarration = "";

                String type;
                if (dir != null) {
                    type = dir.equalsIgnoreCase("CR") ? "CREDIT" : "DEBIT";
                } else if (prevBalance != null && newBalance != null) {
                    type = newBalance.compareTo(prevBalance) > 0 ? "CREDIT" : "DEBIT";
                } else {
                    String upper = desc.toUpperCase();
                    type = (upper.contains("NEFT CR") || upper.contains("IMPS CR") || upper.contains("SALARY")
                            || upper.contains("INTEREST") || upper.contains("REDEMPTION") || upper.contains("REFUND"))
                            ? "CREDIT" : "DEBIT";
                }

                if (newBalance != null) {
                    prevBalance = newBalance;
                }
                txns.add(new ParsedTransaction(date, cleanMerchant(desc), desc, amount, type));
            } else if (!line.startsWith("DATE ") && !line.startsWith("Page ") && !line.matches("^[0-9a-fA-F]{4,}$")) {
                if (line.length() >= 3 && line.length() <= 90 && !line.toUpperCase().startsWith("STATEMENT ")) {
                    pendingNarration = line;
                }
            }
        }

        List<ParsedHolding> holdings = extractBalances(text, bankName);
        return new ParsedStatement(bankName, productName, periodYm, txns, null, holdings);
    }

    private List<ParsedHolding> extractBalances(String text, String fallbackBank) {
        List<ParsedHolding> out = new ArrayList<>();

        // 1. IDFC FIRST Statement: Savings account only (never create consolidated FD/RD summary rows)
        if (text.contains("SUMMARY OF YOUR RELATIONSHIP WITH US")) {
            Matcher acRefMatcher = Pattern.compile("SAVINGS\\s+ACCOUNT\\s+DETAILS\\s+FOR\\s+A/C\\s*:\\s*(\\d+)", Pattern.CASE_INSENSITIVE).matcher(text);
            String acRef = acRefMatcher.find() ? acRefMatcher.group(1) : "IDFC_MAIN";

            BigDecimal sav = ParserSupport.findLabeledAmount(text, Pattern.compile("(?i)Savings\\s+INR\\s+([0-9,]+\\.\\d{2})\\s+CR"));
            if (sav != null) {
                out.add(new ParsedHolding("BANK", "IDFC FIRST Bank", "Savings Account", acRef, sav, sav));
            }
            // Extract individual FD / RD accounts if the statement lists per-deposit account numbers and balances
            Matcher individualDeposit = Pattern.compile(
                    "(?i)(Fixed\\s+Deposit|Recurring\\s+Deposit)\\s+(?:A/c|Account|No\\.?)\\s*[:#-]?\\s*([A-Z0-9*X]{6,20}).{0,40}?(?:INR|Rs\\.?|₹)\\s*([0-9,]+\\.\\d{2})"
            ).matcher(text);
            while (individualDeposit.find()) {
                String kind = individualDeposit.group(1).toLowerCase().contains("recurring") ? "RD" : "FD";
                String ref = individualDeposit.group(2).trim();
                BigDecimal val = ParserSupport.parseAmount(individualDeposit.group(3));
                if (val != null && val.compareTo(BigDecimal.ZERO) > 0) {
                    String label = (kind.equals("RD") ? "Recurring Deposit " : "Fixed Deposit ") + ref;
                    out.add(new ParsedHolding(kind, "IDFC FIRST Bank", label, ref, val, val));
                }
            }
            return out;
        }

        // 2. ICICI Bank Savings Statement: "Savings A/c XXXXXXXX9001 3,703.56 Registered"
        Matcher icici = Pattern.compile("(?i)Savings\\s+A/c\\s+(X+\\d{4})\\s+([0-9,]+\\.\\d{2})").matcher(text);
        if (icici.find()) {
            BigDecimal bal = ParserSupport.parseAmount(icici.group(2));
            if (bal != null) {
                out.add(new ParsedHolding("BANK", "ICICI Bank", "ICICI Savings " + icici.group(1), icici.group(1), bal, bal));
            }
            return out;
        }

        // 3. Bank of Maharashtra: "Account No 60180000001 ... Available Balance 3,331.42"
        Matcher bom = Pattern.compile("(?is)Account\\s+No\\s+(\\d{6,14}).*?Available\\s+Balance\\s+([0-9,]+\\.\\d{2})").matcher(text);
        if (bom.find()) {
            BigDecimal bal = ParserSupport.parseAmount(bom.group(2));
            if (bal != null) {
                String acct = bom.group(1);
                String masked = "XXXX" + acct.substring(Math.max(0, acct.length() - 4));
                out.add(new ParsedHolding("BANK", "Bank of Maharashtra", "Savings Account " + masked, acct, bal, bal));
            }
            return out;
        }

        // 4. AU Digital Saving Account: "Savings Account(s)\n`0.15\n...\nAU Digital Saving Account"
        Matcher au = Pattern.compile("(?is)Savings\\s+Account\\(s\\)\\s*\\r?\\n\\s*[`₹]?([0-9,]+\\.\\d{2}).*?\\((X+\\d{3,4})\\).*?AU\\s+Digital\\s+Saving").matcher(text);
        if (au.find()) {
            BigDecimal bal = ParserSupport.parseAmount(au.group(1));
            if (bal != null) {
                out.add(new ParsedHolding("BANK", "AU Small Finance Bank", "AU Digital Saving " + au.group(2), au.group(2), bal, bal));
            }
            return out;
        }

        // 5. DCB Bank NIYOX
        Matcher dcb = Pattern.compile("(?is)NIYOX\\s*-\\s*INR\\s+(048X+\\d{4}).*?Closing\\s+Balance\\s+([0-9,]*\\.\\d{2}|NIL)").matcher(text);
        if (dcb.find()) {
            BigDecimal bal = "NIL".equalsIgnoreCase(dcb.group(2)) ? BigDecimal.ZERO : ParserSupport.parseAmount(dcb.group(2));
            if (bal != null) {
                out.add(new ParsedHolding("BANK", "DCB Bank", "DCB Niyox " + dcb.group(1), dcb.group(1), bal, bal));
            }
            return out;
        }

        // 6. SBM / STCB Savings Account
        Matcher sbm = Pattern.compile("(?is)IFSC\\s+Code\\s*:\\s*STCB0000065.*?Savings\\s+Account\\s+Balance:\\s*₹?([0-9,]*\\.\\d{2})").matcher(text);
        if (sbm.find()) {
            String raw = sbm.group(1).startsWith(".") ? "0" + sbm.group(1) : sbm.group(1);
            BigDecimal bal = ParserSupport.parseAmount(raw);
            if (bal != null) {
                out.add(new ParsedHolding("BANK", "SBM Bank", "SBM Savings Account", "STCB_SAVINGS", bal, bal));
            }
        }
        return out;
    }

    private String cleanMerchant(String desc) {
        if (desc.startsWith("UPI/")) {
            String[] parts = desc.split("/");
            if (parts.length >= 2 && !parts[1].isBlank()) {
                return "UPI: " + parts[1].trim();
            }
        }
        return desc.length() > 80 ? desc.substring(0, 80) : desc;
    }
}
