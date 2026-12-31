package com.finvault.vault;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.parser.StatementIngestionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inspects remaining NEEDS_PASSWORD documents and their email password hints,
 * determines the exact PII/bank/card fields requested by each PDF, and checks
 * what is already saved vs pending/overrideable inside the encrypted Vault.
 */
@Service
public class LockedRequirementService {

    private static final Pattern MASKED_LAST4 = Pattern.compile("(?:ending(?:\\s+with|\\s+in)?\\s*|x{2,}|\\*{2,})(\\d{4})(?!\\d)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILENAME_LAST4 = Pattern.compile("(?<!\\d)(\\d{4})(?=\\.pdf$)", Pattern.CASE_INSENSITIVE);

    private final JdbcTemplate jdbc;
    private final VaultCryptoService vaultCrypto;
    private final VaultServiceClient remoteClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public LockedRequirementService(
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
    public List<Map<String, Object>> loadDecryptedSecretsIfUnlocked() {
        return loadDecryptedSecretsIfUnlocked(null);
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> loadDecryptedSecretsIfUnlocked(Long userId) {
        if (!vaultCrypto.isUnlocked(userId)) {
            return List.of();
        }
        if (vaultCrypto.usingRemoteService(userId) && remoteClient != null) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> row : remoteClient.listDecryptedAll()) {
                Map<String, Object> copy = row.get("fields") instanceof Map<?, ?> f
                        ? new LinkedHashMap<>((Map<String, Object>) f)
                        : new LinkedHashMap<>();
                copy.put("_label", row.get("label"));
                copy.put("_bank", row.get("bank_name"));
                copy.put("_product", row.get("product_name"));
                out.add(copy);
            }
            return out;
        }
        List<Map<String, Object>> rows = vaultCrypto.isPrimaryUser(userId)
                ? jdbc.queryForList("SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets")
                : jdbc.queryForList("SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM user_vault_secrets WHERE user_id = ?", userId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            try {
                String json = vaultCrypto.decrypt(userId, (String) r.get("encrypted_payload"), (String) r.get("iv_b64"));
                Map<String, Object> map = objectMapper.readValue(json, new TypeReference<>() {});
                map.put("_label", r.get("label"));
                map.put("_bank", r.get("bank_name"));
                map.put("_product", r.get("product_name"));
                out.add(map);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public Map<String, Object> inspectDocumentRequirements(
            String rawBank,
            String rawProduct,
            String filePath,
            String subject,
            String sender,
            String storedHint,
            List<Map<String, Object>> decryptedSecrets
    ) {
        String issuer = inferFriendlyIssuer(rawBank, filePath, subject, sender);
        String itemLabel = inferFriendlyProduct(rawProduct, filePath, subject);
        String last4 = inferLast4(filePath, subject);
        String hint = (storedHint != null && !storedHint.isBlank())
                ? storedHint
                : StatementIngestionService.defaultBankPasswordHint(issuer, rawProduct);

        boolean isCard = isCreditCardProduct(rawProduct, filePath, subject, hint);
        String targetSection = isCard ? "CARD" : "BANK";

        Map<String, Object> personal = extractPersonal(decryptedSecrets);
        Map<String, Object> bankOverride = findMatchingBankOrCardSecret(decryptedSecrets, issuer, rawBank, rawProduct, last4);

        List<Map<String, Object>> askedFields = extractAskedFields(hint, rawBank, rawProduct, isCard, personal, bankOverride);

        long missingCount = askedFields.stream()
                .filter(f -> Boolean.TRUE.equals(f.get("required")) && !Boolean.TRUE.equals(f.get("inVault")))
                .count();
        String fieldsList = String.join(", ", askedFields.stream()
                .filter(f -> Boolean.TRUE.equals(f.get("required")))
                .map(f -> String.valueOf(f.get("label")))
                .toList());

        String note;
        if (fieldsList.isEmpty()) {
            note = "No specific rule detected in email hint. Open this PDF below to check the hint or enter its password manually.";
        } else if (missingCount > 0) {
            List<String> missingLabels = askedFields.stream()
                    .filter(f -> Boolean.TRUE.equals(f.get("required")) && !Boolean.TRUE.equals(f.get("inVault")))
                    .map(f -> String.valueOf(f.get("label")))
                    .toList();
            note = "PDF password asks for: " + fieldsList + ". Missing in Vault: " + String.join(", ", missingLabels)
                    + ". Add these in Vault to unlock automatically.";
        } else if (!isCard && askedFields.stream().anyMatch(f -> "mobileNumber".equals(f.get("key")))) {
            String savedMob = str(personal != null ? maskFieldValue("mobileNumber", str(personal.get("mobileNumber"))) : "");
            String savedDob = str(personal != null ? maskFieldValue("dob", str(personal.get("dob"))) : "");
            note = "PDF asks for Last 5 digits of Registered Mobile + DOB (DDMMYY). Your saved Mobile ("
                    + savedMob + ") & DOB (" + savedDob
                    + ") did not match these statements—likely because an earlier or family mobile number was registered with "
                    + rawBank.replace("_", " ") + " during this period. Enter that previous mobile number or exact password in Vault.";
        } else {
            note = "PDF password asks for: " + fieldsList + ". Your saved profile details did not match this statement — add a "
                    + (isCard ? "card-specific number/override" : "bank-specific override or custom password")
                    + " in Vault.";
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("issuerName", issuer);
        result.put("cardOrAccountName", itemLabel);
        result.put("last4", last4);
        result.put("password_hint", hint);
        result.put("targetSection", targetSection);
        result.put("askedFields", askedFields);
        result.put("vaultNote", note);
        result.put("vaultMatches", bankOverride);
        return result;
    }

    public List<Map<String, Object>> getPendingUnlockGroups() {
        return getPendingUnlockGroups(null);
    }

    public List<Map<String, Object>> getPendingUnlockGroups(Long userId) {
        List<Map<String, Object>> rows = userId != null
                ? jdbc.queryForList(
                        """
                        SELECT d.id, d.bank_name, d.product_name, d.period_ym, d.file_path_locked,
                               COALESCE(d.source_subject, fe.subject) AS source_subject,
                               COALESCE(d.password_hint, fe.body_text) AS stored_hint,
                               fe.sender AS email_sender
                        FROM documents d
                        LEFT JOIN finance_emails fe ON fe.gmail_message_id = d.gmail_message_id AND fe.user_id = d.user_id
                        WHERE d.status = 'NEEDS_PASSWORD' AND d.user_id = ?
                        ORDER BY d.bank_name ASC, d.product_name ASC, d.period_ym ASC
                        """,
                        userId
                )
                : jdbc.queryForList(
                        """
                        SELECT d.id, d.bank_name, d.product_name, d.period_ym, d.file_path_locked,
                               COALESCE(d.source_subject, fe.subject) AS source_subject,
                               COALESCE(d.password_hint, fe.body_text) AS stored_hint,
                               fe.sender AS email_sender
                        FROM documents d
                        LEFT JOIN finance_emails fe ON fe.gmail_message_id = d.gmail_message_id
                        WHERE d.status = 'NEEDS_PASSWORD'
                        ORDER BY d.bank_name ASC, d.product_name ASC, d.period_ym ASC
                        """
                );
        if (rows.isEmpty()) {
            return List.of();
        }

        List<Map<String, Object>> decryptedSecrets = loadDecryptedSecretsIfUnlocked(userId);
        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();

        for (Map<String, Object> row : rows) {
            String rawBank = str(row.get("bank_name"));
            String rawProduct = str(row.get("product_name"));
            String filePath = str(row.get("file_path_locked"));
            String subject = str(row.get("source_subject"));
            String sender = str(row.get("email_sender"));
            String hint = str(row.get("stored_hint"));
            String periodYm = str(row.get("period_ym"));

            Map<String, Object> info = inspectDocumentRequirements(
                    rawBank, rawProduct, filePath, subject, sender, hint, decryptedSecrets
            );
            String last4 = str(info.get("last4"));
            String targetSection = str(info.get("targetSection"));
            String key = rawBank + "::" + targetSection + "::" + last4;

            Map<String, Object> group = groups.computeIfAbsent(key, k -> {
                Map<String, Object> g = new LinkedHashMap<>();
                g.put("bank_name", rawBank);
                g.put("product_name", rawProduct);
                g.put("issuerName", info.get("issuerName"));
                g.put("cardOrAccountName", info.get("cardOrAccountName"));
                g.put("last4", last4.isEmpty() ? null : last4);
                g.put("targetSection", targetSection);
                g.put("lockedCount", 0);
                g.put("periods", new ArrayList<String>());
                g.put("sampleHint", info.get("password_hint"));
                g.put("askedFields", info.get("askedFields"));
                g.put("note", info.get("vaultNote"));
                return g;
            });

            group.put("lockedCount", ((Number) group.get("lockedCount")).intValue() + 1);
            @SuppressWarnings("unchecked")
            List<String> periods = (List<String>) group.get("periods");
            if (!periodYm.isEmpty() && !periods.contains(periodYm)) {
                periods.add(periodYm);
            }
        }

        return new ArrayList<>(groups.values());
    }

    private List<Map<String, Object>> extractAskedFields(
            String hint,
            String rawBank,
            String rawProduct,
            boolean isCard,
            Map<String, Object> personal,
            Map<String, Object> override
    ) {
        String lower = (hint + " " + rawBank + " " + rawProduct).toLowerCase(Locale.ROOT);
        List<Map<String, Object>> fields = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();

        if (lower.contains("mobile") || lower.contains("phone") || lower.contains("sbi")) {
            addAskedField(fields, seenKeys, "mobileNumber", "Registered Mobile Number",
                    "Hint asks for registered mobile digits (e.g. last 5 digits)", "BANK", personal, override);
        }
        if (lower.contains("date of birth") || lower.contains("dob") || lower.contains("ddmmyy") || lower.contains("ddmm")) {
            addAskedField(fields, seenKeys, "dob", "Date of Birth (DDMM / DDMMYY)",
                    "Hint combines DOB with your mobile, name, or card digits", "IDENTITY", personal, override);
        }
        if (isCard || lower.contains("card") || lower.contains("last 4") || lower.contains("last 6") || lower.contains("first 6")) {
            addAskedField(fields, seenKeys, "cardNumber", "Credit Card Number (full / last 4–6 digits)",
                    "Card statements use last 4 or last 6 card digits", "CARD", personal, override);
        }
        if (lower.contains("account number") || lower.contains("account no") || lower.contains("a/c")) {
            addAskedField(fields, seenKeys, "accountNumber", "Bank Account Number",
                    "Hint references your bank account number", "BANK", personal, override);
        }
        if (lower.contains("customer id") || lower.contains("cif") || lower.contains("crn")) {
            addAskedField(fields, seenKeys, "customerId", "Customer ID / CIF",
                    "Hint references Customer ID / CIF", "BANK", personal, override);
        }
        if (lower.contains("pan")) {
            addAskedField(fields, seenKeys, "pan", "PAN Number",
                    "Hint asks for 10-character PAN", "IDENTITY", personal, override);
        }
        if (lower.contains("first four") || lower.contains("first 4") || lower.contains("name prefix")) {
            addAskedField(fields, seenKeys, "fullName", "Full Name (first 4 letters)",
                    "Hint uses the first 4 letters of your name", "IDENTITY", personal, override);
        }

        // Always expose custom password fallback option for edge cases like old mobile numbers
        if (fields.isEmpty() || !isCard) {
            boolean hasOverride = override != null && (
                    !str(override.get("mobileNumber")).isEmpty()
                            || !str(override.get("accountNumber")).isEmpty()
                            || !str(override.get("customerId")).isEmpty()
                            || !str(override.get("customPassword")).isEmpty()
            );
            if (seenKeys.add("bankOverride")) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("key", "customPassword");
                f.put("label", isCard ? "Card Override / Custom Password" : "Alternate Mobile / Custom PDF Password");
                f.put("reason", "Use if older statements used a previous registered mobile number or custom password");
                f.put("suggestedTarget", isCard ? "CARD" : "BANK");
                f.put("required", false);
                f.put("inVault", hasOverride);
                f.put("currentMasked", hasOverride ? "Saved in Vault" : "");
                fields.add(f);
            }
        }

        return fields;
    }

    private void addAskedField(
            List<Map<String, Object>> fields,
            Set<String> seenKeys,
            String key,
            String label,
            String reason,
            String target,
            Map<String, Object> personal,
            Map<String, Object> override
    ) {
        if (!seenKeys.add(key)) {
            return;
        }
        String overrideVal = override != null ? str(override.get(key)) : "";
        String personalVal = personal != null ? str(personal.get(key)) : "";
        if ("cardNumber".equals(key) && overrideVal.isEmpty() && override != null) {
            overrideVal = str(override.get("cardLast4"));
        }
        String effective = !overrideVal.isEmpty() ? overrideVal : personalVal;
        boolean inVault = !effective.isEmpty();

        Map<String, Object> f = new LinkedHashMap<>();
        f.put("key", key);
        f.put("label", label);
        f.put("reason", reason);
        f.put("suggestedTarget", target);
        f.put("required", true);
        f.put("inVault", inVault);
        f.put("hasBankOverride", !overrideVal.isEmpty());
        f.put("currentMasked", maskFieldValue(key, effective));
        fields.add(f);
    }

    private String maskFieldValue(String key, String value) {
        if (value == null || value.isBlank()) return "";
        if ("fullName".equals(key)) return value;
        if ("dob".equals(key) && value.length() >= 4) return "••••" + value.substring(value.length() - 4);
        if (value.length() <= 4) return "••••";
        return "••••" + value.substring(value.length() - 4);
    }

    private Map<String, Object> extractPersonal(List<Map<String, Object>> secrets) {
        Map<String, Object> personal = new LinkedHashMap<>();
        for (Map<String, Object> s : secrets) {
            String label = str(s.get("_label"));
            if ("PERSONAL_IDENTITY".equalsIgnoreCase(label)) {
                personal.putAll(s);
            }
        }
        for (Map<String, Object> s : secrets) {
            String label = str(s.get("_label"));
            if ("PRIMARY_PROFILE".equalsIgnoreCase(label)) {
                for (Map.Entry<String, Object> e : s.entrySet()) {
                    personal.putIfAbsent(e.getKey(), e.getValue());
                }
            }
        }
        return personal;
    }

    private Map<String, Object> findMatchingBankOrCardSecret(
            List<Map<String, Object>> secrets,
            String issuer,
            String rawBank,
            String rawProduct,
            String last4
    ) {
        String normIssuer = issuer.replaceAll("[^a-zA-Z0-9]", "").toUpperCase(Locale.ROOT);
        String normRaw = rawBank.replaceAll("[^a-zA-Z0-9]", "").toUpperCase(Locale.ROOT);
        Map<String, Object> matched = new LinkedHashMap<>();

        for (Map<String, Object> sec : secrets) {
            String label = str(sec.get("_label"));
            if ("PERSONAL_IDENTITY".equalsIgnoreCase(label) || "PRIMARY_PROFILE".equalsIgnoreCase(label)) {
                continue;
            }
            String secBank = str(sec.get("_bank")).replaceAll("[^a-zA-Z0-9]", "").toUpperCase(Locale.ROOT);
            String secLast4 = str(sec.get("cardLast4"));
            boolean last4Matches = last4 != null && !last4.isBlank() && last4.equals(secLast4);
            boolean bankMatches = !secBank.isEmpty() && !"ALL".equals(secBank)
                    && (normIssuer.contains(secBank) || secBank.contains(normRaw) || normRaw.contains(secBank));
            if (last4Matches || bankMatches) {
                matched.putAll(sec);
            }
        }
        return matched.isEmpty() ? null : matched;
    }

    private boolean isCreditCardProduct(String rawProduct, String filePath, String subject, String hint) {
        String s = (str(rawProduct) + " " + str(filePath) + " " + str(subject)).toUpperCase(Locale.ROOT);
        if (s.contains("CREDIT_CARD") || s.contains("CREDIT CARD") || s.contains("HSBC PLATINUM") || s.contains("SCAPIA")) {
            return true;
        }
        return !s.contains("BANK_ACCOUNT") && !s.contains("E-ACCOUNT STATEMENT") && str(hint).toUpperCase(Locale.ROOT).contains("CREDIT CARD");
    }

    public String inferFriendlyIssuer(String rawBank, String filePath, String subject, String sender) {
        String s = (str(rawBank) + " " + str(filePath) + " " + str(subject) + " " + str(sender)).toUpperCase(Locale.ROOT);
        if (s.contains("SCAPIA") || s.contains("FEDERAL")) return "Federal Bank (Scapia)";
        if (s.contains("EXPERIAN")) return "Experian Credit Bureau";
        if (s.contains("5537") || s.contains("SBM") || s.contains("STCB")) return "SBM Bank";
        if (s.contains("HDFC")) return "HDFC Bank";
        if (s.contains("ICICI")) return "ICICI Bank";
        if (s.contains("SBI")) return "State Bank of India (SBI)";
        if (s.contains("HSBC")) return "HSBC";
        if (s.contains("AXIS")) return "Axis Bank";
        if (s.contains("@SC.COM") || s.contains("STANDARD CHARTERED") || s.contains("STANDARD_CHARTERED")) return "Standard Chartered Bank";
        if (s.contains("AU ") || s.contains("AUBANK")) return "AU Small Finance Bank";
        if (s.contains("KOTAK")) return "Kotak Mahindra Bank";
        if (s.contains("INDUSIND")) return "IndusInd Bank";
        return str(rawBank).replace("_", " ");
    }

    public String inferFriendlyProduct(String rawProduct, String filePath, String subject) {
        String s = (str(filePath) + " " + str(subject)).toUpperCase(Locale.ROOT);
        if (s.contains("SCAPIA")) return "Scapia Credit Card";
        if (s.contains("LIC CLASSIC")) return "IDFC LIC Classic Credit Card";
        if (s.contains("HSBC PLATINUM")) return "HSBC Platinum Credit Card";
        if (s.contains("EXPERIAN")) return "Experian Credit Report";
        if (s.contains("PAYMENT FROM")) return "NEFT/Payment Advice";
        if (str(rawProduct).equalsIgnoreCase("Credit_Card")) return "Credit Card Statement";
        if (str(rawProduct).equalsIgnoreCase("CAS_Portfolio")) return "CDSL / NSDL CAS";
        return "Bank Account Statement";
    }

    public String inferLast4(String filePath, String subject) {
        String text = str(subject) + " " + str(filePath);
        Matcher m1 = MASKED_LAST4.matcher(text);
        if (m1.find()) {
            String digits = m1.group(1);
            if (!looksLikeYear(digits) || text.toLowerCase(Locale.ROOT).contains("ending")) {
                return digits;
            }
        }
        Matcher m2 = FILENAME_LAST4.matcher(str(filePath));
        if (m2.find()) {
            String digits = m2.group(1);
            if (!looksLikeYear(digits)) return digits;
        }
        return null;
    }

    private boolean looksLikeYear(String fourDigits) {
        if (fourDigits == null || fourDigits.length() != 4) return false;
        try {
            int y = Integer.parseInt(fourDigits);
            return y >= 2010 && y <= 2035;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private String str(Object obj) {
        return obj == null ? "" : obj.toString().trim();
    }
}
