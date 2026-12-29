package com.finvault.budget;

import com.finvault.security.AuthController;
import com.finvault.transactions.TransactionCategorizerService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/budget")
public class BudgetController {

    private static final Pattern SALARY_KEYWORD_PAT = Pattern.compile(
            "(?i)(SALARY|SAL\\s*CR|PAYROLL|ICSP/SALARY|SALARY[-\\s]|REMUNERATION|STIPEND)"
    );
    private static final Pattern NON_SALARY_PAT = Pattern.compile(
            "(?i)(CARD|BBPS|RD\\s*CLOS|FD\\s*CLOS|OVERNIGHT|MUTUAL\\s*FUND|REDEMPTION|REFUND|CASHBACK|REVERSAL|DIVIDEND|INTEREST\\s*CR|LOAN|DISBURS)"
    );

    private static final String INVEST_CATS_SQL = "('Investments','Mutual Funds','Stocks & Equity','FD Deposit','RD Deposit','Gold & Metals','PPF & NPS')";
    private static final String NEEDS_CATS_SQL = "('Rent & Housing','EMI & Loans','Utilities & Telecom','Groceries','Healthcare','Insurance','Education','Transport','Fuel','Fees & Charges')";
    private static final String EXCLUDED_CATS_SQL = "('Credit Card Payment','Self Transfer')";
    private static final String NORM_CAT_SQL = "COALESCE(NULLIF(TRIM(category), ''), 'Uncategorized')";

    private final JdbcTemplate jdbc;
    private final TransactionCategorizerService rulesCategorizer;
    private final AiTransactionCategorizerService aiCategorizer;
    private final BudgetInsightsService budgetInsights;

