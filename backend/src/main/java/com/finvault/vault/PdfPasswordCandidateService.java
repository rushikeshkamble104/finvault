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

    @SuppressWarnings("unchecked")
    public List<String> buildCandidates(String bankName, String productName) {
        if (!vaultCrypto.isUnlocked()) {
            return List.of();
        }

        Map<String, Object> personal = new LinkedHashMap<>();
        List<Map<String, Object>> matchingProfiles = new ArrayList<>();
        List<Map<String, Object>> allProfiles = new ArrayList<>();

        if (vaultCrypto.usingRemoteService() && remoteClient != null) {
            for (Map<String, Object> row : remoteClient.listDecryptedAll()) {
                String label = String.valueOf(row.get("label"));
                String rowBank = (String) row.get("bank_name");
                Map<String, Object> parsed = row.get("fields") instanceof Map<?, ?> f
                        ? (Map<String, Object>) f
                        : Map.of();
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
        String mobileLast4 = mobile.length() >= 4 ? mobile.substring(mobile.length() - 4) : "";
        String mobileLast5 = mobile.length() >= 5 ? mobile.substring(mobile.length() - 5) : "";

        if (!pan.isEmpty()) {
            out.add(pan.toUpperCase(Locale.ROOT));
            out.add(pan.toLowerCase(Locale.ROOT));
            if (!dob.isEmpty()) out.add(pan.toUpperCase(Locale.ROOT) + dob);
        }
        if (!dob.isEmpty()) {
            out.add(dob);
            if (!ddmmyy.isEmpty()) out.add(ddmmyy);
            if (!ddmm.isEmpty()) out.add(ddmm); // IDFC LIC Classic uses DDMM
        }
        if (!first4Upper.isEmpty() && !ddmm.isEmpty()) {
            out.add(first4Upper + ddmm);
            out.add(first4Lower + ddmm);
        }
        if (!first4Upper.isEmpty() && !mobileLast4.isEmpty()) {
            out.add(first4Upper + mobileLast4); // Experian
            out.add(first4Lower + mobileLast4);
        }
        if (!mobileLast5.isEmpty() && !ddmmyy.isEmpty()) {
            out.add(mobileLast5 + ddmmyy); // SBI e-account statement
            out.add(ddmmyy + mobileLast5);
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
