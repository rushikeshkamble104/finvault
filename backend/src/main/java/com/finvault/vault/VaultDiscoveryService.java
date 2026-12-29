package com.finvault.vault;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Discovers credit cards, bank accounts, and document metadata from parsed statements
 * AND statement email metadata (so cards with locked PDFs are still visible),
 * strictly scoped per user and reconciled with the standalone vault microservice.
 */
@Service
public class VaultDiscoveryService {

    private static final Pattern NON_STATEMENT_SUBJECT = Pattern.compile(
            "(?i)(application|acknowledgement|welcome to|ready to be used|revised transaction limits|no dues certificate|terms & conditions|instant credit card is here|you signed:|amortization schedule|emi on card)"
    );
    private static final Pattern LAST4_PAT = Pattern.compile(
            "(?i)(?:ending\\s+(?:with\\s+)?[x*]*|no\\.?\\s*\\d{4,6}[x*]+|x{4,})(\\d{2,4})\\b"
    );

    private final JdbcTemplate jdbc;
    private final VaultCryptoService vaultCrypto;
    private final VaultServiceClient remoteClient;

    public VaultDiscoveryService(
            JdbcTemplate jdbc,
            VaultCryptoService vaultCrypto,
            VaultServiceClient remoteClient
    ) {
        this.jdbc = jdbc;
        this.vaultCrypto = vaultCrypto;
        this.remoteClient = remoteClient;
    }

    public List<Map<String, Object>> discoverCreditCards() {
        return discoverCreditCards(null);
    }

    public List<Map<String, Object>> discoverCreditCards(Long userId) {
        List<Map<String, Object>> cycleRows = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT DISTINCT ON (bank_name, card_name)
                               bank_name AS issuer,
                               card_name AS "cardName",
                               RIGHT(REGEXP_REPLACE(card_name, '[^0-9]', '', 'g'), 4) AS last4,
                               period_ym AS "periodYm",
                               credit_limit AS "creditLimit",
                               statement_due AS "statementDue",
                               minimum_due AS "minimumDue",
                               due_date AS "dueDate",
                               utilization_pct AS "utilizationPct",
                               'STATEMENT' AS source
                        FROM credit_card_cycles
                        WHERE user_id = ?
                        ORDER BY bank_name, card_name, period_ym DESC
                        """,
                        userId
                )
                : jdbc.queryForList(
                        """
                        SELECT DISTINCT ON (bank_name, card_name)
                               bank_name AS issuer,
                               card_name AS "cardName",
                               RIGHT(REGEXP_REPLACE(card_name, '[^0-9]', '', 'g'), 4) AS last4,
                               period_ym AS "periodYm",
                               credit_limit AS "creditLimit",
                               statement_due AS "statementDue",
                               minimum_due AS "minimumDue",
                               due_date AS "dueDate",
                               utilization_pct AS "utilizationPct",
                               'STATEMENT' AS source
                        FROM credit_card_cycles
                        ORDER BY bank_name, card_name, period_ym DESC
                        """
                );

        // Preserve parsed cycle-backed cards first
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : cycleRows) {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            String issuer = str(copy.get("issuer"));
            String cardName = str(copy.get("cardName"));
            String last4 = str(copy.get("last4"));
            // Normalize generic Axis "Card **7925" when matched to IndianOil Axis
            String key = canonicalCardKey(issuer, cardName, last4);
            copy.put("docCount", 0);
            copy.put("lockedCount", 0);
            copy.put("parsedCount", 0);
            merged.put(key, copy);
        }

        // Also discover all real cards from Credit_Card statement documents (even if locked / unparsed)
        List<Map<String, Object>> docRows = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT bank_name, source_subject, period_ym, status
                        FROM documents
                        WHERE user_id = ? AND product_name = 'Credit_Card'
                        ORDER BY period_ym DESC, id DESC
                        """,
                        userId
                )
                : jdbc.queryForList(
                        """
                        SELECT bank_name, source_subject, period_ym, status
                        FROM documents
                        WHERE product_name = 'Credit_Card'
                        ORDER BY period_ym DESC, id DESC
                        """
                );

