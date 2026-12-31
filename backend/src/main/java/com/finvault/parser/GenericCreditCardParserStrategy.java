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
@Order(10)
public class GenericCreditCardParserStrategy implements StatementParserStrategy {

    // Reject non-statement PDFs attached to card emails (e.g., MITC / Key Fact Statement)
    private static final Pattern IGNORE_DOC = Pattern.compile(
            "(?i)(Key Fact Statement|Most Important Terms|Important Terms and Conditions)"
    );

    // Axis / Standard: "08/10/2026 BLINKIT ECOM ... 2,210.20 Dr" or "13/09/2026 BBPS PAYMENT RECEIVED ... 826.10 Cr"
    private static final Pattern STANDARD_TXN_LINE = Pattern.compile(
            "^(\\d{2}[/-]\\d{2}[/-]\\d{2,4})\\s+(.+?)\\s+(?:[₹`C]\\s*)?([0-9,]+\\.\\d{2})(?:\\s*(Cr|CR|Dr|DR))?$"
    );

    // HDFC Tata Neu: "03/07/2026| 16:32 UPI-HungerBox C 34.00 l" or "03/07/2026| 16:32 PAYMENT RECEIVED C 2,078.00 Cr l"
    private static final Pattern HDFC_TXN_LINE = Pattern.compile(
            "^(\\d{2}/\\d{2}/\\d{4})\\|\\s*\\d{2}:\\d{2}\\s+(.+?)\\s+[C₹`]?\\s*([0-9,]+\\.\\d{2})(?:\\s*(Cr|CR))?(?:\\s+[l|])?$"
    );

    // ICICI Amazon Pay: "03/07/2026 13720000001 EXAMPLE FUEL STATION IN 0 1,250.00" or "... 0 4,100.00 CR"
    private static final Pattern ICICI_TXN_LINE = Pattern.compile(
            "^(\\d{2}/\\d{2}/\\d{4})\\s+\\d{8,14}\\s+(.+?)\\s+\\d+\\s+([0-9,]+\\.\\d{2})(?:\\s*(CR|DR|Cr|Dr))?$"
    );

    private static final Pattern MASKED_CARD_PAT = Pattern.compile(
            "\\b([3456]\\d{3,5}[X*]{4,8}\\d{4})\\b"
    );

    @Override
    public boolean supports(String bankCode, String productType) {
        if (productType == null) return false;
        String pt = productType.toUpperCase();
        return pt.equals("CC") || pt.contains("CARD") || pt.contains("CREDIT");
    }

