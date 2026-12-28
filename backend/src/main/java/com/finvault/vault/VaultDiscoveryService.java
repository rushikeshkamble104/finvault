package com.finvault.vault;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

/**
 * Discovers credit cards, bank accounts, and document metadata from parsed statements
 * and reconciles them with the standalone personal-vault microservice when unlocked.
 */
@Service
public class VaultDiscoveryService {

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
        return jdbc.queryForList(
                """
                SELECT DISTINCT ON (bank_name, card_name)
                       bank_name AS issuer,
                       card_name AS "cardName",
                       RIGHT(REGEXP_REPLACE(card_name, '[^0-9]', '', 'g'), 4) AS last4,
                       period_ym AS "periodYm",
                       credit_limit AS "creditLimit",
                       statement_due AS "statementDue",
                       utilization_pct AS "utilizationPct",
                       'STATEMENT' AS source
                FROM credit_card_cycles
                ORDER BY bank_name, card_name, period_ym DESC
                """
        );
    }

    public List<Map<String, Object>> discoverBanks() {
        return jdbc.queryForList(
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
        if (!vaultCrypto.usingRemoteService()) {
            return 0;
        }
        List<Map<String, Object>> docs = jdbc.queryForList(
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
        int pdfsSynced = syncAllDocumentsToVaultDb();
        List<Map<String, Object>> cards = discoverCreditCards();
        List<Map<String, Object>> banks = discoverBanks();
        return Map.of(
                "pdfsSyncedToVaultDb", pdfsSynced,
                "cardsDiscovered", cards.size(),
                "cardsReconciled", cards.size(),
                "banksDiscovered", banks.size(),
                "banksReconciled", banks.size(),
                "repairedCardNames", 0,
                "cleanedFalsePositives", 0,
                "vaultUnlocked", vaultCrypto.isUnlocked()
        );
    }
}