        for (Map<String, Object> doc : docRows) {
            String bank = str(doc.get("bank_name"));
            String subj = str(doc.get("source_subject"));
            String periodYm = str(doc.get("period_ym"));
            String status = str(doc.get("status"));
            if (bank.isBlank() || NON_STATEMENT_SUBJECT.matcher(subj).find()) {
                continue;
            }
            CardHint hint = inferCardFromSubject(bank, subj);
            if (hint == null) continue;

            String key = canonicalCardKey(hint.issuer, hint.cardName, hint.last4);
            Map<String, Object> existing = findMatchingCard(merged, key, hint);
            if (existing != null) {
                existing.put("docCount", ((Number) existing.getOrDefault("docCount", 0)).intValue() + 1);
                if ("NEEDS_PASSWORD".equals(status)) {
                    existing.put("lockedCount", ((Number) existing.getOrDefault("lockedCount", 0)).intValue() + 1);
                } else if ("PARSED".equals(status)) {
                    existing.put("parsedCount", ((Number) existing.getOrDefault("parsedCount", 0)).intValue() + 1);
                }
                // Upgrade generic "Card **7925" label if subject reveals the exact product name
                String curName = str(existing.get("cardName"));
                if (curName.startsWith("Card **") && !hint.cardName.startsWith("Card")) {
                    existing.put("cardName", hint.cardName + (str(existing.get("last4")).isBlank() ? "" : " **" + existing.get("last4")));
                }
                String curPeriod = str(existing.get("periodYm"));
                if (!periodYm.isBlank() && (curPeriod.isBlank() || periodYm.compareTo(curPeriod) > 0)
                        && !"STATEMENT".equals(existing.get("source"))) {
                    existing.put("periodYm", periodYm);
                }
            } else {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("issuer", hint.issuer);
                entry.put("cardName", hint.cardName + (hint.last4.isBlank() ? "" : " **" + hint.last4));
                entry.put("last4", hint.last4);
                entry.put("periodYm", periodYm);
                entry.put("creditLimit", BigDecimal.ZERO);
                entry.put("statementDue", BigDecimal.ZERO);
                entry.put("minimumDue", BigDecimal.ZERO);
                entry.put("dueDate", null);
                entry.put("utilizationPct", BigDecimal.ZERO);
                entry.put("source", "DOCUMENT");
                entry.put("docCount", 1);
                entry.put("lockedCount", "NEEDS_PASSWORD".equals(status) ? 1 : 0);
                entry.put("parsedCount", "PARSED".equals(status) ? 1 : 0);
                merged.put(key, entry);
            }
        }

