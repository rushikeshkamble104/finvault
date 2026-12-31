package com.finvault.analytics;

import com.finvault.transactions.TransactionBankSql;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class AnalyticsService {

    private final JdbcTemplate jdbc;

    public AnalyticsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> getPortfolioSummary() {
        return getPortfolioSummary(null);
    }

    public Map<String, Object> getPortfolioSummary(Long userId) {
        List<Map<String, Object>> allocation = userId != null
                ? jdbc.queryForList(
                """
                SELECT asset_type,
                       COUNT(*) AS count,
                       COALESCE(SUM(current_value), 0) AS current_value,
                       COALESCE(SUM(invested_value), 0) AS invested_value
                FROM holdings
                WHERE user_id = ?
                GROUP BY asset_type
                ORDER BY current_value DESC
                """, userId)
                : jdbc.queryForList(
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

        Map<String, Object> cashflow = userId != null
                ? jdbc.queryForMap(
                """
                WITH target AS (
                    SELECT COALESCE(
                        CASE WHEN EXISTS (SELECT 1 FROM transactions WHERE user_id = ? AND txn_date >= date_trunc('month', CURRENT_DATE))
                             THEN date_trunc('month', CURRENT_DATE)
                             ELSE date_trunc('month', MAX(txn_date))
                        END,
                        date_trunc('month', CURRENT_DATE)
                    ) AS month_start
                    FROM transactions WHERE user_id = ?
                )
                SELECT
                    TO_CHAR(t.month_start, 'YYYY-MM') AS cashflow_month,
                    (t.month_start = date_trunc('month', CURRENT_DATE)) AS is_current_month,
                    COALESCE(SUM(CASE WHEN tx.txn_type = 'CREDIT' AND date_trunc('month', tx.txn_date) = t.month_start THEN tx.amount ELSE 0 END), 0) AS monthly_income,
                    COALESCE(SUM(CASE WHEN tx.txn_type = 'DEBIT' AND date_trunc('month', tx.txn_date) = t.month_start THEN tx.amount ELSE 0 END), 0) AS monthly_spend,
                    COUNT(tx.id) AS total_transactions
                FROM target t
                LEFT JOIN transactions tx ON tx.user_id = ?
                GROUP BY t.month_start
                """, userId, userId, userId)
                : jdbc.queryForMap(
                """
                WITH target AS (
                    SELECT COALESCE(
                        CASE WHEN EXISTS (SELECT 1 FROM transactions WHERE txn_date >= date_trunc('month', CURRENT_DATE))
                             THEN date_trunc('month', CURRENT_DATE)
                             ELSE date_trunc('month', MAX(txn_date))
                        END,
                        date_trunc('month', CURRENT_DATE)
                    ) AS month_start
                    FROM transactions
                )
                SELECT
                    TO_CHAR(t.month_start, 'YYYY-MM') AS cashflow_month,
                    (t.month_start = date_trunc('month', CURRENT_DATE)) AS is_current_month,
                    COALESCE(SUM(CASE WHEN tx.txn_type = 'CREDIT' AND date_trunc('month', tx.txn_date) = t.month_start THEN tx.amount ELSE 0 END), 0) AS monthly_income,
                    COALESCE(SUM(CASE WHEN tx.txn_type = 'DEBIT' AND date_trunc('month', tx.txn_date) = t.month_start THEN tx.amount ELSE 0 END), 0) AS monthly_spend,
                    COUNT(tx.id) AS total_transactions
                FROM target t
                LEFT JOIN transactions tx ON TRUE
                GROUP BY t.month_start
                """
        );

        LocalDate today = LocalDate.now();
        int fyStartYear = today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1;
        String fyLabel = "FY " + fyStartYear + "-" + String.format("%02d", (fyStartYear + 1) % 100);
        String fyStartYm = fyStartYear + "_04";
        String fyEndYm = (fyStartYear + 1) + "_03";

        // Deduplicate shared bank limits per (bank_name, period_ym) so HDFC/Axis multi-card limits aren't double-counted
        Map<String, Object> fyUtil = userId != null
                ? jdbc.queryForMap(
                """
                WITH per_bank_month AS (
                    SELECT bank_name, period_ym,
                           MAX(credit_limit) AS bank_limit,
                           SUM(statement_due) AS bank_due
                    FROM credit_card_cycles
                    WHERE user_id = ? AND period_ym >= ? AND period_ym <= ?
                    GROUP BY bank_name, period_ym
                )
                SELECT
                    COUNT(*) AS fy_cycles,
                    COALESCE(SUM(bank_due), 0) AS fy_total_due,
                    COALESCE(SUM(bank_limit), 0) AS fy_total_limit,
                    COALESCE(MAX(CASE WHEN bank_limit > 0 THEN ROUND(100.0 * bank_due / bank_limit, 2) ELSE 0 END), 0) AS fy_peak_pct
                FROM per_bank_month
                """,
                userId, fyStartYm, fyEndYm)
                : jdbc.queryForMap(
                """
                WITH per_bank_month AS (
                    SELECT bank_name, period_ym,
                           MAX(credit_limit) AS bank_limit,
                           SUM(statement_due) AS bank_due
                    FROM credit_card_cycles
                    WHERE period_ym >= ? AND period_ym <= ?
                    GROUP BY bank_name, period_ym
                )
                SELECT
                    COUNT(*) AS fy_cycles,
                    COALESCE(SUM(bank_due), 0) AS fy_total_due,
                    COALESCE(SUM(bank_limit), 0) AS fy_total_limit,
                    COALESCE(MAX(CASE WHEN bank_limit > 0 THEN ROUND(100.0 * bank_due / bank_limit, 2) ELSE 0 END), 0) AS fy_peak_pct
                FROM per_bank_month
                """,
                fyStartYm, fyEndYm
        );
        long fyCycles = ((Number) fyUtil.get("fy_cycles")).longValue();
        BigDecimal fyTotalDue = (BigDecimal) fyUtil.get("fy_total_due");
        BigDecimal fyTotalLimit = (BigDecimal) fyUtil.get("fy_total_limit");
        BigDecimal fyPeakPct = (BigDecimal) fyUtil.get("fy_peak_pct");
        BigDecimal fyUtilPct = fyTotalLimit.compareTo(BigDecimal.ZERO) > 0
                ? fyTotalDue.multiply(BigDecimal.valueOf(100)).divide(fyTotalLimit, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        // Active credit limits: shared-limit banks (HDFC, Axis) count once per bank; independent card lines
        // (e.g. ICICI Amazon Pay vs Core/HPCL vs MakeMyTrip, CSB, CUB, Slice) each count their own verified limit.
        String activeCutoffYm = today.minusMonths(9).format(java.time.format.DateTimeFormatter.ofPattern("yyyy_MM"));
        String currentDueCutoffYm = today.minusMonths(1).format(java.time.format.DateTimeFormatter.ofPattern("yyyy_MM"));
        Map<String, Object> ccUtilizationRaw = userId != null
                ? jdbc.queryForMap(
                """
                WITH latest_per_card AS (
                    SELECT DISTINCT ON (bank_name, card_name)
                           bank_name, card_name, period_ym, credit_limit, statement_due,
                           CASE
                               WHEN bank_name IN ('HDFC_Bank', 'Axis_Bank') THEN bank_name
                               ELSE bank_name || '::' || card_name
                           END AS limit_group
                    FROM credit_card_cycles
                    WHERE user_id = ?
                    ORDER BY bank_name, card_name, period_ym DESC
                ),
                active_groups AS (
                    SELECT limit_group,
                           MAX(credit_limit) FILTER (WHERE period_ym = (
                               SELECT MAX(l2.period_ym) FROM latest_per_card l2 WHERE l2.limit_group = latest_per_card.limit_group
                           )) AS group_limit,
                           COALESCE(SUM(statement_due) FILTER (WHERE period_ym >= ?), 0) AS group_current_due,
                           MAX(period_ym) AS latest_period
                    FROM latest_per_card
                    WHERE period_ym >= ? AND credit_limit > 0
                    GROUP BY limit_group
                )
                SELECT
                    COUNT(*) AS active_banks,
                    COALESCE(SUM(group_limit), 0) AS total_limit,
                    COALESCE(SUM(group_current_due), 0) AS total_due,
                    MAX(latest_period) AS latest_period
                FROM active_groups
                """, userId, currentDueCutoffYm, activeCutoffYm)
                : jdbc.queryForMap(
                """
                WITH latest_per_card AS (
                    SELECT DISTINCT ON (bank_name, card_name)
                           bank_name, card_name, period_ym, credit_limit, statement_due,
                           CASE
                               WHEN bank_name IN ('HDFC_Bank', 'Axis_Bank') THEN bank_name
                               ELSE bank_name || '::' || card_name
                           END AS limit_group
                    FROM credit_card_cycles
                    ORDER BY bank_name, card_name, period_ym DESC
                ),
                active_groups AS (
                    SELECT limit_group,
                           MAX(credit_limit) FILTER (WHERE period_ym = (
                               SELECT MAX(l2.period_ym) FROM latest_per_card l2 WHERE l2.limit_group = latest_per_card.limit_group
                           )) AS group_limit,
                           COALESCE(SUM(statement_due) FILTER (WHERE period_ym >= ?), 0) AS group_current_due,
                           MAX(period_ym) AS latest_period
                    FROM latest_per_card
                    WHERE period_ym >= ? AND credit_limit > 0
                    GROUP BY limit_group
                )
                SELECT
                    COUNT(*) AS active_banks,
                    COALESCE(SUM(group_limit), 0) AS total_limit,
                    COALESCE(SUM(group_current_due), 0) AS total_due,
                    MAX(latest_period) AS latest_period
                FROM active_groups
                """, currentDueCutoffYm, activeCutoffYm
        );
        BigDecimal activeLimit = ccUtilizationRaw.get("total_limit") instanceof BigDecimal bd ? bd : BigDecimal.ZERO;
        BigDecimal activeDue = ccUtilizationRaw.get("total_due") instanceof BigDecimal bd ? bd : BigDecimal.ZERO;
        BigDecimal availableLimit = activeLimit.subtract(activeDue).max(BigDecimal.ZERO);
        BigDecimal currentUtilPct = activeLimit.compareTo(BigDecimal.ZERO) > 0
                ? activeDue.multiply(BigDecimal.valueOf(100)).divide(activeLimit, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        Map<String, Object> ccUtilization = new LinkedHashMap<>(ccUtilizationRaw);
        ccUtilization.put("available_limit", availableLimit);
        ccUtilization.put("current_utilization_pct", currentUtilPct);
        ccUtilization.put("fy_label", fyLabel);
        ccUtilization.put("fy_cycles", fyCycles);
        ccUtilization.put("fy_total_due", fyTotalDue);
        ccUtilization.put("fy_total_limit", fyTotalLimit);
        ccUtilization.put("fy_utilization_pct", fyUtilPct);
        ccUtilization.put("fy_peak_pct", fyPeakPct);

        Map<String, Object> loanRow = userId != null
                ? jdbc.queryForMap(
                """
                SELECT
                    COUNT(*) FILTER (WHERE status = 'ACTIVE') AS active_loans,
                    COUNT(*) FILTER (WHERE needs_review = TRUE) AS loans_needing_review,
                    COALESCE(SUM(COALESCE(outstanding_balance, 0)) FILTER (WHERE status IN ('ACTIVE', 'REVIEW')), 0) AS total_liabilities,
                    COALESCE(SUM(COALESCE(emi_amount, 0)) FILTER (WHERE status = 'ACTIVE'), 0) AS total_monthly_emi
                FROM loans
                WHERE user_id = ?
                """,
                userId)
                : jdbc.queryForMap(
                """
                SELECT
                    COUNT(*) FILTER (WHERE status = 'ACTIVE') AS active_loans,
                    COUNT(*) FILTER (WHERE needs_review = TRUE) AS loans_needing_review,
                    COALESCE(SUM(COALESCE(outstanding_balance, 0)) FILTER (WHERE status IN ('ACTIVE', 'REVIEW')), 0) AS total_liabilities,
                    COALESCE(SUM(COALESCE(emi_amount, 0)) FILTER (WHERE status = 'ACTIVE'), 0) AS total_monthly_emi
                FROM loans
                """
        );
        BigDecimal totalLiabilities = loanRow.get("total_liabilities") instanceof BigDecimal bd
                ? bd : BigDecimal.ZERO;
        BigDecimal totalMonthlyEmi = loanRow.get("total_monthly_emi") instanceof BigDecimal bd
                ? bd : BigDecimal.ZERO;
        int activeLoansCount = loanRow.get("active_loans") instanceof Number n ? n.intValue() : 0;
        int loansNeedingReview = loanRow.get("loans_needing_review") instanceof Number n ? n.intValue() : 0;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("netWorth", totalCurrent);
        result.put("grossAssets", totalCurrent);
        result.put("totalLiabilities", totalLiabilities);
        result.put("totalMonthlyEmi", totalMonthlyEmi);
        result.put("activeLoansCount", activeLoansCount);
        result.put("loansNeedingReview", loansNeedingReview);
        result.put("netWorthAfterLoans", totalCurrent.subtract(totalLiabilities));
        result.put("totalInvested", totalInvested);
        result.put("allocation", allocation);
        result.put("cashflow", cashflow);
        result.put("creditUtilization", ccUtilization);
        return result;
    }

    private static final Pattern FY_PATTERN = Pattern.compile("^FY\\s+(\\d{4})-\\d{2}$");
    private static final Pattern YEAR_PATTERN = Pattern.compile("^(\\d{4})$");
    private static final Pattern MONTH_PATTERN = Pattern.compile("^(0[1-9]|1[0-2])$");

    private static final String SOURCE_JOIN_SQL = TransactionBankSql.JOINS_SQL;

    private static final String SOURCE_LABEL_SQL = TransactionBankSql.SOURCE_LABEL_EXPR;

    public Map<String, Object> getTrendsOverview() {
        return getTrendsOverview(null, null, null, null, null);
    }

    public Map<String, Object> getTrendsOverview(
            String bank,
            String accountType,
            String card,
            String year,
            String month
    ) {
        return getTrendsOverview(null, bank, accountType, card, year, month);
    }

    public Map<String, Object> getTrendsOverview(
            Long userId,
            String bank,
            String accountType,
            String card,
            String year,
            String month
    ) {
        StringBuilder baseFilterSql = new StringBuilder(" WHERE 1=1 ");
        List<Object> baseParams = new ArrayList<>();
        if (userId != null) {
            baseFilterSql.append(" AND t.user_id = ? ");
            baseParams.add(userId);
        }
        appendAccountFilters(baseFilterSql, baseParams, bank, accountType, card);

        StringBuilder yearFilterSql = new StringBuilder(baseFilterSql);
        List<Object> yearParams = new ArrayList<>(baseParams);
        appendDateFilters(yearFilterSql, yearParams, year, null);

        StringBuilder fullFilterSql = new StringBuilder(baseFilterSql);
        List<Object> fullParams = new ArrayList<>(baseParams);
        appendDateFilters(fullFilterSql, fullParams, year, month);

        List<Map<String, Object>> monthlySeries = jdbc.queryForList(
                "SELECT TO_CHAR(date_trunc('month', t.txn_date), 'YYYY-MM') AS month, "
                        + "COALESCE(SUM(CASE WHEN t.txn_type = 'CREDIT' THEN t.amount ELSE 0 END), 0) AS income, "
                        + "COALESCE(SUM(CASE WHEN t.txn_type = 'DEBIT' THEN t.amount ELSE 0 END), 0) AS spend "
                        + "FROM transactions t "
                        + SOURCE_JOIN_SQL
                        + yearFilterSql
                        + " GROUP BY date_trunc('month', t.txn_date) "
                        + " ORDER BY date_trunc('month', t.txn_date) ASC",
                yearParams.toArray()
        );

        List<Map<String, Object>> yearlySeries = jdbc.queryForList(
                "SELECT EXTRACT(YEAR FROM t.txn_date)::INT AS year, "
                        + "COALESCE(SUM(CASE WHEN t.txn_type = 'CREDIT' THEN t.amount ELSE 0 END), 0) AS income, "
                        + "COALESCE(SUM(CASE WHEN t.txn_type = 'DEBIT' THEN t.amount ELSE 0 END), 0) AS spend "
                        + "FROM transactions t "
                        + SOURCE_JOIN_SQL
                        + baseFilterSql
                        + " GROUP BY EXTRACT(YEAR FROM t.txn_date) "
                        + " ORDER BY year ASC",
                baseParams.toArray()
        );

        // Per-bank / per-card monthly breakdown (for side-by-side comparison on MoM graph)
        StringBuilder sourceSeriesSql = new StringBuilder(" WHERE 1=1 ");
        List<Object> sourceSeriesParams = new ArrayList<>();
        if (userId != null) {
            sourceSeriesSql.append(" AND t.user_id = ? ");
            sourceSeriesParams.add(userId);
        }
        appendAccountFilters(sourceSeriesSql, sourceSeriesParams, bank, accountType, card);
        appendDateFilters(sourceSeriesSql, sourceSeriesParams, year, null);

        List<Map<String, Object>> bySourceMonthly = jdbc.queryForList(
                "SELECT month, source_label, bank_name, product_name, is_credit_card, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS income, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' THEN amount ELSE 0 END), 0) AS spend "
                        + "FROM ( "
                        + "SELECT TO_CHAR(date_trunc('month', t.txn_date), 'YYYY-MM') AS month, "
                        + SOURCE_LABEL_SQL + " AS source_label, "
                        + TransactionBankSql.EFFECTIVE_BANK_EXPR + " AS bank_name, "
                        + "COALESCE(d.product_name, CASE WHEN " + TransactionBankSql.IS_CREDIT_CARD_EXPR + " THEN 'Credit_Card' ELSE 'Bank_Account' END) AS product_name, "
                        + TransactionBankSql.IS_CREDIT_CARD_EXPR + " AS is_credit_card, "
                        + "t.txn_type, t.amount "
                        + "FROM transactions t "
                        + SOURCE_JOIN_SQL
                        + sourceSeriesSql
                        + " ) s "
                        + "GROUP BY month, source_label, bank_name, product_name, is_credit_card "
                        + "ORDER BY month ASC, source_label ASC",
                sourceSeriesParams.toArray()
        );

        List<Map<String, Object>> topCategories = jdbc.queryForList(
                "SELECT t.category, COALESCE(SUM(t.amount), 0) AS total_spend "
                        + "FROM transactions t "
                        + SOURCE_JOIN_SQL
                        + fullFilterSql
                        + " AND t.txn_type = 'DEBIT' "
                        + " GROUP BY t.category "
                        + " ORDER BY total_spend DESC "
                        + " LIMIT 10",
                fullParams.toArray()
        );

        List<Map<String, Object>> ccHistory = queryCcHistory(userId, bank, accountType, card, year, month);
        List<Map<String, Object>> cardsAndAccounts = buildCardsAndAccountsSummary(userId, year);
        Map<String, Object> filterOptions = buildFilterOptions(userId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("monthly", monthlySeries);
        result.put("yearly", yearlySeries);
        result.put("categories", topCategories);
        result.put("creditUtilizationHistory", ccHistory);
        result.put("bySourceMonthly", bySourceMonthly);
        result.put("cardsAndAccounts", cardsAndAccounts);
        result.put("filterOptions", filterOptions);
        return result;
    }

    private void appendAccountFilters(
            StringBuilder sql,
            List<Object> params,
            String bank,
            String accountType,
            String card
    ) {
        if (bank != null && !bank.isBlank()) {
            sql.append(" AND LOWER(").append(TransactionBankSql.EFFECTIVE_BANK_EXPR).append(") = ?");
            params.add(bank.trim().toLowerCase());
        }
        if (accountType != null && !accountType.isBlank()) {
            String norm = accountType.trim().toUpperCase();
            if ("CREDIT_CARD".equals(norm)) {
                sql.append(" AND ").append(TransactionBankSql.IS_CREDIT_CARD_EXPR);
            } else if ("BANK_ACCOUNT".equals(norm)) {
                sql.append(" AND NOT ").append(TransactionBankSql.IS_CREDIT_CARD_EXPR);
            }
        }
        if (card != null && !card.isBlank()) {
            sql.append(" AND LOWER(").append(SOURCE_LABEL_SQL).append(") = ?");
            params.add(card.trim().toLowerCase());
        }
    }

    private void appendDateFilters(
            StringBuilder sql,
            List<Object> params,
            String year,
            String month
    ) {
        if (year != null && !year.isBlank()) {
            String trimmed = year.trim();
            Matcher fy = FY_PATTERN.matcher(trimmed);
            Matcher cal = YEAR_PATTERN.matcher(trimmed);
            if (fy.matches()) {
                int startYear = Integer.parseInt(fy.group(1));
                sql.append(" AND t.txn_date >= ? AND t.txn_date <= ?");
                params.add(Date.valueOf(LocalDate.of(startYear, 4, 1)));
                params.add(Date.valueOf(LocalDate.of(startYear + 1, 3, 31)));
            } else if (cal.matches()) {
                sql.append(" AND EXTRACT(YEAR FROM t.txn_date) = ?");
                params.add(Integer.parseInt(cal.group(1)));
            }
        }
        if (month != null && !month.isBlank()) {
            Matcher m = MONTH_PATTERN.matcher(month.trim());
            if (m.matches()) {
                sql.append(" AND EXTRACT(MONTH FROM t.txn_date) = ?");
                params.add(Integer.parseInt(m.group(1)));
            }
        }
    }

    private List<Map<String, Object>> queryCcHistory(
            Long userId,
            String bank,
            String accountType,
            String card,
            String year,
            String month
    ) {
        if (accountType != null && "BANK_ACCOUNT".equalsIgnoreCase(accountType.trim())) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder(
                "SELECT period_ym, bank_name, card_name, credit_limit, statement_due, utilization_pct "
                        + "FROM credit_card_cycles WHERE 1=1 "
        );
        List<Object> params = new ArrayList<>();
        if (userId != null) {
            sql.append(" AND user_id = ?");
            params.add(userId);
        }
        if (bank != null && !bank.isBlank()) {
            sql.append(" AND LOWER(bank_name) = ?");
            params.add(bank.trim().toLowerCase());
        }
        if (card != null && !card.isBlank()) {
            sql.append(" AND LOWER(card_name) = ?");
            params.add(card.trim().toLowerCase());
        }
        if (year != null && !year.isBlank()) {
            String trimmed = year.trim();
            Matcher fy = FY_PATTERN.matcher(trimmed);
            Matcher cal = YEAR_PATTERN.matcher(trimmed);
            if (fy.matches()) {
                int startYear = Integer.parseInt(fy.group(1));
                sql.append(" AND period_ym >= ? AND period_ym <= ?");
                params.add(startYear + "_04");
                params.add((startYear + 1) + "_03");
            } else if (cal.matches()) {
                sql.append(" AND period_ym LIKE ?");
                params.add(cal.group(1) + "_%");
            }
        }
        if (month != null && !month.isBlank()) {
            Matcher m = MONTH_PATTERN.matcher(month.trim());
            if (m.matches()) {
                sql.append(" AND period_ym LIKE ?");
                params.add("%_" + m.group(1));
            }
        }
        sql.append(" ORDER BY period_ym ASC, bank_name ASC, card_name ASC");
        return jdbc.queryForList(sql.toString(), params.toArray());
    }

    private List<Map<String, Object>> buildCardsAndAccountsSummary(Long userId, String year) {
        StringBuilder txnWhere = new StringBuilder(" WHERE 1=1 ");
        List<Object> txnParams = new ArrayList<>();
        if (userId != null) {
            txnWhere.append(" AND t.user_id = ? ");
            txnParams.add(userId);
        }
        appendDateFilters(txnWhere, txnParams, year, null);

        List<Map<String, Object>> txnAgg = jdbc.queryForList(
                "SELECT bank_name, product_name, source_label, "
                        + "BOOL_OR(is_credit_card) AS is_credit_card, "
                        + "COUNT(*) AS txn_count, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'CREDIT' THEN amount ELSE 0 END), 0) AS total_income, "
                        + "COALESCE(SUM(CASE WHEN txn_type = 'DEBIT' THEN amount ELSE 0 END), 0) AS total_spend "
                        + "FROM ( "
                        + "SELECT " + TransactionBankSql.EFFECTIVE_BANK_EXPR + " AS bank_name, "
                        + "COALESCE(d.product_name, CASE WHEN " + TransactionBankSql.IS_CREDIT_CARD_EXPR + " THEN 'Credit_Card' ELSE 'Bank_Account' END) AS product_name, "
                        + SOURCE_LABEL_SQL + " AS source_label, "
                        + TransactionBankSql.IS_CREDIT_CARD_EXPR + " AS is_credit_card, "
                        + "t.txn_type, t.amount "
                        + "FROM transactions t "
                        + SOURCE_JOIN_SQL
                        + txnWhere
                        + " ) s "
                        + "GROUP BY bank_name, product_name, source_label",
                txnParams.toArray()
        );

        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : txnAgg) {
            String key = String.valueOf(row.get("bank_name")) + "::" + String.valueOf(row.get("source_label"));
            Map<String, Object> entry = new LinkedHashMap<>(row);
            entry.put("latest_due", BigDecimal.ZERO);
            entry.put("credit_limit", BigDecimal.ZERO);
            entry.put("latest_period", null);
            entry.put("utilization_pct", BigDecimal.ZERO);
            merged.put(key, entry);
        }

        List<Map<String, Object>> ccLatest = userId != null
                ? jdbc.queryForList(
                """
                SELECT DISTINCT ON (bank_name, card_name)
                       bank_name, card_name, period_ym, credit_limit, statement_due, utilization_pct
                FROM credit_card_cycles
                WHERE user_id = ?
                ORDER BY bank_name, card_name, period_ym DESC
                """, userId)
                : jdbc.queryForList(
                """
                SELECT DISTINCT ON (bank_name, card_name)
                       bank_name, card_name, period_ym, credit_limit, statement_due, utilization_pct
                FROM credit_card_cycles
                ORDER BY bank_name, card_name, period_ym DESC
                """
        );

        for (Map<String, Object> cc : ccLatest) {
            String bankName = String.valueOf(cc.get("bank_name"));
            String cardName = String.valueOf(cc.get("card_name"));
            String key = bankName + "::" + cardName;
            Map<String, Object> entry = merged.get(key);
            if (entry == null) {
                entry = new LinkedHashMap<>();
                entry.put("bank_name", bankName);
                entry.put("product_name", "Credit_Card");
                entry.put("source_label", cardName);
                entry.put("is_credit_card", true);
                entry.put("txn_count", 0);
                entry.put("total_income", BigDecimal.ZERO);
                entry.put("total_spend", BigDecimal.ZERO);
                merged.put(key, entry);
            }
            entry.put("is_credit_card", true);
            entry.put("latest_due", cc.get("statement_due"));
            entry.put("credit_limit", cc.get("credit_limit"));
            entry.put("latest_period", cc.get("period_ym"));
            entry.put("utilization_pct", cc.get("utilization_pct"));
        }

        List<Map<String, Object>> result = new ArrayList<>(merged.values());
        result.sort(Comparator
                .comparing((Map<String, Object> m) -> Boolean.TRUE.equals(m.get("is_credit_card")) ? 0 : 1)
                .thenComparing(m -> String.valueOf(m.get("bank_name")))
                .thenComparing(m -> String.valueOf(m.get("source_label"))));
        return result;
    }

    private Map<String, Object> buildFilterOptions(Long userId) {
        List<String> banks = userId != null
                ? jdbc.queryForList(
                "SELECT DISTINCT bank_name FROM ("
                        + "SELECT " + TransactionBankSql.EFFECTIVE_BANK_EXPR + " AS bank_name FROM transactions t " + TransactionBankSql.JOINS_SQL + " WHERE t.user_id = ? "
                        + "UNION SELECT bank_name FROM documents WHERE user_id = ? AND bank_name IS NOT NULL AND bank_name <> '' "
                        + "UNION SELECT bank_name FROM credit_card_cycles WHERE user_id = ? AND bank_name IS NOT NULL AND bank_name <> ''"
                        + ") b WHERE bank_name IS NOT NULL AND bank_name <> '' AND bank_name <> 'Other' ORDER BY bank_name ASC",
                String.class, userId, userId, userId)
                : jdbc.queryForList(
                "SELECT DISTINCT bank_name FROM ("
                        + "SELECT " + TransactionBankSql.EFFECTIVE_BANK_EXPR + " AS bank_name FROM transactions t " + TransactionBankSql.JOINS_SQL + " "
                        + "UNION SELECT bank_name FROM documents WHERE bank_name IS NOT NULL AND bank_name <> '' "
                        + "UNION SELECT bank_name FROM credit_card_cycles WHERE bank_name IS NOT NULL AND bank_name <> ''"
                        + ") b WHERE bank_name IS NOT NULL AND bank_name <> '' AND bank_name <> 'Other' ORDER BY bank_name ASC",
                String.class
        );

        List<Map<String, Object>> cards = buildCardsAndAccountsSummary(userId, null).stream()
                .map(m -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("bank_name", m.get("bank_name"));
                    item.put("product_name", m.get("product_name"));
                    item.put("source_label", m.get("source_label"));
                    item.put("is_credit_card", m.get("is_credit_card"));
                    return item;
                })
                .toList();

        List<String> ymList = userId != null
                ? jdbc.queryForList(
                """
                SELECT DISTINCT ym FROM (
                    SELECT TO_CHAR(txn_date, 'YYYY_MM') AS ym FROM transactions WHERE user_id = ?
                    UNION
                    SELECT period_ym AS ym FROM credit_card_cycles WHERE user_id = ?
                ) y
                ORDER BY ym DESC
                """,
                String.class, userId, userId)
                : jdbc.queryForList(
                """
                SELECT DISTINCT ym FROM (
                    SELECT TO_CHAR(txn_date, 'YYYY_MM') AS ym FROM transactions
                    UNION
                    SELECT period_ym AS ym FROM credit_card_cycles
                ) y
                ORDER BY ym DESC
                """,
                String.class
        );

        Set<String> fyYears = new LinkedHashSet<>();
        Set<String> calYears = new LinkedHashSet<>();
        Set<String> months = new LinkedHashSet<>();
        for (String ym : ymList) {
            if (ym != null && ym.matches("\\d{4}_\\d{2}")) {
                int y = Integer.parseInt(ym.substring(0, 4));
                int m = Integer.parseInt(ym.substring(5, 7));
                int fyStart = m >= 4 ? y : y - 1;
                fyYears.add(String.format("FY %d-%02d", fyStart, (fyStart + 1) % 100));
                calYears.add(String.valueOf(y));
                months.add(ym.substring(5, 7));
            }
        }
        List<String> years = new ArrayList<>();
        fyYears.stream().sorted(Comparator.reverseOrder()).forEach(years::add);
        calYears.stream().sorted(Comparator.reverseOrder()).forEach(years::add);

        List<String> sortedMonths = months.stream().sorted().toList();

        return Map.of(
                "banks", banks,
                "cards", cards,
                "years", years,
                "months", sortedMonths
        );
    }
}
