package com.finvault.budget;

import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.util.*;

@RestController
@RequestMapping("/api/budget")
public class BudgetController {

    private final JdbcTemplate jdbc;

    public BudgetController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(@RequestParam(required = false) String month, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        String monthKey = (month == null || month.isBlank()) ? YearMonth.now().toString() : month.trim();
        Map<String, Object> current = buildPlan(userId, monthKey);
        List<Map<String, Object>> all = listAll(req);

        List<Map<String, Object>> availableMonths = jdbc.queryForList(
                """
                SELECT TO_CHAR(txn_date, 'YYYY-MM') AS month_key,
                       COUNT(*) AS txn_count,
                       EXISTS(SELECT 1 FROM budget_plans p WHERE p.month_key = TO_CHAR(t.txn_date, 'YYYY-MM')
                              AND (?::BIGINT IS NULL OR p.user_id = ? OR p.user_id IS NULL)) AS has_plan
                FROM transactions t
                WHERE (?::BIGINT IS NULL OR t.user_id = ? OR t.user_id IS NULL)
                GROUP BY TO_CHAR(txn_date, 'YYYY-MM')
                ORDER BY month_key DESC
                LIMIT 24
                """,
                userId, userId, userId, userId
        );

        Map<String, Object> snapRaw = jdbc.queryForMap(
                """
                SELECT
                    COALESCE(SUM(CASE WHEN asset_type='BANK' THEN current_value ELSE 0 END), 0) AS bank,
                    COALESCE(SUM(CASE WHEN asset_type='FD' THEN current_value ELSE 0 END), 0) AS fd,
                    COALESCE(SUM(CASE WHEN asset_type='RD' THEN current_value ELSE 0 END), 0) AS rd,
                    COALESCE(SUM(CASE WHEN asset_type='STOCK' THEN current_value ELSE 0 END), 0) AS stocks,
                    COALESCE(SUM(CASE WHEN asset_type='MF' THEN current_value ELSE 0 END), 0) AS mutualFunds,
                    COALESCE(SUM(current_value), 0) AS total
                FROM holdings
                WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)
                """,
                userId, userId
        );
        Integer uncat = jdbc.queryForObject(
                "SELECT COUNT(*) FROM transactions WHERE category = 'Uncategorized' AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)",
                Integer.class, userId, userId
        );
        return Map.of(
                "currentBudget", current,
                "allBudgets", all,
                "availableMonths", availableMonths,
                "holdingsSnapshot", snapRaw,
                "uncategorizedTxnCount", uncat != null ? uncat : 0,
                "insights", List.of("Budget targets compare planned 50/30/20 allocation against synced PostgreSQL transactions.")
        );
    }

    @GetMapping("/month/{monthKey}")
    public Map<String, Object> monthPlan(@PathVariable String monthKey, HttpServletRequest req) {
        return buildPlan(AuthController.extractUserId(req).orElse(null), monthKey);
    }

    @GetMapping("/all")
    public List<Map<String, Object>> listAll(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        List<String> months = jdbc.queryForList(
                "SELECT month_key FROM budget_plans WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) ORDER BY month_key DESC LIMIT 24",
                String.class, userId, userId
        );
        List<Map<String, Object>> out = new ArrayList<>();
        for (String m : months) out.add(buildPlan(userId, m));
        return out;
    }

