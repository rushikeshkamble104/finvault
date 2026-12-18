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
        if (IGNORE_DOC.matcher(text).find() && !text.toUpperCase().contains("TOTAL AMOUNT DUE")
                && !text.toUpperCase().contains("TOTAL PAYMENT DUE")) {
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
        String resolvedCardName = resolveCardName(text, productName);

        return new ParsedStatement(bankName, resolvedCardName, periodYm, txns, cycle, List.of());
    }

    private String resolveCardName(String text, String fallback) {
        String headerSection = text.substring(0, Math.min(text.length(), 1200));
        String upper = headerSection.toUpperCase();
        String prefix = "";
        if (upper.contains("TATA NEU")) prefix = "Tata Neu";
        else if (upper.contains("NEO CREDIT CARD")) prefix = "Axis Neo";
        else if (upper.contains("AMAZON PAY")) prefix = "Amazon Pay";
        else if (upper.contains("SWIGGY")) prefix = "HDFC Swiggy";
        else if (upper.contains("HPCL")) prefix = "ICICI HPCL";
        else if (upper.contains("MAKEMYTRIP") || upper.contains("MMT")) prefix = "ICICI MakeMyTrip";
        else if (upper.contains("EDGE CSB")) prefix = "Jupiter Edge CSB";
        else if (upper.contains("HSBC")) prefix = "HSBC";

        Matcher endingWith = Pattern.compile("(?i)ending\\s+with\\s+(\\d{4})\\b").matcher(headerSection);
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
            if ("3000".equals(last4) && prefix.isEmpty()) prefix = "ICICI MakeMyTrip";
            if ("8015".equals(last4) && prefix.isEmpty()) prefix = "Amazon Pay";
            if ("1659".equals(last4) && prefix.isEmpty()) prefix = "ICICI MakeMyTrip";
            return (prefix + " Card **" + last4).trim();
        }
        Matcher spacedCard = Pattern.compile("\\b([3456]\\d{3})\\s+[X*]{4}\\s+[X*]{4}\\s+(\\d{4})\\b").matcher(headerSection);
        if (spacedCard.find()) {
            String last4 = spacedCard.group(2);
            return (prefix + " Card **" + last4).trim();
        }
        return prefix.isBlank() ? fallback : prefix.trim();
    }

    private ParsedCreditCycle extractCreditCycle(String text) {
        // HDFC Tata Neu / Swiggy layout:
        // AVAILABLE CASH LIMIT MINIMUM DUE DUE DATE
        // C600.00 21 Aug, 2026
        // C50,000 C38,025 C20,000
        Matcher hdfcLimitRow = Pattern.compile(
                "(?is)DUE\\s+DATE\\s*\\r?\\n\\s*[C₹`]\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s+\\d{2}\\s+[A-Za-z]{3},?\\s+\\d{4}\\s*\\r?\\n\\s*[C₹`]\\s*([0-9,]+)"
        ).matcher(text);

        BigDecimal limit = null;
        BigDecimal minDue = null;
        if (hdfcLimitRow.find()) {
            minDue = ParserSupport.parseAmount(hdfcLimitRow.group(1));
            limit = ParserSupport.parseAmount(hdfcLimitRow.group(2));
        }

        if (limit == null) {
            limit = findAmountAcrossLines(text,
                    "(?is)Credit\\s+Limit\\s+Available\\s+Credit\\s+Limit.*?\\b\\d{4,6}[X*]+\\d{4}\\s+([0-9,]+\\.\\d{2})",
                    "(?is)Credit\\s+Limit\\s*\\(Including\\s+cash\\).*?`\\s*([0-9,]+\\.\\d{2})",
                    "(?i)(?:Total\\s+Credit\\s+Limit|Credit\\s+Limit)\\s*[:\\-]?\\s*(?:Rs\\.?|INR|₹|`|C)?\\s*([0-9,]+(?:\\.\\d{1,2})?)"
            );
        }

        BigDecimal totalDue = findAmountAcrossLines(text,
                "(?is)Total\\s+Payment\\s+Due\\s+Minimum\\s+Payment\\s+Due.*?\\r?\\n\\s*([0-9,]+\\.\\d{2})\\s*(?:Dr|Cr)?",
                "(?is)Total\\s+Amount\\s+due\\s*\\r?\\n\\s*[`₹C]?\\s*([0-9,]+\\.\\d{2})",
                "(?is)TOTAL\\s+AMOUNT\\s+DUE.*?_\\s*[C₹`]\\s*([0-9,]+\\.\\d{2})",
                "(?is)TOTAL\\s+AMOUNT\\s+DUE.*?C[0-9,.]+\\s*\\+\\s*C[0-9,.]+\\s*\\+\\s*C[0-9,.]+\\s*=\\s*[C₹`]?\\s*([0-9,]+\\.\\d{2})",
                "(?i)(?:Total\\s+Amount\\s+Due|Total\\s+Payment\\s+Due|Total\\s+Dues)\\s*[:\\-]?\\s*(?:Rs\\.?|INR|₹|`|C)?\\s*([0-9,]+(?:\\.\\d{1,2})?)"
        );

        if (minDue == null) {
            minDue = findAmountAcrossLines(text,
                    "(?is)Minimum\\s+Amount\\s+due\\s*\\r?\\n\\s*[`₹C]?\\s*([0-9,]+\\.\\d{2})",
                    "(?i)(?:Minimum\\s+Amount\\s+Due|Minimum\\s+Payment\\s+Due)\\s*[:\\-]?\\s*(?:Rs\\.?|INR|₹|`|C)?\\s*([0-9,]+(?:\\.\\d{1,2})?)"
            );
        }

        if (limit == null && totalDue == null) {
            return null;
        }
        return new ParsedCreditCycle(
                limit != null ? limit : BigDecimal.ZERO,
                totalDue != null ? totalDue : BigDecimal.ZERO,
                minDue != null ? minDue : BigDecimal.ZERO,
                null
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
