package com.finvault.parser;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@Order(20)
public class CasPortfolioParserStrategy implements StatementParserStrategy {

    private static final Pattern CDSL_DEMAT_PAT = Pattern.compile(
            "(?i)CDSL\\s+Demat\\s+Accounts\\s+([0-9,]+\\.\\d{2})"
    );
    private static final Pattern NSDL_DEMAT_PAT = Pattern.compile(
            "(?i)NSDL\\s+Demat\\s+Accounts\\*?\\s+([0-9,]+\\.\\d{2})"
    );
    private static final Pattern MF_FOLIOS_PAT = Pattern.compile(
            "(?i)Mutual\\s+Fund\\s+Folios\\s+([0-9,]+\\.\\d{2})"
    );
    private static final Pattern MF_ISIN_PAT = Pattern.compile("^INF[A-Z0-9]{9}$");
    private static final Pattern SCHEME_CODE_PREFIX = Pattern.compile("^[A-Z0-9]{2,8}\\s*-\\s*");

    @Override
    public boolean supports(String bankCode, String productType) {
        String combined = ((bankCode == null ? "" : bankCode) + " " + (productType == null ? "" : productType)).toUpperCase();
        return combined.contains("CAS") || combined.contains("CDSL") || combined.contains("NSDL");
    }

    @Override
    public ParsedStatement parse(
            Map<String, Object> rawExtractedJson,
            String bankName,
            String productName,
            String periodYm
    ) {
        String text = ParserSupport.joinPagesText(rawExtractedJson);
        List<ParsedHolding> holdings = new ArrayList<>();

        BigDecimal cdslDemat = ParserSupport.findLabeledAmount(text, CDSL_DEMAT_PAT);
        if (cdslDemat != null && cdslDemat.compareTo(BigDecimal.ZERO) > 0) {
            holdings.add(new ParsedHolding("STOCK", "CDSL Demat", "CDSL Demat Securities (" + periodYm + ")", "CDSL_DEMAT", cdslDemat, cdslDemat));
        }

        BigDecimal nsdlDemat = ParserSupport.findLabeledAmount(text, NSDL_DEMAT_PAT);
        if (nsdlDemat != null && nsdlDemat.compareTo(BigDecimal.ZERO) > 0) {
            holdings.add(new ParsedHolding("STOCK", "NSDL Demat", "NSDL Demat Securities (" + periodYm + ")", "NSDL_DEMAT", nsdlDemat, nsdlDemat));
        }

        // Prefer per-folio MF valuation rows because CDSL CAS carries exact Cumulative Invested & Valuation
        List<ParsedHolding> mfHoldings = parseMfValuationTables(rawExtractedJson, periodYm);
        if (!mfHoldings.isEmpty()) {
            holdings.addAll(mfHoldings);
        } else {
            BigDecimal mfFolios = ParserSupport.findLabeledAmount(text, MF_FOLIOS_PAT);
            if (mfFolios != null && mfFolios.compareTo(BigDecimal.ZERO) > 0) {
                holdings.add(new ParsedHolding("MF", "CDSL CAS", "Mutual Fund Folios (" + periodYm + ")", "CAS_MF", mfFolios, mfFolios));
            }
        }

        // Also check individual folio summary lines only if page 1 summary wasn't found
        if (holdings.isEmpty()) {
            Matcher m = Pattern.compile("(?i)Total\\s+Portfolio\\s+Value\\s+([0-9,]+\\.\\d{2})").matcher(text);
            if (m.find()) {
                BigDecimal total = ParserSupport.parseAmount(m.group(1));
                if (total != null && total.compareTo(BigDecimal.ZERO) > 0) {
                    holdings.add(new ParsedHolding("MF", "CDSL CAS", "CAS Total Portfolio (" + periodYm + ")", "CAS_TOTAL", total, total));
                }
            }
        }

        return new ParsedStatement(bankName, productName, periodYm, List.of(), null, holdings);
    }

