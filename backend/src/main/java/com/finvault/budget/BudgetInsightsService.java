package com.finvault.budget;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.ai.OllamaInsightProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Large-scale deterministic + local-Ollama Budget Intelligence engine.
 * Computes multi-month category baselines, spikes vs 3-month averages, discretionary
 * leakage merchants, recurring subscriptions, investment consistency/gaps, 10-year
 * compounding impact, and a 0-100 budget health score directly from PostgreSQL.
 * Optional local Ollama refinement adds sharper coaching with abortable Stop support.
 */
@Service
public class BudgetInsightsService {

    private static final Logger log = LoggerFactory.getLogger(BudgetInsightsService.class);
    private static final int OLLAMA_TIMEOUT_SECONDS = 35;
    private static final Set<String> INVEST_CATS = Set.of(
            "Investments", "Mutual Funds", "Stocks & Equity", "FD Deposit", "RD Deposit", "Gold & Metals", "PPF & NPS"
    );
    private static final Set<String> NEEDS_CATS = Set.of(
            "Rent & Housing", "EMI & Loans", "Utilities & Telecom", "Groceries", "Healthcare", "Insurance", "Education", "Transport", "Fuel", "Fees & Charges"
    );
    private static final Set<String> EXCLUDED_CATS = Set.of("Credit Card Payment", "Self Transfer");
    private static final Set<String> PLACEHOLDER_MERCHANTS = Set.of(
            "customer", "dear customer", "valued customer", "cardmember", "cardholder",
            "bank/card alert", "au bank card", "icici bank card", "idfc first bank",
            "credit card bill payment", "every step", "every step of the way",
            "upi transfer", "bank", "cash", "unknown", "first", "dev", "n/a", "ltd"
    );
    private static final double LOW_COVERAGE_THRESHOLD_PCT = 50.0;

    private static final class ActiveAiJob {
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Thread thread;
        volatile Runnable cancelHttp = () -> {};

        void cancel() {
            cancelled.set(true);
            Runnable abort = this.cancelHttp;
            if (abort != null) {
                try { abort.run(); } catch (Exception ignored) {}
            }
            Thread t = this.thread;
            if (t != null) t.interrupt();
        }
    }

    private final JdbcTemplate jdbc;
    private final OllamaInsightProvider ollama;
    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<Long, ActiveAiJob> runningJobs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<String, Object>> aiCache = new ConcurrentHashMap<>();