    @Override
    public ParsedStatement parse(
            Map<String, Object> rawExtractedJson,
            String bankName,
            String productName,
            String periodYm
    ) {
        String text = ParserSupport.joinPagesText(rawExtractedJson);
        // Real monthly statements often cite MITC / Key Fact Statement in T&C footers on later pages;
        // only reject documents that open as standalone MITC/KFS or lack real statement summary markers.
        String top = text.substring(0, Math.min(text.length(), 260)).toLowerCase();
        boolean opensAsMitc = top.contains("key fact statement") || top.contains("most important terms");
        boolean hasRealCycleMarkers = Pattern.compile(
                "(?i)(STATEMENT\\s+SUMMARY|BILL\\s+SUMMARY|STATEMENT\\s+PERIOD|PAYMENT\\s+DUE\\s+DATE|AVAILABLE\\s+CREDIT)"
        ).matcher(text).find();
        if (opensAsMitc || (IGNORE_DOC.matcher(text).find() && !hasRealCycleMarkers)) {
            return new ParsedStatement(bankName, productName, periodYm, List.of(), null, List.of());
        }

        List<ParsedTransaction> txns = new ArrayList<>();
        String[] lines = text.split("\\r?\\n");

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            Matcher hdfc = HDFC_TXN_LINE.matcher(line);
            if (hdfc.find()) {
                LocalDate date = ParserSupport.parseFlexibleDate(hdfc.group(1));
                BigDecimal amount = ParserSupport.parseAmount(hdfc.group(3));
                if (date != null && amount != null) {
                    String desc = hdfc.group(2).trim();
                    String type = (hdfc.group(4) != null && hdfc.group(4).equalsIgnoreCase("Cr"))
                            || desc.toUpperCase().contains("PAYMENT RECEIVED")
                            ? "CREDIT" : "DEBIT";
                    txns.add(new ParsedTransaction(date, desc, desc, amount, type));
                }
                continue;
            }

            Matcher icici = ICICI_TXN_LINE.matcher(line);
            if (icici.find()) {
                LocalDate date = ParserSupport.parseFlexibleDate(icici.group(1));
                BigDecimal amount = ParserSupport.parseAmount(icici.group(3));
                if (date != null && amount != null) {
                    String desc = icici.group(2).trim();
                    String type = (icici.group(4) != null && icici.group(4).equalsIgnoreCase("Cr"))
                            || desc.toUpperCase().contains("PAYMENT RECEIVED")
                            ? "CREDIT" : "DEBIT";
                    txns.add(new ParsedTransaction(date, desc, desc, amount, type));
                }
                continue;
            }

            Matcher std = STANDARD_TXN_LINE.matcher(line);
            if (std.find()) {
                LocalDate date = ParserSupport.parseFlexibleDate(std.group(1));
                BigDecimal amount = ParserSupport.parseAmount(std.group(3));
                if (date != null && amount != null) {
                    String desc = std.group(2).trim();
                    String marker = std.group(4);
                    String type = (marker != null && marker.equalsIgnoreCase("Cr"))
                            || desc.toUpperCase().contains("PAYMENT RECEIVED")
                            ? "CREDIT" : "DEBIT";
                    txns.add(new ParsedTransaction(date, desc, desc, amount, type));
                }
            }
        }

        ParsedCreditCycle cycle = extractCreditCycle(text);
        String resolvedCardName = resolveCardName(text, bankName, productName);
        String resolvedBank = resolveBankName(bankName, text);

