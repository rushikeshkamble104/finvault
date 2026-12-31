package com.finvault.gold;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/**
 * Full Gold Inventory controller exposing both FinVault (/api/gold/*) and
 * diy-tools (/api/gold/save, /excel-import, /excel-template, /user/{userId},
 * /skills, /ai-*) contracts, strictly tenant-scoped to the authenticated user.
 */
@RestController
@RequestMapping("/api/gold")
public class GoldController {

    private final GoldService goldService;
    private final GoldMailDetectorService goldMailDetectorService;
    private final GoldPriceService goldPriceService;
    private final GoldAnalyticsService goldAnalyticsService;
    private final GoldSkillService goldSkillService;
    private final GoldPdfAiAnalyzerService goldPdfAiAnalyzerService;
    private final ObjectMapper objectMapper;

    public GoldController(GoldService goldService,
                          GoldMailDetectorService goldMailDetectorService,
                          GoldPriceService goldPriceService,
                          GoldAnalyticsService goldAnalyticsService,
                          GoldSkillService goldSkillService,
                          GoldPdfAiAnalyzerService goldPdfAiAnalyzerService,
                          ObjectMapper objectMapper) {
        this.goldService = goldService;
        this.goldMailDetectorService = goldMailDetectorService;
        this.goldPriceService = goldPriceService;
        this.goldAnalyticsService = goldAnalyticsService;
        this.goldSkillService = goldSkillService;
        this.goldPdfAiAnalyzerService = goldPdfAiAnalyzerService;
        this.objectMapper = objectMapper;
    }

    // ---- FinVault endpoints ----