    public BudgetInsightsService(JdbcTemplate jdbc, OllamaInsightProvider ollama, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.ollama = ollama;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> computeDeepInsights(Long userId, String rawMonthKey) {
        YearMonth ym = parseYm(rawMonthKey);
        String monthKey = ym.toString();
        String prev3Start = ym.minusMonths(3).toString();
        String prev6Start = ym.minusMonths(6).toString();
        String prev1End = ym.minusMonths(1).toString();

        // 1. Load saved plan if present
        List<Map<String, Object>> planRows = userId != null
                ? jdbc.queryForList("SELECT monthly_income, needs_pct, wants_pct, investments_pct, needs_spent, wants_spent, investments_spent FROM budget_plans WHERE user_id = ? AND month_key = ?", userId, monthKey)
                : jdbc.queryForList("SELECT monthly_income, needs_pct, wants_pct, investments_pct, needs_spent, wants_spent, investments_spent FROM budget_plans WHERE month_key = ?", monthKey);

        // 2. Load 7-month category aggregates for exact baseline comparisons
        List<Map<String, Object>> catMonths = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT TO_CHAR(txn_date, 'YYYY-MM') AS mk,
                               COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') AS category,
                               COUNT(*) AS txn_count,
                               ROUND(SUM(amount)::numeric, 2) AS total
                        FROM transactions
                        WHERE user_id = ? AND txn_type = 'DEBIT'
                          AND TO_CHAR(txn_date, 'YYYY-MM') BETWEEN ? AND ?
                        GROUP BY 1, 2
                        """,
                        userId, prev6Start, monthKey
                )
                : jdbc.queryForList(
                        """
                        SELECT TO_CHAR(txn_date, 'YYYY-MM') AS mk,
                               COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') AS category,
                               COUNT(*) AS txn_count,
                               ROUND(SUM(amount)::numeric, 2) AS total
                        FROM transactions
                        WHERE txn_type = 'DEBIT'
                          AND TO_CHAR(txn_date, 'YYYY-MM') BETWEEN ? AND ?
                        GROUP BY 1, 2
                        """,
                        prev6Start, monthKey
                );

        // 3. Load selected-month income, uncategorized count & placeholder merchant count
        Map<String, Object> incomeRow = userId != null
                ? jdbc.queryForMap(
                        """
                        SELECT
                          COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS income,
                          COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') = 'Uncategorized' THEN 1 ELSE 0 END), 0) AS uncat_cnt,
                          COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') = 'Uncategorized' AND LOWER(TRIM(COALESCE(merchant, ''))) IN
                            ('customer','bank/card alert','au bank card','icici bank card','every step','every step of the way','upi transfer','idfc first bank','credit card bill payment','bank')
                            THEN 1 ELSE 0 END), 0) AS placeholder_cnt
                        FROM transactions
                        WHERE user_id = ? AND TO_CHAR(txn_date, 'YYYY-MM') = ?
                        """,
                        userId, monthKey
                )
                : jdbc.queryForMap(
                        """
                        SELECT
                          COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS income,
                          COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') = 'Uncategorized' THEN 1 ELSE 0 END), 0) AS uncat_cnt,
                          COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') = 'Uncategorized' AND LOWER(TRIM(COALESCE(merchant, ''))) IN
                            ('customer','bank/card alert','au bank card','icici bank card','every step','every step of the way','upi transfer','idfc first bank','credit card bill payment','bank')
                            THEN 1 ELSE 0 END), 0) AS placeholder_cnt
                        FROM transactions
                        WHERE TO_CHAR(txn_date, 'YYYY-MM') = ?
                        """,
                        monthKey
                );

        // 4. Load top merchants for selected month (for concrete "Cut Down" suggestions)
        List<Map<String, Object>> topMerchants = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT merchant,
                               COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') AS category,
                               COUNT(*) AS txn_count,
                               ROUND(SUM(amount)::numeric, 2) AS total
                        FROM transactions
                        WHERE user_id = ? AND txn_type = 'DEBIT'
                          AND TO_CHAR(txn_date, 'YYYY-MM') = ?
                          AND merchant IS NOT NULL AND TRIM(merchant) <> ''
                        GROUP BY 1, 2
                        ORDER BY total DESC
                        LIMIT 40
                        """,
                        userId, monthKey
                )
                : jdbc.queryForList(
                        """
                        SELECT merchant,
                               COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') AS category,
                               COUNT(*) AS txn_count,
                               ROUND(SUM(amount)::numeric, 2) AS total
                        FROM transactions
                        WHERE txn_type = 'DEBIT'
                          AND TO_CHAR(txn_date, 'YYYY-MM') = ?
                          AND merchant IS NOT NULL AND TRIM(merchant) <> ''
                        GROUP BY 1, 2
                        ORDER BY total DESC
                        LIMIT 40
                        """,
                        monthKey
                );

        // 5. Load recurring merchant activity across last 4 months
        List<Map<String, Object>> recurringRaw = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT merchant,
                               COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') AS category,
                               COUNT(DISTINCT TO_CHAR(txn_date, 'YYYY-MM')) AS months_seen,
                               COUNT(*) AS total_txns,
                               ROUND(AVG(amount)::numeric, 2) AS avg_amt,
                               ROUND(MIN(amount)::numeric, 2) AS min_amt,
                               ROUND(MAX(amount)::numeric, 2) AS max_amt
                        FROM transactions
                        WHERE user_id = ? AND txn_type = 'DEBIT'
                          AND TO_CHAR(txn_date, 'YYYY-MM') BETWEEN ? AND ?
                          AND merchant IS NOT NULL AND TRIM(merchant) <> ''
                        GROUP BY 1, 2
                        HAVING COUNT(DISTINCT TO_CHAR(txn_date, 'YYYY-MM')) >= 2
                        ORDER BY months_seen DESC, avg_amt DESC
                        LIMIT 35
                        """,
                        userId, prev3Start, monthKey
                )
                : jdbc.queryForList(
                        """
                        SELECT merchant,
                               COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized') AS category,
                               COUNT(DISTINCT TO_CHAR(txn_date, 'YYYY-MM')) AS months_seen,
                               COUNT(*) AS total_txns,
                               ROUND(AVG(amount)::numeric, 2) AS avg_amt,
                               ROUND(MIN(amount)::numeric, 2) AS min_amt,
                               ROUND(MAX(amount)::numeric, 2) AS max_amt
                        FROM transactions
                        WHERE txn_type = 'DEBIT'
                          AND TO_CHAR(txn_date, 'YYYY-MM') BETWEEN ? AND ?
                          AND merchant IS NOT NULL AND TRIM(merchant) <> ''
                        GROUP BY 1, 2
                        HAVING COUNT(DISTINCT TO_CHAR(txn_date, 'YYYY-MM')) >= 2
                        ORDER BY months_seen DESC, avg_amt DESC
                        LIMIT 35
                        """,
                        prev3Start, monthKey
                );

        // 6. Bank liquidity for emergency runway calculation
        BigDecimal liquidBank = asBd(userId != null
                ? jdbc.queryForObject("SELECT COALESCE(SUM(current_value), 0) FROM holdings WHERE user_id = ? AND asset_type = 'BANK'", BigDecimal.class, userId)
                : jdbc.queryForObject("SELECT COALESCE(SUM(current_value), 0) FROM holdings WHERE asset_type = 'BANK'", BigDecimal.class));

        // Aggregate category baselines & current month
        Map<String, BigDecimal> curByCat = new HashMap<>();
        Map<String, Integer> curTxnByCat = new HashMap<>();
        Map<String, BigDecimal> prev3SumByCat = new HashMap<>();
        Map<String, Set<String>> prev3MonthsByCat = new HashMap<>();
        Map<String, BigDecimal> invByMonth = new HashMap<>();
        Set<String> prev6ActiveMonths = new HashSet<>();

        BigDecimal detNeeds = BigDecimal.ZERO;
        BigDecimal detWants = BigDecimal.ZERO;
        BigDecimal detUncategorized = BigDecimal.ZERO;
        BigDecimal detInvest = BigDecimal.ZERO;
        BigDecimal detExcluded = BigDecimal.ZERO;

        for (Map<String, Object> row : catMonths) {
            String mk = String.valueOf(row.get("mk"));
            String cat = String.valueOf(row.get("category"));
            BigDecimal amt = asBd(row.get("total"));
            int cnt = ((Number) row.get("txn_count")).intValue();

            if (EXCLUDED_CATS.contains(cat)) {
                if (mk.equals(monthKey)) detExcluded = detExcluded.add(amt);
                continue;
            }
            if (mk.compareTo(prev6Start) >= 0 && mk.compareTo(monthKey) <= 0) {
                prev6ActiveMonths.add(mk);
                if (INVEST_CATS.contains(cat)) {
                    invByMonth.merge(mk, amt, BigDecimal::add);
                }
            }
            if (mk.equals(monthKey)) {
                curByCat.merge(cat, amt, BigDecimal::add);
                curTxnByCat.merge(cat, cnt, Integer::sum);
                if ("Uncategorized".equals(cat)) detUncategorized = detUncategorized.add(amt);
                else if (INVEST_CATS.contains(cat)) detInvest = detInvest.add(amt);
                else if (NEEDS_CATS.contains(cat)) detNeeds = detNeeds.add(amt);
                else detWants = detWants.add(amt);
            } else if (mk.compareTo(prev3Start) >= 0 && mk.compareTo(prev1End) <= 0) {
                prev3SumByCat.merge(cat, amt, BigDecimal::add);
                prev3MonthsByCat.computeIfAbsent(cat, k -> new HashSet<>()).add(mk);
            }
        }

        // Always ground analytics in live DB categorized buckets; only fall back to saved plan spent if DB has no debits
        BigDecimal detectedIncome = asBd(incomeRow.get("income"));
        int uncatCount = ((Number) incomeRow.get("uncat_cnt")).intValue();
        int placeholderMerchantCount = incomeRow.get("placeholder_cnt") instanceof Number pn ? pn.intValue() : 0;
        BigDecimal liveDebitTotal = detNeeds.add(detWants).add(detInvest).add(detUncategorized);
        BigDecimal categorizedDebitTotal = detNeeds.add(detWants).add(detInvest);
        double categorizedCoveragePct = liveDebitTotal.signum() > 0
                ? categorizedDebitTotal.multiply(BigDecimal.valueOf(100)).divide(liveDebitTotal, 1, RoundingMode.HALF_UP).doubleValue()
                : 100.0;
        boolean lowConfidence = liveDebitTotal.signum() > 0 && categorizedCoveragePct < LOW_COVERAGE_THRESHOLD_PCT;

        BigDecimal monthlyIncome = detectedIncome;
        int needsPct = 50, wantsPct = 30, invPct = 20;
        BigDecimal needsSpent = detNeeds, wantsSpent = detWants, invSpent = detInvest;

        if (!planRows.isEmpty()) {
            Map<String, Object> p = planRows.get(0);
            BigDecimal pi = asBd(p.get("monthly_income"));
            if (pi.signum() > 0) monthlyIncome = pi;
            if (p.get("needs_pct") != null) needsPct = ((Number) p.get("needs_pct")).intValue();
            if (p.get("wants_pct") != null) wantsPct = ((Number) p.get("wants_pct")).intValue();
            if (p.get("investments_pct") != null) invPct = ((Number) p.get("investments_pct")).intValue();
            // Only use saved spent overrides when the month has no synced debit transactions yet
            if (liveDebitTotal.signum() == 0) {
                BigDecimal pNeeds = asBd(p.get("needs_spent"));
                BigDecimal pWants = asBd(p.get("wants_spent"));
                BigDecimal pInv = asBd(p.get("investments_spent"));
                if (pNeeds.signum() > 0) needsSpent = pNeeds;
                if (pWants.signum() > 0) wantsSpent = pWants;
                if (pInv.signum() > 0) invSpent = pInv;
            }
        }

        BigDecimal needsTarget = pctOf(monthlyIncome, needsPct);
        BigDecimal wantsTarget = pctOf(monthlyIncome, wantsPct);
        BigDecimal invTarget = pctOf(monthlyIncome, invPct);
        // Cash balance and savings rate must include Uncategorized debits so real bank outflows are never hidden
        BigDecimal totalExpenses = needsSpent.add(wantsSpent).add(detUncategorized);
        BigDecimal totalOutflow = totalExpenses.add(invSpent);
        BigDecimal cashBalance = monthlyIncome.subtract(totalOutflow);
        double savingsRate = monthlyIncome.signum() > 0
                ? monthlyIncome.subtract(totalExpenses).multiply(BigDecimal.valueOf(100)).divide(monthlyIncome, 1, RoundingMode.HALF_UP).doubleValue()
                : 0.0;
        double runwayMonths = totalExpenses.signum() > 0
                ? liquidBank.divide(totalExpenses.max(BigDecimal.ONE), 1, RoundingMode.HALF_UP).doubleValue()
                : 0.0;

        // Category deltas vs 3-month baseline (Uncategorized kept strictly isolated — never SPIKE/SAVED)
        List<Map<String, Object>> categoryDeltas = new ArrayList<>();
        Set<String> allCats = new HashSet<>(curByCat.keySet());
        for (String cat : allCats) {
            BigDecimal cur = curByCat.getOrDefault(cat, BigDecimal.ZERO);
            BigDecimal sum3 = prev3SumByCat.getOrDefault(cat, BigDecimal.ZERO);
            BigDecimal avg3 = sum3.signum() > 0 ? sum3.divide(BigDecimal.valueOf(3), 2, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            String bucket = "Uncategorized".equals(cat)
                    ? "UNCATEGORIZED"
                    : (INVEST_CATS.contains(cat) ? "INVESTMENTS" : (NEEDS_CATS.contains(cat) ? "NEEDS" : "WANTS"));
            Double deltaPct = !"UNCATEGORIZED".equals(bucket) && avg3.compareTo(BigDecimal.valueOf(100)) >= 0
                    ? cur.subtract(avg3).multiply(BigDecimal.valueOf(100)).divide(avg3, 1, RoundingMode.HALF_UP).doubleValue()
                    : null;
            String status = "NORMAL";
            if (deltaPct != null && !"INVESTMENTS".equals(bucket) && !"UNCATEGORIZED".equals(bucket)) {
                if (deltaPct >= 20 && cur.subtract(avg3).compareTo(BigDecimal.valueOf(500)) >= 0) status = "SPIKE";
                else if (deltaPct <= -15 && avg3.subtract(cur).compareTo(BigDecimal.valueOf(500)) >= 0) status = "SAVED";
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("category", cat);
            row.put("bucket", bucket);
            row.put("amount", round0(cur));
            row.put("avg3m", round0(avg3));
            row.put("deltaPct", deltaPct);
            row.put("txnCount", curTxnByCat.getOrDefault(cat, 0));
            row.put("status", status);
            categoryDeltas.add(row);
        }
        categoryDeltas.sort((a, b) -> asBd(b.get("amount")).compareTo(asBd(a.get("amount"))));

        // Recurring charges / potential subscriptions (exclude placeholder merchants & uncategorized alert noise)
        List<Map<String, Object>> recurringCharges = new ArrayList<>();
        for (Map<String, Object> r : recurringRaw) {
            String merch = String.valueOf(r.get("merchant")).trim();
            String cat = String.valueOf(r.get("category"));
            if (EXCLUDED_CATS.contains(cat) || INVEST_CATS.contains(cat) || "Uncategorized".equals(cat)) continue;
            if (isPlaceholderMerchant(merch)) continue;
            BigDecimal avgAmt = asBd(r.get("avg_amt"));
            BigDecimal minAmt = asBd(r.get("min_amt"));
            BigDecimal maxAmt = asBd(r.get("max_amt"));
            if (avgAmt.compareTo(BigDecimal.valueOf(99)) < 0) continue;
            int monthsSeen = ((Number) r.get("months_seen")).intValue();
            boolean steady = maxAmt.subtract(minAmt).compareTo(avgAmt.multiply(BigDecimal.valueOf(0.45))) <= 0;
            if (!steady && monthsSeen < 3) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("merchant", merch);
            item.put("category", cat);
            item.put("monthsSeen", monthsSeen);
            item.put("avgAmount", round0(avgAmt));
            item.put("annualized", round0(avgAmt.multiply(BigDecimal.valueOf(12))));
            item.put("steadySubscription", steady);
            recurringCharges.add(item);
        }
        recurringCharges.sort((a, b) -> asBd(b.get("annualized")).compareTo(asBd(a.get("annualized"))));
        if (recurringCharges.size() > 8) recurringCharges = new ArrayList<>(recurringCharges.subList(0, 8));

        // Build concrete "What to Cut Down" plan (strictly real categorized spends only — NEVER Uncategorized or placeholder merchants)
        List<Map<String, Object>> cutDownPlan = buildCutDownPlan(
                categoryDeltas, topMerchants, wantsSpent, wantsTarget, needsSpent, needsTarget
        );
        BigDecimal totalMonthlySaving = cutDownPlan.stream()
                .map(c -> asBd(c.get("monthlySaving")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalAnnualSaving = totalMonthlySaving.multiply(BigDecimal.valueOf(12));
        BigDecimal tenYearSip = totalMonthlySaving.signum() > 0
                ? futureValueMonthlySip(totalMonthlySaving, 0.12, 120)
                : BigDecimal.ZERO;

        // Investment breakdown & 6-month consistency
        List<Map<String, Object>> investmentBreakdown = new ArrayList<>();
        for (Map<String, Object> cd : categoryDeltas) {
            if ("INVESTMENTS".equals(cd.get("bucket"))) {
                investmentBreakdown.add(cd);
            }
        }
        int monthsInvested6m = invByMonth.size();
        BigDecimal avgInv6m = invByMonth.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(BigDecimal.valueOf(Math.max(1, prev6ActiveMonths.size())), 0, RoundingMode.HALF_UP);
        BigDecimal invGap = invTarget.subtract(invSpent).max(BigDecimal.ZERO);

        // Compute honest Budget Health Score (suppresses Needs/Wants 25/25 scores when coverage < 50%)
        Map<String, Object> score = computeHealthScore(
                monthlyIncome, needsSpent, needsTarget, wantsSpent, wantsTarget,
                invSpent, invTarget, cashBalance, uncatCount, categorizedCoveragePct, lowConfidence
        );

        // Concrete Improvements list
        List<Map<String, Object>> improvements = buildImprovements(
                monthlyIncome, needsSpent, needsTarget, wantsSpent, wantsTarget,
                detUncategorized, placeholderMerchantCount, categorizedCoveragePct, lowConfidence,
                invSpent, invTarget, invGap, monthsInvested6m, cashBalance, runwayMonths,
                uncatCount, recurringCharges, totalMonthlySaving, tenYearSip
        );

        // 4 Executive Pillar Cards (strictly separated Uncategorized honesty)
        List<Map<String, Object>> pillars = buildPillars(
                monthlyIncome, needsSpent, needsTarget, wantsSpent, wantsTarget,
                detUncategorized, categorizedCoveragePct, lowConfidence,
                invSpent, invTarget, invGap, cashBalance, savingsRate, runwayMonths, detExcluded
        );

        String headline = buildHeadline(
                monthKey, monthlyIncome, totalExpenses, categorizedDebitTotal, liveDebitTotal,
                detUncategorized, placeholderMerchantCount, categorizedCoveragePct, lowConfidence,
                invSpent, invGap, totalMonthlySaving, (Integer) score.get("score"), String.valueOf(score.get("grade"))
        );

        // Merge cached local Ollama refinement if present for this user+month
        List<String> models = ollama.listInstalledModels();
        boolean ollamaAvailable = !models.isEmpty();
        String detectedModel = ollamaAvailable ? ollama.resolveActiveModel() : null;
        String cacheKey = (userId == null ? "anon" : userId) + ":" + monthKey;
        Map<String, Object> cachedAi = aiCache.get(cacheKey);
        ActiveAiJob running = userId != null ? runningJobs.get(userId) : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("monthKey", monthKey);
        out.put("healthScore", score.get("score"));
        out.put("healthGrade", score.get("grade"));
        out.put("scoreBreakdown", score.get("breakdown"));
        out.put("lowConfidence", lowConfidence);
        out.put("categorizedCoveragePct", categorizedCoveragePct);
        out.put("categorizedDebitAmount", round0(categorizedDebitTotal));
        out.put("totalDebitAmount", round0(liveDebitTotal));
        out.put("uncategorizedAmount", round0(detUncategorized));
        out.put("placeholderMerchantCount", placeholderMerchantCount);
        out.put("headline", cachedAi != null && cachedAi.get("headline") != null ? cachedAi.get("headline") : headline);
        out.put("pillars", pillars);
        out.put("cutDownPlan", cutDownPlan);
        out.put("totalPotentialMonthlySaving", round0(totalMonthlySaving));
        out.put("totalPotentialAnnualSaving", round0(totalAnnualSaving));
        out.put("tenYearSipValueAt12Pct", round0(tenYearSip));
        out.put("improvements", improvements);
        out.put("categoryDeltas", categoryDeltas);
        out.put("recurringCharges", recurringCharges);
        out.put("investmentStats", Map.of(
                "currentInvested", round0(invSpent),
                "targetInvested", round0(invTarget),
                "gap", round0(invGap),
                "monthsInvested6m", monthsInvested6m,
                "activeMonths6m", prev6ActiveMonths.size(),
                "avgMonthlyInvested6m", avgInv6m,
                "breakdown", investmentBreakdown
        ));
        out.put("uncategorizedCount", uncatCount);
        out.put("excludedCardTransfers", round0(detExcluded));
        out.put("ollamaAvailable", ollamaAvailable);
        out.put("detectedModel", detectedModel);
        out.put("aiStatus", running != null && !running.cancelled.get() ? "RUNNING" : (cachedAi != null ? "COMPLETED" : "IDLE"));
        out.put("provider", cachedAi != null ? cachedAi.get("provider") : "deterministic-deep");
        out.put("aiNotes", cachedAi != null ? cachedAi.get("aiNotes") : List.of());
        out.put("aiActionPlan", cachedAi != null ? cachedAi.get("aiActionPlan") : List.of());
        out.put("aiAnalyzedAt", cachedAi != null ? cachedAi.get("analyzedAt") : null);
        return out;
    }

    public Map<String, Object> runAiRefinement(Long userId, String monthKey) {
        String mk = parseYm(monthKey).toString();
        Map<String, Object> baseline = computeDeepInsights(userId, mk);
        if (!ollama.isReachable()) {
            return baseline;
        }
        String cacheKey = (userId == null ? "anon" : userId) + ":" + mk;
        ActiveAiJob job = new ActiveAiJob();
        if (userId != null) {
            ActiveAiJob prev = runningJobs.put(userId, job);
            if (prev != null) prev.cancel();
        }
        job.thread = Thread.currentThread();
        String model = ollama.resolveActiveModel();
        try {
            Map<String, Object> safeContext = new LinkedHashMap<>();
            safeContext.put("month", mk);
            safeContext.put("healthScore", baseline.get("healthScore"));
            safeContext.put("lowConfidence", baseline.get("lowConfidence"));
            safeContext.put("categorizedCoveragePct", baseline.get("categorizedCoveragePct"));
            safeContext.put("uncategorizedAmount", baseline.get("uncategorizedAmount"));
            safeContext.put("placeholderMerchantCount", baseline.get("placeholderMerchantCount"));
            safeContext.put("pillars", baseline.get("pillars"));
            safeContext.put("cutDownPlan", baseline.get("cutDownPlan"));
            safeContext.put("improvements", baseline.get("improvements"));
            safeContext.put("recurringCharges", baseline.get("recurringCharges"));
            safeContext.put("investmentStats", baseline.get("investmentStats"));
            safeContext.put("totalPotentialMonthlySaving", baseline.get("totalPotentialMonthlySaving"));

            String sys = """
                    You are FinVault's local Budget & Spend Coach.
                    Analyze ONLY the JSON inside <BUDGET_DATA>. Do NOT invent numbers or claim Needs/Wants are healthy if lowConfidence is true.
                    If lowConfidence is true, clearly explain that uncategorized alert rows prevent accurate Needs/Wants scoring and prioritize merchant re-sync/categorization.
                    Return STRICT JSON (no markdown) with schema:
                    {
                      "headline": "2 crisp sentences explaining spends, investments, budget standing, and top priority cut",
                      "aiNotes": ["3 to 4 sharp data-backed observations on what to cut down and what to improve"],
                      "actionPlan": [{"title":"...","impact":"e.g. Save ₹X/mo","detail":"specific action step","priority":"high|medium|low"}]
                    }
                    Limit actionPlan to 4 items.
                    <BUDGET_DATA>
                    """ + objectMapper.writeValueAsString(safeContext) + "\n</BUDGET_DATA>";

            String raw = ollama.answerJson(sys, "Generate the budget coaching JSON now.", OLLAMA_TIMEOUT_SECONDS, 550, abort -> job.cancelHttp = abort);
            if (job.cancelled.get()) {
                return computeDeepInsights(userId, mk);
            }
            JsonNode root = objectMapper.readTree(stripFences(raw));
            Map<String, Object> cached = new LinkedHashMap<>();
            String hl = root.path("headline").asText("").trim();
            if (!hl.isEmpty()) cached.put("headline", hl);
            List<String> notes = new ArrayList<>();
            if (root.path("aiNotes").isArray()) {
                for (JsonNode n : root.path("aiNotes")) {
                    String s = n.asText("").trim();
                    if (!s.isEmpty() && notes.size() < 5) notes.add(s);
                }
            }
            List<Map<String, Object>> plan = new ArrayList<>();
            if (root.path("actionPlan").isArray()) {
                for (JsonNode a : root.path("actionPlan")) {
                    String title = a.path("title").asText("").trim();
                    String detail = a.path("detail").asText("").trim();
                    if (title.isEmpty() || detail.isEmpty() || plan.size() >= 4) continue;
                    plan.add(Map.of(
                            "title", title,
                            "impact", a.path("impact").asText("").trim(),
                            "detail", detail,
                            "priority", Set.of("high", "medium", "low").contains(a.path("priority").asText("").toLowerCase(Locale.ROOT))
                                    ? a.path("priority").asText("").toLowerCase(Locale.ROOT)
                                    : "medium"
                    ));
                }
            }
            cached.put("aiNotes", notes);
            cached.put("aiActionPlan", plan);
            cached.put("provider", "ollama:" + model);
            cached.put("analyzedAt", java.time.Instant.now().toString());
            aiCache.put(cacheKey, cached);
        } catch (Exception ex) {
            if (!job.cancelled.get()) {
                log.warn("Local Ollama budget coaching skipped: {}", ex.getMessage());
            }
        } finally {
            if (userId != null) runningJobs.remove(userId, job);
        }
        return computeDeepInsights(userId, mk);
    }

    public Map<String, Object> stopAiRefinement(Long userId) {
        if (userId != null) {
            ActiveAiJob prev = runningJobs.remove(userId);
            if (prev != null) prev.cancel();
        }
        return Map.of("stopped", true);
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> answerQuestion(Long userId, String monthKey, String rawQuestion) {
        Map<String, Object> data = computeDeepInsights(userId, monthKey);
        String q = rawQuestion == null ? "" : rawQuestion.trim();
        String lower = q.toLowerCase(Locale.ROOT);

        List<Map<String, Object>> cuts = (List<Map<String, Object>>) data.get("cutDownPlan");
        List<Map<String, Object>> imps = (List<Map<String, Object>>) data.get("improvements");
        List<Map<String, Object>> recs = (List<Map<String, Object>>) data.get("recurringCharges");
        Map<String, Object> inv = (Map<String, Object>) data.get("investmentStats");

        StringBuilder answer = new StringBuilder();
        String provider = "deterministic-deep";

        if (lower.contains("cut") || lower.contains("reduce") || lower.contains("save") || lower.contains("trim")) {
            boolean isLowConf = Boolean.TRUE.equals(data.get("lowConfidence"));
            if (isLowConf && cuts.isEmpty()) {
                answer.append("Cut-down recommendations are paused for ").append(data.get("monthKey"))
                        .append(" because only ").append(data.get("categorizedCoveragePct"))
                        .append("% of debits are categorized (₹").append(fmt(data.get("uncategorizedAmount")))
                        .append(" sits in Uncategorized bank alerts");
                int ph = data.get("placeholderMerchantCount") instanceof Number pn ? pn.intValue() : 0;
                if (ph > 0) answer.append(", ").append(ph).append(" with generic alert labels");
                answer.append(").\n• Re-sync mail in Settings → Mail Sync to extract real merchant names, then run the Rules Pass or Local AI Categorizer.");
            } else {
                answer.append("Top cut-down opportunities for ").append(data.get("monthKey"))
                        .append(" (potential ₹").append(fmt(data.get("totalPotentialMonthlySaving"))).append("/mo · ₹")
                        .append(fmt(data.get("totalPotentialAnnualSaving"))).append("/yr):\n");
                for (int i = 0; i < Math.min(5, cuts.size()); i++) {
                    Map<String, Object> c = cuts.get(i);
                    answer.append("• ").append(c.get("target")).append(": save ₹").append(fmt(c.get("monthlySaving")))
                            .append("/mo (").append(c.get("reason")).append(")\n");
                }
                if (cuts.isEmpty()) answer.append("• No major discretionary overruns flagged in categorized spends this month.");
            }
        } else if (lower.contains("invest") || lower.contains("sip") || lower.contains("mutual") || lower.contains("rd") || lower.contains("fd")) {
            answer.append("Investments for ").append(data.get("monthKey")).append(": ₹")
                    .append(fmt(inv.get("currentInvested"))).append(" vs ₹").append(fmt(inv.get("targetInvested")))
                    .append(" target (gap ₹").append(fmt(inv.get("gap"))).append(").\n")
                    .append("Consistency: invested in ").append(inv.get("monthsInvested6m")).append(" of ")
                    .append(inv.get("activeMonths6m")).append(" recent months (avg ₹").append(fmt(inv.get("avgMonthlyInvested6m"))).append("/mo).");
        } else if (lower.contains("recurr") || lower.contains("subscri") || lower.contains("repeat") || lower.contains("bill")) {
            answer.append("Detected recurring charges (last 4 months):\n");
            for (Map<String, Object> r : recs) {
                answer.append("• ").append(r.get("merchant")).append(" (").append(r.get("category")).append("): ~₹")
                        .append(fmt(r.get("avgAmount"))).append("/mo · ₹").append(fmt(r.get("annualized"))).append("/yr\n");
            }
            if (recs.isEmpty()) answer.append("• No steady recurring subscriptions detected yet.");
        } else {
            answer.append(data.get("headline")).append("\n\n");
            if (!cuts.isEmpty()) {
                answer.append("Biggest cut: ").append(cuts.get(0).get("target")).append(" — save ₹")
                        .append(fmt(cuts.get(0).get("monthlySaving"))).append("/mo.\n");
            }
            if (!imps.isEmpty()) {
                answer.append("Top improvement: ").append(imps.get(0).get("title")).append(" — ").append(imps.get(0).get("detail"));
            }
            // Use local Ollama when connected for open-ended questions
            if (!q.isEmpty() && ollama.isReachable()) {
                try {
                    String sys = "You are FinVault's local Budget Coach. Answer concisely in 3-5 bullet points using ONLY this JSON:\n"
                            + objectMapper.writeValueAsString(Map.of(
                            "month", data.get("monthKey"),
                            "score", data.get("healthScore"),
                            "pillars", data.get("pillars"),
                            "cuts", cuts,
                            "improvements", imps,
                            "investments", inv,
                            "recurring", recs
                    ));
                    String ai = ollama.answerJson("{\"reply\":\"...\"} format strictly. " + sys, q, 25, 320, null);
                    JsonNode node = objectMapper.readTree(stripFences(ai));
                    String reply = node.path("reply").asText("").trim();
                    if (!reply.isEmpty()) {
                        answer = new StringBuilder(reply);
                        provider = "ollama:" + ollama.resolveActiveModel();
                    }
                } catch (Exception ignored) {
                }
            }
        }

        List<String> recommendations = imps.stream()
                .limit(4)
                .map(i -> i.get("title") + ": " + i.get("detail"))
                .toList();

        return Map.of(
                "monthKey", data.get("monthKey"),
                "answer", answer.toString().trim(),
                "provider", provider,
                "recommendations", recommendations,
                "reminders", List.of()
        );
    }

    private List<Map<String, Object>> buildCutDownPlan(
            List<Map<String, Object>> categoryDeltas,
            List<Map<String, Object>> topMerchants,
            BigDecimal wantsSpent,
            BigDecimal wantsTarget,
            BigDecimal needsSpent,
            BigDecimal needsTarget
    ) {
        List<Map<String, Object>> cuts = new ArrayList<>();

        // 1. Category spikes vs 3-month baseline (non-investment, non-uncategorized)
        for (Map<String, Object> cd : categoryDeltas) {
            if ("INVESTMENTS".equals(cd.get("bucket")) || "UNCATEGORIZED".equals(cd.get("bucket"))) continue;
            if (!"SPIKE".equals(cd.get("status"))) continue;
            BigDecimal cur = asBd(cd.get("amount"));
            BigDecimal avg = asBd(cd.get("avg3m"));
            BigDecimal save = cur.subtract(avg).max(BigDecimal.ZERO);
            if (save.compareTo(BigDecimal.valueOf(500)) < 0) continue;
            cuts.add(cutItem(
                    String.valueOf(cd.get("category")),
                    "CATEGORY_SPIKE",
                    cur,
                    avg,
                    save,
                    "Up " + cd.get("deltaPct") + "% vs your 3-month avg of ₹" + fmt(avg) + " (" + cd.get("txnCount") + " txns).",
                    asBd(cd.get("deltaPct")).compareTo(BigDecimal.valueOf(50)) >= 0 ? "high" : "medium"
            ));
        }

        // 2. Wants bucket overrun vs target (categorized Wants only)
        if (wantsTarget.signum() > 0 && wantsSpent.compareTo(wantsTarget) > 0) {
            BigDecimal over = wantsSpent.subtract(wantsTarget);
            if (over.compareTo(BigDecimal.valueOf(500)) >= 0) {
                cuts.add(cutItem(
                        "Discretionary Wants Budget",
                        "BUDGET_OVERRUN",
                        wantsSpent,
                        wantsTarget,
                        over,
                        "Categorized Wants exceeded your monthly target by ₹" + fmt(over) + ". Trimming non-essentials restores balance.",
                        "high"
                ));
            }
        }

        // 3. Top real categorized discretionary merchants (never Uncategorized or placeholder alert labels)
        int merchAdded = 0;
        for (Map<String, Object> m : topMerchants) {
            if (merchAdded >= 4) break;
            String cat = String.valueOf(m.get("category"));
            String name = String.valueOf(m.get("merchant")).trim();
            if ("Uncategorized".equals(cat) || INVEST_CATS.contains(cat) || EXCLUDED_CATS.contains(cat) || NEEDS_CATS.contains(cat)) continue;
            if (isPlaceholderMerchant(name)) continue;
            BigDecimal total = asBd(m.get("total"));
            int cnt = ((Number) m.get("txn_count")).intValue();
            if (total.compareTo(BigDecimal.valueOf(1500)) < 0 && cnt < 3) continue;
            BigDecimal suggestedCut = total.multiply(BigDecimal.valueOf(0.25)).setScale(0, RoundingMode.HALF_UP);
            if (suggestedCut.compareTo(BigDecimal.valueOf(300)) < 0) continue;
            cuts.add(cutItem(
                    name + " (" + cat + ")",
                    cnt >= 3 && total.divide(BigDecimal.valueOf(cnt), 0, RoundingMode.HALF_UP).compareTo(BigDecimal.valueOf(1000)) < 0
                            ? "FREQUENT_LEAK"
                            : "TOP_DISCRETIONARY",
                    total,
                    total.subtract(suggestedCut),
                    suggestedCut,
                    cnt + " transaction(s) this month totaling ₹" + fmt(total) + ". A 25% cap frees ₹" + fmt(suggestedCut) + "/mo.",
                    cnt >= 4 ? "high" : "medium"
            ));
            merchAdded++;
        }

        // 4. Essential Needs significantly over target
        if (needsTarget.signum() > 0 && needsSpent.compareTo(needsTarget.multiply(BigDecimal.valueOf(1.15))) > 0) {
            BigDecimal over = needsSpent.subtract(needsTarget);
            cuts.add(cutItem(
                    "Fixed Needs Ratio",
                    "NEEDS_HIGH",
                    needsSpent,
                    needsTarget,
                    over,
                    "Essentials exceed your planned share by ₹" + fmt(over) + ". Audit utilities, insurance renewals, or EMI refinancing.",
                    "medium"
            ));
        }

        cuts.sort((a, b) -> asBd(b.get("monthlySaving")).compareTo(asBd(a.get("monthlySaving"))));
        return cuts.size() > 7 ? new ArrayList<>(cuts.subList(0, 7)) : cuts;
    }

    private Map<String, Object> cutItem(String target, String kind, BigDecimal current, BigDecimal suggested, BigDecimal save, String reason, String severity) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("target", target);
        m.put("kind", kind);
        m.put("currentSpend", round0(current));
        m.put("suggestedTarget", round0(suggested));
        m.put("monthlySaving", round0(save));
        m.put("annualSaving", round0(save.multiply(BigDecimal.valueOf(12))));
        m.put("reason", reason);
        m.put("severity", severity);
        return m;
    }

    private List<Map<String, Object>> buildImprovements(
            BigDecimal income,
            BigDecimal needsSpent, BigDecimal needsTarget,
            BigDecimal wantsSpent, BigDecimal wantsTarget,
            BigDecimal uncategorizedAmt,
            int placeholderMerchantCount,
            double coveragePct,
            boolean lowConfidence,
            BigDecimal invSpent, BigDecimal invTarget, BigDecimal invGap,
            int monthsInvested6m,
            BigDecimal cashBalance,
            double runwayMonths,
            int uncatCount,
            List<Map<String, Object>> recurring,
            BigDecimal potentialSave,
            BigDecimal tenYearSip
    ) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (lowConfidence || uncatCount > 0) {
            String title = lowConfidence
                    ? "Only " + coveragePct + "% of Debits Are Categorized"
                    : "Classify " + uncatCount + " Uncategorized Txn(s)";
            String detail = "₹" + fmt(uncategorizedAmt) + " across " + uncatCount + " debit(s) sits in Uncategorized.";
            if (placeholderMerchantCount > 0) {
                detail += " " + placeholderMerchantCount + " alert row(s) have generic labels (e.g. AU Bank Card, customer, every step) because older email bodies were purged under Minimal retention — re-sync mail in Settings → Mail Sync to recover real merchant names.";
            } else {
                detail += " Run the Rules Pass or Local AI Categorizer below to separate Needs from Wants.";
            }
            out.add(imp(title, lowConfidence ? "high" : "medium", detail));
        }
        if (invGap.compareTo(BigDecimal.valueOf(500)) >= 0) {
            out.add(imp("Close ₹" + fmt(invGap) + " Investment Gap", "high",
                    "Detected investments (₹" + fmt(invSpent) + ") trail your target (₹" + fmt(invTarget) + "). Automating a SIP right after salary credit locks in compounding."));
        } else if (invSpent.signum() > 0) {
            out.add(imp("Investment Target On Track", "low",
                    "You invested ₹" + fmt(invSpent) + " across " + monthsInvested6m + " of recent months — keep SIP auto-debits active after month-end salary."));
        }
        if (potentialSave.compareTo(BigDecimal.valueOf(500)) >= 0) {
            out.add(imp("Redirect Real Cuts into Long-Term Wealth", "high",
                    "Shifting ₹" + fmt(potentialSave) + "/mo from categorized cuts into diversified equity SIPs compounds to ~₹" + fmt(tenYearSip) + " in 10 years (at 12% p.a.)."));
        }
        if (cashBalance.compareTo(BigDecimal.valueOf(5000)) >= 0 && runwayMonths >= 6 && !lowConfidence) {
            out.add(imp("Deploy Idle Monthly Surplus", "medium",
                    "With ~" + runwayMonths + " months of bank runway, move your ₹" + fmt(cashBalance) + " surplus above expenses into FD ladder, Gold, or index funds."));
        } else if (runwayMonths > 0 && runwayMonths < 3) {
            out.add(imp("Strengthen Emergency Reserve", "high",
                    "Liquid bank runway is " + runwayMonths + " months (including uncategorized debits). Aim for 3–6 months before taking on additional discretionary EMIs."));
        }
        if (!recurring.isEmpty()) {
            BigDecimal totalRecYr = recurring.stream().map(r -> asBd(r.get("annualized"))).reduce(BigDecimal.ZERO, BigDecimal::add);
            out.add(imp("Audit " + recurring.size() + " Recurring Charge(s)", "medium",
                    "Repeated identified merchants add up to ~₹" + fmt(totalRecYr) + "/yr. Cancel unused memberships or switch to annual discounts."));
        }
        if (!lowConfidence && uncatCount == 0 && income.signum() > 0
                && wantsSpent.compareTo(wantsTarget) <= 0 && needsSpent.compareTo(needsTarget) <= 0 && invGap.signum() == 0) {
            out.add(imp("All 3 Buckets Within Target", "low",
                    "Needs, Wants, and Investments all meet your monthly budget split — consider stepping up Investments by 5% next quarter."));
        }
        return out;
    }

    private List<Map<String, Object>> buildPillars(
            BigDecimal income,
            BigDecimal needsSpent, BigDecimal needsTarget,
            BigDecimal wantsSpent, BigDecimal wantsTarget,
            BigDecimal uncategorizedAmt,
            double coveragePct,
            boolean lowConfidence,
            BigDecimal invSpent, BigDecimal invTarget, BigDecimal invGap,
            BigDecimal cashBalance,
            double savingsRate,
            double runwayMonths,
            BigDecimal excluded
    ) {
        List<Map<String, Object>> out = new ArrayList<>();
        double needsUse = needsTarget.signum() > 0 ? needsSpent.multiply(BigDecimal.valueOf(100)).divide(needsTarget, 0, RoundingMode.HALF_UP).doubleValue() : 0;
        double wantsUse = wantsTarget.signum() > 0 ? wantsSpent.multiply(BigDecimal.valueOf(100)).divide(wantsTarget, 0, RoundingMode.HALF_UP).doubleValue() : 0;
        double invUse = invTarget.signum() > 0 ? invSpent.multiply(BigDecimal.valueOf(100)).divide(invTarget, 0, RoundingMode.HALF_UP).doubleValue() : 0;

        String needsDetail = lowConfidence && needsSpent.signum() == 0
                ? "Only " + coveragePct + "% of debits are categorized — ₹" + fmt(uncategorizedAmt) + " sits in Uncategorized alerts, so real Needs are not yet separated."
                : needsTarget.signum() > 0
                    ? Math.round(needsUse) + "% of ₹" + fmt(needsTarget) + " target (categorized rent, groceries, bills, EMIs)."
                    : "Categorize bills to track essentials vs target.";
        out.add(pillar("Spends & Needs", lowConfidence && needsSpent.signum() == 0 ? "₹0 classified" : "₹" + fmt(needsSpent),
                needsDetail,
                lowConfidence ? "warn" : (needsUse > 110 ? "danger" : (needsUse > 95 ? "warn" : "accent"))));

        StringBuilder wantsDetail = new StringBuilder();
        if (wantsTarget.signum() > 0) {
            wantsDetail.append(Math.round(wantsUse)).append("% of ₹").append(fmt(wantsTarget)).append(" target (categorized only)");
        } else {
            wantsDetail.append("Categorized discretionary shopping, dining & lifestyle");
        }
        if (uncategorizedAmt.signum() > 0) wantsDetail.append(" · ₹").append(fmt(uncategorizedAmt)).append(" Uncategorized excluded");
        if (excluded.signum() > 0) wantsDetail.append(" · ₹").append(fmt(excluded)).append(" card/self excluded");
        wantsDetail.append('.');
        out.add(pillar("Categorized Wants", "₹" + fmt(wantsSpent),
                wantsDetail.toString(),
                lowConfidence && wantsSpent.signum() == 0 ? "neutral" : (wantsUse > 100 ? "danger" : (wantsUse > 80 ? "warn" : "accent"))));

        out.add(pillar("Investments & Gap", "₹" + fmt(invSpent),
                invTarget.signum() > 0 ? Math.round(invUse) + "% of ₹" + fmt(invTarget) + " target" + (invGap.signum() > 0 ? " · Gap ₹" + fmt(invGap) : " · Goal met") : "MF, Stocks, FD, RD, Gold & PPF detected from mail.",
                invGap.signum() > 0 && invUse < 60 ? "warn" : "gold"));

        String surplusDetail = income.signum() > 0
                ? savingsRate + "% unspent" + (uncategorizedAmt.signum() > 0 ? " (incl. ₹" + fmt(uncategorizedAmt) + " uncat debit)" : "") + (runwayMonths > 0 ? " · " + runwayMonths + " mo bank runway." : ".")
                : "Set monthly income or sync salary mail to score savings.";
        out.add(pillar("Surplus & Runway", (cashBalance.signum() >= 0 ? "+" : "") + "₹" + fmt(cashBalance),
                surplusDetail,
                cashBalance.signum() < 0 ? "danger" : "accent"));
        return out;
    }

    Map<String, Object> computeHealthScore(
            BigDecimal income,
            BigDecimal needsSpent, BigDecimal needsTarget,
            BigDecimal wantsSpent, BigDecimal wantsTarget,
            BigDecimal invSpent, BigDecimal invTarget,
            BigDecimal cashBalance,
            int uncatCount
    ) {
        return computeHealthScore(income, needsSpent, needsTarget, wantsSpent, wantsTarget,
                invSpent, invTarget, cashBalance, uncatCount, 100.0, false);
    }

    Map<String, Object> computeHealthScore(
            BigDecimal income,
            BigDecimal needsSpent, BigDecimal needsTarget,
            BigDecimal wantsSpent, BigDecimal wantsTarget,
            BigDecimal invSpent, BigDecimal invTarget,
            BigDecimal cashBalance,
            int uncatCount,
            double coveragePct,
            boolean lowConfidence
    ) {
        Integer needsScore = lowConfidence
                ? null
                : (needsTarget.signum() <= 0 ? 15 : (needsSpent.compareTo(needsTarget) <= 0 ? 25 : (needsSpent.compareTo(needsTarget.multiply(BigDecimal.valueOf(1.15))) <= 0 ? 16 : 8)));
        Integer wantsScore = lowConfidence
                ? null
                : (wantsTarget.signum() <= 0 ? 15 : (wantsSpent.compareTo(wantsTarget) <= 0 ? 25 : (wantsSpent.compareTo(wantsTarget.multiply(BigDecimal.valueOf(1.2))) <= 0 ? 14 : 6)));
        int invScore = invTarget.signum() <= 0 ? 10 : Math.min(25, (int) Math.round(invSpent.doubleValue() * 25.0 / Math.max(1.0, invTarget.doubleValue())));
        int cashScore = income.signum() <= 0 ? 8 : (cashBalance.signum() >= 0 ? 15 : 5);
        int hygieneScore = uncatCount == 0 ? 10 : (coveragePct >= 85 ? 8 : (coveragePct >= 50 ? 5 : 1));
        Integer total = lowConfidence
                ? null
                : Math.max(0, Math.min(100, (needsScore != null ? needsScore : 0) + (wantsScore != null ? wantsScore : 0) + invScore + cashScore + hygieneScore));
        String grade = lowConfidence
                ? "Low Data Coverage"
                : (total >= 82 ? "Excellent" : (total >= 65 ? "Strong" : (total >= 45 ? "Needs Tuning" : "Attention Needed")));
        Map<String, Object> breakdown = new LinkedHashMap<>();
        breakdown.put("needs", needsScore);
        breakdown.put("wants", wantsScore);
        breakdown.put("investments", invScore);
        breakdown.put("cashflow", cashScore);
        breakdown.put("hygiene", hygieneScore);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("score", total);
        result.put("grade", grade);
        result.put("breakdown", breakdown);
        return result;
    }

    private String buildHeadline(
            String monthKey,
            BigDecimal income,
            BigDecimal totalExpenses,
            BigDecimal categorizedDebitTotal,
            BigDecimal liveDebitTotal,
            BigDecimal uncategorizedAmt,
            int placeholderMerchantCount,
            double coveragePct,
            boolean lowConfidence,
            BigDecimal invested,
            BigDecimal invGap,
            BigDecimal potentialCut,
            Integer score,
            String grade
    ) {
        if (income.signum() <= 0 && liveDebitTotal.signum() <= 0 && totalExpenses.signum() <= 0) {
            return "No income or debit transactions recorded for " + monthKey + " yet. Pick a recent month with synced mail or run Auto-Sync Salary Months.";
        }
        if (lowConfidence) {
            StringBuilder sb = new StringBuilder();
            sb.append("Only ").append(coveragePct).append("% of ").append(monthKey)
                    .append(" debits (₹").append(fmt(categorizedDebitTotal)).append(" of ₹").append(fmt(liveDebitTotal))
                    .append(") are categorized. ₹").append(fmt(uncategorizedAmt)).append(" sits in Uncategorized bank alerts");
            if (placeholderMerchantCount > 0) {
                sb.append(" (").append(placeholderMerchantCount).append(" with missing merchant names from older syncs)");
            }
            sb.append(" — Needs/Wants score and cut-down targets are paused until merchants are re-synced and classified.");
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder();
        sb.append(monthKey).append(" scored ").append(score).append("/100 (").append(grade).append("): ")
                .append("₹").append(fmt(totalExpenses)).append(" spent and ₹").append(fmt(invested)).append(" invested")
                .append(income.signum() > 0 ? " against ₹" + fmt(income) + " income." : ".");
        if (potentialCut.compareTo(BigDecimal.valueOf(500)) >= 0) {
            sb.append(" Flagged cuts can free ~₹").append(fmt(potentialCut)).append("/mo");
            if (invGap.signum() > 0) sb.append(" to close your ₹").append(fmt(invGap)).append(" investment gap.");
            else sb.append(" for additional savings.");
        } else if (invGap.signum() > 0) {
            sb.append(" Closing your ₹").append(fmt(invGap)).append(" investment gap will lift your score.");
        }
        return sb.toString();
    }

    private boolean isPlaceholderMerchant(String name) {
        if (name == null) return true;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        if (lower.length() < 3 || PLACEHOLDER_MERCHANTS.contains(lower)) return true;
        return lower.startsWith("nav of ") || lower.startsWith("our toll-free")
                || lower.startsWith("every step") || lower.matches("^\\d{2}[/-]\\d{2}[/-]\\d{2,4}$");
    }

    private Map<String, Object> pillar(String title, String metric, String detail, String tone) {
        return Map.of("title", title, "metric", metric, "detail", detail, "tone", tone);
    }

    private Map<String, Object> imp(String title, String priority, String detail) {
        return Map.of("title", title, "priority", priority, "detail", detail);
    }

    static BigDecimal futureValueMonthlySip(BigDecimal monthlyAmount, double annualRate, int months) {
        if (monthlyAmount == null || monthlyAmount.signum() <= 0 || months <= 0) return BigDecimal.ZERO;
        double r = annualRate / 12.0;
        double p = monthlyAmount.doubleValue();
        double fv = p * ((Math.pow(1.0 + r, months) - 1.0) / r) * (1.0 + r);
        return BigDecimal.valueOf(fv).setScale(0, RoundingMode.HALF_UP);
    }

    private YearMonth parseYm(String raw) {
        if (raw != null && raw.matches("^\\d{4}-\\d{2}$")) {
            try { return YearMonth.parse(raw); } catch (Exception ignored) {}
        }
        return YearMonth.now();
    }

    private BigDecimal pctOf(BigDecimal base, int pct) {
        return base.multiply(BigDecimal.valueOf(pct)).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
    }

    private BigDecimal round0(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v.setScale(0, RoundingMode.HALF_UP);
    }

    private String fmt(Object o) {
        return asBd(o).setScale(0, RoundingMode.HALF_UP).toPlainString();
    }

    private BigDecimal asBd(Object o) {
        if (o == null) return BigDecimal.ZERO;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try { return new BigDecimal(o.toString().trim()); } catch (Exception e) { return BigDecimal.ZERO; }
    }

    private String stripFences(String raw) {
        if (raw == null) return "{}";
        String c = raw.trim();
        if (c.startsWith("```")) {
            c = c.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int s = c.indexOf('{');
        int e = c.lastIndexOf('}');
        return (s >= 0 && e > s) ? c.substring(s, e + 1) : c;
    }
}