    public BudgetController(
            JdbcTemplate jdbc,
            TransactionCategorizerService rulesCategorizer,
            AiTransactionCategorizerService aiCategorizer,
            BudgetInsightsService budgetInsights
    ) {
        this.jdbc = jdbc;
        this.rulesCategorizer = rulesCategorizer;
        this.aiCategorizer = aiCategorizer;
        this.budgetInsights = budgetInsights;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(@RequestParam(required = false) String month, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        YearMonth nowYm = YearMonth.now();
        String monthKey = parseYearMonth(month, nowYm).toString();

        List<Map<String, Object>> availableMonths = jdbc.queryForList(
                userId != null
                        ? """
                        WITH months AS (
                            SELECT TO_CHAR(txn_date, 'YYYY-MM') AS month_key,
                                   COUNT(*) AS txn_count
                            FROM transactions
                            WHERE user_id = ?
                            GROUP BY TO_CHAR(txn_date, 'YYYY-MM')
                        )
                        SELECT m.month_key,
                               m.txn_count,
                               EXISTS(
                                   SELECT 1 FROM budget_plans p
                                   WHERE p.month_key = m.month_key AND p.user_id = ?
                               ) AS has_plan
                        FROM months m
                        ORDER BY m.month_key DESC
                        LIMIT 36
                        """
                        : """
                        WITH months AS (
                            SELECT TO_CHAR(txn_date, 'YYYY-MM') AS month_key,
                                   COUNT(*) AS txn_count
                            FROM transactions
                            GROUP BY TO_CHAR(txn_date, 'YYYY-MM')
                        )
                        SELECT m.month_key,
                               m.txn_count,
                               EXISTS(SELECT 1 FROM budget_plans p WHERE p.month_key = m.month_key) AS has_plan
                        FROM months m
                        ORDER BY m.month_key DESC
                        LIMIT 36
                        """,
                userId != null ? new Object[]{userId, userId} : new Object[]{}
        );

        List<Map<String, Object>> salaryHistory = buildSalaryHistory(userId, availableMonths, nowYm);
        Map<String, Object> salaryByMonth = new HashMap<>();
        for (Map<String, Object> s : salaryHistory) {
            salaryByMonth.put(String.valueOf(s.get("monthKey")), s);
        }
        BigDecimal avgSalary = computeMedianSalary(salaryHistory);
        Map<String, Object> latestCreditedSalary = salaryHistory.stream()
                .filter(s -> Boolean.TRUE.equals(s.get("detected")))
                .findFirst()
                .orElse(null);

        @SuppressWarnings("unchecked")
        Map<String, Object> selectedSalaryCheck = (Map<String, Object>) salaryByMonth.getOrDefault(
                monthKey,
                emptySalaryCheck(YearMonth.parse(monthKey), nowYm, avgSalary)
        );

        Map<String, Object> current = buildPlan(userId, monthKey, selectedSalaryCheck, avgSalary, latestCreditedSalary);
        List<Map<String, Object>> all = listAll(req);

        List<Map<String, Object>> categoryBreakdown = jdbc.queryForList(
                userId != null
                        ? """
                        SELECT COALESCE(NULLIF(category, ''), 'Uncategorized') AS category,
                               COUNT(*) AS txn_count,
                               COALESCE(SUM(amount), 0) AS total
                        FROM transactions
                        WHERE user_id = ? AND txn_type = 'DEBIT' AND TO_CHAR(txn_date, 'YYYY-MM') = ?
                          AND COALESCE(category, '') NOT IN """ + " " + EXCLUDED_CATS_SQL + """
                        GROUP BY 1
                        ORDER BY total DESC
                        """
                        : """
                        SELECT COALESCE(NULLIF(category, ''), 'Uncategorized') AS category,
                               COUNT(*) AS txn_count,
                               COALESCE(SUM(amount), 0) AS total
                        FROM transactions
                        WHERE txn_type = 'DEBIT' AND TO_CHAR(txn_date, 'YYYY-MM') = ?
                          AND COALESCE(category, '') NOT IN """ + " " + EXCLUDED_CATS_SQL + """
                        GROUP BY 1
                        ORDER BY total DESC
                        """,
                userId != null ? new Object[]{userId, monthKey} : new Object[]{monthKey}
        );

        List<Map<String, Object>> detectedRecurring = jdbc.queryForList(
                userId != null
                        ? """
                        SELECT category,
                               LEFT(merchant, 64) AS label,
                               COUNT(*) AS txn_count,
                               COALESCE(SUM(amount), 0) AS amount,
                               CASE
                                 WHEN category IN """ + " " + INVEST_CATS_SQL + " THEN 'INVESTMENTS' "
                               + "WHEN category IN " + NEEDS_CATS_SQL + " THEN 'NEEDS' "
                               + "ELSE 'WANTS' END AS bucket "
                               + """
                        FROM transactions
                        WHERE user_id = ? AND txn_type = 'DEBIT' AND TO_CHAR(txn_date, 'YYYY-MM') = ?
                          AND category IN """ + " " + "('Investments','Mutual Funds','Stocks & Equity','FD Deposit','RD Deposit','Gold & Metals','PPF & NPS','Rent & Housing','EMI & Loans','Insurance','Utilities & Telecom','Groceries','Entertainment')" + """
                        GROUP BY category, LEFT(merchant, 64)
                        ORDER BY amount DESC
                        LIMIT 20
                        """
                        : """
                        SELECT category,
                               LEFT(merchant, 64) AS label,
                               COUNT(*) AS txn_count,
                               COALESCE(SUM(amount), 0) AS amount,
                               CASE
                                 WHEN category IN """ + " " + INVEST_CATS_SQL + " THEN 'INVESTMENTS' "
                               + "WHEN category IN " + NEEDS_CATS_SQL + " THEN 'NEEDS' "
                               + "ELSE 'WANTS' END AS bucket "
                               + """
                        FROM transactions
                        WHERE txn_type = 'DEBIT' AND TO_CHAR(txn_date, 'YYYY-MM') = ?
                          AND category IN """ + " " + "('Investments','Mutual Funds','Stocks & Equity','FD Deposit','RD Deposit','Gold & Metals','PPF & NPS','Rent & Housing','EMI & Loans','Insurance','Utilities & Telecom','Groceries','Entertainment')" + """
                        GROUP BY category, LEFT(merchant, 64)
                        ORDER BY amount DESC
                        LIMIT 20
                        """,
                userId != null ? new Object[]{userId, monthKey} : new Object[]{monthKey}
        );

        List<Map<String, Object>> monthlyHistory = jdbc.queryForList(
                userId != null
                        ? "SELECT TO_CHAR(txn_date, 'YYYY-MM') AS month_key, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS income, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " IN " + INVEST_CATS_SQL + " THEN amount ELSE 0 END), 0) AS investments, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " IN " + NEEDS_CATS_SQL + " THEN amount ELSE 0 END), 0) AS needs, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " NOT IN " + INVEST_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + NEEDS_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + EXCLUDED_CATS_SQL + " AND " + NORM_CAT_SQL + " <> 'Uncategorized' THEN amount ELSE 0 END), 0) AS wants, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " = 'Uncategorized' THEN amount ELSE 0 END), 0) AS uncategorized "
                        + "FROM transactions WHERE user_id = ? GROUP BY 1 ORDER BY 1 DESC LIMIT 12"
                        : "SELECT TO_CHAR(txn_date, 'YYYY-MM') AS month_key, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS income, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " IN " + INVEST_CATS_SQL + " THEN amount ELSE 0 END), 0) AS investments, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " IN " + NEEDS_CATS_SQL + " THEN amount ELSE 0 END), 0) AS needs, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " NOT IN " + INVEST_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + NEEDS_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + EXCLUDED_CATS_SQL + " AND " + NORM_CAT_SQL + " <> 'Uncategorized' THEN amount ELSE 0 END), 0) AS wants, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND " + NORM_CAT_SQL + " = 'Uncategorized' THEN amount ELSE 0 END), 0) AS uncategorized "
                        + "FROM transactions GROUP BY 1 ORDER BY 1 DESC LIMIT 12",
                userId != null ? new Object[]{userId} : new Object[]{}
        );
        List<Map<String, Object>> enrichedHistory = new ArrayList<>();
        for (int i = monthlyHistory.size() - 1; i >= 0; i--) {
            Map<String, Object> row = monthlyHistory.get(i);
            String mk = String.valueOf(row.get("month_key"));
            BigDecimal inc = asBd(row.get("income"));
            BigDecimal needs = asBd(row.get("needs"));
            BigDecimal wants = asBd(row.get("wants"));
            BigDecimal uncatAmt = asBd(row.get("uncategorized"));
            BigDecimal inv = asBd(row.get("investments"));
            BigDecimal totalExp = needs.add(wants).add(uncatAmt);
            BigDecimal totalOut = totalExp.add(inv);
            @SuppressWarnings("unchecked")
            Map<String, Object> sRow = (Map<String, Object>) salaryByMonth.get(mk);
            BigDecimal detectedSal = sRow != null && Boolean.TRUE.equals(sRow.get("detected"))
                    ? asBd(sRow.get("salaryAmount")) : BigDecimal.ZERO;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("monthKey", mk);
            item.put("salary", detectedSal);
            item.put("income", inc);
            item.put("needs", needs);
            item.put("wants", wants);
            item.put("uncategorized", uncatAmt);
            item.put("investments", inv);
            item.put("expenses", totalExp);
            item.put("outflow", totalOut);
            item.put("savings", inc.subtract(totalExp));
            enrichedHistory.add(item);
        }

        Map<String, Object> snapRaw = jdbc.queryForMap(
                userId != null
                        ? """
                        SELECT
                            COALESCE(SUM(CASE WHEN asset_type='BANK' THEN current_value ELSE 0 END), 0) AS bank,
                            COALESCE(SUM(CASE WHEN asset_type='FD' THEN current_value ELSE 0 END), 0) AS fd,
                            COALESCE(SUM(CASE WHEN asset_type='RD' THEN current_value ELSE 0 END), 0) AS rd,
                            COALESCE(SUM(CASE WHEN asset_type='STOCK' THEN current_value ELSE 0 END), 0) AS stocks,
                            COALESCE(SUM(CASE WHEN asset_type='MF' THEN current_value ELSE 0 END), 0) AS mutualFunds,
                            COALESCE(SUM(current_value), 0) AS total
                        FROM holdings WHERE user_id = ?
                        """
                        : """
                        SELECT
                            COALESCE(SUM(CASE WHEN asset_type='BANK' THEN current_value ELSE 0 END), 0) AS bank,
                            COALESCE(SUM(CASE WHEN asset_type='FD' THEN current_value ELSE 0 END), 0) AS fd,
                            COALESCE(SUM(CASE WHEN asset_type='RD' THEN current_value ELSE 0 END), 0) AS rd,
                            COALESCE(SUM(CASE WHEN asset_type='STOCK' THEN current_value ELSE 0 END), 0) AS stocks,
                            COALESCE(SUM(CASE WHEN asset_type='MF' THEN current_value ELSE 0 END), 0) AS mutualFunds,
                            COALESCE(SUM(current_value), 0) AS total
                        FROM holdings
                        """,
                userId != null ? new Object[]{userId} : new Object[]{}
        );

        Integer uncat = userId != null
                ? jdbc.queryForObject(
                        "SELECT COUNT(*) FROM transactions WHERE category = 'Uncategorized' AND user_id = ?",
                        Integer.class, userId)
                : jdbc.queryForObject(
                        "SELECT COUNT(*) FROM transactions WHERE category = 'Uncategorized'",
                        Integer.class);

        List<String> insights = buildInsights(current, selectedSalaryCheck, latestCreditedSalary, avgSalary, categoryBreakdown, uncat != null ? uncat : 0);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("currentBudget", current);
        result.put("allBudgets", all);
        result.put("availableMonths", availableMonths);
        result.put("salaryCheck", selectedSalaryCheck);
        result.put("salaryHistory", salaryHistory);
        result.put("avgSalary", avgSalary);
        result.put("latestSalary", latestCreditedSalary);
        result.put("categoryBreakdown", categoryBreakdown);
        result.put("detectedRecurring", detectedRecurring);
        result.put("monthlyHistory", enrichedHistory);
        result.put("holdingsSnapshot", snapRaw);
        result.put("uncategorizedTxnCount", uncat != null ? uncat : 0);
        result.put("insights", insights);
        return result;
    }

    @PostMapping("/auto-sync-salaries")
    @Transactional
    public Map<String, Object> autoSyncSalaries(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        YearMonth nowYm = YearMonth.now();
        List<Map<String, Object>> salaryHistory = buildSalaryHistory(userId, List.of(), nowYm);
        int synced = 0;
        int skippedVerified = 0;
        for (Map<String, Object> s : salaryHistory) {
            if (!Boolean.TRUE.equals(s.get("detected"))) continue;
            String mk = String.valueOf(s.get("monthKey"));
            BigDecimal salAmt = asBd(s.get("salaryAmount"));
            if (salAmt.signum() <= 0) continue;

            List<Map<String, Object>> existing = userId != null
                    ? jdbc.queryForList("SELECT id, user_verified FROM budget_plans WHERE user_id = ? AND month_key = ? LIMIT 1", userId, mk)
                    : jdbc.queryForList("SELECT id, user_verified FROM budget_plans WHERE month_key = ? LIMIT 1", mk);
            if (!existing.isEmpty() && Boolean.TRUE.equals(existing.get(0).get("user_verified"))) {
                skippedVerified++;
                continue;
            }
            Map<String, Object> detected = fetchMonthDetected(userId, mk);
            String note = "Auto-detected month-end salary (" + s.get("salaryDate") + " · " + s.get("merchant") + ")";
            jdbc.update(
                    """
                    INSERT INTO budget_plans (user_id, month_key, monthly_income, needs_pct, wants_pct, investments_pct,
                        needs_spent, wants_spent, investments_spent, user_verified, source, notes, updated_at)
                    VALUES (?, ?, ?, 50, 30, 20, ?, ?, ?, FALSE, 'MAIL_SALARY_AUTO', ?, NOW())
                    ON CONFLICT ((COALESCE(user_id, 0)), month_key) DO UPDATE SET
                        monthly_income = EXCLUDED.monthly_income,
                        needs_spent = EXCLUDED.needs_spent,
                        wants_spent = EXCLUDED.wants_spent,
                        investments_spent = EXCLUDED.investments_spent,
                        source = 'MAIL_SALARY_AUTO',
                        notes = EXCLUDED.notes,
                        updated_at = NOW()
                    """,
                    userId, mk, salAmt,
                    asBd(detected.get("needs")), asBd(detected.get("wants")), asBd(detected.get("investments")),
                    note
            );
            synced++;
        }
        return Map.of("syncedMonths", synced, "skippedVerified", skippedVerified, "checkedMonths", salaryHistory.size());
    }

    @GetMapping("/month/{monthKey}")
    public Map<String, Object> monthPlan(@PathVariable String monthKey, HttpServletRequest req) {
        return buildPlan(AuthController.extractUserId(req).orElse(null), monthKey, null, BigDecimal.ZERO, null);
    }

    @GetMapping("/all")
    public List<Map<String, Object>> listAll(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        List<String> months = userId != null
                ? jdbc.queryForList(
                        "SELECT month_key FROM budget_plans WHERE user_id = ? ORDER BY month_key DESC LIMIT 24",
                        String.class, userId)
                : jdbc.queryForList(
                        "SELECT month_key FROM budget_plans ORDER BY month_key DESC LIMIT 24",
                        String.class);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String m : months) out.add(buildPlan(userId, m, null, BigDecimal.ZERO, null));
        return out;
    }

    @PostMapping("/save")
    @Transactional
    public Map<String, Object> save(@RequestBody SaveBudgetRequest req, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        String monthKey = req.monthKey() == null || req.monthKey().isBlank() ? YearMonth.now().toString() : req.monthKey().trim();
        BigDecimal nPct = nz(req.needsPct(), BigDecimal.valueOf(50));
        BigDecimal wPct = nz(req.wantsPct(), BigDecimal.valueOf(30));
        BigDecimal iPct = nz(req.investmentsPct(), BigDecimal.valueOf(20));
        Long planId = jdbc.queryForObject(
                """
                INSERT INTO budget_plans (user_id, month_key, monthly_income, needs_pct, wants_pct, investments_pct,
                    needs_spent, wants_spent, investments_spent, user_verified, source, notes, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                ON CONFLICT ((COALESCE(user_id, 0)), month_key) DO UPDATE SET
                    monthly_income = EXCLUDED.monthly_income,
                    needs_pct = EXCLUDED.needs_pct,
                    wants_pct = EXCLUDED.wants_pct,
                    investments_pct = EXCLUDED.investments_pct,
                    needs_spent = EXCLUDED.needs_spent,
                    wants_spent = EXCLUDED.wants_spent,
                    investments_spent = EXCLUDED.investments_spent,
                    user_verified = EXCLUDED.user_verified,
                    source = EXCLUDED.source,
                    notes = EXCLUDED.notes,
                    updated_at = NOW()
                RETURNING id
                """,
                Long.class,
                userId, monthKey, nz(req.monthlyIncome()),
                nPct, wPct, iPct,
                nz(req.needsSpent()), nz(req.wantsSpent()), nz(req.investmentsSpent()),
                Boolean.TRUE.equals(req.userVerified()),
                req.source() != null ? req.source() : "MANUAL",
                req.notes()
        );
        if (planId != null && req.lineItems() != null) {
            jdbc.update("DELETE FROM budget_line_items WHERE plan_id = ?", planId);
            for (var item : req.lineItems()) {
                if (item.label() == null || item.label().isBlank()) continue;
                jdbc.update(
                        """
                        INSERT INTO budget_line_items (plan_id, bucket, item_key, label, planned_amount, actual_amount, paid, detected_from_mail, user_verified, matched_txn_count, source_note)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        planId, item.bucket() != null ? item.bucket() : "NEEDS",
                        item.itemKey() != null ? item.itemKey() : item.label().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_"),
                        item.label().trim(),
                        nz(item.plannedAmount()), nz(item.actualAmount()),
                        Boolean.TRUE.equals(item.paid()), Boolean.TRUE.equals(item.detectedFromMail()),
                        Boolean.TRUE.equals(item.userVerified()), item.matchedTxnCount() != null ? item.matchedTxnCount() : 0,
                        item.sourceNote()
                );
            }
        }
        return buildPlan(userId, monthKey, null, BigDecimal.ZERO, null);
    }

    @PostMapping("/month/{monthKey}/sync-from-mail")
    public Map<String, Object> syncFromMail(@PathVariable String monthKey, HttpServletRequest req) {
        return buildPlan(AuthController.extractUserId(req).orElse(null), monthKey, null, BigDecimal.ZERO, null);
    }

    @PostMapping("/recategorize-transactions")
    public Map<String, Object> recategorize(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        return rulesCategorizer.recategorizeUser(userId);
    }

    @GetMapping("/ai-categorize/health")
    public Map<String, Object> aiHealth() {
        return aiCategorizer.health();
    }

    @GetMapping("/ai-categorize/status")
    public Map<String, Object> aiStatus() {
        return aiCategorizer.getStatus();
    }

    @PostMapping("/ai-categorize/start")
    public Map<String, Object> aiStart(@RequestBody(required = false) Map<String, Object> body, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        int maxMerchants = body != null && body.get("maxMerchants") instanceof Number n ? n.intValue() : 0;
        return aiCategorizer.start(userId, maxMerchants);
    }

    @PostMapping("/ai-categorize/stop")
    public Map<String, Object> aiStop() {
        return aiCategorizer.stop();
    }

    @GetMapping("/deep-insights")
    public Map<String, Object> deepInsights(
            @RequestParam(required = false) String month,
            HttpServletRequest req
    ) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        return budgetInsights.computeDeepInsights(userId, month);
    }

    @PostMapping("/deep-insights/ai-refine")
    public Map<String, Object> refineDeepInsights(
            @RequestBody(required = false) Map<String, String> body,
            HttpServletRequest req
    ) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        String month = body != null ? body.get("monthKey") : null;
        return budgetInsights.runAiRefinement(userId, month);
    }

    @PostMapping("/deep-insights/stop")
    public Map<String, Object> stopDeepInsights(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        return budgetInsights.stopAiRefinement(userId);
    }

    @PostMapping("/assistant")
    public Map<String, Object> assistant(@RequestBody Map<String, String> body, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        String mk = body.getOrDefault("monthKey", YearMonth.now().toString());
        String question = body.getOrDefault("question", "");
        return budgetInsights.answerQuestion(userId, mk, question);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        int rows = userId != null
                ? jdbc.update("DELETE FROM budget_plans WHERE id = ? AND user_id = ?", id, userId)
                : jdbc.update("DELETE FROM budget_plans WHERE id = ?", id);
        return rows > 0 ? ResponseEntity.noContent().build() : ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }

    private List<Map<String, Object>> buildSalaryHistory(Long userId, List<Map<String, Object>> availableMonths, YearMonth nowYm) {
        List<Map<String, Object>> credits = jdbc.queryForList(
                userId != null
                        ? """
                        SELECT txn_date, merchant, description, amount, source
                        FROM transactions
                        WHERE user_id = ? AND txn_type = 'CREDIT' AND amount >= 10000
                        ORDER BY txn_date DESC, amount DESC
                        """
                        : """
                        SELECT txn_date, merchant, description, amount, source
                        FROM transactions
                        WHERE txn_type = 'CREDIT' AND amount >= 10000
                        ORDER BY txn_date DESC, amount DESC
                        """,
                userId != null ? new Object[]{userId} : new Object[]{}
        );

        Set<String> planMonths = new HashSet<>(userId != null
                ? jdbc.queryForList("SELECT month_key FROM budget_plans WHERE user_id = ?", String.class, userId)
                : jdbc.queryForList("SELECT month_key FROM budget_plans", String.class));

        Map<String, Map<String, Object>> bestByMonth = new LinkedHashMap<>();
        for (Map<String, Object> c : credits) {
            LocalDate d = ((Date) c.get("txn_date")).toLocalDate();
            String merchant = c.get("merchant") != null ? String.valueOf(c.get("merchant")) : "";
            String desc = c.get("description") != null ? String.valueOf(c.get("description")) : "";
            String combined = merchant + " " + desc;
            BigDecimal amt = asBd(c.get("amount"));
            String src = c.get("source") != null ? String.valueOf(c.get("source")) : "EMAIL_BODY";

            if (NON_SALARY_PAT.matcher(combined).find()) continue;
            boolean kwMatch = SALARY_KEYWORD_PAT.matcher(combined).find();
            YearMonth creditYm = YearMonth.from(d);
            int lastDay = d.lengthOfMonth();
            boolean monthEndWindow = d.getDayOfMonth() >= Math.max(1, lastDay - 6);
            if (!kwMatch && !(monthEndWindow && amt.compareTo(BigDecimal.valueOf(15000)) >= 0)) continue;

            // Month-end salary credited in month M funds budget month M+1 (e.g. Nov 30 -> Dec, Dec 31 -> Jan)
            YearMonth budgetYm = monthEndWindow ? creditYm.plusMonths(1) : creditYm;
            String mk = budgetYm.toString();

            int score = (kwMatch ? 100 : 50) + (monthEndWindow ? 20 : 0) + (d.getDayOfMonth() == lastDay ? 10 : 0);
            Map<String, Object> existing = bestByMonth.get(mk);
            if (existing == null || score > (Integer) existing.get("_score")
                    || (score == (Integer) existing.get("_score") && amt.compareTo(asBd(existing.get("salaryAmount"))) > 0)) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("monthKey", mk);
                entry.put("creditMonthKey", creditYm.toString());
                entry.put("checkDate", budgetYm.minusMonths(1).atEndOfMonth().toString());
                entry.put("detected", true);
                entry.put("salaryAmount", amt);
                entry.put("salaryDate", d.toString());
                entry.put("merchant", merchant.isBlank() ? "Bank Salary Credit" : merchant);
                entry.put("source", src);
                entry.put("matchReason", kwMatch ? "SALARY_MAIL" : "MONTH_END_CREDIT");
                entry.put("status", "CREDITED");
                entry.put("hasPlan", planMonths.contains(mk));
                entry.put("_score", score);
                bestByMonth.put(mk, entry);
            }
        }

        // Build unified sorted month list (next month waiting on current month-end salary + last 12 months + older detected)
        Set<String> allMonthKeys = new TreeSet<>(Comparator.reverseOrder());
        allMonthKeys.add(nowYm.plusMonths(1).toString());
        for (int i = 0; i < 12; i++) {
            allMonthKeys.add(nowYm.minusMonths(i).toString());
        }
        allMonthKeys.addAll(bestByMonth.keySet());
        for (Map<String, Object> m : availableMonths) {
            if (m.get("month_key") != null) allMonthKeys.add(String.valueOf(m.get("month_key")));
        }

        List<Map<String, Object>> interim = new ArrayList<>();
        int count = 0;
        for (String mk : allMonthKeys) {
            if (count++ >= 18) break;
            YearMonth ym = parseYearMonth(mk, nowYm);
            Map<String, Object> entry = bestByMonth.get(mk);
            if (entry != null) {
                entry.remove("_score");
                interim.add(entry);
            } else {
                Map<String, Object> empty = emptySalaryCheck(ym, nowYm, BigDecimal.ZERO);
                empty.put("hasPlan", planMonths.contains(mk));
                interim.add(empty);
            }
        }

        BigDecimal median = computeMedianSalary(interim);
        for (Map<String, Object> row : interim) {
            if (Boolean.TRUE.equals(row.get("detected")) && median.signum() > 0) {
                row.put("varianceVsAvg", asBd(row.get("salaryAmount")).subtract(median).setScale(2, RoundingMode.HALF_UP));
            } else {
                row.put("varianceVsAvg", null);
            }
        }
        return interim;
    }

    private Map<String, Object> emptySalaryCheck(YearMonth ym, YearMonth nowYm, BigDecimal avgSalary) {
        LocalDate lastDay = ym.minusMonths(1).atEndOfMonth();
        String status = !LocalDate.now().isAfter(lastDay)
                ? "PENDING_MONTH_END"
                : "NOT_DETECTED";
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("monthKey", ym.toString());
        entry.put("creditMonthKey", ym.minusMonths(1).toString());
        entry.put("checkDate", lastDay.toString());
        entry.put("detected", false);
        entry.put("salaryAmount", null);
        entry.put("salaryDate", null);
        entry.put("merchant", null);
        entry.put("source", null);
        entry.put("matchReason", null);
        entry.put("status", status);
        entry.put("expectedSalary", avgSalary.signum() > 0 ? avgSalary : null);
        entry.put("hasPlan", false);
        return entry;
    }

    private BigDecimal computeMedianSalary(List<Map<String, Object>> history) {
        List<BigDecimal> vals = history.stream()
                .filter(r -> Boolean.TRUE.equals(r.get("detected")))
                .map(r -> asBd(r.get("salaryAmount")))
                .filter(v -> v.signum() > 0)
                .sorted()
                .limit(6)
                .toList();
        if (vals.isEmpty()) return BigDecimal.ZERO;
        // Take the 6 most recent detected salaries (history is newest-first)
        List<BigDecimal> recent = history.stream()
                .filter(r -> Boolean.TRUE.equals(r.get("detected")))
                .limit(6)
                .map(r -> asBd(r.get("salaryAmount")))
                .sorted()
                .toList();
        int n = recent.size();
        if (n % 2 == 1) return recent.get(n / 2).setScale(2, RoundingMode.HALF_UP);
        return recent.get(n / 2 - 1).add(recent.get(n / 2)).divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
    }

    private List<String> buildInsights(
            Map<String, Object> current,
            Map<String, Object> salaryCheck,
            Map<String, Object> latestSalary,
            BigDecimal avgSalary,
            List<Map<String, Object>> categoryBreakdown,
            int uncatCount
    ) {
        List<String> out = new ArrayList<>();
        if (Boolean.TRUE.equals(salaryCheck.get("detected"))) {
            BigDecimal amt = asBd(salaryCheck.get("salaryAmount"));
            String msg = "Budget funded by prior month-end salary: ₹" + amt.setScale(0, RoundingMode.HALF_UP).toPlainString()
                    + " credited on " + salaryCheck.get("salaryDate") + " (" + salaryCheck.get("merchant") + ").";
            if (avgSalary.signum() > 0) {
                BigDecimal diff = amt.subtract(avgSalary);
                if (diff.abs().compareTo(BigDecimal.valueOf(500)) >= 0) {
                    msg += (diff.signum() > 0 ? " +" : " ") + "₹" + diff.setScale(0, RoundingMode.HALF_UP).toPlainString() + " vs recent median.";
                }
            }
            out.add(msg);
        } else if ("PENDING_MONTH_END".equals(salaryCheck.get("status"))) {
            String msg = "Waiting for prior month-end salary credit (" + salaryCheck.get("checkDate") + ") to fund this month.";
            if (latestSalary != null) {
                msg += " Latest credited salary was ₹" + asBd(latestSalary.get("salaryAmount")).setScale(0, RoundingMode.HALF_UP).toPlainString()
                        + " on " + latestSalary.get("salaryDate") + ".";
            }
            out.add(msg);
        } else {
            out.add("No month-end salary credit detected for " + current.get("monthKey") + ". You can enter income manually or sync latest mail.");
        }

        BigDecimal savingsRate = asBd(current.get("savingsRate"));
        BigDecimal income = asBd(current.get("monthlyIncome"));
        if (income.signum() > 0) {
            if (savingsRate.compareTo(BigDecimal.valueOf(20)) >= 0) {
                out.add("Savings rate is " + savingsRate + "% — meeting or beating the 20% benchmark.");
            } else if (savingsRate.signum() >= 0) {
                out.add("Savings rate is " + savingsRate + "% — consider trimming discretionary wants to reach 20%.");
            } else {
                out.add("Outflow exceeded income this month (" + savingsRate + "% savings rate). Review top debit categories below.");
            }
        }
        if (!categoryBreakdown.isEmpty()) {
            Map<String, Object> top = categoryBreakdown.get(0);
            out.add("Largest spend bucket this month: " + top.get("category") + " (₹"
                    + asBd(top.get("total")).setScale(0, RoundingMode.HALF_UP).toPlainString() + " across " + top.get("txn_count") + " txns).");
        }
        if (uncatCount > 0) {
            out.add(uncatCount + " transaction(s) are still Uncategorized — categorizing them improves Needs vs Wants accuracy.");
        }
        return out;
    }

    private Map<String, Object> fetchMonthDetected(Long userId, String monthKey) {
        return jdbc.queryForMap(
                userId != null
                        ? "SELECT "
                        + "COALESCE(SUM(CASE WHEN txn_type='CREDIT' THEN amount ELSE 0 END), 0) AS income, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " IN " + INVEST_CATS_SQL + " THEN amount ELSE 0 END), 0) AS investments, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " IN " + NEEDS_CATS_SQL + " THEN amount ELSE 0 END), 0) AS needs, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " NOT IN " + INVEST_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + NEEDS_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + EXCLUDED_CATS_SQL + " AND " + NORM_CAT_SQL + " <> 'Uncategorized' THEN amount ELSE 0 END), 0) AS wants, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " = 'Uncategorized' THEN amount ELSE 0 END), 0) AS uncategorized, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " IN " + EXCLUDED_CATS_SQL + " THEN amount ELSE 0 END), 0) AS excluded "
                        + "FROM transactions WHERE TO_CHAR(txn_date, 'YYYY-MM') = ? AND user_id = ?"
                        : "SELECT "
                        + "COALESCE(SUM(CASE WHEN txn_type='CREDIT' THEN amount ELSE 0 END), 0) AS income, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " IN " + INVEST_CATS_SQL + " THEN amount ELSE 0 END), 0) AS investments, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " IN " + NEEDS_CATS_SQL + " THEN amount ELSE 0 END), 0) AS needs, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " NOT IN " + INVEST_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + NEEDS_CATS_SQL + " AND " + NORM_CAT_SQL + " NOT IN " + EXCLUDED_CATS_SQL + " AND " + NORM_CAT_SQL + " <> 'Uncategorized' THEN amount ELSE 0 END), 0) AS wants, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " = 'Uncategorized' THEN amount ELSE 0 END), 0) AS uncategorized, "
                        + "COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND " + NORM_CAT_SQL + " IN " + EXCLUDED_CATS_SQL + " THEN amount ELSE 0 END), 0) AS excluded "
                        + "FROM transactions WHERE TO_CHAR(txn_date, 'YYYY-MM') = ?",
                userId != null ? new Object[]{monthKey, userId} : new Object[]{monthKey}
        );
    }

    private Map<String, Object> buildPlan(
            Long userId,
            String monthKey,
            Map<String, Object> salaryCheck,
            BigDecimal avgSalary,
            Map<String, Object> latestSalary
    ) {
        Map<String, Object> detected = fetchMonthDetected(userId, monthKey);
        List<Map<String, Object>> plans = userId != null
                ? jdbc.queryForList("SELECT * FROM budget_plans WHERE month_key = ? AND user_id = ? LIMIT 1", monthKey, userId)
                : jdbc.queryForList("SELECT * FROM budget_plans WHERE month_key = ? LIMIT 1", monthKey);
        Map<String, Object> p = plans.isEmpty() ? null : plans.get(0);
        BigDecimal dIncome = asBd(detected.get("income"));
        BigDecimal dNeeds = asBd(detected.get("needs"));
        BigDecimal dWants = asBd(detected.get("wants"));
        BigDecimal dUncat = asBd(detected.get("uncategorized"));
        BigDecimal dInv = asBd(detected.get("investments"));
        BigDecimal dAllDebits = dNeeds.add(dWants).add(dInv).add(dUncat);
        BigDecimal dCategorized = dNeeds.add(dWants).add(dInv);
        BigDecimal coveragePct = dAllDebits.signum() > 0
                ? dCategorized.multiply(BigDecimal.valueOf(100)).divide(dAllDebits, 1, RoundingMode.HALF_UP)
                : BigDecimal.valueOf(100);

        BigDecimal detectedSal = salaryCheck != null && Boolean.TRUE.equals(salaryCheck.get("detected"))
                ? asBd(salaryCheck.get("salaryAmount")) : BigDecimal.ZERO;
        boolean verifiedPlan = p != null && Boolean.TRUE.equals(p.get("user_verified"));
        boolean useAutoSalary = detectedSal.signum() > 0 && !verifiedPlan;
        BigDecimal income;
        if (verifiedPlan && asBd(p.get("monthly_income")).signum() > 0) {
            income = asBd(p.get("monthly_income"));
        } else if (useAutoSalary) {
            income = detectedSal;
        } else if (p != null && asBd(p.get("monthly_income")).signum() > 0) {
            income = asBd(p.get("monthly_income"));
        } else {
            income = dIncome;
        }

        BigDecimal needsPct = p != null ? asBd(p.get("needs_pct")) : BigDecimal.valueOf(50);
        BigDecimal wantsPct = p != null ? asBd(p.get("wants_pct")) : BigDecimal.valueOf(30);
        BigDecimal invPct = p != null ? asBd(p.get("investments_pct")) : BigDecimal.valueOf(20);
        BigDecimal pNeeds = p != null ? asBd(p.get("needs_spent")) : BigDecimal.ZERO;
        BigDecimal pWants = p != null ? asBd(p.get("wants_spent")) : BigDecimal.ZERO;
        BigDecimal pInv = p != null ? asBd(p.get("investments_spent")) : BigDecimal.ZERO;
        // Detect stale pre-fix budget_plans.wants_spent values that absorbed Uncategorized (and optionally Investments)
        boolean staleWantsOverride = dUncat.signum() > 0 && pWants.signum() > 0 && (
                pWants.subtract(dWants.add(dUncat)).abs().compareTo(BigDecimal.ONE) <= 0
                || pWants.subtract(dWants.add(dUncat).add(dInv)).abs().compareTo(BigDecimal.ONE) <= 0
        );
        BigDecimal needsSpent = pNeeds.signum() > 0 ? pNeeds : dNeeds;
        BigDecimal wantsSpent = (pWants.signum() > 0 && !staleWantsOverride) ? pWants : dWants;
        BigDecimal invSpent = pInv.signum() > 0 ? pInv : dInv;

        // Include Uncategorized in true total expenses/outflow so cashBalance never hides uncategorized debits
        BigDecimal totalExpenses = needsSpent.add(wantsSpent).add(dUncat);
        BigDecimal totalOutflow = totalExpenses.add(invSpent);
        BigDecimal cashBalance = income.subtract(totalOutflow);
        BigDecimal pctSpent = income.signum() > 0 ? totalOutflow.multiply(BigDecimal.valueOf(100)).divide(income, 1, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        BigDecimal savingsRate = income.signum() > 0 ? income.subtract(totalExpenses).multiply(BigDecimal.valueOf(100)).divide(income, 1, RoundingMode.HALF_UP) : BigDecimal.ZERO;

        List<Map<String, Object>> lineItems = p != null
                ? jdbc.queryForList("SELECT id, bucket, item_key AS \"itemKey\", label, planned_amount AS \"plannedAmount\", actual_amount AS \"actualAmount\", paid, detected_from_mail AS \"detectedFromMail\", user_verified AS \"userVerified\", matched_txn_count AS \"matchedTxnCount\", source_note AS \"sourceNote\" FROM budget_line_items WHERE plan_id = ? ORDER BY id", p.get("id"))
                : List.of();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", p != null ? p.get("id") : null);
        out.put("monthKey", monthKey);
        out.put("saved", p != null);
        out.put("monthlyIncome", income);
        out.put("needsPct", needsPct);
        out.put("wantsPct", wantsPct);
        out.put("investmentsPct", invPct);
        out.put("needsTarget", income.multiply(needsPct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        out.put("wantsTarget", income.multiply(wantsPct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        out.put("investmentsTarget", income.multiply(invPct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
        out.put("needsSpent", needsSpent);
        out.put("wantsSpent", wantsSpent);
        out.put("investmentsSpent", invSpent);
        out.put("detectedIncome", dIncome);
        out.put("detectedSalary", detectedSal);
        out.put("detectedNeeds", dNeeds);
        out.put("detectedWants", dWants);
        out.put("detectedUncategorized", dUncat);
        out.put("detectedInvestments", dInv);
        out.put("categorizedCoveragePct", coveragePct);
        out.put("staleWantsOverrideIgnored", staleWantsOverride);
        out.put("cardPaymentsAndTransfers", asBd(detected.get("excluded")));
        out.put("totalExpenses", totalExpenses);
        out.put("totalOutflow", totalOutflow);
        out.put("cashBalance", cashBalance);
        out.put("percentageSpent", pctSpent);
        out.put("savingsRate", savingsRate);
        out.put("userVerified", verifiedPlan);
        out.put("source", useAutoSalary ? "MAIL_SALARY_AUTO" : (p != null ? p.get("source") : (detectedSal.signum() > 0 ? "MAIL_SALARY_AUTO" : "MAIL_AUTO")));
        out.put("notes", p != null ? p.get("notes") : null);
        out.put("updatedAt", p != null ? p.get("updated_at") : null);
        out.put("lineItems", lineItems);
        return out;
    }

    private YearMonth parseYearMonth(String raw, YearMonth fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return YearMonth.parse(raw.trim());
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private BigDecimal asBd(Object v) {
        if (v instanceof BigDecimal bd) return bd;
        if (v instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return BigDecimal.ZERO;
    }

    private BigDecimal nz(BigDecimal v) { return nz(v, BigDecimal.ZERO); }
    private BigDecimal nz(BigDecimal v, BigDecimal def) { return v != null ? v : def; }

    public record LineItemDto(String bucket, String itemKey, String label, BigDecimal plannedAmount, BigDecimal actualAmount, Boolean paid, Boolean detectedFromMail, Boolean userVerified, Integer matchedTxnCount, String sourceNote) {}
    public record SaveBudgetRequest(String monthKey, BigDecimal monthlyIncome, BigDecimal needsPct, BigDecimal wantsPct, BigDecimal investmentsPct, BigDecimal needsSpent, BigDecimal wantsSpent, BigDecimal investmentsSpent, Boolean userVerified, String source, String notes, List<LineItemDto> lineItems) {}
}