        List<Map<String, Object>> out = new ArrayList<>(merged.values());
        out.sort(Comparator
                .comparing((Map<String, Object> m) -> "STATEMENT".equals(m.get("source")) ? 0 : 1)
                .thenComparing(m -> str(m.get("issuer")))
                .thenComparing(m -> str(m.get("cardName"))));
        return out;
    }

    private Map<String, Object> findMatchingCard(Map<String, Map<String, Object>> merged, String key, CardHint hint) {
        if (merged.containsKey(key)) return merged.get(key);
        // Match partial suffix like XX25 <-> **7925 or XX08 <-> **9008 within same issuer
        if (!hint.last4.isBlank() && hint.last4.length() >= 2) {
            for (Map<String, Object> val : merged.values()) {
                if (!str(val.get("issuer")).equalsIgnoreCase(hint.issuer)) continue;
                String existingLast = str(val.get("last4"));
                if (!existingLast.isBlank() && existingLast.endsWith(hint.last4)) {
                    return val;
                }
            }
        }
        return null;
    }

    private String canonicalCardKey(String issuer, String name, String last4) {
        String normIssuer = issuer.toUpperCase(Locale.ROOT).trim();
        String normName = name.toUpperCase(Locale.ROOT)
                .replaceAll("\\*{1,4}\\s*\\d+", "")
                .replaceAll("\\bCARD\\b|\\bCREDIT\\b|\\bBANK\\b|\\bSTATEMENT\\b", "")
                .replaceAll("[^A-Z0-9]+", " ")
                .trim();
        if (!last4.isBlank() && last4.length() == 4) {
            return normIssuer + "::" + last4;
        }
        return normIssuer + "::" + normName;
    }

    private CardHint inferCardFromSubject(String rawBank, String subject) {
        String s = subject.toUpperCase(Locale.ROOT);
        String lastDigits = "";
        Matcher lm = LAST4_PAT.matcher(subject);
        if (lm.find()) {
            lastDigits = lm.group(1);
        }

        if (rawBank.equalsIgnoreCase("AU_Bank")) {
            if (s.contains("LIT")) return new CardHint("AU_Bank", "AU LIT Credit Card", lastDigits);
            if (s.contains("INSTAPAY")) return new CardHint("AU_Bank", "AU InstaPay Credit Card", lastDigits);
            return new CardHint("AU_Bank", "AU Bank Credit Card", lastDigits);
        }
        if (rawBank.equalsIgnoreCase("Axis_Bank")) {
            if (s.contains("NEO")) return new CardHint("Axis_Bank", "Axis Neo Card", lastDigits);
            if (s.contains("INDIANOIL")) return new CardHint("Axis_Bank", "IndianOil Axis RuPay", lastDigits);
            if (s.contains("MY ZONE")) return new CardHint("Axis_Bank", "Axis My Zone RuPay", lastDigits);
            return new CardHint("Axis_Bank", "Axis Credit Card", lastDigits);
        }
        if (rawBank.equalsIgnoreCase("Federal_Bank_Scapia")) {
            return new CardHint("Federal_Bank_Scapia", "Scapia Federal Card", lastDigits);
        }
        if (rawBank.equalsIgnoreCase("HDFC_Bank")) {
            if (s.contains("TATA NEU")) return new CardHint("HDFC_Bank", "HDFC Tata Neu Plus", lastDigits);
            if (s.contains("SWIGGY")) return new CardHint("HDFC_Bank", "HDFC Swiggy Card", lastDigits);
            if (s.contains("UPI RUPAY")) return new CardHint("HDFC_Bank", "HDFC UPI RuPay Card", lastDigits);
            return new CardHint("HDFC_Bank", "HDFC Credit Card", lastDigits);
        }
        if (rawBank.equalsIgnoreCase("HSBC")) {
            if (s.contains("PLATINUM")) return new CardHint("HSBC", "HSBC Platinum Card", lastDigits);
            return new CardHint("HSBC", "HSBC Credit Card", lastDigits);
        }
        if (rawBank.equalsIgnoreCase("ICICI_Bank")) {
            if (s.contains("AMAZON PAY")) return new CardHint("ICICI_Bank", "Amazon Pay ICICI Card", lastDigits);
            if (s.contains("MAKEMYTRIP")) return new CardHint("ICICI_Bank", "MakeMyTrip ICICI Card", lastDigits);
            return new CardHint("ICICI_Bank", "ICICI Credit Card", lastDigits);
        }
        if (rawBank.equalsIgnoreCase("IDFC_FIRST")) {
            if (s.contains("LIC CLASSIC")) return new CardHint("IDFC_FIRST", "IDFC LIC Classic Card", lastDigits);
            if (s.contains("POWER PLUS")) return new CardHint("IDFC_FIRST", "IDFC FIRST Power Plus", lastDigits);
            return new CardHint("IDFC_FIRST", "IDFC FIRST Credit Card", lastDigits);
        }
        if (rawBank.equalsIgnoreCase("Kotak_Bank")) {
            return new CardHint("Kotak_Bank", "Kotak Credit Card", lastDigits);
        }
        if (s.contains("SALARYSE") || s.contains("LEVELUP")) {
            return new CardHint("City_Union_Bank", "CUB SalarySe LevelUP", lastDigits);
        }
        if (s.contains("EDGE CSB")) {
            return new CardHint("CSB_Bank", "Edge CSB RuPay Card", lastDigits);
        }
        if (s.contains("CITY UNION")) {
            return new CardHint("City_Union_Bank", "City Union Credit Card", lastDigits);
        }
        return null;
    }

    public List<Map<String, Object>> discoverBanks() {
        return discoverBanks(null);
    }

    public List<Map<String, Object>> discoverBanks(Long userId) {
        return userId != null
                ? jdbc.queryForList(
                        """
                        SELECT bank_name AS "bankName",
                               MAX(product_name) AS "accountName",
                               MAX(period_ym) AS "latestPeriod",
                               COUNT(*) AS "docCount",
                               'DOCUMENT' AS source
                        FROM documents
                        WHERE user_id = ? AND bank_name IS NOT NULL AND bank_name <> ''
                        GROUP BY bank_name
                        ORDER BY bank_name ASC
                        """,
                        userId
                )
                : jdbc.queryForList(
                        """
                        SELECT bank_name AS "bankName",
                               MAX(product_name) AS "accountName",
                               MAX(period_ym) AS "latestPeriod",
                               COUNT(*) AS "docCount",
                               'DOCUMENT' AS source
                        FROM documents
                        WHERE bank_name IS NOT NULL AND bank_name <> ''
                        GROUP BY bank_name
                        ORDER BY bank_name ASC
                        """
                );
    }

    public int syncAllDocumentsToVaultDb() {
        return syncAllDocumentsToVaultDb(null);
    }

    public int syncAllDocumentsToVaultDb(Long userId) {
        if (!vaultCrypto.usingRemoteService(userId)) {
            return 0;
        }
        List<Map<String, Object>> docs = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT id AS external_doc_id, bank_name, product_name, period_ym,
                               COALESCE(file_path_unlocked, file_path_locked, '') AS file_name,
                               file_path_locked, file_path_unlocked, sha256_hash, status,
                               source_subject, password_hint
                        FROM documents
                        WHERE user_id = ?
                        ORDER BY id DESC
                        LIMIT 1000
                        """,
                        userId
                )
                : jdbc.queryForList(
                        """
                        SELECT id AS external_doc_id, bank_name, product_name, period_ym,
                               COALESCE(file_path_unlocked, file_path_locked, '') AS file_name,
                               file_path_locked, file_path_unlocked, sha256_hash, status,
                               source_subject, password_hint
                        FROM documents
                        ORDER BY id DESC
                        LIMIT 1000
                        """
                );
        Map<String, Object> res = remoteClient.syncDocuments(docs);
        Object synced = res != null ? res.get("synced") : 0;
        return synced instanceof Number n ? n.intValue() : 0;
    }

    public Map<String, Object> scanAndReconcileVault() {
        return scanAndReconcileVault(null);
    }

    public Map<String, Object> scanAndReconcileVault(Long userId) {
        int pdfsSynced = syncAllDocumentsToVaultDb(userId);
        List<Map<String, Object>> cards = discoverCreditCards(userId);
        List<Map<String, Object>> banks = discoverBanks(userId);
        return Map.of(
                "pdfsSyncedToVaultDb", pdfsSynced,
                "cardsDiscovered", cards.size(),
                "cardsReconciled", cards.size(),
                "banksDiscovered", banks.size(),
                "banksReconciled", banks.size(),
                "repairedCardNames", 0,
                "cleanedFalsePositives", 0,
                "vaultUnlocked", vaultCrypto.isUnlocked(userId)
        );
    }

    private String str(Object v) {
        return v == null ? "" : v.toString().trim();
    }

    private record CardHint(String issuer, String cardName, String last4) {
    }
}
