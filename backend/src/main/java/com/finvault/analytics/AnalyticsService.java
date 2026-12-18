package com.finvault.analytics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class AnalyticsService {

    private final JdbcTemplate jdbc;

    public AnalyticsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> getPortfolioSummary() {
        List<Map<String, Object>> allocation = jdbc.queryForList(
                """
                SELECT asset_type,
                       COUNT(*) AS count,
                       COALESCE(SUM(current_value), 0) AS current_value,
                       COALESCE(SUM(invested_value), 0) AS invested_value
                FROM holdings
                GROUP BY asset_type
                ORDER BY current_value DESC
                """
        );

        BigDecimal totalCurrent = BigDecimal.ZERO;
        BigDecimal totalInvested = BigDecimal.ZERO;
        for (Map<String, Object> row : allocation) {
            totalCurrent = totalCurrent.add((BigDecimal) row.get("current_value"));
            totalInvested = totalInvested.add((BigDecimal) row.get("invested_value"));
        }

        Map<String, Object> cashflow = jdbc.queryForMap(
                """
                SELECT
                    COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' AND txn_date >= date_trunc('month', CURRENT_DATE) THEN amount ELSE 0 END), 0) AS monthly_income,
                    COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' AND txn_date >= date_trunc('month', CURRENT_DATE) THEN amount ELSE 0 END), 0) AS monthly_spend,
                    COUNT(*) AS total_transactions
                FROM transactions
                """
        );

        Map<String, Object> ccUtilization = jdbc.queryForMap(
                """
                SELECT
                    COALESCE(SUM(credit_limit), 0) AS total_limit,
                    COALESCE(SUM(statement_due), 0) AS total_due
                FROM (
                    SELECT DISTINCT ON (bank_name, card_name) credit_limit, statement_due
                    FROM credit_card_cycles
                    ORDER BY bank_name, card_name, period_ym DESC
                ) latest_cycles
                """
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("netWorth", totalCurrent);
        result.put("totalInvested", totalInvested);
        result.put("allocation", allocation);
        result.put("cashflow", cashflow);
        result.put("creditUtilization", ccUtilization);
        return result;
    }

    public Map<String, Object> getTrendsOverview() {
        List<Map<String, Object>> monthlySeries = jdbc.queryForList(
                """
                SELECT TO_CHAR(date_trunc('month', txn_date), 'YYYY-MM') AS month,
                       COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS income,
                       COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' THEN amount ELSE 0 END), 0) AS spend
                FROM transactions
                GROUP BY date_trunc('month', txn_date)
                ORDER BY date_trunc('month', txn_date) ASC
                """
        );

        List<Map<String, Object>> yearlySeries = jdbc.queryForList(
                """
                SELECT EXTRACT(YEAR FROM txn_date)::INT AS year,
                       COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS income,
                       COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' THEN amount ELSE 0 END), 0) AS spend
                FROM transactions
                GROUP BY EXTRACT(YEAR FROM txn_date)
                ORDER BY year ASC
                """
        );

        List<Map<String, Object>> topCategories = jdbc.queryForList(
                """
                SELECT category, COALESCE(SUM(amount), 0) AS total_spend
                FROM transactions
                WHERE txn_type = 'DEBIT'
                GROUP BY category
                ORDER BY total_spend DESC
                LIMIT 10
                """
        );

        List<Map<String, Object>> ccHistory = jdbc.queryForList(
                """
                SELECT period_ym, bank_name, card_name, credit_limit, statement_due, utilization_pct
                FROM credit_card_cycles
                ORDER BY period_ym ASC, bank_name ASC
                """
        );

        return Map.of(
                "monthly", monthlySeries,
                "yearly", yearlySeries,
                "categories", topCategories,
                "creditUtilizationHistory", ccHistory
        );
    }
}
