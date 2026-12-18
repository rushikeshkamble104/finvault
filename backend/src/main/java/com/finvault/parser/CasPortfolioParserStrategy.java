package com.finvault.parser;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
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

        BigDecimal mfFolios = ParserSupport.findLabeledAmount(text, MF_FOLIOS_PAT);
        if (mfFolios != null && mfFolios.compareTo(BigDecimal.ZERO) > 0) {
            holdings.add(new ParsedHolding("MF", "CDSL CAS", "Mutual Fund Folios (" + periodYm + ")", "CAS_MF", mfFolios, mfFolios));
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
}