    @PostMapping("/save")
    @Transactional
    public Map<String, Object> save(@RequestBody SaveBudgetRequest req, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        String monthKey = req.monthKey() == null || req.monthKey().isBlank() ? YearMonth.now().toString() : req.monthKey().trim();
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
                nz(req.needsPct(), BigDecimal.valueOf(50)),
                nz(req.wantsPct(), BigDecimal.valueOf(30)),
                nz(req.investmentsPct(), BigDecimal.valueOf(20)),
                nz(req.needsSpent()), nz(req.wantsSpent()), nz(req.investmentsSpent()),
                Boolean.TRUE.equals(req.userVerified()),
                req.source() != null ? req.source() : "MANUAL",
                req.notes()
        );
        if (planId != null && req.lineItems() != null) {
            jdbc.update("DELETE FROM budget_line_items WHERE plan_id = ?", planId);
            for (var item : req.lineItems()) {
                jdbc.update(
                        """
                        INSERT INTO budget_line_items (plan_id, bucket, item_key, label, planned_amount, actual_amount, paid, detected_from_mail, user_verified, matched_txn_count, source_note)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        planId, item.bucket(), item.itemKey(), item.label(),
                        nz(item.plannedAmount()), nz(item.actualAmount()),
                        Boolean.TRUE.equals(item.paid()), Boolean.TRUE.equals(item.detectedFromMail()),
                        Boolean.TRUE.equals(item.userVerified()), item.matchedTxnCount() != null ? item.matchedTxnCount() : 0,
                        item.sourceNote()
                );
            }
        }
        return buildPlan(userId, monthKey);
    }

    @PostMapping("/month/{monthKey}/sync-from-mail")
    public Map<String, Object> syncFromMail(@PathVariable String monthKey, HttpServletRequest req) {
        return buildPlan(AuthController.extractUserId(req).orElse(null), monthKey);
    }

    @PostMapping("/recategorize-transactions")
    public Map<String, Object> recategorize(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        Integer uncat = jdbc.queryForObject(
                "SELECT COUNT(*) FROM transactions WHERE category = 'Uncategorized' AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)",
                Integer.class, userId, userId
        );
        return Map.of("recategorized", 0, "remainingUncategorized", uncat != null ? uncat : 0);
    }

    @GetMapping("/ai-categorize/health")
    public Map<String, Object> aiHealth() {
        return Map.of("connected", false, "loopbackOnly", true, "availableModels", List.of());
    }

    @GetMapping("/ai-categorize/status")
    public Map<String, Object> aiStatus() {
        return Map.of("status", "IDLE", "connectionVerified", false, "merchantsTotal", 0, "merchantsProcessed", 0, "batchesTotal", 0, "batchesDone", 0, "txnsUpdated", 0, "skippedNoise", 0, "failedBatches", 0, "recentMappings", List.of());
    }

    @PostMapping("/ai-categorize/start")
    public Map<String, Object> aiStart() { return aiStatus(); }

    @PostMapping("/ai-categorize/stop")
    public Map<String, Object> aiStop() { return aiStatus(); }

    @PostMapping("/assistant")
    public Map<String, Object> assistant(@RequestBody Map<String, String> body, HttpServletRequest req) {
        String mk = body.getOrDefault("monthKey", YearMonth.now().toString());
        Map<String, Object> plan = buildPlan(AuthController.extractUserId(req).orElse(null), mk);
        return Map.of(
                "monthKey", mk,
                "answer", "Month " + mk + ": Income " + plan.get("monthlyIncome") + ", Outflow " + plan.get("totalOutflow") + ", Cash balance " + plan.get("cashBalance") + ".",
                "recommendations", List.of("Keep needs <= 50% and automate investments >= 20%."),
                "reminders", List.of()
        );
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        int rows = jdbc.update("DELETE FROM budget_plans WHERE id = ? AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)", id, userId, userId);
        return rows > 0 ? ResponseEntity.noContent().build() : ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }

    private Map<String, Object> buildPlan(Long userId, String monthKey) {
        Map<String, Object> detected = jdbc.queryForMap(
                """
                SELECT
                    COALESCE(SUM(CASE WHEN txn_type='CREDIT' THEN amount ELSE 0 END), 0) AS income,
                    COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND category='Investments' THEN amount ELSE 0 END), 0) AS investments,
                    COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND category IN ('Utilities & Telecom','Groceries','Transport','Fuel') THEN amount ELSE 0 END), 0) AS needs,
                    COALESCE(SUM(CASE WHEN txn_type='DEBIT' AND category NOT IN ('Investments','Utilities & Telecom','Groceries','Transport','Fuel') THEN amount ELSE 0 END), 0) AS wants
                FROM transactions
                WHERE TO_CHAR(txn_date, 'YYYY-MM') = ? AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)
                """,
                monthKey, userId, userId
        );
        List<Map<String, Object>> plans = jdbc.queryForList(
                "SELECT * FROM budget_plans WHERE month_key = ? AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) LIMIT 1",
                monthKey, userId, userId
        );
        Map<String, Object> p = plans.isEmpty() ? null : plans.get(0);
        BigDecimal dIncome = (BigDecimal) detected.get("income");
        BigDecimal dNeeds = (BigDecimal) detected.get("needs");
        BigDecimal dWants = (BigDecimal) detected.get("wants");
        BigDecimal dInv = (BigDecimal) detected.get("investments");

        BigDecimal income = p != null && ((BigDecimal) p.get("monthly_income")).signum() > 0 ? (BigDecimal) p.get("monthly_income") : dIncome;
        BigDecimal needsPct = p != null ? (BigDecimal) p.get("needs_pct") : BigDecimal.valueOf(50);
        BigDecimal wantsPct = p != null ? (BigDecimal) p.get("wants_pct") : BigDecimal.valueOf(30);
        BigDecimal invPct = p != null ? (BigDecimal) p.get("investments_pct") : BigDecimal.valueOf(20);
        BigDecimal needsSpent = p != null && ((BigDecimal) p.get("needs_spent")).signum() > 0 ? (BigDecimal) p.get("needs_spent") : dNeeds;
        BigDecimal wantsSpent = p != null && ((BigDecimal) p.get("wants_spent")).signum() > 0 ? (BigDecimal) p.get("wants_spent") : dWants;
        BigDecimal invSpent = p != null && ((BigDecimal) p.get("investments_spent")).signum() > 0 ? (BigDecimal) p.get("investments_spent") : dInv;

        BigDecimal totalExpenses = needsSpent.add(wantsSpent);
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
        out.put("detectedNeeds", dNeeds);
        out.put("detectedWants", dWants);
        out.put("detectedInvestments", dInv);
        out.put("totalExpenses", totalExpenses);
        out.put("totalOutflow", totalOutflow);
        out.put("cashBalance", cashBalance);
        out.put("percentageSpent", pctSpent);
        out.put("savingsRate", savingsRate);
        out.put("userVerified", p != null && Boolean.TRUE.equals(p.get("user_verified")));
        out.put("source", p != null ? p.get("source") : "MAIL_AUTO");
        out.put("notes", p != null ? p.get("notes") : null);
        out.put("updatedAt", p != null ? p.get("updated_at") : null);
        out.put("lineItems", lineItems);
        return out;
    }

    private BigDecimal nz(BigDecimal v) { return nz(v, BigDecimal.ZERO); }
    private BigDecimal nz(BigDecimal v, BigDecimal def) { return v != null ? v : def; }

    public record LineItemDto(String bucket, String itemKey, String label, BigDecimal plannedAmount, BigDecimal actualAmount, Boolean paid, Boolean detectedFromMail, Boolean userVerified, Integer matchedTxnCount, String sourceNote) {}
    public record SaveBudgetRequest(String monthKey, BigDecimal monthlyIncome, BigDecimal needsPct, BigDecimal wantsPct, BigDecimal investmentsPct, BigDecimal needsSpent, BigDecimal wantsSpent, BigDecimal investmentsSpent, Boolean userVerified, String source, String notes, List<LineItemDto> lineItems) {}
}