    @GetMapping
    public List<GoldResponse> list(HttpServletRequest req) {
        return goldService.getUserGoldHoldings(requireUserId(req));
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(HttpServletRequest req) {
        return goldService.getFinVaultSummary(requireUserId(req));
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        Long userId = requireUserId(req);
        try {
            GoldRequest r = fromFlexibleMap(body);
            if (r.getEntryMethod() == null || r.getEntryMethod().isBlank()) r.setEntryMethod("MANUAL");
            if (r.getGoldType() == null || r.getGoldType().isBlank()) r.setGoldType("Bullion");
            if (r.getGstAmount() == null) r.setGstAmount(BigDecimal.ZERO);
            if (r.getReceiptDetailsJson() == null || r.getReceiptDetailsJson().isBlank()) {
                BigDecimal basis = r.getPurchaseAmount() != null ? r.getPurchaseAmount() : BigDecimal.ZERO;
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("entryMethod", "manual");
                details.put("goldOnlyPurchaseBasisInr", basis);
                details.put("purchaseAmountInr", basis);
                details.put("purchaseAmountSource", "manualGoldOnlyAmount");
                details.put("purchaseAmountCalculated", false);
                details.put("gstAmountInr", r.getGstAmount());
                r.setReceiptDetailsJson(objectMapper.writeValueAsString(details));
            }
            return ResponseEntity.status(HttpStatus.CREATED).body(goldService.saveOrUpdateGold(userId, r));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Could not save gold holding."));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        Long userId = requireUserId(req);
        try {
            GoldRequest r = fromFlexibleMap(body);
            r.setId(id);
            return ResponseEntity.ok(goldService.saveOrUpdateGold(userId, r));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        }
    }

    @PostMapping("/{id}/verify")
    public ResponseEntity<?> verify(@PathVariable Long id, HttpServletRequest req) {
        try {
            return ResponseEntity.ok(goldService.verifyGold(requireUserId(req), id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", safeError(e)));
        }
    }

    // ---- diy-tools exact endpoints ----

    @PostMapping("/save")
    public ResponseEntity<?> saveGold(@RequestBody GoldRequest request, HttpServletRequest req) {
        Long userId = requireUserId(req);
        try {
            return ResponseEntity.ok(goldService.saveOrUpdateGold(userId, request));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        }
    }

    @PostMapping("/excel-import")
    public ResponseEntity<Map<String, Object>> importExcel(@RequestParam(value = "file", required = false) MultipartFile file,
                                                           @RequestParam(value = "userId", required = false) Long ignoredUserId,
                                                           HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Choose a non-empty Excel workbook."));
        }
        try {
            return ResponseEntity.ok(goldService.importExcel(file, userId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        } catch (DataIntegrityViolationException e) {
            boolean duplicateReceiptLine = causeContains(e, "idx_gold_receipt_identity");
            String message = duplicateReceiptLine
                    ? "A holding with this receipt, source page, and source line already exists. No holdings were changed."
                    : "The database rejected a receipt value or constraint. No holdings were changed; check the workbook fields and retry.";
            return ResponseEntity.status(409).body(Map.of("success", false, "error", message));
        }
    }

    @GetMapping("/excel-template")
    public ResponseEntity<byte[]> downloadExcelTemplate() throws IOException {
        byte[] workbook = goldService.createExcelTemplate();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=gold_inventory_template.xlsx")
                .body(workbook);
    }

    @GetMapping("/user/{ignoredUserId}")
    public ResponseEntity<List<GoldResponse>> getUserGoldHoldings(@PathVariable Long ignoredUserId, HttpServletRequest req) {
        // Always scope to authenticated session user to prevent IDOR.
        return ResponseEntity.ok(goldService.getUserGoldHoldings(requireUserId(req)));
    }

    @GetMapping("/{goldId}")
    public ResponseEntity<?> getGoldById(@PathVariable Long goldId, HttpServletRequest req) {
        try {
            return ResponseEntity.ok(goldService.getGoldById(requireUserId(req), goldId));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", safeError(e)));
        }
    }

    @DeleteMapping("/{goldId}")
    public ResponseEntity<?> deleteGold(@PathVariable Long goldId, HttpServletRequest req) {
        try {
            goldService.deleteGold(requireUserId(req), goldId);
            return ResponseEntity.noContent().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", safeError(e)));
        }
    }

    @GetMapping("/user/{ignoredUserId}/summary")
    public ResponseEntity<Map<String, Object>> getUserGoldSummary(@PathVariable Long ignoredUserId, HttpServletRequest req) {
        return ResponseEntity.ok(goldService.getUserGoldSummary(requireUserId(req)));
    }

    @GetMapping("/current-prices")
    public ResponseEntity<Map<String, Object>> getCurrentGoldPrices() {
        try {
            return ResponseEntity.ok(goldPriceService.getCurrentPriceSnapshot());
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("success", false, "available", false, "rates", Map.of(), "stale", true, "error", safeError(e)));
        }
    }

    @PostMapping("/current-prices/refresh")
    public ResponseEntity<Map<String, Object>> refreshCurrentGoldPrices(
            @RequestParam(value = "userId", required = false) Long ignoredUserId,
            HttpServletRequest req) {
        Long userId = requireUserId(req);
        try {
            return ResponseEntity.ok(goldService.refreshPricesAndRevalueAll(userId));
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("success", false, "error", safeError(e)));
        }
    }

    @PostMapping("/current-prices/manual")
    public ResponseEntity<Map<String, Object>> saveManualPrices(@RequestBody Map<String, Double> rates) {
        try {
            return ResponseEntity.ok(goldPriceService.saveManualPrices(rates));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        }
    }

    @GetMapping("/price-history")
    public ResponseEntity<Map<String, Object>> getGoldPriceHistory(@RequestParam(defaultValue = "30") int days) {
        if (days < 7 || days > 365) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", "Choose a history window between 7 and 365 days."));
        }
        return ResponseEntity.ok(goldPriceService.getPriceHistory(days));
    }

    @GetMapping("/analytics")
    public ResponseEntity<Map<String, Object>> getGoldAnalytics() {
        try {
            return ResponseEntity.ok(goldAnalyticsService.analyze());
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("success", false, "available", false, "error", safeError(e)));
        }
    }

    @GetMapping("/skills")
    public ResponseEntity<Map<String, Object>> getGoldSkills(HttpServletRequest req) {
        requireUserId(req);
        return ResponseEntity.ok(goldSkillService.getSkillPack());
    }

    @GetMapping("/skills/bundle")
    public ResponseEntity<byte[]> downloadSkillBundle(HttpServletRequest req) throws IOException {
        requireUserId(req);
        byte[] bundle = goldSkillService.buildSkillZipBundle();
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=gold-inventory-from-pdf-skills.zip")
                .body(bundle);
    }

    @PostMapping({"/ai-analyze-pdf", "/ai-analyze"})
    public ResponseEntity<Map<String, Object>> analyzePdfWithAi(
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "files", required = false) List<MultipartFile> files,
            @RequestParam(value = "password", required = false) String password,
            @RequestParam(value = "ownerName", required = false) String ownerName,
            @RequestHeader(value = "X-Gemini-Api-Key", required = false) String geminiApiKey,
            HttpServletRequest req) {
        requireUserId(req);
        try {
            List<MultipartFile> uploads = new ArrayList<>();
            if (file != null && !file.isEmpty()) uploads.add(file);
            if (files != null) {
                for (MultipartFile f : files) {
                    if (f != null && !f.isEmpty()) uploads.add(f);
                }
            }
            return ResponseEntity.ok(goldPdfAiAnalyzerService.analyzeUploads(uploads, password, ownerName, geminiApiKey));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        }
    }

