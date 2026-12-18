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

/**
 * Dedicated deterministic parser for SBI e-Account Statements.
 * Separates Savings Account cashflows & closing balance from DL/TL Loan ledger pages
 * so loan principal balances are never misread as transaction debits.
 */
@Component
@Order(5)
public class SbiBankStatementParserStrategy implements StatementParserStrategy {

    private static final Pattern SAVING_BAL_PAGE2 = Pattern.compile(
            "(?i)(X+\\d{4})\\s+OPEN\\s+INR\\s+([0-9,]+\\.\\d{2})\\s+[0-9,]+\\.\\d{2}\\s+([0-9,]+\\.\\d{2})\\s+([0-9,]+\\.\\d{2})"
    );
    private static final Pattern SAVING_ACCOUNT_HDR = Pattern.compile(
            "(?is)SAVING\\s+ACCOUNT\\s+(X+\\d{4}).*?Available\\s+Balance\\s+([0-9,]+\\.\\d{2})(?:.*?Multi-Option\\s+Deposit\\s+Balance\\s+([0-9,]+\\.\\d{2}))?"
    );
    private static final Pattern OPENING_BAL = Pattern.compile(
            "(?i)on\\s+\\d{2}-\\d{2}-\\d{2}:\\s*([0-9,]+\\.\\d{2})"
    );
    private static final Pattern CLOSING_BAL = Pattern.compile(
            "(?i)Closing\\s+Balance\\s+on\\s+\\d{2}-\\d{2}-\\d{2}:\\s*([0-9,]+\\.\\d{2})"
    );
    private static final Pattern SBI_TXN_ROW = Pattern.compile(
            "^(\\d{2}-\\d{2}-\\d{2})\\s+(.*?)\\s+([0-9,]+\\.\\d{2}|-|0)\\s+([0-9,]+\\.\\d{2}|-|0)\\s+([0-9,]+\\.\\d{2})$"
    );

    @Override
    public boolean supports(String bankCode, String productType) {
        String bank = bankCode == null ? "" : bankCode.toUpperCase();
        String prod = productType == null ? "" : productType.toUpperCase();
        return bank.contains("SBI") && !prod.contains("CARD") && !prod.contains("CAS");
    }

    @Override
    public ParsedStatement parse(
            Map<String, Object> rawExtractedJson,
            String bankName,
            String productName,
            String periodYm
    ) {
        String fullText = ParserSupport.joinPagesText(rawExtractedJson);
        List<ParsedHolding> holdings = extractHoldings(fullText);
        List<ParsedTransaction> txns = extractSavingsTransactions(rawExtractedJson);
        return new ParsedStatement(bankName, productName, periodYm, txns, null, holdings);
    }

    private List<ParsedHolding> extractHoldings(String text) {
        List<ParsedHolding> holdings = new ArrayList<>();
        String acctRef = null;
        BigDecimal availBal = null;
        BigDecimal modBal = null;

        Matcher mPage4 = SAVING_ACCOUNT_HDR.matcher(text);
        if (mPage4.find()) {
            acctRef = mPage4.group(1);
            availBal = ParserSupport.parseAmount(mPage4.group(2));
            if (mPage4.group(3) != null) {
                modBal = ParserSupport.parseAmount(mPage4.group(3));
            }
        }
        if (availBal == null) {
            Matcher mPage2 = SAVING_BAL_PAGE2.matcher(text);
            if (mPage2.find()) {
                acctRef = mPage2.group(1);
                modBal = ParserSupport.parseAmount(mPage2.group(3));
                availBal = ParserSupport.parseAmount(mPage2.group(4));
            }
        }
        if (availBal == null) {
            Matcher mClose = CLOSING_BAL.matcher(text);
            if (mClose.find()) {
                availBal = ParserSupport.parseAmount(mClose.group(1));
            }
        }

        if (availBal != null && availBal.compareTo(BigDecimal.ZERO) >= 0) {
            String ref = acctRef != null ? acctRef : "SBI_SAVINGS";
            holdings.add(new ParsedHolding(
                    "BANK",
                    "SBI",
                    "SBI Savings " + ref,
                    ref,
                    availBal,
                    availBal
            ));
        }
        if (modBal != null && modBal.compareTo(BigDecimal.ZERO) > 0) {
            String ref = (acctRef != null ? acctRef : "SBI") + "_MOD";
            holdings.add(new ParsedHolding(
                    "FD",
                    "SBI",
                    "SBI Multi-Option Deposit " + ref,
                    ref,
                    modBal,
                    modBal
            ));
        }
        return holdings;
    }

