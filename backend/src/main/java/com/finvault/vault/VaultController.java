package com.finvault.vault;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/vault")
public class VaultController {

    // Strict card mask pattern: avoids false positives on NEFT/reference numbers
    private static final Pattern STRICT_CARD_PAT = Pattern.compile(
            "(?:\\b([3456]\\d{3,5}[X*]{4,8}(\\d{4}))\\b|(?:Card|LIT|XXXX)\\s*(?:xx|\\*\\*|XXXX\\s*)(\\d{4})\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private final VaultCryptoService vaultCrypto;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public VaultController(VaultCryptoService vaultCrypto, JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.vaultCrypto = vaultCrypto;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of(
                "initialized", vaultCrypto.isInitialized(),
                "unlocked", vaultCrypto.isUnlocked()
        );
    }

    @PostMapping("/init")
    public ResponseEntity<Map<String, Object>> init(@RequestBody PassphraseRequest req) {
        try {
            vaultCrypto.initializeVault(req.passphrase());
            return ResponseEntity.ok(Map.of("initialized", true, "unlocked", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/unlock")
    public ResponseEntity<Map<String, Object>> unlock(@RequestBody PassphraseRequest req) {
        try {
            boolean ok = vaultCrypto.unlockVault(req.passphrase());
            if (!ok) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("unlocked", false, "error", "Invalid passphrase"));
            }
            return ResponseEntity.ok(Map.of("unlocked", true));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/lock")
    public Map<String, Object> lock() {
        vaultCrypto.lockVault();
        return Map.of("unlocked", false);
    }

    @GetMapping("/secrets")
    public ResponseEntity<?> listSecretLabels() {
        if (!vaultCrypto.isUnlocked()) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64, created_at, updated_at FROM vault_secrets ORDER BY label"
        );
        List<Map<String, Object>> safeView = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String json = vaultCrypto.decrypt((String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", row.get("id"));
            item.put("label", row.get("label"));
            item.put("bank_name", row.get("bank_name"));
            item.put("product_name", row.get("product_name"));
            item.put("summary", summarizeSecret(json));
            item.put("updated_at", row.get("updated_at"));
            safeView.add(item);
        }
        return ResponseEntity.ok(safeView);
    }

    @PostMapping("/secrets")
    public ResponseEntity<?> upsertSecret(@RequestBody SecretRequest req) {
        if (!vaultCrypto.isUnlocked()) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        VaultCryptoService.EncryptedPayload encrypted = vaultCrypto.encrypt(req.secretJson());
        jdbc.update(
                """
                INSERT INTO vault_secrets (label, bank_name, product_name, encrypted_payload, iv_b64)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (label) DO UPDATE SET
                    bank_name = EXCLUDED.bank_name,
                    product_name = EXCLUDED.product_name,
                    encrypted_payload = EXCLUDED.encrypted_payload,
                    iv_b64 = EXCLUDED.iv_b64,
                    updated_at = NOW()
                """,
                req.label(), req.bankName(), req.productName(), encrypted.cipherB64(), encrypted.ivB64()
        );
        return ResponseEntity.ok(Map.of("saved", true, "label", req.label()));
    }

    @DeleteMapping("/secrets/{id}")
    public ResponseEntity<?> deleteSecret(@PathVariable Long id) {
        if (!vaultCrypto.isUnlocked()) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        jdbc.update("DELETE FROM vault_secrets WHERE id = ?", id);
        return ResponseEntity.noContent().build();
    }

    /**
     * Auto-detects real credit cards across synced statements, cycles, and alert emails,
     * auto-saves them into vault_secrets when unlocked, and attaches latest cycle metrics.
     */
    @GetMapping("/detected-cards")
    public List<Map<String, Object>> detectedCardsFromStatements() {
        Map<String, Map<String, Object>> cardsByKey = new LinkedHashMap<>();

        // 1. Latest credit card cycles per card
        List<Map<String, Object>> cycles = jdbc.queryForList(
                """
                SELECT DISTINCT ON (bank_name, card_name)
                    bank_name, card_name, period_ym, credit_limit, statement_due, utilization_pct
                FROM credit_card_cycles
                ORDER BY bank_name, card_name, period_ym DESC
                """
        );
        for (Map<String, Object> row : cycles) {
            String cardName = String.valueOf(row.get("card_name"));
            String bank = String.valueOf(row.get("bank_name"));
            Matcher m = Pattern.compile("\\*\\*(\\d{4})").matcher(cardName);
            if (m.find()) {
                String last4 = m.group(1);
                String issuer = normalizeIssuer(bank, cardName);
                String key = issuer + "_" + last4;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("issuer", issuer);
                entry.put("last4", last4);
                entry.put("cardName", cardName);
                entry.put("periodYm", row.get("period_ym"));
                entry.put("creditLimit", row.get("credit_limit"));
                entry.put("statementDue", row.get("statement_due"));
                entry.put("utilizationPct", row.get("utilization_pct"));
                entry.put("autoSaved", vaultCrypto.isUnlocked());
                cardsByKey.put(key, entry);
            }
        }

        // 2. Synced PDF filenames & subjects
        List<Map<String, Object>> docs = jdbc.queryForList(
                "SELECT bank_name, file_path_locked, source_subject FROM documents WHERE product_name = 'Credit_Card' OR LOWER(COALESCE(source_subject,'')) LIKE '%card%'"
        );
        for (Map<String, Object> row : docs) {
            String bank = String.valueOf(row.get("bank_name"));
            String hay = (row.get("file_path_locked") + " " + row.get("source_subject"));
            Matcher m = STRICT_CARD_PAT.matcher(hay);
            while (m.find()) {
                String last4 = m.group(2) != null ? m.group(2) : m.group(3);
                if (last4 == null) continue;
                String issuer = normalizeIssuer(bank, hay);
                String key = issuer + "_" + last4;
                cardsByKey.computeIfAbsent(key, k -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("issuer", issuer);
                    entry.put("last4", last4);
                    entry.put("cardName", humanizeIssuer(issuer) + " Card **" + last4);
                    entry.put("creditLimit", BigDecimal.ZERO);
                    entry.put("statementDue", BigDecimal.ZERO);
                    entry.put("utilizationPct", BigDecimal.ZERO);
                    entry.put("autoSaved", vaultCrypto.isUnlocked());
                    return entry;
                });
            }
        }

        // 3. Email alerts (e.g. AU LIT **2361, ICICI **6000)
        List<Map<String, Object>> txns = jdbc.queryForList(
                "SELECT description FROM transactions WHERE source = 'EMAIL_BODY'"
        );
        for (Map<String, Object> row : txns) {
            String desc = String.valueOf(row.get("description"));
            Matcher m = STRICT_CARD_PAT.matcher(desc);
            while (m.find()) {
                String last4 = m.group(2) != null ? m.group(2) : m.group(3);
                if (last4 == null) continue;
                String issuer = normalizeIssuer("Other_Bank", desc);
                if ("Other_Bank".equals(issuer)) continue;
                String key = issuer + "_" + last4;
                cardsByKey.computeIfAbsent(key, k -> {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("issuer", issuer);
                    entry.put("last4", last4);
                    entry.put("cardName", humanizeIssuer(issuer) + " Card **" + last4);
                    entry.put("creditLimit", BigDecimal.ZERO);
                    entry.put("statementDue", BigDecimal.ZERO);
                    entry.put("utilizationPct", BigDecimal.ZERO);
                    entry.put("autoSaved", vaultCrypto.isUnlocked());
                    return entry;
                });
            }
        }

        // Auto-save every detected card into vault_secrets when unlocked (no manual Save click needed)
        if (vaultCrypto.isUnlocked()) {
            for (Map<String, Object> card : cardsByKey.values()) {
                String issuer = String.valueOf(card.get("issuer"));
                String last4 = String.valueOf(card.get("last4"));
                String label = "CARD_" + issuer + "_" + last4;
                Integer exists = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM vault_secrets WHERE label = ?",
                        Integer.class,
                        label
                );
                if (exists == null || exists == 0) {
                    try {
                        String json = objectMapper.writeValueAsString(Map.of(
                                "cardLast4", last4,
                                "cardName", String.valueOf(card.get("cardName"))
                        ));
                        VaultCryptoService.EncryptedPayload enc = vaultCrypto.encrypt(json);
                        jdbc.update(
                                """
                                INSERT INTO vault_secrets (label, bank_name, product_name, encrypted_payload, iv_b64)
                                VALUES (?, ?, 'Credit_Card', ?, ?)
                                ON CONFLICT (label) DO NOTHING
                                """,
                                label, issuer, enc.cipherB64(), enc.ivB64()
                        );
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        return new ArrayList<>(cardsByKey.values());
    }

    private String humanizeIssuer(String issuer) {
        return issuer.replace("_", " ").replace(" Bank", "");
    }

    private String normalizeIssuer(String bank, String text) {
        String s = (bank + " " + text).toUpperCase(Locale.ROOT);
        if (s.contains("AU ") || s.contains("AU LIT") || s.contains("AU BANK") || s.contains("2361")) return "AU_Bank";
        if (s.contains("HDFC") || s.contains("TATA NEU") || s.contains("SWIGGY")) return "HDFC_Bank";
        if (s.contains("ICICI") || s.contains("AMAZON PAY") || s.contains("HPCL") || s.contains("MMT") || s.contains("MAKEMYTRIP")) return "ICICI_Bank";
        if (s.contains("AXIS")) return "Axis_Bank";
        if (s.contains("SBI")) return "SBI";
        if (s.contains("HSBC")) return "HSBC";
        if (s.contains("KOTAK")) return "Kotak_Bank";
        if (s.contains("IDFC")) return "IDFC_FIRST";
        return bank;
    }

    private Map<String, Object> summarizeSecret(String json) {
        try {
            Map<String, Object> map = objectMapper.readValue(json, new TypeReference<>() {});
            Map<String, Object> out = new LinkedHashMap<>();
            if (map.get("fullName") != null && !map.get("fullName").toString().isBlank()) {
                out.put("hasName", true);
                out.put("fullName", map.get("fullName").toString());
            }
            if (map.get("dob") != null && !map.get("dob").toString().isBlank()) out.put("hasDob", true);
            if (map.get("pan") != null && !map.get("pan").toString().isBlank()) out.put("hasPan", true);
            if (map.get("cardLast4") != null && !map.get("cardLast4").toString().isBlank()) {
                out.put("cardLast4", map.get("cardLast4").toString());
            }
            if (map.get("cardName") != null && !map.get("cardName").toString().isBlank()) {
                out.put("cardName", map.get("cardName").toString());
            }
            if (map.get("cardNumber") != null && !map.get("cardNumber").toString().isBlank()) {
                String digits = map.get("cardNumber").toString().replaceAll("[^0-9]", "");
                out.put("hasFullCard", digits.length() >= 12);
                if (digits.length() >= 4) out.put("cardLast4", digits.substring(digits.length() - 4));
            }
            if (map.get("customerId") != null && !map.get("customerId").toString().isBlank()) {
                out.put("hasCustomerId", true);
            }
            return out;
        } catch (Exception e) {
            return Map.of();
        }
    }

    public record PassphraseRequest(@NotBlank String passphrase) {
    }

    public record SecretRequest(@NotBlank String label, String bankName, String productName, @NotBlank String secretJson) {
    }
}
