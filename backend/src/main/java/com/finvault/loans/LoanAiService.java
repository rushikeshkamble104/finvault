package com.finvault.loans;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.ai.OllamaInsightProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Grounded Loan AI Advisor: combines exact LoanCalculator amortization math
 * with real T&C / fee / GST clauses extracted from attached loan PDFs, then
 * invokes the local Ollama model (never hallucinating numbers) with an honest
 * deterministic fallback when Ollama is offline.
 */
@Service
public class LoanAiService {

    private static final int AI_TIMEOUT_SECONDS = 300;
    private static final int AI_MAX_TOKENS = 900;
    private static final Pattern CLAUSE_TRIGGER = Pattern.compile(
            "(?i)(foreclos|prepay|pre-clos|part[-\\s]*pay|penal|late\\s+(?:fee|payment)|lpc|bounce|nach|ecs|processing\\s+fee|insurance|mclr|rllr|eblr|spread|reset|gst|sgst-ci|cgst-ci|igst-ci|no\\s+cost\\s+emi|blocked|apr|arrear|overdue|interest\\s+amount\\s+amortization)"
    );
    private static final Pattern SBI_INT_LINE = Pattern.compile(
            "(?i)INTEREST\\s+-\\s+0\\s+([0-9,]+\\.\\d{2})\\s+([0-9,]+\\.\\d{2})"
    );
    private static final Pattern ICICI_GST_LINE = Pattern.compile(
            "(?i)(SGST|CGST|IGST)-CI@\\d+%\\s+0?\\s*([0-9,]+\\.\\d{2})"
    );

    private final JdbcTemplate jdbc;
    private final LoanService loanService;
    private final OllamaInsightProvider ollama;
    private final ObjectMapper objectMapper;

