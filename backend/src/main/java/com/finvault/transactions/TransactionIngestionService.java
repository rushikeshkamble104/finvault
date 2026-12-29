package com.finvault.transactions;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class TransactionIngestionService {

    static final Set<String> PLACEHOLDER_MERCHANTS = Set.of(
            "customer", "dear customer", "valued customer", "cardmember", "cardholder",
            "au bank card", "icici bank card", "idfc first bank", "bank/card alert",
            "upi transfer", "every step", "every step of the way",
            "credit card bill payment", "is due", "unknown", "bank"
    );

    private final JdbcTemplate jdbc;
    private final TransactionCategorizerService categorizer;

    public TransactionIngestionService(JdbcTemplate jdbc, TransactionCategorizerService categorizer) {
        this.jdbc = jdbc;
        this.categorizer = categorizer;
    }

    public boolean insertIfAbsent(
            Long documentId,
            Long accountId,
            String gmailMsgId,
            LocalDate txnDate,
            String merchant,
            String description,
            BigDecimal amount,
            String txnType,
            String source,
            String rawPayloadJson
    ) {
        return insertIfAbsent(null, documentId, accountId, gmailMsgId, txnDate, merchant, description, amount, txnType, source, rawPayloadJson);
    }

    public boolean insertIfAbsent(
            Long userId,
            Long documentId,
            Long accountId,
            String gmailMsgId,
            LocalDate txnDate,
            String merchant,
            String description,
            BigDecimal amount,
            String txnType,
            String source,
            String rawPayloadJson
    ) {
        String normalizedType = txnType.toUpperCase(Locale.ROOT).trim();
        String normalizedSource = source.toUpperCase(Locale.ROOT).trim();
        String safeMerchant = merchant == null || merchant.isBlank() ? "Unknown" : merchant.trim().replaceAll("\\s+", " ");
        boolean incomingIsPlaceholder = isPlaceholderMerchant(safeMerchant);

        // Strict cross-source deduplication:
        // An authoritative PDF statement transaction ALWAYS takes precedence over generic EMAIL_BODY alert rows
        // with the exact same (user, date, amount, txn_type).
        if ("EMAIL_BODY".equals(normalizedSource)) {
            Integer pdfMatches = jdbc.queryForObject(
                    """
                    SELECT COUNT(*) FROM transactions
                    WHERE COALESCE(user_id, 0) = COALESCE(?, 0)
                      AND txn_date = ? AND amount = ? AND txn_type = ? AND source = 'PDF'
                    """,
                    Integer.class,
                    userId, txnDate, amount, normalizedType
            );
            if (pdfMatches != null && pdfMatches > 0 && incomingIsPlaceholder) {
                return false;
            }
            if (incomingIsPlaceholder) {
                // Prevent duplicate generic alert emails (e.g. bank alert + UPI receipt) for the same spend
                List<Map<String, Object>> existingAlerts = jdbc.queryForList(
                        """
                        SELECT id, merchant, description FROM transactions
                        WHERE COALESCE(user_id, 0) = COALESCE(?, 0)
                          AND txn_date = ? AND amount = ? AND txn_type = ? AND source = 'EMAIL_BODY'
                        """,
                        userId, txnDate, amount, normalizedType
                );
                for (Map<String, Object> existing : existingAlerts) {
                    String em = existing.get("merchant") != null ? String.valueOf(existing.get("merchant")) : "";
                    if (isPlaceholderMerchant(em)) {
                        String existingDesc = existing.get("description") != null ? String.valueOf(existing.get("description")) : "";
                        // If the new alert carries a better description (e.g. "Payment successful for X"), upgrade instead of duplicating
                        if (isRicherAlertDescription(description, existingDesc)) {
                            Long existingId = ((Number) existing.get("id")).longValue();
                            String upgradedCat = categorizer.categorize(safeMerchant, description, normalizedType);
                            jdbc.update(
                                    "UPDATE transactions SET merchant = ?, description = ?, category = ?, dedup_hash = ? WHERE id = ?",
                                    safeMerchant, description, upgradedCat,
                                    computeDedupHash(userId, txnDate, safeMerchant, amount, normalizedType, normalizedSource),
                                    existingId
                            );
                        }
                        return false;
                    }
                }
            }
        }

        String category = categorizer.categorize(safeMerchant, description, normalizedType);
        String dedupHash = computeDedupHash(userId, txnDate, safeMerchant, amount, normalizedType, normalizedSource);

        int inserted = jdbc.update(
                """
                INSERT INTO transactions (
                    user_id, document_id, account_id, gmail_msg_id, txn_date, merchant, description,
                    amount, txn_type, category, source, raw_payload, dedup_hash
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                ON CONFLICT (dedup_hash) WHERE dedup_hash IS NOT NULL DO NOTHING
                """,
                userId,
                documentId,
                accountId,
                gmailMsgId,
                txnDate,
                safeMerchant,
                description,
                amount,
                normalizedType,
                category,
                normalizedSource,
                rawPayloadJson,
                dedupHash
        );

        if ("PDF".equals(normalizedSource)) {
            // Upgrade/supersede any matching generic EMAIL_BODY placeholder alerts so the PDF entry is never double-counted
            jdbc.update(
                    """
                    DELETE FROM transactions
                    WHERE COALESCE(user_id, 0) = COALESCE(?, 0)
                      AND txn_date = ? AND amount = ? AND txn_type = ? AND source = 'EMAIL_BODY'
                      AND LOWER(TRIM(COALESCE(merchant, ''))) IN (
                        'customer','dear customer','valued customer','cardmember','cardholder',
                        'au bank card','icici bank card','idfc first bank','bank/card alert',
                        'upi transfer','every step','every step of the way',
                        'credit card bill payment','is due','unknown','bank'
                      )
                    """,
                    userId, txnDate, amount, normalizedType
            );
        }

        return inserted > 0;
    }

    static boolean isPlaceholderMerchant(String merchant) {
        if (merchant == null) return true;
        String norm = merchant.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return norm.length() < 3 || PLACEHOLDER_MERCHANTS.contains(norm);
    }

    private static boolean isRicherAlertDescription(String candidate, String existing) {
        if (candidate == null) return false;
        String c = candidate.toLowerCase(Locale.ROOT);
        String e = existing == null ? "" : existing.toLowerCase(Locale.ROOT);
        return c.contains("payment successful for") && !e.contains("payment successful for");
    }

    public static String computeDedupHash(
            LocalDate txnDate,
            String merchant,
            BigDecimal amount,
            String txnType,
            String source
    ) {
        return computeDedupHash(null, txnDate, merchant, amount, txnType, source);
    }

    public static String computeDedupHash(
            Long userId,
            LocalDate txnDate,
            String merchant,
            BigDecimal amount,
            String txnType,
            String source
    ) {
        String prefix = userId == null ? "" : ("U" + userId + "|");
        String normMerchant = (merchant == null ? "" : merchant.trim().replaceAll("\\s+", " ")).toUpperCase(Locale.ROOT);
        String canonical = prefix + txnDate + "|" + normMerchant + "|" + amount.stripTrailingZeros().toPlainString()
                + "|" + txnType.trim().toUpperCase(Locale.ROOT) + "|" + source.trim().toUpperCase(Locale.ROOT);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