    @SuppressWarnings("unchecked")
    private List<ParsedTransaction> extractSavingsTransactions(Map<String, Object> rawExtractedJson) {
        List<ParsedTransaction> txns = new ArrayList<>();
        Object pagesObj = rawExtractedJson != null ? rawExtractedJson.get("pages") : null;
        if (!(pagesObj instanceof List<?> pages)) {
            return txns;
        }

        for (Object pObj : pages) {
            if (!(pObj instanceof Map<?, ?> pageMap)) continue;
            Object txtObj = pageMap.get("text");
            if (txtObj == null) continue;
            String pageText = txtObj.toString();

            // Skip page 1-3 summary/loan tables & page 5 DL/TL loan ledger
            if (!pageText.contains("TRANSACTION OVERVIEW")) continue;
            if (pageText.contains("DL/TL ACCOUNT")) continue;

            BigDecimal prevBalance = null;
            List<String> pendingDesc = new ArrayList<>();
            boolean inTable = false;

            for (String rawLine : pageText.split("\\r?\\n")) {
                String line = rawLine.trim();
                if (line.isEmpty()) continue;

                if (line.startsWith("Date Transaction Reference")) {
                    inTable = true;
                    pendingDesc.clear();
                    continue;
                }
                if (!inTable) continue;

                Matcher openM = OPENING_BAL.matcher(line);
                if (openM.find() && (line.toLowerCase().contains("null") || line.toLowerCase().contains("opening") || line.toLowerCase().contains("oupllening"))) {
                    prevBalance = ParserSupport.parseAmount(openM.group(1));
                    pendingDesc.clear();
                    continue;
                }
                if (CLOSING_BAL.matcher(line).find() || line.startsWith("*All dates") || line.startsWith("Visithttps")) {
                    break;
                }

                Matcher rowM = SBI_TXN_ROW.matcher(line);
                if (rowM.find()) {
                    LocalDate date = ParserSupport.parseFlexibleDate(rowM.group(1));
                    String inlineDesc = rowM.group(2).trim();
                    BigDecimal creditCol = parseColAmount(rowM.group(3));
                    BigDecimal debitCol = parseColAmount(rowM.group(4));
                    BigDecimal rowBalance = ParserSupport.parseAmount(rowM.group(5));

                    String fullDesc = buildDescription(pendingDesc, inlineDesc);
                    pendingDesc.clear();

                    if (date == null || rowBalance == null) continue;

                    BigDecimal amount = null;
                    String txnType = null;

                    if (creditCol != null && creditCol.compareTo(BigDecimal.ZERO) > 0
                            && (debitCol == null || debitCol.compareTo(BigDecimal.ZERO) == 0)) {
                        amount = creditCol;
                        txnType = "CREDIT";
                    } else if (debitCol != null && debitCol.compareTo(BigDecimal.ZERO) > 0
                            && (creditCol == null || creditCol.compareTo(BigDecimal.ZERO) == 0)) {
                        amount = debitCol;
                        txnType = "DEBIT";
                    } else if (prevBalance != null) {
                        BigDecimal delta = rowBalance.subtract(prevBalance);
                        if (delta.compareTo(BigDecimal.ZERO) > 0) {
                            amount = delta;
                            txnType = "CREDIT";
                        } else if (delta.compareTo(BigDecimal.ZERO) < 0) {
                            amount = delta.abs();
                            txnType = "DEBIT";
                        }
                    }

                    prevBalance = rowBalance;
                    if (amount != null && amount.compareTo(BigDecimal.ZERO) > 0 && txnType != null) {
                        txns.add(new ParsedTransaction(date, normalizeMerchant(fullDesc), fullDesc, amount, txnType));
                    }
                } else {
                    pendingDesc.add(line);
                }
            }
        }
        return txns;
    }

    private BigDecimal parseColAmount(String token) {
        if (token == null) return null;
        String t = token.trim();
        if (t.isEmpty() || t.equals("-") || t.equals("0")) return BigDecimal.ZERO;
        return ParserSupport.parseAmount(t);
    }

    private String buildDescription(List<String> pendingLines, String inlineDesc) {
        List<String> parts = new ArrayList<>();
        for (String p : pendingLines) {
            String cleaned = p.trim();
            if (!cleaned.isEmpty() && !cleaned.equals("-")) parts.add(cleaned);
        }
        String inline = inlineDesc == null ? "" : inlineDesc.replaceAll("^-\\s*|\\s*-$", "").trim();
        if (!inline.isEmpty() && !inline.equals("-")) parts.add(inline);
        String joined = String.join(" ", parts).replaceAll("\\s+", " ").trim();
        return joined.isEmpty() ? "SBI Savings Transaction" : joined;
    }

    private String normalizeMerchant(String desc) {
        if (desc == null || desc.isBlank()) return "SBI Transaction";
        String upper = desc.toUpperCase();
        if (upper.startsWith("UPI/CR/") || upper.startsWith("UPI/DR/")) {
            String[] segs = desc.split("/");
            if (segs.length >= 4 && !segs[3].isBlank()) {
                return "UPI: " + segs[3].trim();
            }
        }
        if (upper.contains("DIRECT DR")) return "SBI Direct Debit / EMI";
        if (upper.contains("INTEREST CREDIT")) return "SBI Savings Interest";
        if (upper.contains("STAMP DUTY")) return "Stamp Duty / Charges";
        return desc.length() > 64 ? desc.substring(0, 64) : desc;
    }
}