    public LoanAiService(
            JdbcTemplate jdbc,
            LoanService loanService,
            OllamaInsightProvider ollama,
            ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.loanService = loanService;
        this.ollama = ollama;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> calculate(Long userId, Long loanId, LoanCalculator.ScenarioInput input) {
        Map<String, Object> loan = loanService.getLoan(userId, loanId)
                .orElseThrow(() -> new NoSuchElementException("Loan not found"));
        boolean isCardEmi = "CREDIT_CARD_EMI".equalsIgnoreCase(str(loan.get("loan_type")));
        BigDecimal balance = toBdNullable(loan.get("outstanding_balance"));
        BigDecimal rate = toBdNullable(loan.get("interest_rate"));
        BigDecimal emi = toBdNullable(loan.get("emi_amount"));
        Integer remMonths = loan.get("remaining_months") instanceof Number n ? n.intValue() : null;

        LoanCalculator.ScenarioInput safe = new LoanCalculator.ScenarioInput(
                input.extraMonthly(), input.extraAnnual(), input.lumpSum(), input.penaltyPct(), isCardEmi
        );
        Map<String, Object> report = LoanCalculator.buildFullReport(balance, rate, emi, remMonths, isCardEmi, safe, LocalDate.now());
        List<Map<String, Object>> auditFindings = extractDocumentAuditFindings(userId, loanId, loan);
        report.put("documentAudit", auditFindings);
        report.put("loanId", loanId);
        report.put("lender", str(loan.get("lender")));
        report.put("accountRef", str(loan.get("account_ref")));
        return report;
    }

    public Map<String, Object> analyzeWithLocalAi(Long userId, Long loanId, LoanCalculator.ScenarioInput input) {
        Map<String, Object> calc = calculate(userId, loanId, input);
        Map<String, Object> loan = loanService.getLoan(userId, loanId).orElseThrow();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> docFindings = (List<Map<String, Object>>) calc.getOrDefault("documentAudit", List.of());
        List<String> snippets = extractClauseSnippets(userId, loanId, 14);

        boolean reachable = ollama.isReachable();
        String model = reachable ? ollama.resolveActiveModel() : "baseline";
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("calculator", calc);
        response.put("documentAudit", docFindings);
        response.put("provider", reachable ? "ollama:" + model : "baseline");
        response.put("ollamaAvailable", reachable);
        response.put("snippetsScanned", snippets.size());

        if (reachable && Boolean.TRUE.equals(calc.get("valid"))) {
            String systemPrompt = """
                    You are FinVault's local Indian personal-loan & credit-card EMI advisor.
                    RULES:
                    1. Use ONLY the exact numbers provided in CALCULATOR_JSON. Never recalculate or invent different rupee amounts.
                    2. Never fabricate fraud accusations. Be legally precise: highlight hidden effective costs (e.g. 18% GST on credit card EMI interest), foreclosure penalties, missing sanction letters/KFS, penal/bounce fees, or ROI vs actual charged interest discrepancies ONLY if supported by DOCUMENTS/FINDINGS.
                    3. Give practical, concrete Indian banking advice: extra monthly/annual prepayment amount, part-payment vs full foreclosure verdict (accounting for penalty + 18% GST), and when keeping cash in an FD beats closing.
                    4. Respond strictly as valid JSON with keys:
                       {"verdict": string, "bestStrategy": string, "clauseFindings": [{"severity": "high"|"medium"|"low"|"info", "title": string, "detail": string}], "closureAdvice": string, "nextSteps": [string]}
                    """;

            Map<String, Object> promptData = new LinkedHashMap<>();
            promptData.put("loan", Map.of(
                    "lender", str(loan.get("lender")),
                    "type", str(loan.get("loan_type")),
                    "accountRef", str(loan.get("account_ref")),
                    "principal", String.valueOf(loan.get("principal_amount")),
                    "outstanding", String.valueOf(loan.get("outstanding_balance")),
                    "ratePct", String.valueOf(loan.get("interest_rate")),
                    "emi", String.valueOf(loan.get("emi_amount")),
                    "tenureMonths", String.valueOf(loan.get("tenure_months")),
                    "remainingMonths", String.valueOf(loan.get("remaining_months"))
            ));
            Map<String, Object> trimmedCalc = new LinkedHashMap<>(calc);
            trimmedCalc.remove("curve");
            trimmedCalc.remove("documentAudit");
            promptData.put("CALCULATOR_JSON", trimmedCalc);
            promptData.put("VERIFIED_DOC_FINDINGS", docFindings);
            promptData.put("CLAUSE_SNIPPETS", snippets);

            try {
                String jsonPrompt = objectMapper.writeValueAsString(promptData);
                String raw = ollama.answerJson(systemPrompt, jsonPrompt, AI_TIMEOUT_SECONDS, AI_MAX_TOKENS, null);
                Map<String, Object> parsed = parseAiResponse(raw);
                if (parsed != null) {
                    response.put("analysis", parsed);
                    return response;
                }
            } catch (Exception ignored) {
                // Fall through cleanly to honest deterministic baseline
            }
        }

        response.put("provider", "baseline");
        response.put("analysis", buildDeterministicAdvice(loan, calc, docFindings));
        return response;
    }

    private List<Map<String, Object>> extractDocumentAuditFindings(Long userId, Long loanId, Map<String, Object> loan) {
        List<Map<String, Object>> findings = new ArrayList<>();
        boolean isCardEmi = "CREDIT_CARD_EMI".equalsIgnoreCase(str(loan.get("loan_type")));
        BigDecimal statedRate = toBdNullable(loan.get("interest_rate"));
        if (isCardEmi && statedRate != null && statedRate.compareTo(BigDecimal.ZERO) > 0) {
            double eff = LoanCalculator.round2(statedRate.doubleValue() * 1.18);
            findings.add(finding("high", "18% GST applies on Credit Card EMI interest",
                    "Stated rate " + statedRate.setScale(2, RoundingMode.HALF_UP) + "% p.a. effectively costs ~"
                            + eff + "% p.a. after 18% GST (CGST 9% + SGST 9%) on monthly interest."));
        }

        List<Map<String, Object>> docs = jdbc.queryForList(
                """
                SELECT DISTINCT d.id, d.period_ym, d.product_name, d.source_subject, ld.label,
                       d.raw_extracted_json::text AS raw_json,
                       CASE
                           WHEN lower(COALESCE(ld.label,'') || ' ' || COALESCE(d.product_name,'') || ' ' || COALESCE(d.source_subject,''))
                                ~ '(sanction|loan_document|kfs|key fact|agreement|arrangement|policy|welcome|amortiz|schedule|noc|no dues|closure|certificate)'
                           THEN 0 ELSE 1
                       END AS doc_priority
                FROM documents d
                LEFT JOIN loan_documents ld ON ld.document_id = d.id AND ld.loan_id = ? AND ld.user_id = ?
                LEFT JOIN loans l ON l.id = ? AND l.user_id = ?
                WHERE d.user_id = ?
                  AND (ld.loan_id IS NOT NULL OR l.source_document_id = d.id)
                  AND d.raw_extracted_json IS NOT NULL
                ORDER BY doc_priority ASC, d.period_ym DESC, d.id DESC
                LIMIT 6
                """,
                loanId, userId, loanId, userId, userId
        );

        if (docs.isEmpty()) {
            findings.add(finding("medium", "No loan PDFs attached yet",
                    "Upload your sanction letter, Key Fact Statement (KFS), or monthly statement under PDFs so FinVault can inspect real foreclosure, penalty, and interest clauses."));
            return findings;
        }

        boolean hasSanctionLetter = docs.stream().anyMatch(d -> {
            String s = (str(d.get("label")) + " " + str(d.get("product_name")) + " " + str(d.get("source_subject"))).toLowerCase(Locale.ROOT);
            return s.contains("sanction") || s.contains("loan_document") || s.contains("kfs") || s.contains("agreement") || s.contains("arrangement") || s.contains("policy");
        });
        if (!hasSanctionLetter) {
            findings.add(finding("info", "Sanction letter / KFS not attached",
                    "Only monthly statements are attached. Upload the original loan agreement or Key Fact Statement under PDFs to verify exact foreclosure penalties and reset terms."));
        }

        double gstChargedLatest = 0.0;
        String gstPeriod = "";
        boolean sbiInterestChecked = false;
        boolean mentionsNoCost = false;
        boolean mentionsBlockedLimit = false;
        boolean mentionsForeclosure = false;

        for (Map<String, Object> d : docs) {
            String period = str(d.get("period_ym")).replace('_', '-');
            String text = extractPlainText(str(d.get("raw_json")));
            String lower = text.toLowerCase(Locale.ROOT);

            if (!mentionsNoCost && lower.contains("no cost emi")) {
                mentionsNoCost = true;
                findings.add(finding("info", "No-Cost EMI disclosure in statement",
                        "Statement (" + period + ") notes: 'Bank charges interest on every EMI transaction' — verify merchant discount matched the interest + 18% GST."));
            }
            if (!mentionsBlockedLimit && lower.contains("credit limit of the credit card will be blocked")) {
                mentionsBlockedLimit = true;
                findings.add(finding("low", "Card limit blocked by outstanding EMI",
                        "Statement (" + period + ") confirms remaining EMI balance + taxes reduce your available credit limit, affecting utilization."));
            }
            if (!mentionsForeclosure && (lower.contains("foreclosure") || lower.contains("pre-closure") || lower.contains("prepayment"))) {
                mentionsForeclosure = true;
                findings.add(finding("medium", "Foreclosure / prepayment clause detected",
                        "Statement (" + period + ") references prepayment/foreclosure terms — confirm whether a fee + 18% GST applies before closing."));
            }

            if (gstChargedLatest == 0.0) {
                Matcher gm = ICICI_GST_LINE.matcher(text);
                double sum = 0.0;
                while (gm.find()) {
                    BigDecimal v = LoanMailParser.parseMoney(gm.group(2));
                    if (v != null) sum += v.doubleValue();
                }
                if (sum > 0) {
                    gstChargedLatest = LoanCalculator.round2(sum);
                    gstPeriod = period;
                }
            }

            if (!sbiInterestChecked && "SBI".equalsIgnoreCase(str(loan.get("lender")))) {
                Matcher im = SBI_INT_LINE.matcher(text);
                if (im.find()) {
                    BigDecimal intAmt = LoanMailParser.parseMoney(im.group(1));
                    BigDecimal balAfter = LoanMailParser.parseMoney(im.group(2));
                    if (intAmt != null && balAfter != null && balAfter.compareTo(BigDecimal.ZERO) > 0) {
                        double impliedAnnual = LoanCalculator.round2((intAmt.doubleValue() / balAfter.doubleValue()) * 12.0 * 100.0);
                        String matchNote = (statedRate != null && Math.abs(impliedAnnual - statedRate.doubleValue()) > 1.0)
                                ? "Check with SBI: differs by >1% from stated " + statedRate + "% ROI."
                                : "Matches stated ROI (" + (statedRate != null ? statedRate : "N/A") + "%) closely.";
                        findings.add(finding(
                                (statedRate != null && Math.abs(impliedAnnual - statedRate.doubleValue()) > 1.0) ? "high" : "info",
                                "Statement interest check (" + period + ")",
                                "Interest billed ₹" + intAmt.setScale(2, RoundingMode.HALF_UP) + " on closing ₹"
                                        + balAfter.setScale(2, RoundingMode.HALF_UP) + " (~" + impliedAnnual + "% annualized). " + matchNote
                        ));
                        sbiInterestChecked = true;
                    }
                }
            }
        }

        if (gstChargedLatest > 0) {
            findings.add(finding("medium", "GST billed on EMI interest (" + gstPeriod + ")",
                    "Statement billed ₹" + gstChargedLatest + " in GST on top of EMI interest this cycle."));
        }
        return findings;
    }

    private List<String> extractClauseSnippets(Long userId, Long loanId, int maxSnippets) {
        List<Map<String, Object>> docs = jdbc.queryForList(
                """
                SELECT DISTINCT d.period_ym, d.raw_extracted_json::text AS raw_json,
                       CASE
                           WHEN lower(COALESCE(ld.label,'') || ' ' || COALESCE(d.product_name,'') || ' ' || COALESCE(d.source_subject,''))
                                ~ '(sanction|loan_document|kfs|key fact|agreement|arrangement|policy|welcome|amortiz|schedule|noc|no dues|closure|certificate)'
                           THEN 0 ELSE 1
                       END AS doc_priority
                FROM documents d
                LEFT JOIN loan_documents ld ON ld.document_id = d.id AND ld.loan_id = ? AND ld.user_id = ?
                LEFT JOIN loans l ON l.id = ? AND l.user_id = ?
                WHERE d.user_id = ?
                  AND (ld.loan_id IS NOT NULL OR l.source_document_id = d.id)
                  AND d.raw_extracted_json IS NOT NULL
                ORDER BY doc_priority ASC, d.period_ym DESC
                LIMIT 3
                """,
                loanId, userId, loanId, userId, userId
        );
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> d : docs) {
            String period = str(d.get("period_ym")).replace('_', '-');
            String text = extractPlainText(str(d.get("raw_json")));
            for (String line : text.split("\\r?\\n")) {
                String clean = line.trim().replaceAll("\\s+", " ");
                if (clean.length() < 18 || clean.length() > 220) continue;
                if (CLAUSE_TRIGGER.matcher(clean).find() && seen.add(clean.toLowerCase(Locale.ROOT))) {
                    out.add("[" + period + "] " + clean);
                    if (out.size() >= maxSnippets) return out;
                }
            }
        }
        return out;
    }

