package com.finvault.vault;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Autowired;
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
            "(?:\\b([3456]\\d{3,5}[X*]{4,8}(\\d{4}))\\b|(?:Card|LIT|XXXX)\\s*(?:xx|\\*\\*|XXXX\\s*)(\\d{4})\\b|Credit\\s+card(?:\\s+no\\.?|\\s+number)?\\s+ending\\s+(?:with\\s+)?(\\d{4})\\b)",
            Pattern.CASE_INSENSITIVE
    );

    private final VaultCryptoService vaultCrypto;
    private final VaultServiceClient remoteClient;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final LockedRequirementService requirementService;

    @Autowired
    public VaultController(
            VaultCryptoService vaultCrypto,
            VaultServiceClient remoteClient,
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            LockedRequirementService requirementService
    ) {
        this.vaultCrypto = vaultCrypto;
        this.remoteClient = remoteClient;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.requirementService = requirementService;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of(
                "initialized", vaultCrypto.isInitialized(),
                "unlocked", vaultCrypto.isUnlocked()
        );
    }

    @GetMapping("/readiness")
    public Map<String, Object> readiness() {
        boolean initialized = vaultCrypto.isInitialized();
        boolean unlocked = vaultCrypto.isUnlocked();
        if (vaultCrypto.usingRemoteService()) {
            return remoteClient.readiness();
        }
        if (!unlocked) {
            return Map.of(
                    "initialized", initialized,
                    "unlocked", false,
                    "ready", false,
                    "missingFields", List.of("fullName", "dob", "pan", "mobileNumber")
            );
        }
        Map<String, Object> identity = loadMergedPersonalIdentity();
        String fullName = str(identity.get("fullName"));
        String dob = str(identity.get("dob")).replaceAll("[^0-9]", "");
        String pan = str(identity.get("pan")).trim();
        String mobile = str(identity.get("mobileNumber")).replaceAll("[^0-9]", "");

        List<String> missing = new ArrayList<>();
        if (fullName.isBlank()) missing.add("fullName");
        if (dob.length() != 8) missing.add("dob");
        if (pan.length() < 10) missing.add("pan");
        if (mobile.length() < 10) missing.add("mobileNumber");

        String firstName = fullName.isBlank() ? "" : capitalizeFirst(fullName.trim().split("\\s+")[0]);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("initialized", initialized);
        out.put("unlocked", true);
        out.put("ready", !fullName.isBlank() && dob.length() == 8 && mobile.length() >= 10);
        out.put("hasName", !fullName.isBlank());
        out.put("firstName", firstName);
        out.put("fullName", fullName);
        out.put("hasDob", dob.length() == 8);
        out.put("dobMasked", dob.length() == 8 ? "••••" + dob.substring(4) : "");
        out.put("hasPan", pan.length() >= 10);
        out.put("panMasked", pan.length() >= 6 ? pan.substring(0, 3) + "••••" + pan.substring(pan.length() - 2) : "");
        out.put("hasMobile", mobile.length() >= 10);
        out.put("mobileMasked", mobile.length() >= 4 ? "••••••" + mobile.substring(mobile.length() - 4) : "");
        out.put("missingFields", missing);
        return out;
    }

    @GetMapping("/pending-unlocks")
    public List<Map<String, Object>> pendingUnlocks() {
        return requirementService.getPendingUnlockGroups();
    }

    @GetMapping("/secrets/{id}/reveal")
    public ResponseEntity<?> revealSecret(@PathVariable Long id) {
        if (!vaultCrypto.isUnlocked()) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        if (vaultCrypto.usingRemoteService()) {
            try {
                return ResponseEntity.ok(remoteClient.revealSecret(id));
            } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
                return ResponseEntity.notFound().build();
            }
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets WHERE id = ?",
                id
        );
        if (rows.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> row = rows.get(0);
        String json = vaultCrypto.decrypt((String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
        try {
            Map<String, Object> fields = objectMapper.readValue(json, new TypeReference<>() {});
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", row.get("id"));
            out.put("label", row.get("label"));
            out.put("bank_name", row.get("bank_name"));
            out.put("product_name", row.get("product_name"));
            out.put("fields", fields);
            return ResponseEntity.ok(out);
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", "Unable to parse secret"));
        }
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
        if (vaultCrypto.usingRemoteService()) {
            return ResponseEntity.ok(remoteClient.listSecrets());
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
        if (vaultCrypto.usingRemoteService()) {
            return ResponseEntity.ok(remoteClient.upsertSecret(req.label(), req.bankName(), req.productName(), req.secretJson()));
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
        if (vaultCrypto.usingRemoteService()) {
            remoteClient.deleteSecret(id);
            return ResponseEntity.noContent().build();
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
            scanTextForCards(
                    String.valueOf(row.get("bank_name")),
                    row.get("file_path_locked") + " " + row.get("source_subject"),
                    cardsByKey
            );
        }

        // 3. Email alerts & archived finance emails (e.g. HSBC "ending with 8549", AU LIT **2361)
        List<Map<String, Object>> txns = jdbc.queryForList(
                "SELECT description FROM transactions WHERE source = 'EMAIL_BODY'"
        );
        for (Map<String, Object> row : txns) {
            scanTextForCards("Other_Bank", String.valueOf(row.get("description")), cardsByKey);
        }

        List<Map<String, Object>> emails = jdbc.queryForList(
                """
                SELECT bank_name, subject, LEFT(body_text, 600) AS snippet
                FROM finance_emails
                WHERE LOWER(COALESCE(subject,'') || ' ' || COALESCE(body_text,'')) LIKE '%credit card%'
                """
        );
        for (Map<String, Object> row : emails) {
            scanTextForCards(
                    String.valueOf(row.get("bank_name")),
                    row.get("subject") + " " + row.get("snippet"),
                    cardsByKey
            );
        }

        // Auto-save every detected card into vault_secrets when unlocked (no manual Save click needed)
        if (vaultCrypto.isUnlocked()) {
            Map<String, Long> labelToId = new HashMap<>();
            if (vaultCrypto.usingRemoteService()) {
                for (Map<String, Object> row : remoteClient.listSecrets()) {
                    if (row.get("label") != null && row.get("id") instanceof Number n) {
                        labelToId.put(row.get("label").toString(), n.longValue());
                    }
                }
            }
            for (Map<String, Object> card : cardsByKey.values()) {
                String issuer = String.valueOf(card.get("issuer"));
                String last4 = String.valueOf(card.get("last4"));
                String label = "CARD_" + issuer + "_" + last4;
                if (vaultCrypto.usingRemoteService()) {
                    if (!labelToId.containsKey(label)) {
                        try {
                            String json = objectMapper.writeValueAsString(Map.of(
                                    "cardLast4", last4,
                                    "cardName", String.valueOf(card.get("cardName"))
                            ));
                            remoteClient.upsertSecret(label, issuer, "Credit_Card", json);
                        } catch (Exception ignored) {
                        }
                    } else {
                        card.put("secretId", labelToId.get(label));
                    }
                    continue;
                }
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

    private void scanTextForCards(String defaultBank, String text, Map<String, Map<String, Object>> cardsByKey) {
        if (text == null || text.isBlank()) return;
        Matcher m = STRICT_CARD_PAT.matcher(text);
        while (m.find()) {
            String last4 = m.group(2) != null ? m.group(2) : (m.group(3) != null ? m.group(3) : m.group(4));
            if (last4 == null) continue;
            String issuer = normalizeIssuer(defaultBank, text);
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

    private String humanizeIssuer(String issuer) {
        return issuer.replace("_", " ").replace(" Bank", "");
    }

    private String normalizeIssuer(String bank, String text) {
        if (bank != null && !bank.isBlank() && !"Other_Bank".equalsIgnoreCase(bank)) {
            return bank;
        }
        String s = (text == null ? "" : text).toUpperCase(Locale.ROOT);
        if (s.contains("HSBC")) return "HSBC";
        if (s.contains("AU BANK") || s.contains("AU LIT") || s.contains("AU SMALL")) return "AU_Bank";
        if (s.contains("HDFC") || s.contains("TATA NEU")) return "HDFC_Bank";
        if (s.contains("ICICI") || s.contains("AMAZON PAY ICICI") || s.contains("ICICI HPCL")) return "ICICI_Bank";
        if (s.contains("AXIS")) return "Axis_Bank";
        if (s.contains("SBI")) return "SBI";
        if (s.contains("KOTAK")) return "Kotak_Bank";
        if (s.contains("IDFC")) return "IDFC_FIRST";
        return bank == null || bank.isBlank() ? "Other_Bank" : bank;
    }

    private Map<String, Object> summarizeSecret(String json) {
        try {
            Map<String, Object> map = objectMapper.readValue(json, new TypeReference<>() {});
            Map<String, Object> out = new LinkedHashMap<>();
            if (map.get("fullName") != null && !map.get("fullName").toString().isBlank()) {
                out.put("hasName", true);
                out.put("fullName", map.get("fullName").toString());
            }
            String dobStr = str(map.get("dob")).replaceAll("[^0-9]", "");
            if (!dobStr.isEmpty()) {
                out.put("hasDob", true);
                if (dobStr.length() == 8) out.put("dobMasked", "••••" + dobStr.substring(4));
            }
            String panStr = str(map.get("pan"));
            if (!panStr.isEmpty()) {
                out.put("hasPan", true);
                if (panStr.length() >= 6) out.put("panMasked", panStr.substring(0, 3) + "••••" + panStr.substring(panStr.length() - 2));
            }
            String mobStr = str(map.get("mobileNumber")).replaceAll("[^0-9]", "");
            if (!mobStr.isEmpty()) {
                out.put("hasMobile", true);
                if (mobStr.length() >= 4) out.put("mobileMasked", "••••••" + mobStr.substring(mobStr.length() - 4));
            }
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
            String acctNum = str(map.get("accountNumber")).replaceAll("[^0-9]", "");
            String acctLast4 = str(map.get("accountLast4")).replaceAll("[^0-9]", "");
            if (acctLast4.isEmpty() && acctNum.length() >= 4) {
                acctLast4 = acctNum.substring(acctNum.length() - 4);
            }
            if (!acctLast4.isEmpty()) out.put("accountLast4", acctLast4);
            if (!acctNum.isEmpty()) out.put("hasAccountNumber", true);
            if (map.get("customerId") != null && !map.get("customerId").toString().isBlank()) {
                out.put("hasCustomerId", true);
            }
            if (!str(map.get("customPassword")).isEmpty()) {
                out.put("hasCustomPassword", true);
            }
            return out;
        } catch (Exception e) {
            return Map.of();
        }
    }

    private Map<String, Object> loadMergedPersonalIdentity() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT label, encrypted_payload, iv_b64 FROM vault_secrets WHERE label IN ('PRIMARY_PROFILE', 'PERSONAL_IDENTITY') ORDER BY label DESC"
        );
        Map<String, Object> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String json = vaultCrypto.decrypt((String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
            try {
                Map<String, Object> map = objectMapper.readValue(json, new TypeReference<>() {});
                for (Map.Entry<String, Object> e : map.entrySet()) {
                    if (e.getValue() != null && !e.getValue().toString().isBlank()) {
                        merged.putIfAbsent(e.getKey(), e.getValue());
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return merged;
    }

    private String str(Object v) {
        return v == null ? "" : v.toString().trim();
    }

    private String capitalizeFirst(String s) {
        if (s == null || s.isEmpty()) return "";
        return Character.toUpperCase(s.charAt(0)) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    public record PassphraseRequest(@NotBlank String passphrase) {
    }

    public record SecretRequest(@NotBlank String label, String bankName, String productName, @NotBlank String secretJson) {
    }
}