    @SuppressWarnings("unchecked")
    private List<ParsedHolding> parseMfValuationTables(Map<String, Object> rawExtractedJson, String periodYm) {
        if (rawExtractedJson == null) return List.of();
        Object pagesObj = rawExtractedJson.get("pages");
        if (!(pagesObj instanceof List<?> pages)) return List.of();

        Map<String, ParsedHolding> byRef = new LinkedHashMap<>();
        BigDecimal grandTotalInvested = null;
        BigDecimal grandTotalCurrent = null;

        for (Object pageObj : pages) {
            if (!(pageObj instanceof Map<?, ?> page)) continue;
            Object tablesObj = page.get("tables");
            if (!(tablesObj instanceof List<?> tables)) continue;

            for (Object tableObj : tables) {
                if (!(tableObj instanceof List<?> rows) || rows.size() < 2) continue;

                int headerIdx = -1;
                int isinCol = 1;
                int folioCol = 2;
                int investedCol = 5;
                int valuationCol = 6;

                for (int r = 0; r < Math.min(3, rows.size()); r++) {
                    if (!(rows.get(r) instanceof List<?> row) || row.size() < 7) continue;
                    String compactHeader = compactRowText(row);
                    if (compactHeader.contains("scheme")
                            && compactHeader.contains("invested")
                            && (compactHeader.contains("valuation") || compactHeader.contains("profit/loss"))) {
                        headerIdx = r;
                        for (int c = 0; c < row.size(); c++) {
                            String h = compactText(cellStr(row.get(c)));
                            if (h.equals("isin") || h.startsWith("isin")) isinCol = c;
                            else if (h.contains("folio")) folioCol = c;
                            else if (h.contains("invested")) investedCol = c;
                            else if (h.contains("valuation") || h.contains("marketvalue") || h.contains("currentvalue")) valuationCol = c;
                        }
                        break;
                    }
                }
                if (headerIdx < 0) continue;

                for (int r = headerIdx + 1; r < rows.size(); r++) {
                    if (!(rows.get(r) instanceof List<?> row) || row.size() <= Math.max(investedCol, valuationCol)) continue;
                    String firstCol = cellStr(row.get(0));
                    String compactFirst = compactText(firstCol);
                    BigDecimal invested = ParserSupport.parseAmount(cellStr(row.get(investedCol)));
                    BigDecimal valuation = ParserSupport.parseAmount(cellStr(row.get(valuationCol)));

                    if (compactFirst.contains("grandtotal") || compactFirst.equals("total")) {
                        if (invested != null && invested.compareTo(BigDecimal.ZERO) > 0) grandTotalInvested = invested;
                        if (valuation != null && valuation.compareTo(BigDecimal.ZERO) > 0) grandTotalCurrent = valuation;
                        continue;
                    }

                    String isin = cellStr(row.get(isinCol)).trim().toUpperCase(Locale.ROOT);
                    String folio = cellStr(row.get(folioCol)).trim().replaceAll("\\s+", "");
                    if (!MF_ISIN_PAT.matcher(isin).matches() || folio.isEmpty() || valuation == null) continue;
                    if (valuation.compareTo(BigDecimal.ZERO) <= 0 && (invested == null || invested.compareTo(BigDecimal.ZERO) <= 0)) {
                        continue;
                    }

                    BigDecimal safeInvested = (invested != null && invested.compareTo(BigDecimal.ZERO) > 0) ? invested : valuation;
                    String cleanScheme = SCHEME_CODE_PREFIX.matcher(firstCol.replace('\n', ' ').replaceAll("\\s+", " ").trim()).replaceFirst("");
                    if (cleanScheme.isBlank()) cleanScheme = isin;
                    String displayName = cleanScheme + " (" + folio + ")";
                    if (displayName.length() > 250) displayName = displayName.substring(0, 250);
                    String acctRef = "CAS_MF:" + folio;
                    if (acctRef.length() > 64) acctRef = acctRef.substring(0, 64);

                    byRef.put(acctRef, new ParsedHolding("MF", "CDSL CAS", displayName, acctRef, valuation, safeInvested));
                }
            }
        }

        if (!byRef.isEmpty()) {
            return new ArrayList<>(byRef.values());
        }
        if (grandTotalCurrent != null && grandTotalCurrent.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal safeInv = (grandTotalInvested != null && grandTotalInvested.compareTo(BigDecimal.ZERO) > 0)
                    ? grandTotalInvested
                    : grandTotalCurrent;
            return List.of(new ParsedHolding("MF", "CDSL CAS", "Mutual Fund Folios (" + periodYm + ")", "CAS_MF", grandTotalCurrent, safeInv));
        }
        return List.of();
    }

    private static String cellStr(Object cell) {
        return cell == null ? "" : String.valueOf(cell);
    }

    private static String compactText(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String compactRowText(List<?> row) {
        StringBuilder sb = new StringBuilder();
        for (Object cell : row) {
            sb.append(compactText(cellStr(cell))).append('|');
        }
        return sb.toString();
    }
}