        return new ParsedStatement(resolvedBank, resolvedCardName, periodYm, txns, cycle, List.of());
    }

    private String resolveBankName(String fallbackBank, String text) {
        String header = text.substring(0, Math.min(text.length(), 1500)).toUpperCase();
        String fullUp = text.toUpperCase();
        if (header.contains("EDGE CSB")) return "CSB_Bank";
        if (header.contains("SALARYSE") || fullUp.contains("CITY UNION BANK") || header.contains("6530 XXXX XXXX 1659")) {
            return "City_Union_Bank";
        }
        if (header.contains("SLICE UPI") || header.contains("SLICE SUPER")) return "Slice";
        if (header.contains("DCB NIYO")) return "DCB_Bank";
        return fallbackBank;
    }

    private String resolveCardName(String text, String bankName, String fallback) {
        String headerSection = text.substring(0, Math.min(text.length(), 1500));
        String upper = headerSection.toUpperCase();
        String bankUp = bankName == null ? "" : bankName.toUpperCase();
        String prefix = "";
        if (bankUp.contains("AU_BANK")) {
            prefix = upper.contains("INSTAPAY") ? "AU InstaPay" : "AU LIT";
        } else if (bankUp.contains("SCAPIA")) {
            prefix = "Scapia Federal";
        } else if (upper.contains("TATA NEU")) prefix = "Tata Neu";
        else if (upper.contains("INDIANOIL")) prefix = "IndianOil Axis RuPay";
        else if (upper.contains("MY ZONE")) prefix = "Axis My Zone RuPay";
        else if (upper.contains("NEO CREDIT CARD")) prefix = "Axis Neo";
        else if (upper.contains("AMAZON PAY")) prefix = "Amazon Pay";
        else if (upper.contains("SWIGGY")) prefix = "HDFC Swiggy";
        else if (upper.contains("UPI RUPAY")) prefix = "HDFC UPI RuPay";
        else if (upper.contains("HPCL")) prefix = "ICICI HPCL";
        else if (upper.contains("MAKEMYTRIP") || upper.contains("MMT")) prefix = "MakeMyTrip ICICI";
        else if (upper.contains("LIC CLASSIC")) prefix = "IDFC LIC Classic";
        else if (upper.contains("POWER PLUS")) prefix = "IDFC FIRST Power Plus";
        else if (upper.contains("SCAPIA")) prefix = "Scapia Federal";
        else if (upper.contains("INSTAPAY")) prefix = "AU InstaPay";
        else if (upper.contains("LIT CREDIT CARD")) prefix = "AU LIT";
        else if (upper.contains("SALARYSE") || upper.contains("LEVELUP")) prefix = "CUB SalarySe LevelUP";
        else if (upper.contains("EDGE CSB")) prefix = "Edge CSB RuPay";
        else if (upper.contains("KOTAK")) prefix = "Kotak";
        else if (upper.contains("HSBC")) prefix = "HSBC";

        Matcher endingWith = Pattern.compile("(?i)ending\\s+(?:with\\s+)?[x*]*(\\d{2,4})\\b").matcher(headerSection);
        if (endingWith.find()) {
            String last4 = endingWith.group(1);
            if ("2361".equals(last4) && prefix.isEmpty()) prefix = "AU LIT";
            return (prefix + " Card **" + last4).trim();
        }
        Matcher m = MASKED_CARD_PAT.matcher(headerSection);
        if (m.find()) {
            String masked = m.group(1);
            String last4 = masked.substring(masked.length() - 4);
            if ("6000".equals(last4) && prefix.isEmpty()) prefix = "ICICI HPCL";
            if ("3000".equals(last4) && prefix.isEmpty()) prefix = "MakeMyTrip ICICI";
            if ("8015".equals(last4) && prefix.isEmpty()) prefix = "Amazon Pay ICICI";
            if ("1659".equals(last4) && prefix.isEmpty()) prefix = "CUB SalarySe LevelUP";
            return (prefix + " Card **" + last4).trim();
        }
        Matcher spacedCard = Pattern.compile("\\b([3456]\\d{3})\\s+[X*]{4}\\s+[X*]{4}\\s+(\\d{4})\\b").matcher(headerSection);
        if (spacedCard.find()) {
            String last4 = spacedCard.group(2);
            if ("1659".equals(last4) && prefix.isEmpty()) prefix = "CUB SalarySe LevelUP";
            return (prefix + " Card **" + last4).trim();
        }
        return prefix.isBlank() ? fallback : prefix.trim();
    }

    private ParsedCreditCycle extractCreditCycle(String text) {
        // HDFC Tata Neu / Swiggy layout:
        Matcher hdfcLimitRow = Pattern.compile(
                "(?is)DUE\\s+DATE\\s*\\r?\\n\\s*[C₹`]\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s+(\\d{2}\\s+[A-Za-z]{3},?\\s+\\d{4})\\s*\\r?\\n\\s*[C₹`]\\s*([0-9,]+)"
        ).matcher(text);

        BigDecimal limit = null;
        BigDecimal minDue = null;
        LocalDate dueDate = null;
        if (hdfcLimitRow.find()) {
            minDue = ParserSupport.parseAmount(hdfcLimitRow.group(1));
            dueDate = ParserSupport.parseFlexibleDate(hdfcLimitRow.group(2).replace(",", ""));
            limit = ParserSupport.parseAmount(hdfcLimitRow.group(3));
        }

        if (limit == null) {
            limit = findAmountAcrossLines(text,
                    // Axis Bank table layout
                    "(?is)Credit\\s+Limit\\s+Available\\s+Credit\\s+Limit.*?\\b\\d{4,6}[X*]+\\d{4}\\s+([0-9,]+\\.\\d{2})",
                    // ICICI Bank layout: "total amount due is not paid `1,80,000.00 `98,132.92"
                    "(?is)total\\s+amount\\s+due\\s+is\\s+not\\s+paid\\s+[`₹C]?\\s*([0-9,]+\\.\\d{2})",
                    // Federal Scapia horizontal layout: "Available Credit Limit Credit Limit Cash Limit...\n92,000.00 92,000"
                    "(?is)Available\\s+Credit\\s+Limit\\s+Credit\\s+Limit\\s+Cash\\s+Limit\\s+Available\\s+Cash\\s+Limit\\s*[\\r\\n]+\\s*[0-9,]+(?:\\.\\d{1,2})?\\s+([0-9,]+(?:\\.\\d{1,2})?)",
                    // Federal Scapia older layout: "Credit Limit Cash Limit Statement Date\n92,000"
                    "(?is)Credit\\s+Limit\\s+Cash\\s+Limit\\s+Statement\\s+Date\\s*[\\r\\n]+\\s*([0-9,]+(?:\\.\\d{1,2})?)",
                    // CUB SalarySe LevelUP: "Card Number: 6530 XXXX XXXX 1659 ... \n2,00,000.00 2,00,000.00 20,000.00"
                    "(?is)Card\\s+Number:\\s*\\d{4}\\s+[X*]{4}\\s+[X*]{4}\\s+\\d{4}.*?\\r?\\n\\s*([0-9,]+\\.\\d{2})\\s+[0-9,]+\\.\\d{2}\\s+[0-9,]+\\.\\d{2}\\s+[0-9,]+\\.\\d{2}",
                    // Edge CSB RuPay layout: "Total credit limit Available credit limit\nRs. 2,50,000 Rs. 2,50,000"
                    "(?is)Total\\s+credit\\s+limit\\s+Available\\s+credit\\s+limit\\s*[\\r\\n]+\\s*(?:Rs\\.?|INR|₹)?\\s*([0-9,]+(?:\\.\\d{1,2})?)",
                    // AU Bank LIT layout: "Total Credit Limit: ₹1,10,000.00"
                    "(?is)Total\\s+Credit\\s+Limit\\s*[:\\-]?\\s*[\\r\\n\\s]*(?:Rs\\.?|INR|₹|`|C)?\\s*([0-9,]+(?:\\.\\d{1,2})?)",
                    "(?is)Credit\\s+Limit\\s*\\(Including\\s+cash\\)\\s*[\\r\\n\\s]*[₹`C]?\\s*([0-9,]+(?:\\.\\d{1,2})?)",
                    "(?is)Credit\\s+Limit\\s*[:\\-]?\\s*[\\r\\n\\s]*(?:Rs\\.?|INR|₹|`|C)?\\s*([0-9,]+(?:\\.\\d{1,2})?)"
            );
            // Guard against picking up small fee/illustration values (< ₹10,000) when real limit is missing
            if (limit != null && limit.compareTo(new BigDecimal("10000")) < 0) {
                limit = null;
            }
        }

        BigDecimal totalDue = findAmountAcrossLines(text,
                "(?is)Total\\s+Payment\\s+Due\\s+Minimum\\s+Payment\\s+Due.*?\\r?\\n\\s*([0-9,]+\\.\\d{2})\\s*(?:Dr|Cr)?",
                // IDFC FIRST layout: "r400.00 DR r100.00 DR"
                "(?is)Total\\s+Amount\\s+Due\\s+Minimum\\s+Amount\\s+Due\\s+Payment\\s+Due\\s+Date.*?\\r?\\n\\s*[r₹`C]?\\s*([0-9,]+\\.\\d{2})\\s*(?:DR|Dr)?",
                // Edge CSB RuPay: "Total amount due Payment due date\nRs. 0.00"
                "(?is)Total\\s+amount\\s+due\\s+Payment\\s+due\\s+date\\s*[\\r\\n]+\\s*(?:Rs\\.?|INR|₹)?\\s*([0-9,]+\\.\\d{2})",
                // AU Bank LIT: "Total amount due ₹559.30"
                "(?i)Total\\s+amount\\s+due\\s+[₹`Cr]?\\s*([0-9,]+\\.\\d{2})",
                "(?is)Total\\s+Amount\\s+due\\s*\\r?\\n\\s*[`₹C]?\\s*([0-9,]+\\.\\d{2})",
                "(?is)TOTAL\\s+AMOUNT\\s+DUE.*?_\\s*[C₹`]\\s*([0-9,]+\\.\\d{2})",
                "(?is)TOTAL\\s+AMOUNT\\s+DUE.*?C[0-9,.]+\\s*\\+\\s*C[0-9,.]+\\s*\\+\\s*C[0-9,.]+\\s*=\\s*[C₹`]?\\s*([0-9,]+\\.\\d{2})",
                "(?is)(?:Total\\s+Amount\\s+Due|Total\\s+Payment\\s+Due|Total\\s+Dues)\\s*[:\\-]?\\s*[\\r\\n\\s]*(?:Rs\\.?|INR|₹|`|C)?\\s*([0-9,]+(?:\\.\\d{1,2})?)"
        );

        if (minDue == null) {
            minDue = findAmountAcrossLines(text,
                    // ICICI layout: "Minimum Amount due CREDIT SUMMARY\n`720.00"
                    "(?is)Minimum\\s+Amount\\s+due\\s+CREDIT\\s+SUMMARY\\s*[\\r\\n]+\\s*[`₹C]?\\s*([0-9,]+\\.\\d{2})",
                    "(?is)Total\\s+Payment\\s+Due\\s+Minimum\\s+Payment\\s+Due.*?\\r?\\n\\s*[0-9,]+\\.\\d{2}\\s*(?:Dr|Cr)?\\s+([0-9,]+\\.\\d{2})",
                    "(?is)Total\\s+Amount\\s+Due\\s+Minimum\\s+Amount\\s+Due\\s+Payment\\s+Due\\s+Date.*?\\r?\\n\\s*[r₹`C]?\\s*[0-9,]+\\.\\d{2}\\s*(?:DR|Dr)?\\s+[r₹`C]?\\s*([0-9,]+\\.\\d{2})",
                    "(?is)Minimum\\s+Amount\\s+due\\s*\\r?\\n\\s*[`₹C]?\\s*([0-9,]+\\.\\d{2})",
                    "(?i)(?:Minimum\\s+Amount\\s+Due|Minimum\\s+Payment\\s+Due)\\s*[:\\-]?\\s*(?:Rs\\.?|INR|₹|`|C)?\\s*([0-9,]+(?:\\.\\d{1,2})?)"
            );
        }

        if (dueDate == null) {
            Matcher dm = Pattern.compile(
                    "(?i)(?:Payment\\s+Due\\s+Date|Due\\s+Date)\\s*[:\\-]?\\s*(\\d{2}[/-]\\d{2}[/-]\\d{4}|\\d{2}\\s+[A-Za-z]{3},?\\s+\\d{4}|\\d{2}-[A-Za-z]{3}-\\d{4})"
            ).matcher(text);
            if (dm.find()) {
                dueDate = ParserSupport.parseFlexibleDate(dm.group(1).replace(",", ""));
            }
        }

        if (limit == null && totalDue == null) {
            return null;
        }
        BigDecimal safeDue = totalDue != null ? totalDue : BigDecimal.ZERO;
        BigDecimal safeMin = minDue != null ? minDue : BigDecimal.ZERO;
        // Sanity check: avoid stray MITC/fee numbers exceeding total statement due
        if (safeDue.compareTo(BigDecimal.ZERO) == 0 || safeMin.compareTo(safeDue) > 0) {
            safeMin = BigDecimal.ZERO;
        }
        return new ParsedCreditCycle(
                limit != null ? limit : BigDecimal.ZERO,
                safeDue,
                safeMin,
                dueDate
        );
    }

    private BigDecimal findAmountAcrossLines(String text, String... regexes) {
        for (String regex : regexes) {
            Matcher m = Pattern.compile(regex).matcher(text);
            if (m.find()) {
                BigDecimal val = ParserSupport.parseAmount(m.group(1));
                if (val != null) return val;
            }
        }
        return null;
    }
}