    private String extractPlainText(String rawJson) {
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            JsonNode pages = root.path("pages");
            if (!pages.isArray()) return "";
            StringBuilder sb = new StringBuilder();
            for (JsonNode p : pages) {
                sb.append(p.path("text").asText("")).append('\n');
            }
            return sb.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private Map<String, Object> parseAiResponse(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            String trimmed = raw.trim();
            int s = trimmed.indexOf('{');
            int e = trimmed.lastIndexOf('}');
            if (s < 0 || e <= s) return null;
            return objectMapper.readValue(trimmed.substring(s, e + 1), new TypeReference<>() {});
        } catch (Exception ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> buildDeterministicAdvice(
            Map<String, Object> loan,
            Map<String, Object> calc,
            List<Map<String, Object>> docFindings
    ) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!Boolean.TRUE.equals(calc.get("valid"))) {
            out.put("verdict", str(calc.get("error")));
            out.put("bestStrategy", "Add outstanding balance, interest rate, and EMI to calculate exact prepayment savings.");
            out.put("clauseFindings", docFindings);
            out.put("closureAdvice", "Insufficient data to evaluate closure vs holding.");
            out.put("nextSteps", List.of("Edit the loan and enter outstanding balance, ROI %, and EMI.", "Attach the sanction letter PDF under PDFs."));
            return out;
        }
        Map<String, Object> base = (Map<String, Object>) calc.get("baseline");
        List<Map<String, Object>> presets = (List<Map<String, Object>>) calc.getOrDefault("presets", List.of());
        Map<String, Object> closure = (Map<String, Object>) calc.get("foreclosure");
        Map<String, Object> best = presets.isEmpty() ? null : presets.get(presets.size() - 1);
        Map<String, Object> oneEmi = presets.isEmpty() ? null : presets.get(0);

        out.put("verdict", String.format(Locale.US,
                "%s remaining at %s%% effective cost will incur ₹%.2f in interest%s over %s months (payoff %s).",
                str(loan.get("account_ref")).isBlank() ? str(loan.get("lender")) : str(loan.get("account_ref")),
                calc.get("effectiveRatePct"),
                ((Number) base.get("totalInterestPlusGst")).doubleValue(),
                Boolean.TRUE.equals(calc.get("isCreditCardEmi")) ? " incl. 18% GST" : "",
                base.get("months"),
                base.get("payoffDate")));
        out.put("bestStrategy", oneEmi != null && best != null
                ? String.format(Locale.US,
                "Paying 1 extra EMI/year (₹%.0f/yr) saves ₹%.2f and closes %s months early. Stepping up EMI by 20%% saves ₹%.2f (%s months early).",
                ((Number) oneEmi.get("extraAnnual")).doubleValue(),
                ((Number) oneEmi.get("interestSaved")).doubleValue(),
                oneEmi.get("monthsSaved"),
                ((Number) best.get("interestSaved")).doubleValue(),
                best.get("monthsSaved"))
                : "Increase monthly prepayment toward principal to cut remaining interest.");
        out.put("clauseFindings", docFindings);
        out.put("closureAdvice", String.format(Locale.US,
                "Closing today with %.2f%% penalty (+18%% GST = ₹%.2f fee) nets ₹%.2f saved vs holding. Keep cash only if post-tax returns beat %s%% p.a.",
                ((Number) closure.get("penaltyPct")).doubleValue(),
                ((Number) closure.get("penaltyFee")).doubleValue() + ((Number) closure.get("gstOnPenalty")).doubleValue(),
                ((Number) closure.get("netSavingsVsHolding")).doubleValue(),
                closure.get("breakEvenPostTaxYieldPct")));
        out.put("nextSteps", List.of(
                "Upload the original sanction letter / KFS under PDFs to verify exact foreclosure penalties and reset terms.",
                "Use the sliders above to pick a monthly or yearly extra payment that keeps your emergency reserve intact.",
                "Start Ollama locally for a tailored narrative review using your installed model."
        ));
        return out;
    }

    private Map<String, Object> finding(String severity, String title, String detail) {
        return Map.of("severity", severity, "title", title, "detail", detail);
    }

    private BigDecimal toBdNullable(Object o) {
        if (o == null) return null;
        if (o instanceof BigDecimal bd) return bd;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try {
            return new BigDecimal(String.valueOf(o).trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }
}
