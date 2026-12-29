package com.finvault.transactions;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Deterministic rule-based transaction categorizer backed by PostgreSQL category_rules.
 */
@Service
public class TransactionCategorizerService {

    public static final Set<String> INVESTMENT_CATEGORIES = Set.of(
            "Investments", "Mutual Funds", "Stocks & Equity", "FD Deposit", "RD Deposit", "Gold & Metals", "PPF & NPS"
    );

    private final JdbcTemplate jdbc;

    public TransactionCategorizerService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String categorize(String merchant, String description, String txnType) {
        List<RuleRow> rules = loadRules();
        return matchRules(rules, merchant, description, txnType);
    }

    @Transactional
    public Map<String, Object> recategorizeUser(Long userId) {
        List<RuleRow> rules = loadRules();
        List<Map<String, Object>> uncat = userId != null
                ? jdbc.queryForList(
                        "SELECT id, merchant, description, txn_type FROM transactions WHERE user_id = ? AND (category IS NULL OR category = '' OR category = 'Uncategorized') AND COALESCE(category_status, 'PENDING') NOT IN ('MANUAL', 'NO_MERCHANT_IN_ALERT', 'AI_UNCERTAIN')",
                        userId
                )
                : jdbc.queryForList(
                        "SELECT id, merchant, description, txn_type FROM transactions WHERE (category IS NULL OR category = '' OR category = 'Uncategorized') AND COALESCE(category_status, 'PENDING') NOT IN ('MANUAL', 'NO_MERCHANT_IN_ALERT', 'AI_UNCERTAIN')"
                );

        List<Object[]> batch = new ArrayList<>();
        int investmentsCategorized = 0;
        Map<String, Integer> byCategory = new LinkedHashMap<>();
        for (Map<String, Object> row : uncat) {
            Long id = ((Number) row.get("id")).longValue();
            String merchant = row.get("merchant") != null ? String.valueOf(row.get("merchant")) : "";
            String desc = row.get("description") != null ? String.valueOf(row.get("description")) : "";
            String txnType = row.get("txn_type") != null ? String.valueOf(row.get("txn_type")) : "DEBIT";
            String cat = matchRules(rules, merchant, desc, txnType);
            if (!"Uncategorized".equals(cat)) {
                batch.add(new Object[]{cat, id});
                byCategory.merge(cat, 1, Integer::sum);
                if (INVESTMENT_CATEGORIES.contains(cat)) {
                    investmentsCategorized++;
                }
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate("UPDATE transactions SET category = ?, category_status = 'RULE' WHERE id = ?", batch);
        }
        Integer remaining = userId != null
                ? jdbc.queryForObject(
                        "SELECT COUNT(*) FROM transactions WHERE user_id = ? AND category = 'Uncategorized'",
                        Integer.class, userId)
                : jdbc.queryForObject(
                        "SELECT COUNT(*) FROM transactions WHERE category = 'Uncategorized'",
                        Integer.class);
        return Map.of(
                "recategorized", batch.size(),
                "investmentsCategorized", investmentsCategorized,
                "remainingUncategorized", remaining != null ? remaining : 0,
                "categoryCounts", byCategory
        );
    }

    private List<RuleRow> loadRules() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT keyword, category, txn_type FROM category_rules ORDER BY priority ASC, id ASC"
        );
        List<RuleRow> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            String kw = r.get("keyword") != null ? String.valueOf(r.get("keyword")).toUpperCase(Locale.ROOT) : "";
            String cat = r.get("category") != null ? String.valueOf(r.get("category")) : "Uncategorized";
            String tt = r.get("txn_type") != null ? String.valueOf(r.get("txn_type")) : null;
            if (!kw.isEmpty()) out.add(new RuleRow(kw, cat, tt));
        }
        return out;
    }

    private String matchRules(List<RuleRow> rules, String merchant, String description, String txnType) {
        String haystack = ((merchant == null ? "" : merchant) + " " + (description == null ? "" : description))
                .toUpperCase(Locale.ROOT);
        for (RuleRow rule : rules) {
            if (rule.txnType != null && txnType != null && !rule.txnType.equalsIgnoreCase(txnType)) {
                continue;
            }
            if (haystack.contains(rule.keyword)) {
                return rule.category;
            }
        }
        if ("CREDIT".equalsIgnoreCase(txnType)) {
            return "Other Income";
        }
        return "Uncategorized";
    }

    private record RuleRow(String keyword, String category, String txnType) {
    }
}
