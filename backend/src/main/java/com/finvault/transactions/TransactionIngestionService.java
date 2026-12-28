package com.finvault.transactions;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;

@Service
public class TransactionIngestionService {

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
        String normalizedType = txnType.toUpperCase();
        String safeMerchant = merchant == null || merchant.isBlank() ? "Unknown" : merchant.trim();
        String category = categorizer.categorize(safeMerchant, description, normalizedType);
        String dedupHash = computeDedupHash(userId, txnDate, safeMerchant, amount, normalizedType, source);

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
                source,
                rawPayloadJson,
                dedupHash
        );
        return inserted > 0;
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
        String canonical = prefix + txnDate + "|" + merchant.toUpperCase() + "|" + amount.stripTrailingZeros().toPlainString()
                + "|" + txnType.toUpperCase() + "|" + source.toUpperCase();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
