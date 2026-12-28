package com.finvault.companion;

import com.finvault.analytics.AnalyticsService;
import com.finvault.config.AppProperties;
import com.finvault.holdings.HoldingRepository;
import com.finvault.security.AuthController;
import com.finvault.vault.VaultController;
import com.finvault.vault.VaultCryptoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
public class CompanionController {

    private final AppProperties properties;
    private final VaultCryptoService vaultCrypto;
    private final VaultController vaultController;
    private final AnalyticsService analyticsService;
    private final HoldingRepository holdingRepository;
    private final JdbcTemplate jdbc;

    public CompanionController(
            AppProperties properties,
            VaultCryptoService vaultCrypto,
            VaultController vaultController,
            AnalyticsService analyticsService,
            HoldingRepository holdingRepository,
            JdbcTemplate jdbc
    ) {
        this.properties = properties;
        this.vaultCrypto = vaultCrypto;
        this.vaultController = vaultController;
        this.analyticsService = analyticsService;
        this.holdingRepository = holdingRepository;
        this.jdbc = jdbc;
    }

    @GetMapping("/companion/info")
    public Map<String, Object> info() {
        boolean tokenEnabled = properties.apiToken() != null && !properties.apiToken().isBlank();
        return Map.of(
                "app", "FinVault",
                "apiVersion", "1.0",
                "bundleFormat", "fvault-v1",
                "tokenAuthRequired", tokenEnabled,
                "vaultInitialized", vaultCrypto.isInitialized(),
                "vaultUnlocked", vaultCrypto.isUnlocked()
        );
    }

    @GetMapping("/companion/export-vault")
    public ResponseEntity<?> exportEncryptedVault() {
        try {
            return ResponseEntity.ok(vaultCrypto.exportEncryptedBundle());
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/companion/sync-snapshot")
    public Map<String, Object> syncSnapshot(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("portfolio", analyticsService.getPortfolioSummary());
        out.put("trends", analyticsService.getTrendsOverview());
        out.put("holdings", userId != null
                ? holdingRepository.findByUserIdOrUserIdIsNullOrderByAssetTypeAscCurrentValueDesc(userId)
                : holdingRepository.findAllByOrderByAssetTypeAscCurrentValueDesc());
        out.put("cards", vaultController.detectedCardsFromStatements());
        out.put("transactions", jdbc.queryForList(
                """
                SELECT id, txn_date, merchant, description, amount, txn_type, category, source
                FROM transactions
                WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)
                ORDER BY txn_date DESC, id DESC
                LIMIT 200
                """,
                userId, userId
        ));
        return out;
    }

    @GetMapping("/mail/summary")
    public Map<String, Object> mailSummary(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)",
                Integer.class, userId, userId
        );
        List<Map<String, Object>> byBank = jdbc.queryForList(
                "SELECT COALESCE(bank_name,'Other') AS bank_name, COUNT(*) AS count FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) GROUP BY bank_name ORDER BY count DESC",
                userId, userId
        );
        List<Map<String, Object>> byCategory = jdbc.queryForList(
                "SELECT COALESCE(category,'OTHER') AS category, COUNT(*) AS count FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) GROUP BY category ORDER BY count DESC",
                userId, userId
        );
        return Map.of("total", total != null ? total : 0, "byBank", byBank, "byCategory", byCategory);
    }

    @GetMapping("/mail/emails")
    public List<Map<String, Object>> listSyncedEmails(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String bank,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "200") int limit,
            HttpServletRequest req
    ) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        StringBuilder sql = new StringBuilder(
                "SELECT id, gmail_message_id, sender, subject, LEFT(COALESCE(body_text,''), 260) AS snippet, received_at, bank_name, category FROM finance_emails WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) "
        );
        List<Object> params = new ArrayList<>();
        params.add(userId);
        params.add(userId);
        if (bank != null && !bank.isBlank()) {
            sql.append(" AND LOWER(COALESCE(bank_name,'')) = ?");
            params.add(bank.trim().toLowerCase());
        }
        if (category != null && !category.isBlank()) {
            sql.append(" AND LOWER(COALESCE(category,'')) = ?");
            params.add(category.trim().toLowerCase());
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (LOWER(COALESCE(subject,'')) LIKE ? OR LOWER(COALESCE(sender,'')) LIKE ?)");
            String like = "%" + search.trim().toLowerCase() + "%";
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY received_at DESC NULLS LAST LIMIT ?");
        params.add(Math.max(1, Math.min(limit, 500)));
        return jdbc.queryForList(sql.toString(), params.toArray());
    }
}
