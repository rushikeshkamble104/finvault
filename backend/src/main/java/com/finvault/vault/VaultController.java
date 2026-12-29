package com.finvault.vault;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.security.AuthFilter;
import com.finvault.security.AuthService;
import com.finvault.security.SecurityAuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/vault")
public class VaultController {

    private final VaultCryptoService vaultCrypto;
    private final VaultServiceClient remoteClient;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final LockedRequirementService requirementService;
    private final VaultDiscoveryService discoveryService;
    private final SecurityAuditService audit;

    @Autowired
    public VaultController(
            VaultCryptoService vaultCrypto,
            VaultServiceClient remoteClient,
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            LockedRequirementService requirementService,
            VaultDiscoveryService discoveryService,
            SecurityAuditService audit
    ) {
        this.vaultCrypto = vaultCrypto;
        this.remoteClient = remoteClient;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.requirementService = requirementService;
        this.discoveryService = discoveryService;
        this.audit = audit;
    }

    @GetMapping("/status")
    public Map<String, Object> status(HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        return Map.of(
                "initialized", vaultCrypto.isInitialized(userId),
                "unlocked", vaultCrypto.isUnlocked(userId)
        );
    }

    @GetMapping("/readiness")
    public Map<String, Object> readiness(HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        boolean initialized = vaultCrypto.isInitialized(userId);
        boolean unlocked = vaultCrypto.isUnlocked(userId);
        if (vaultCrypto.usingRemoteService(userId)) {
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
        Map<String, Object> identity = loadMergedPersonalIdentity(userId);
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
    public List<Map<String, Object>> pendingUnlocks(HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        return requirementService.getPendingUnlockGroups(userId);
    }

    @GetMapping("/secrets/{id}/reveal")
    public ResponseEntity<?> revealSecret(@PathVariable Long id, HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        if (!vaultCrypto.isUnlocked(userId)) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        audit.log("VAULT_REVEAL", principal != null ? principal.username() : "unknown", principal != null ? principal.clientMode() : "", "Revealed secret #" + id);
        if (vaultCrypto.usingRemoteService(userId)) {
            try {
                return ResponseEntity.ok(remoteClient.revealSecret(id));
            } catch (org.springframework.web.client.HttpClientErrorException.NotFound e) {
                return ResponseEntity.notFound().build();
            }
        }
        List<Map<String, Object>> rows = vaultCrypto.isPrimaryUser(userId)
                ? jdbc.queryForList(
                        "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets WHERE id = ?",
                        id
                )
                : jdbc.queryForList(
                        "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64 FROM user_vault_secrets WHERE id = ? AND user_id = ?",
                        id, userId
                );
        if (rows.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> row = rows.get(0);
        String json = vaultCrypto.decrypt(userId, (String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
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
    public ResponseEntity<Map<String, Object>> init(@RequestBody PassphraseRequest req, HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        try {
            vaultCrypto.initializeVault(userId, req.passphrase());
            return ResponseEntity.ok(Map.of("initialized", true, "unlocked", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/unlock")
    public ResponseEntity<Map<String, Object>> unlock(@RequestBody PassphraseRequest req, HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        String actor = principal != null ? principal.username() : "unknown";
        String mode = principal != null ? principal.clientMode() : "";
        try {
            boolean ok = vaultCrypto.unlockVault(userId, req.passphrase());
            if (!ok) {
                audit.log("VAULT_UNLOCK_FAIL", actor, mode, "Invalid Vault passphrase");
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("unlocked", false, "error", "Invalid passphrase"));
            }
            audit.log("VAULT_UNLOCK_OK", actor, mode, "Vault unlocked");
            return ResponseEntity.ok(Map.of("unlocked", true));
        } catch (org.springframework.web.client.HttpClientErrorException.TooManyRequests e) {
            audit.log("VAULT_UNLOCK_BLOCKED", actor, mode, "Vault unlock rate-limited");
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("unlocked", false, "error", "Too many wrong Vault passphrases. Wait 5 minutes."));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/lock")
    public Map<String, Object> lock(HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        vaultCrypto.lockVault(userId);
        audit.log("VAULT_LOCK", principal != null ? principal.username() : "unknown", principal != null ? principal.clientMode() : "", "Vault locked");
        return Map.of("unlocked", false);
    }

    @GetMapping("/secrets")
    public ResponseEntity<?> listSecretLabels(HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        if (!vaultCrypto.isUnlocked(userId)) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        if (vaultCrypto.usingRemoteService(userId)) {
            return ResponseEntity.ok(remoteClient.listSecrets());
        }
        List<Map<String, Object>> rows = vaultCrypto.isPrimaryUser(userId)
                ? jdbc.queryForList(
                        "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64, created_at, updated_at FROM vault_secrets ORDER BY label"
                )
                : jdbc.queryForList(
                        "SELECT id, label, bank_name, product_name, encrypted_payload, iv_b64, created_at, updated_at FROM user_vault_secrets WHERE user_id = ? ORDER BY label",
                        userId
                );
        List<Map<String, Object>> safeView = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String json = vaultCrypto.decrypt(userId, (String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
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
    public ResponseEntity<?> upsertSecret(@RequestBody SecretRequest req, HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        if (!vaultCrypto.isUnlocked(userId)) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        if (vaultCrypto.usingRemoteService(userId)) {
            return ResponseEntity.ok(remoteClient.upsertSecret(req.label(), req.bankName(), req.productName(), req.secretJson()));
        }
        VaultCryptoService.EncryptedPayload encrypted = vaultCrypto.encrypt(userId, req.secretJson());
        if (vaultCrypto.isPrimaryUser(userId)) {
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
        } else {
            jdbc.update(
                    """
                    INSERT INTO user_vault_secrets (user_id, label, bank_name, product_name, encrypted_payload, iv_b64)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT (user_id, label) DO UPDATE SET
                        bank_name = EXCLUDED.bank_name,
                        product_name = EXCLUDED.product_name,
                        encrypted_payload = EXCLUDED.encrypted_payload,
                        iv_b64 = EXCLUDED.iv_b64,
                        updated_at = NOW()
                    """,
                    userId, req.label(), req.bankName(), req.productName(), encrypted.cipherB64(), encrypted.ivB64()
            );
        }
        return ResponseEntity.ok(Map.of("saved", true, "label", req.label()));
    }

    @DeleteMapping("/secrets/{id}")
    public ResponseEntity<?> deleteSecret(@PathVariable Long id, HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        if (!vaultCrypto.isUnlocked(userId)) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        if (vaultCrypto.usingRemoteService(userId)) {
            remoteClient.deleteSecret(id);
            return ResponseEntity.noContent().build();
        }
        if (vaultCrypto.isPrimaryUser(userId)) {
            jdbc.update("DELETE FROM vault_secrets WHERE id = ?", id);
        } else {
            jdbc.update("DELETE FROM user_vault_secrets WHERE id = ? AND user_id = ?", id, userId);
        }
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/secrets/merge")
    public ResponseEntity<?> mergeSecret(@RequestBody MergeSecretRequest req, HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        if (!vaultCrypto.isUnlocked(userId)) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(Map.of("error", "Vault is locked"));
        }
        if (vaultCrypto.usingRemoteService(userId)) {
            return ResponseEntity.ok(remoteClient.mergeSecret(req.label(), req.bankName(), req.productName(), req.patch()));
        }
        try {
            Map<String, Object> existing = new LinkedHashMap<>();
            List<Map<String, Object>> rows = vaultCrypto.isPrimaryUser(userId)
                    ? jdbc.queryForList(
                            "SELECT encrypted_payload, iv_b64 FROM vault_secrets WHERE label = ?",
                            req.label()
                    )
                    : jdbc.queryForList(
                            "SELECT encrypted_payload, iv_b64 FROM user_vault_secrets WHERE user_id = ? AND label = ?",
                            userId, req.label()
                    );
            if (!rows.isEmpty()) {
                String json = vaultCrypto.decrypt(userId, (String) rows.get(0).get("encrypted_payload"), (String) rows.get(0).get("iv_b64"));
                existing.putAll(objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {}));
            }
            if (req.patch() != null) {
                req.patch().forEach((k, v) -> {
                    if (v != null && !v.toString().isBlank()) existing.put(k, v);
                });
            }
            String mergedJson = objectMapper.writeValueAsString(existing);
            VaultCryptoService.EncryptedPayload enc = vaultCrypto.encrypt(userId, mergedJson);
            if (vaultCrypto.isPrimaryUser(userId)) {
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
                        req.label(), req.bankName(), req.productName(), enc.cipherB64(), enc.ivB64()
                );
            } else {
                jdbc.update(
                        """
                        INSERT INTO user_vault_secrets (user_id, label, bank_name, product_name, encrypted_payload, iv_b64)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT (user_id, label) DO UPDATE SET
                            bank_name = EXCLUDED.bank_name,
                            product_name = EXCLUDED.product_name,
                            encrypted_payload = EXCLUDED.encrypted_payload,
                            iv_b64 = EXCLUDED.iv_b64,
                            updated_at = NOW()
                        """,
                        userId, req.label(), req.bankName(), req.productName(), enc.cipherB64(), enc.ivB64()
                );
            }
            return ResponseEntity.ok(Map.of("saved", true, "label", req.label()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", "Unable to merge vault secret"));
        }
    }

    @PostMapping("/scan-from-mail")
    public Map<String, Object> scanFromMail(HttpServletRequest req) {
        Long userId = com.finvault.security.AuthController.extractUserId(req).orElse(null);
        return discoveryService.scanAndReconcileVault(userId);
    }

    @GetMapping("/detected-banks")
    public List<Map<String, Object>> detectedBanks(HttpServletRequest req) {
        Long userId = com.finvault.security.AuthController.extractUserId(req).orElse(null);
        return discoveryService.discoverBanks(userId);
    }

    @GetMapping("/documents")
    public ResponseEntity<?> vaultDocuments(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "500") int limit,
            HttpServletRequest httpReq
    ) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        if (!vaultCrypto.usingRemoteService(userId)) {
            return ResponseEntity.ok(List.of());
        }
        return ResponseEntity.ok(remoteClient.listVaultDocuments(status, limit));
    }

    @GetMapping("/documents/summary")
    public Map<String, Object> vaultDocumentsSummary(HttpServletRequest httpReq) {
        Long userId = com.finvault.security.AuthController.extractUserId(httpReq).orElse(null);
        if (!vaultCrypto.usingRemoteService(userId)) {
            return Map.of("totals", Map.of("total", 0, "parsed", 0, "needs_password", 0), "breakdown", List.of());
        }
        return remoteClient.vaultDocumentsSummary();
    }

    @PostMapping("/documents/sync")
    public Map<String, Object> syncVaultDocuments(HttpServletRequest req) {
        Long userId = com.finvault.security.AuthController.extractUserId(req).orElse(null);
        return Map.of("synced", discoveryService.syncAllDocumentsToVaultDb(userId));
    }

    public List<Map<String, Object>> detectedCardsFromStatements() {
        return discoveryService.discoverCreditCards();
    }

    @GetMapping("/detected-cards")
    public List<Map<String, Object>> detectedCardsFromStatements(HttpServletRequest req) {
        Long userId = com.finvault.security.AuthController.extractUserId(req).orElse(null);
        return discoveryService.discoverCreditCards(userId);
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
            String holder = str(map.get("cardholderName"));
            if (!holder.isEmpty()) out.put("cardholderName", holder);
            String network = str(map.get("network"));
            if (!network.isEmpty()) out.put("network", network);
            if (map.get("cardNumber") != null && !map.get("cardNumber").toString().isBlank()) {
                String digits = map.get("cardNumber").toString().replaceAll("[^0-9]", "");
                out.put("hasFullCard", digits.length() >= 12);
                if (digits.length() >= 4) out.put("cardLast4", digits.substring(digits.length() - 4));
            }
            String expiry = str(map.get("expiry"));
            if (!expiry.isEmpty()) {
                out.put("hasExpiry", true);
                out.put("expiryMasked", "••/••");
            }
            String cvv = str(map.get("cvv")).replaceAll("[^0-9]", "");
            if (!cvv.isEmpty()) {
                out.put("hasCvv", true);
                out.put("cvvMasked", cvv.length() == 4 ? "••••" : "•••");
            }
            if (map.get("creditLimit") != null && !str(map.get("creditLimit")).isEmpty()) {
                out.put("creditLimit", map.get("creditLimit"));
            }
            if (map.get("billingDay") != null && !str(map.get("billingDay")).isEmpty()) {
                out.put("billingDay", map.get("billingDay"));
            }
            String acctNum = str(map.get("accountNumber")).replaceAll("[^0-9]", "");
            String acctLast4 = str(map.get("accountLast4")).replaceAll("[^0-9]", "");
            if (acctLast4.isEmpty() && acctNum.length() >= 4) {
                acctLast4 = acctNum.substring(acctNum.length() - 4);
            }
            if (!acctLast4.isEmpty()) out.put("accountLast4", acctLast4);
            if (!acctNum.isEmpty()) out.put("hasAccountNumber", true);
            String acctType = str(map.get("accountType"));
            if (!acctType.isEmpty()) out.put("accountType", acctType);
            String ifsc = str(map.get("ifsc")).toUpperCase(Locale.ROOT);
            if (!ifsc.isEmpty()) {
                out.put("hasIfsc", true);
                out.put("ifsc", ifsc);
            }
            if (!str(map.get("upiId")).isEmpty()) out.put("hasUpi", true);
            if (!str(map.get("pin")).isEmpty()) out.put("hasPin", true);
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

    private Map<String, Object> loadMergedPersonalIdentity(Long userId) {
        List<Map<String, Object>> rows = vaultCrypto.isPrimaryUser(userId)
                ? jdbc.queryForList(
                        "SELECT label, encrypted_payload, iv_b64 FROM vault_secrets WHERE label IN ('PRIMARY_PROFILE', 'PERSONAL_IDENTITY') ORDER BY label DESC"
                )
                : jdbc.queryForList(
                        "SELECT label, encrypted_payload, iv_b64 FROM user_vault_secrets WHERE user_id = ? AND label IN ('PRIMARY_PROFILE', 'PERSONAL_IDENTITY') ORDER BY label DESC",
                        userId
                );
        Map<String, Object> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String json = vaultCrypto.decrypt(userId, (String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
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

    public record MergeSecretRequest(@NotBlank String label, String bankName, String productName, Map<String, Object> patch) {
    }
}
