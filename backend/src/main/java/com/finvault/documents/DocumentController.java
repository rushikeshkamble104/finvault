package com.finvault.documents;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.gmail.GmailSyncService;
import com.finvault.parser.StatementIngestionService;
import com.finvault.vault.VaultCryptoService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/documents")
public class DocumentController {

    private static final Pattern FILENAME_LAST4 = Pattern.compile("(?:X{4,}|\\*{4,})(\\d{4})", Pattern.CASE_INSENSITIVE);

    private final JdbcTemplate jdbc;
    private final StatementIngestionService ingestionService;
    private final GmailSyncService gmailSyncService;
    private final VaultCryptoService vaultCrypto;
    private final ObjectMapper objectMapper;

    public DocumentController(
            JdbcTemplate jdbc,
            StatementIngestionService ingestionService,
            GmailSyncService gmailSyncService,
            VaultCryptoService vaultCrypto,
            ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.ingestionService = ingestionService;
        this.gmailSyncService = gmailSyncService;
        this.vaultCrypto = vaultCrypto;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    public List<Map<String, Object>> listDocuments() {
        return jdbc.queryForList(
                """
                SELECT id, bank_name, product_name, period_ym, file_path_locked, file_path_unlocked,
                       sha256_hash, status, source_subject, password_hint, created_at
                FROM documents
                ORDER BY created_at DESC
                LIMIT 300
                """
        );
    }

    @GetMapping("/locked")
    public List<Map<String, Object>> listLockedDocuments() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT d.id, d.bank_name, d.product_name, d.period_ym, d.file_path_locked,
                       COALESCE(d.source_subject, fe.subject) AS source_subject,
                       COALESCE(d.password_hint, fe.body_text) AS stored_hint,
                       fe.sender AS email_sender,
                       d.created_at
                FROM documents d
                LEFT JOIN finance_emails fe ON fe.gmail_message_id = d.gmail_message_id
                WHERE d.status = 'NEEDS_PASSWORD'
                ORDER BY d.bank_name ASC, d.period_ym DESC, d.id DESC
                """
        );

        List<Map<String, Object>> decryptedSecrets = loadDecryptedSecretsIfUnlocked();

        return rows.stream().map(row -> {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            String filePath = String.valueOf(copy.get("file_path_locked"));
            String rawBank = String.valueOf(copy.get("bank_name"));
            String rawProduct = String.valueOf(copy.get("product_name"));
            String subject = copy.get("source_subject") != null ? String.valueOf(copy.get("source_subject")) : "";
            String sender = copy.get("email_sender") != null ? String.valueOf(copy.get("email_sender")) : "";

            String issuer = inferFriendlyIssuer(rawBank, filePath, subject, sender);
            String itemLabel = inferFriendlyProduct(rawProduct, filePath, subject);
            String last4 = inferLast4(filePath, subject);

            copy.put("issuerName", issuer);
            copy.put("cardOrAccountName", itemLabel);
            copy.put("last4", last4);

            String hint = (String) copy.get("stored_hint");
            if (hint == null || hint.isBlank()) {
                hint = StatementIngestionService.defaultBankPasswordHint(issuer, rawProduct);
            }
            copy.put("password_hint", hint);
            copy.remove("stored_hint");

            // Attach matching Vault full card number / customerId / custom password if Vault is unlocked
            copy.put("vaultUnlocked", vaultCrypto.isUnlocked());
            attachVaultMatches(copy, decryptedSecrets, issuer, rawBank, rawProduct, last4);
            return copy;
        }).toList();
    }

    @PostMapping("/refresh-hints")
    public ResponseEntity<?> refreshLockedHints() {
        try {
            return ResponseEntity.ok(gmailSyncService.backfillLockedDocumentHints());
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        List<Map<String, Object>> breakdown = jdbc.queryForList(
                """
                SELECT bank_name, product_name, status, COUNT(*) AS count
                FROM documents
                GROUP BY bank_name, product_name, status
                ORDER BY count DESC
                """
        );
        Map<String, Object> totals = jdbc.queryForMap(
                """
                SELECT
                    COUNT(*) AS total,
                    COUNT(*) FILTER (WHERE status = 'PARSED') AS parsed,
                    COUNT(*) FILTER (WHERE status = 'NEEDS_PASSWORD') AS needs_password
                FROM documents
                """
        );
        return Map.of("totals", totals, "breakdown", breakdown);
    }

    @PostMapping("/analyze")
    public ResponseEntity<Map<String, Object>> analyzeAll() {
        return ResponseEntity.accepted().body(ingestionService.startAnalysisAsync());
    }

    @GetMapping("/analysis-status")
    public Map<String, Object> analysisStatus() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT id, status, current_step, total_files, processed_files,
                       newly_unlocked, still_locked, txns_inserted, logs_text, started_at, finished_at
                FROM analysis_jobs
                ORDER BY id DESC
                LIMIT 1
                """
        );
        if (rows.isEmpty()) {
            return Map.of("status", "IDLE", "logs_text", "");
        }
        return rows.get(0);
    }

    @PostMapping("/{id}/unlock")
    public ResponseEntity<Map<String, Object>> unlockOne(
            @PathVariable Long id,
            @RequestBody Map<String, String> body
    ) {
        String password = body.getOrDefault("password", "").trim();
        if (password.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Password is required"));
        }
        try {
            return ResponseEntity.ok(ingestionService.unlockSingleDocument(id, password));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                    .body(Map.of("unlocked", false, "error", "Incorrect password or unable to unlock PDF"));
        }
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> importLocalPdf(
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "GenericBank") String bankName,
            @RequestParam(defaultValue = "CreditCard") String productName,
            @RequestParam(defaultValue = "2026_12") String periodYm
    ) throws IOException {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "PDF file is empty"));
        }
        StatementIngestionService.IngestionResult result = ingestionService.ingestPdfBytes(
                null,
                null,
                bankName,
                productName,
                periodYm,
                file.getOriginalFilename(),
                file.getBytes()
        );
        return ResponseEntity.ok(result);
    }

    @PostMapping("/reparse-all")
    public ResponseEntity<Map<String, Object>> reparseAll() throws IOException {
        return ResponseEntity.ok(ingestionService.reparseAllStoredDocuments());
    }

    private List<Map<String, Object>> loadDecryptedSecretsIfUnlocked() {
        if (!vaultCrypto.isUnlocked()) return List.of();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT label, bank_name, product_name, encrypted_payload, iv_b64 FROM vault_secrets"
        );
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            try {
                String json = vaultCrypto.decrypt((String) r.get("encrypted_payload"), (String) r.get("iv_b64"));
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

    private void attachVaultMatches(
            Map<String, Object> target,
            List<Map<String, Object>> secrets,
            String issuer,
            String rawBank,
            String rawProduct,
            String last4
    ) {
        if (secrets.isEmpty()) return;
        String normIssuer = issuer.replaceAll("[^a-zA-Z0-9]", "").toUpperCase();
        String normRaw = rawBank.replaceAll("[^a-zA-Z0-9]", "").toUpperCase();

        for (Map<String, Object> sec : secrets) {
            String secBank = sec.get("_bank") != null ? sec.get("_bank").toString().replaceAll("[^a-zA-Z0-9]", "").toUpperCase() : "";
            String secLast4 = sec.get("cardLast4") != null ? sec.get("cardLast4").toString() : "";
            boolean last4Matches = last4 != null && !last4.isBlank() && last4.equals(secLast4);
            boolean bankMatches = !secBank.isEmpty() && !"ALL".equals(secBank)
                    && (normIssuer.contains(secBank) || secBank.contains(normRaw) || normRaw.contains(secBank));

            if (last4Matches || bankMatches) {
                if (sec.get("cardNumber") != null && !sec.get("cardNumber").toString().isBlank()) {
                    target.put("vaultCardNumber", sec.get("cardNumber").toString());
                }
                if (!secLast4.isBlank() && (last4 == null || last4.isBlank())) {
                    target.put("last4", secLast4);
                }
                if (sec.get("cardName") != null && !sec.get("cardName").toString().isBlank()) {
                    target.put("cardOrAccountName", sec.get("cardName").toString());
                }
                if (sec.get("customerId") != null && !sec.get("customerId").toString().isBlank()) {
                    target.put("vaultCustomerId", sec.get("customerId").toString());
                }
                if (sec.get("customPassword") != null && !sec.get("customPassword").toString().isBlank()) {
                    target.put("vaultCustomPassword", sec.get("customPassword").toString());
                }
            }
        }
    }

    private String inferFriendlyIssuer(String rawBank, String filePath, String subject, String sender) {
        String s = (rawBank + " " + filePath + " " + subject + " " + sender).toUpperCase();
        if (s.contains("SCAPIA") || s.contains("FEDERAL")) return "Federal Bank (Scapia)";
        if (s.contains("EXPERIAN")) return "Experian Credit Bureau";
        if (s.contains("5537") || s.contains("SBM") || s.contains("STCB")) return "SBM Bank";
        if (s.contains("HDFC")) return "HDFC Bank";
        if (s.contains("ICICI")) return "ICICI Bank";
        if (s.contains("SBI")) return "State Bank of India (SBI)";
        if (s.contains("AXIS")) return "Axis Bank";
        if (s.contains("AU ") || s.contains("AUBANK")) return "AU Small Finance Bank";
        if (s.contains("KOTAK")) return "Kotak Mahindra Bank";
        if (s.contains("INDUSIND")) return "IndusInd Bank";
        return rawBank.replace("_", " ");
    }

    private String inferFriendlyProduct(String rawProduct, String filePath, String subject) {
        String s = (filePath + " " + subject).toUpperCase();
        if (s.contains("SCAPIA")) return "Scapia Credit Card";
        if (s.contains("LIC CLASSIC")) return "IDFC LIC Classic Credit Card";
        if (s.contains("HSBC PLATINUM")) return "HSBC Platinum Credit Card";
        if (s.contains("EXPERIAN")) return "Experian Credit Report";
        if (s.contains("PAYMENT FROM")) return "NEFT/Payment Advice";
        if (rawProduct.equalsIgnoreCase("Credit_Card")) return "Credit Card Statement";
        if (rawProduct.equalsIgnoreCase("CAS_Portfolio")) return "CDSL / NSDL CAS";
        return "Bank Account Statement";
    }

    private String inferLast4(String filePath, String subject) {
        Matcher m = FILENAME_LAST4.matcher(filePath + " " + subject);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }
}
