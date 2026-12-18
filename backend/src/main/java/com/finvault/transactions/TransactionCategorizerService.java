package com.finvault.transactions;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic rule-based transaction categorizer backed by PostgreSQL category_rules.
 */
@Service
public class TransactionCategorizerService {

    private final JdbcTemplate jdbc;

    public TransactionCategorizerService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String categorize(String merchant, String description, String txnType) {
        String haystack = ((merchant == null ? "" : merchant) + " " + (description == null ? "" : description))
                .toUpperCase(Locale.ROOT);

        List<Map<String, Object>> rules = jdbc.queryForList(
                "SELECT keyword, category, txn_type FROM category_rules ORDER BY priority ASC, id ASC"
        );

        for (Map<String, Object> rule : rules) {
            String keyword = ((String) rule.get("keyword")).toUpperCase(Locale.ROOT);
            String ruleType = (String) rule.get("txn_type");
            if (ruleType != null && txnType != null && !ruleType.equalsIgnoreCase(txnType)) {
                continue;
            }
            if (haystack.contains(keyword)) {
                return (String) rule.get("category");
            }
        }

        if ("CREDIT".equalsIgnoreCase(txnType)) {
            return "Other Income";
        }
        return "Uncategorized";
    }
}