    @PostMapping("/ai-audit-json")
    public ResponseEntity<Map<String, Object>> auditAiJson(@RequestBody Map<String, Object> request, HttpServletRequest req) {
        requireUserId(req);
        try {
            String ownerName = request != null && request.get("ownerName") != null ? String.valueOf(request.get("ownerName")) : "";
            String jsonText = request != null && request.get("json") != null
                    ? String.valueOf(request.get("json"))
                    : objectMapper.writeValueAsString(request);
            var audit = goldPdfAiAnalyzerService.auditJsonPayload(jsonText, ownerName);
            return ResponseEntity.ok(Map.of(
                    "success", audit.blockingErrors().isEmpty(),
                    "rows", audit.normalizedRows(),
                    "blockingErrors", audit.blockingErrors(),
                    "warnings", audit.warnings()
            ));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        }
    }

    @PostMapping("/ai-generate-excel")
    public ResponseEntity<?> generateExcelFromAi(@RequestBody Map<String, Object> request, HttpServletRequest req) {
        requireUserId(req);
        try {
            String ownerName = request != null && request.get("ownerName") != null ? String.valueOf(request.get("ownerName")) : "";
            byte[] workbook;
            if (request != null && request.get("json") != null) {
                workbook = goldPdfAiAnalyzerService.buildValidatedExcelFromJson(String.valueOf(request.get("json")), ownerName);
            } else {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rows = request != null && request.get("rows") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> reviewRows = request != null && request.get("excludedOrReview") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
                workbook = goldPdfAiAnalyzerService.buildValidatedExcel(rows, reviewRows, ownerName);
            }
            return ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=gold_ai_verified.xlsx")
                    .body(workbook);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "error", safeError(e)));
        } catch (IOException e) {
            return ResponseEntity.status(500).body(Map.of("success", false, "error", "Failed to build Excel workbook."));
        }
    }

    @PostMapping("/detect-from-mail")
    public Map<String, Object> detectFromMail(
            @RequestParam(required = false) String ownerName,
            HttpServletRequest req
    ) {
        Long userId = requireUserId(req);
        return goldMailDetectorService.detectFromMail(userId, ownerName);
    }

    @GetMapping("/duplicates")
    public List<Map<String, Object>> duplicates() { return List.of(); }

    private Long requireUserId(HttpServletRequest req) {
        return AuthController.extractUserId(req)
                .orElseThrow(() -> new SecurityException("Authentication required."));
    }

    private GoldRequest fromFlexibleMap(Map<String, Object> body) {
        GoldRequest r = new GoldRequest();
        r.setPersonName(str(body.get("personName"), "Owner"));
        r.setPurchaseDate(body.get("purchaseDate") != null ? LocalDate.parse(String.valueOf(body.get("purchaseDate"))) : LocalDate.now());
        r.setPurchaseWeightGrams(decOrNull(body.get("purchaseWeightGrams")));
        r.setPurchasePricePerGram(decOrNull(body.get("purchasePricePerGram")));
        r.setPurchaseAmount(decOrNull(body.get("purchaseAmount")));
        r.setPurchaseLocation(strOrNull(body.get("purchaseLocation")));
        r.setPurity(str(body.get("purity"), "24K").toUpperCase(Locale.ROOT));
        r.setGoldType(strOrNull(body.get("goldType")));
        r.setTransactionType(str(body.get("transactionType"), "BUY"));
        r.setItemDescription(strOrNull(body.get("itemDescription")));
        r.setReceiptNumber(strOrNull(body.get("receiptNumber")));
        r.setSellerGstin(strOrNull(body.get("sellerGstin")));
        r.setGrossWeightGrams(decOrNull(body.get("grossWeightGrams")));
        r.setMakingCharges(decOrNull(body.get("makingCharges")));
        r.setGstAmount(decOrNull(body.get("gstAmount")));
        r.setInvoiceTotal(decOrNull(body.get("invoiceTotal")));
        r.setReceiptDetailsJson(strOrNull(body.get("receiptDetailsJson")));
        r.setEntryMethod(strOrNull(body.get("entryMethod")));
        r.setNotes(strOrNull(body.get("notes")));
        r.setImageUrl(strOrNull(body.get("imageUrl")));
        return r;
    }

    private String safeError(Exception e) {
        return e.getMessage() == null || e.getMessage().isBlank() ? "The request could not be completed." : e.getMessage();
    }

    private boolean causeContains(Throwable error, String fragment) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null && cause.getMessage().toLowerCase(Locale.ROOT)
                    .contains(fragment.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private BigDecimal decOrNull(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try { return new BigDecimal(o.toString().trim()); } catch (Exception e) { return null; }
    }

    private String str(Object o, String def) {
        return o == null || o.toString().isBlank() ? def : o.toString().trim();
    }

    private String strOrNull(Object o) {
        return o == null || o.toString().isBlank() ? null : o.toString().trim();
    }
}
