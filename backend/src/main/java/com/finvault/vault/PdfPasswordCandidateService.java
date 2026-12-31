package com.finvault.vault;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Generates deterministic PDF password candidates by combining the user's
 * PERSONAL_IDENTITY secret (fullName, dob, pan) with bank/card secrets
 * (cardLast4, cardNumber, customerId, customPasswords).
 */
@Service
public class PdfPasswordCandidateService {

    private final JdbcTemplate jdbc;
    private final VaultCryptoService vaultCrypto;
    private final VaultServiceClient remoteClient;
    private final ObjectMapper objectMapper;

    public PdfPasswordCandidateService(
            JdbcTemplate jdbc,
            VaultCryptoService vaultCrypto,
            ObjectMapper objectMapper
    ) {
        this(jdbc, vaultCrypto, null, objectMapper);
    }

    @Autowired
    public PdfPasswordCandidateService(
            JdbcTemplate jdbc,
            VaultCryptoService vaultCrypto,
            VaultServiceClient remoteClient,
            ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.vaultCrypto = vaultCrypto;
        this.remoteClient = remoteClient;
        this.objectMapper = objectMapper;
    }

    public List<String> buildCandidates(String bankName, String productName) {
        return buildCandidates(null, bankName, productName);
    }

    @SuppressWarnings("unchecked")
    public List<String> buildCandidates(Long userId, String bankName, String productName) {
        boolean isPrimary = vaultCrypto.isPrimaryUser(userId);
        if (userId != null ? !vaultCrypto.isUnlocked(userId) : !vaultCrypto.isUnlocked()) {
            return List.of();
        }

        Map<String, Object> personal = new LinkedHashMap<>();
        List<Map<String, Object>> matchingProfiles = new ArrayList<>();
        List<Map<String, Object>> allProfiles = new ArrayList<>();

        if (isPrimary && vaultCrypto.usingRemoteService() && remoteClient != null) {
            for (Map<String, Object> row : remoteClient.listDecryptedAll()) {
                String label = String.valueOf(row.get("label"));
                String rowBank = (String) row.get("bank_name");
                Map<String, Object> parsed = row.get("fields") instanceof Map<?, ?> f
                        ? (Map<String, Object>) f
                        : Map.of();
                collectProfileRow(label, rowBank, bankName, parsed, personal, matchingProfiles, allProfiles);
            }
        } else if (!isPrimary && userId != null) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM user_vault_secrets WHERE user_id = ? ORDER BY label",
                    userId
            );
            for (Map<String, Object> row : rows) {
                String label = String.valueOf(row.get("label"));
                String rowBank = (String) row.get("bank_name");
                String json = vaultCrypto.decrypt(userId, (String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
                Map<String, Object> parsed = parseJson(json);
                collectProfileRow(label, rowBank, bankName, parsed, personal, matchingProfiles, allProfiles);
            }
        } else {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets ORDER BY label"
            );
            for (Map<String, Object> row : rows) {
                String label = String.valueOf(row.get("label"));
                String rowBank = (String) row.get("bank_name");
                String json = vaultCrypto.decrypt((String) row.get("encrypted_payload"), (String) row.get("iv_b64"));
                Map<String, Object> parsed = parseJson(json);
                collectProfileRow(label, rowBank, bankName, parsed, personal, matchingProfiles, allProfiles);
            }
        }

        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (!personal.isEmpty()) {
            candidates.addAll(generatePermutationsFromMap(personal));
        }
        List<Map<String, Object>> targetProfiles = matchingProfiles.isEmpty() ? allProfiles : matchingProfiles;
        for (Map<String, Object> profile : targetProfiles) {
            Map<String, Object> merged = new LinkedHashMap<>(personal);
            merged.putAll(profile);
            candidates.addAll(generatePermutationsFromMap(merged));
        }
        if (matchingProfiles.size() < allProfiles.size()) {
            for (Map<String, Object> profile : allProfiles) {
                Map<String, Object> merged = new LinkedHashMap<>(personal);
                merged.putAll(profile);
                candidates.addAll(generatePermutationsFromMap(merged));
            }
        }
        return List.copyOf(candidates);
    }

    private void collectProfileRow(
            String label,
            String rowBank,
            String targetBank,
            Map<String, Object> parsed,
            Map<String, Object> personal,
            List<Map<String, Object>> matchingProfiles,
            List<Map<String, Object>> allProfiles
    ) {
        if ("PERSONAL_IDENTITY".equalsIgnoreCase(label)) {
            personal.putAll(parsed);
            return;
        }
        if ("PRIMARY_PROFILE".equalsIgnoreCase(label)) {
            for (Map.Entry<String, Object> e : parsed.entrySet()) {
                personal.putIfAbsent(e.getKey(), e.getValue());
            }
            return;
        }
        allProfiles.add(parsed);
        if (targetBank == null || rowBank == null || rowBank.isBlank()
                || "ALL".equalsIgnoreCase(rowBank)
                || normalizeBank(rowBank).equals(normalizeBank(targetBank))) {
            matchingProfiles.add(parsed);
        }
    }

    public List<String> generatePermutationsFromJson(String secretJson) {
        return generatePermutationsFromMap(parseJson(secretJson));
    }

    private List<String> generatePermutationsFromMap(Map<String, Object> data) {
        LinkedHashSet<String> out = new LinkedHashSet<>();

        if (data.get("customPasswords") instanceof List<?> customList) {
            for (Object item : customList) {
                if (item != null && !item.toString().isBlank()) {
                    out.add(item.toString().trim());
                }
            }
        }
        String singleCustom = str(data.get("customPassword"));
        if (!singleCustom.isEmpty()) {
            for (String token : singleCustom.split("[,\\r\\n]+")) {
                if (!token.trim().isEmpty()) {
                    out.add(token.trim());
                }
            }
        }

        String fullName = str(data.get("fullName")).replaceAll("\\s+", "");
        String dob = str(data.get("dob")).replaceAll("[^0-9]", "");
        String pan = str(data.get("pan")).trim();
        String mobile = str(data.get("mobileNumber")).replaceAll("[^0-9]", "");
        String customerId = str(data.get("customerId")).trim();
        String cardNumber = str(data.get("cardNumber")).replaceAll("[^0-9]", "");
        String cardLast4 = str(data.get("cardLast4")).replaceAll("[^0-9]", "");
        if (cardLast4.isEmpty() && cardNumber.length() >= 4) {
            cardLast4 = cardNumber.substring(cardNumber.length() - 4);
        }
        String cardLast6 = cardNumber.length() >= 6 ? cardNumber.substring(cardNumber.length() - 6) : "";
        String accountNumber = str(data.get("accountNumber")).replaceAll("[^0-9]", "");
        String accountLast4 = str(data.get("accountLast4")).replaceAll("[^0-9]", "");
        if (accountLast4.isEmpty() && accountNumber.length() >= 4) {
            accountLast4 = accountNumber.substring(accountNumber.length() - 4);
        }
        String accountLast5 = accountNumber.length() >= 5 ? accountNumber.substring(accountNumber.length() - 5) : "";

        String ddmm = dob.length() == 8 ? dob.substring(0, 4) : "";
        String ddmmyy = dob.length() == 8 ? dob.substring(0, 4) + dob.substring(6, 8) : "";
        String first4Upper = fullName.length() >= 4 ? fullName.substring(0, 4).toUpperCase(Locale.ROOT) : fullName.toUpperCase(Locale.ROOT);
        String first4Lower = first4Upper.toLowerCase(Locale.ROOT);
        String first4Title = first4Upper.isEmpty() ? "" : (first4Upper.substring(0, 1) + first4Lower.substring(1));
        String mobileLast4 = mobile.length() >= 4 ? mobile.substring(mobile.length() - 4) : "";
        String mobileLast5 = mobile.length() >= 5 ? mobile.substring(mobile.length() - 5) : "";

        if (!pan.isEmpty()) {
            out.add(pan.toUpperCase(Locale.ROOT));
            out.add(pan.toLowerCase(Locale.ROOT));
            if (!dob.isEmpty()) {
                out.add(pan.toUpperCase(Locale.ROOT) + dob);
                out.add(pan.toLowerCase(Locale.ROOT) + dob);
            }
            if (!ddmmyy.isEmpty()) {
                out.add(pan.toUpperCase(Locale.ROOT) + ddmmyy);
                out.add(pan.toLowerCase(Locale.ROOT) + ddmmyy);
            }
            if (!ddmm.isEmpty()) {
                out.add(pan.toUpperCase(Locale.ROOT) + ddmm);
                out.add(pan.toLowerCase(Locale.ROOT) + ddmm);
            }
        }
        if (!dob.isEmpty()) {
            out.add(dob);
            if (!ddmmyy.isEmpty()) out.add(ddmmyy);
            if (!ddmm.isEmpty()) out.add(ddmm); // IDFC LIC Classic uses DDMM
        }
        if (!first4Upper.isEmpty() && !ddmm.isEmpty()) {
            out.add(first4Upper + ddmm);
            out.add(first4Lower + ddmm);
            out.add(first4Title + ddmm);
        }
        if (!first4Upper.isEmpty() && !ddmmyy.isEmpty()) {
            out.add(first4Upper + ddmmyy);
            out.add(first4Lower + ddmmyy);
            out.add(first4Title + ddmmyy);
        }
        if (!first4Upper.isEmpty() && !dob.isEmpty()) {
            out.add(first4Upper + dob);
            out.add(first4Lower + dob);
            out.add(first4Title + dob);
        }
        if (!first4Upper.isEmpty() && !mobileLast4.isEmpty()) {
            out.add(first4Upper + mobileLast4); // Experian
            out.add(first4Lower + mobileLast4);
            out.add(first4Title + mobileLast4);
        }
        if (!first4Upper.isEmpty() && !mobileLast5.isEmpty()) {
            out.add(first4Upper + mobileLast5);
            out.add(first4Lower + mobileLast5);
        }
        if (!mobileLast4.isEmpty() && !dob.isEmpty()) {
            out.add(mobileLast4 + dob); // e.g. 321015011990
            out.add(dob + mobileLast4);
        }
        if (!mobileLast4.isEmpty() && !ddmmyy.isEmpty()) {
            out.add(mobileLast4 + ddmmyy);
            out.add(ddmmyy + mobileLast4);
        }
        if (!mobileLast5.isEmpty() && !ddmmyy.isEmpty()) {
            out.add(mobileLast5 + ddmmyy); // SBI e-account statement
            out.add(ddmmyy + mobileLast5);
        }
        if (!mobileLast5.isEmpty() && !dob.isEmpty()) {
            out.add(mobileLast5 + dob);
            out.add(dob + mobileLast5);
        }
        if (!mobile.isEmpty()) {
            String mob10 = mobile.length() > 10 ? mobile.substring(mobile.length() - 10) : mobile;
            out.add(mob10);
            out.add(mobile);
            if (mob10.length() == 10) {
                out.add("91" + mob10);
            }
        }
        if (!ddmmyy.isEmpty() && !cardLast6.isEmpty()) {
            out.add(ddmmyy + cardLast6); // HSBC Platinum
        }
        if (!first4Upper.isEmpty() && !cardLast4.isEmpty()) {
            out.add(first4Upper + cardLast4);
            out.add(first4Lower + cardLast4);
        }
        if (!cardLast4.isEmpty() && !ddmm.isEmpty()) {
            out.add(cardLast4 + ddmm);
            out.add(ddmm + cardLast4);
        }
        if (!cardNumber.isEmpty()) {
            out.add(cardNumber);
            if (cardNumber.length() >= 6) {
                out.add(cardNumber.substring(0, 6));
            }
        }
        if (!customerId.isEmpty()) {
            out.add(customerId);
            if (!ddmm.isEmpty()) out.add(customerId + ddmm);
        }
        if (!accountNumber.isEmpty()) {
            out.add(accountNumber);
            if (!ddmmyy.isEmpty()) {
                out.add(accountLast5 + ddmmyy);
                out.add(ddmmyy + accountLast5);
            }
        } else if (!accountLast5.isEmpty() && !ddmmyy.isEmpty()) {
            out.add(accountLast5 + ddmmyy);
        }
        if (!first4Upper.isEmpty() && !accountLast4.isEmpty()) {
            out.add(first4Upper + accountLast4);
            out.add(first4Lower + accountLast4);
        }
        if (!first4Upper.isEmpty() && dob.length() == 8) {
            out.add(first4Upper + dob.substring(4, 8));
            out.add(first4Lower + dob.substring(4, 8));
        }
        return List.copyOf(out);
    }

    /**
     * Encrypts and persists a verified manual PDF password into the user's Vault
     * under PDF_PW_<BANK>_<PRODUCT> so future Auto-Unlock and Mail Sync runs
     * reuse it automatically. Never logs or returns the password.
     */
    @SuppressWarnings("unchecked")
    public boolean saveLearnedPdfPassword(Long userId, String bankName, String productName, String password) {
        if (password == null || password.isBlank()) return false;
        boolean isPrimary = vaultCrypto.isPrimaryUser(userId);
        if (userId != null ? !vaultCrypto.isUnlocked(userId) : !vaultCrypto.isUnlocked()) {
            return false;
        }
        String safeBank = normalizeBank(bankName == null || bankName.isBlank() ? "OTHER" : bankName);
        String safeProd = normalizeBank(productName == null || productName.isBlank() ? "STATEMENT" : productName);
        String label = "PDF_PW_" + safeBank + "_" + safeProd;
        String bankStore = (bankName == null || bankName.isBlank()) ? "ALL" : bankName.trim();
        String prodStore = (productName == null || productName.isBlank()) ? "STATEMENT" : productName.trim();

        LinkedHashSet<String> passwords = new LinkedHashSet<>();
        try {
            if (isPrimary && vaultCrypto.usingRemoteService() && remoteClient != null) {
                for (Map<String, Object> row : remoteClient.listDecryptedAll()) {
                    if (label.equalsIgnoreCase(String.valueOf(row.get("label")))
                            && row.get("fields") instanceof Map<?, ?> f) {
                        collectExistingPasswords((Map<String, Object>) f, passwords);
                    }
                }
            } else if (!isPrimary && userId != null) {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT encrypted_payload, iv_b64 FROM user_vault_secrets WHERE user_id = ? AND label = ?",
                        userId, label
                );
                if (!rows.isEmpty()) {
                    String json = vaultCrypto.decrypt(userId,
                            (String) rows.get(0).get("encrypted_payload"),
                            (String) rows.get(0).get("iv_b64"));
                    collectExistingPasswords(parseJson(json), passwords);
                }
            } else {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT encrypted_payload, iv_b64 FROM vault_secrets WHERE label = ?",
                        label
                );
                if (!rows.isEmpty()) {
                    String json = vaultCrypto.decrypt(
                            (String) rows.get(0).get("encrypted_payload"),
                            (String) rows.get(0).get("iv_b64"));
                    collectExistingPasswords(parseJson(json), passwords);
                }
            }
        } catch (Exception ignored) {
            // Proceed to store the new verified password cleanly
        }

        passwords.add(password.trim());
        List<String> bounded = new ArrayList<>(passwords);
        if (bounded.size() > 10) {
            bounded = bounded.subList(bounded.size() - 10, bounded.size());
        }

        try {
            String secretJson = objectMapper.writeValueAsString(Map.of("customPasswords", bounded));
            if (isPrimary && vaultCrypto.usingRemoteService() && remoteClient != null) {
                remoteClient.upsertSecret(label, bankStore, prodStore, secretJson);
                return true;
            }
            VaultCryptoService.EncryptedPayload enc = vaultCrypto.encrypt(userId, secretJson);
            if (!isPrimary && userId != null) {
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
                        userId, label, bankStore, prodStore, enc.cipherB64(), enc.ivB64()
                );
            } else {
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
                        label, bankStore, prodStore, enc.cipherB64(), enc.ivB64()
                );
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private void collectExistingPasswords(Map<String, Object> fields, LinkedHashSet<String> out) {
        if (fields.get("customPasswords") instanceof List<?> list) {
            for (Object item : list) {
                if (item != null && !item.toString().isBlank()) out.add(item.toString().trim());
            }
        }
        String single = str(fields.get("customPassword"));
        if (!single.isEmpty()) out.add(single);
    }

    private Map<String, Object> parseJson(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String normalizeBank(String bank) {
        return bank.replaceAll("[^a-zA-Z0-9]", "").toUpperCase(Locale.ROOT);
    }

    private String str(Object obj) {
        return obj == null ? "" : obj.toString().trim();
    }
}
