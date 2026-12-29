package com.finvault.budget;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.ai.OllamaInsightProvider;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BudgetInsightsTest {

    @Test
    void computesHealthScoreAndSipCompoundingCorrectly() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        BudgetInsightsService svc = new BudgetInsightsService(jdbc, ollama, new ObjectMapper());

        Map<String, Object> healthy = svc.computeHealthScore(
                new BigDecimal("100000"),
                new BigDecimal("45000"), new BigDecimal("50000"),
                new BigDecimal("20000"), new BigDecimal("30000"),
                new BigDecimal("25000"), new BigDecimal("20000"),
                new BigDecimal("10000"),
                0
        );
        assertThat((Integer) healthy.get("score")).isEqualTo(100);
        assertThat(healthy.get("grade")).isEqualTo("Excellent");

        Map<String, Object> weak = svc.computeHealthScore(
                new BigDecimal("50000"),
                new BigDecimal("40000"), new BigDecimal("25000"),
                new BigDecimal("20000"), new BigDecimal("15000"),
                new BigDecimal("0"), new BigDecimal("10000"),
                new BigDecimal("-10000"),
                600
        );
        assertThat((Integer) weak.get("score")).isLessThan(35);

        // ₹5,000/month @ 12% p.a. for 120 months ≈ ₹11.6L
        BigDecimal fv = BudgetInsightsService.futureValueMonthlySip(new BigDecimal("5000"), 0.12, 120);
        assertThat(fv).isBetween(new BigDecimal("1100000"), new BigDecimal("1200000"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void computesSpikesCutsRecurringAndAnswersCutQuestion() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        when(ollama.listInstalledModels()).thenReturn(List.of());
        when(jdbc.queryForList(contains("FROM budget_plans"), eq(1L), eq("2026-12"))).thenReturn(List.of());
        when(jdbc.queryForList(contains("GROUP BY 1, 2"), eq(1L), anyString(), eq("2026-12"))).thenReturn(List.of(
                Map.of("mk", "2026-09", "category", "Food & Dining", "txn_count", 4, "total", new BigDecimal("3000")),
                Map.of("mk", "2026-10", "category", "Food & Dining", "txn_count", 4, "total", new BigDecimal("3000")),
                Map.of("mk", "2026-11", "category", "Food & Dining", "txn_count", 4, "total", new BigDecimal("3000")),
                Map.of("mk", "2026-12", "category", "Food & Dining", "txn_count", 8, "total", new BigDecimal("7500")),
                Map.of("mk", "2026-12", "category", "Mutual Funds", "txn_count", 1, "total", new BigDecimal("5000"))
        ));
        when(jdbc.queryForMap(contains("SUM(CASE WHEN txn_type = 'CREDIT'"), eq(1L), eq("2026-12")))
                .thenReturn(Map.of("income", new BigDecimal("60000"), "uncat_cnt", 12));
        when(jdbc.queryForList(contains("ORDER BY total DESC"), eq(1L), eq("2026-12"))).thenReturn(List.of(
                Map.of("merchant", "Swiggy", "category", "Food & Dining", "txn_count", 7, "total", new BigDecimal("5200"))
        ));
        when(jdbc.queryForList(contains("HAVING COUNT(DISTINCT"), eq(1L), anyString(), eq("2026-12"))).thenReturn(List.of(
                Map.of("merchant", "Netflix", "category", "Entertainment", "months_seen", 3, "total_txns", 3,
                        "avg_amt", new BigDecimal("649"), "min_amt", new BigDecimal("649"), "max_amt", new BigDecimal("649"))
        ));
        when(jdbc.queryForObject(contains("FROM holdings"), eq(BigDecimal.class), eq(1L)))
                .thenReturn(new BigDecimal("45000"));

        BudgetInsightsService svc = new BudgetInsightsService(jdbc, ollama, new ObjectMapper());
        Map<String, Object> out = svc.computeDeepInsights(1L, "2026-12");

        List<Map<String, Object>> cuts = (List<Map<String, Object>>) out.get("cutDownPlan");
        List<Map<String, Object>> recs = (List<Map<String, Object>>) out.get("recurringCharges");
        assertThat(cuts).isNotEmpty();
        assertThat(recs).hasSize(1);
        assertThat(recs.get(0).get("merchant")).isEqualTo("Netflix");
        assertThat(((BigDecimal) out.get("totalPotentialMonthlySaving")).signum()).isPositive();
        assertThat(((BigDecimal) out.get("tenYearSipValueAt12Pct")).signum()).isPositive();

        Map<String, Object> qa = svc.answerQuestion(1L, "2026-12", "Where should I cut down?");
        assertThat(String.valueOf(qa.get("answer"))).contains("Food & Dining");
    }

    @Test
    @SuppressWarnings("unchecked")
    void separatesUncategorizedFromWantsAndFlagsLowCoverageHonestly() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        when(ollama.listInstalledModels()).thenReturn(List.of());
        // Simulate stale pre-fix budget_plans row that falsely dumped Uncategorized + MF into wants_spent
        when(jdbc.queryForList(contains("FROM budget_plans"), eq(1L), eq("2026-12"))).thenReturn(List.of(
                Map.of(
                        "monthly_income", new BigDecimal("89000"),
                        "needs_pct", 50,
                        "wants_pct", 30,
                        "investments_pct", 20,
                        "needs_spent", BigDecimal.ZERO,
                        "wants_spent", new BigDecimal("30608.76"),
                        "investments_spent", BigDecimal.ZERO
                )
        ));
        when(jdbc.queryForList(contains("GROUP BY 1, 2"), eq(1L), anyString(), eq("2026-12"))).thenReturn(List.of(
                Map.of("mk", "2026-11", "category", "Uncategorized", "txn_count", 40, "total", new BigDecimal("20000")),
                Map.of("mk", "2026-12", "category", "Uncategorized", "txn_count", 55, "total", new BigDecimal("29608.81")),
                Map.of("mk", "2026-12", "category", "Mutual Funds", "txn_count", 1, "total", new BigDecimal("999.95"))
        ));
        when(jdbc.queryForMap(contains("SUM(CASE WHEN txn_type = 'CREDIT'"), eq(1L), eq("2026-12")))
                .thenReturn(Map.of("income", new BigDecimal("16729.58"), "uncat_cnt", 55, "placeholder_cnt", 54));
        when(jdbc.queryForList(contains("ORDER BY total DESC"), eq(1L), eq("2026-12"))).thenReturn(List.of(
                Map.of("merchant", "AU Bank Card", "category", "Uncategorized", "txn_count", 12, "total", new BigDecimal("15000")),
                Map.of("merchant", "customer", "category", "Uncategorized", "txn_count", 15, "total", new BigDecimal("10000"))
        ));
        when(jdbc.queryForList(contains("HAVING COUNT(DISTINCT"), eq(1L), anyString(), eq("2026-12"))).thenReturn(List.of(
                Map.of("merchant", "every step", "category", "Uncategorized", "months_seen", 3, "total_txns", 9,
                        "avg_amt", new BigDecimal("800"), "min_amt", new BigDecimal("700"), "max_amt", new BigDecimal("900"))
        ));
        when(jdbc.queryForObject(contains("FROM holdings"), eq(BigDecimal.class), eq(1L)))
                .thenReturn(new BigDecimal("30007"));

        BudgetInsightsService svc = new BudgetInsightsService(jdbc, ollama, new ObjectMapper());
        Map<String, Object> out = svc.computeDeepInsights(1L, "2026-12");

        // Must NOT fabricate Needs 25/25, Wants overrun, or fake cuts from Uncategorized/placeholder rows
        assertThat(out.get("lowConfidence")).isEqualTo(true);
        assertThat(out.get("healthScore")).isNull();
        assertThat(out.get("healthGrade")).isEqualTo("Low Data Coverage");
        Map<String, Object> breakdown = (Map<String, Object>) out.get("scoreBreakdown");
        assertThat(breakdown.get("needs")).isNull();
        assertThat(breakdown.get("wants")).isNull();

        assertThat((List<Map<String, Object>>) out.get("cutDownPlan")).isEmpty();
        assertThat((List<Map<String, Object>>) out.get("recurringCharges")).isEmpty();
        assertThat((BigDecimal) out.get("totalPotentialMonthlySaving")).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat((BigDecimal) out.get("tenYearSipValueAt12Pct")).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat((BigDecimal) out.get("uncategorizedAmount")).isEqualByComparingTo(new BigDecimal("29609"));

        // Must still show real live Mutual Funds investment (NOT hidden by stale budget_plans row!)
        Map<String, Object> inv = (Map<String, Object>) out.get("investmentStats");
        assertThat((BigDecimal) inv.get("currentInvested")).isEqualByComparingTo(new BigDecimal("1000"));

        // Must report truthful Wants = ₹0 (never ₹30,609!)
        List<Map<String, Object>> pillars = (List<Map<String, Object>>) out.get("pillars");
        Map<String, Object> wantsPillar = pillars.stream()
                .filter(p -> "Categorized Wants".equals(p.get("title")))
                .findFirst().orElseThrow();
        assertThat(wantsPillar.get("metric")).isEqualTo("₹0");

        Map<String, Object> qa = svc.answerQuestion(1L, "2026-12", "Where should I cut down?");
        assertThat(String.valueOf(qa.get("answer"))).contains("paused").contains("Uncategorized");
    }
}
