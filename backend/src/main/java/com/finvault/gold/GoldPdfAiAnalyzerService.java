package com.finvault.gold;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class GoldPdfAiAnalyzerService {
    private static final Logger log = LoggerFactory.getLogger(GoldPdfAiAnalyzerService.class);
    private static final long MAX_PDF_BYTES = 25L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 30L * 1024 * 1024;
    private static final int MAX_FILES = 20;
    private static final Set<String> IMAGE_EXTS = Set.of(".png", ".jpg", ".jpeg", ".webp", ".heic", ".heif");
    private static final Set<String> VALID_PURITIES = Set.of("24K", "24K995", "22K", "21K", "20K", "18K", "16K", "14K", "10K", "9K");
    private static final Set<String> SUPPORTED_BASIS_SOURCES = Set.of(
            "printedGoldValueInr", "printedGoldPriceInr", "printedSaleValueInr", "printedAmountB", "verifiedRateTimesNetWeight");
    private static final Pattern KARAT_PATTERN = Pattern.compile("(?<!\\d)(24|22|21|20|18|16|14|10|9)(?:K)?(?!\\d)");
    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final GoldExcelService goldExcelService;
    private final GoldSkillService goldSkillService;
    private final ObjectMapper objectMapper;

    @Value("${finvault.gold.gemini-api-key:}")
    private String configuredGeminiApiKey;

    @Value("${finvault.gold.gemini-model:gemini-2.5-flash}")
    private String geminiModel;

    public GoldPdfAiAnalyzerService(GoldExcelService goldExcelService,
                                    GoldSkillService goldSkillService,
                                    ObjectMapper objectMapper) {
        this.goldExcelService = goldExcelService;
        this.goldSkillService = goldSkillService;
        this.objectMapper = objectMapper;
    }

    public record AuditResult(
            List<Map<String, Object>> normalizedRows,
            List<String> blockingErrors,
            List<String> warnings
    ) {}

    public Map<String, Object> analyzePdf(MultipartFile pdfFile, String password, String defaultOwnerName, String requestGeminiKey) {
        if (pdfFile == null || pdfFile.isEmpty()) {
            throw new IllegalArgumentException("Upload a non-empty gold receipt PDF or image.");
        }
        return analyzeUploads(List.of(pdfFile), password, defaultOwnerName, requestGeminiKey);
    }

    public Map<String, Object> analyzeUploads(List<MultipartFile> files, String password, String defaultOwnerName, String requestGeminiKey) {
        List<MultipartFile> validFiles = files == null ? List.of() : files.stream()
                .filter(f -> f != null && !f.isEmpty())
                .toList();
        if (validFiles.isEmpty()) {
            throw new IllegalArgumentException("Upload at least one non-empty gold receipt PDF or image (.pdf, .png, .jpg, .jpeg, .webp, .heic).");
        }
        if (validFiles.size() > MAX_FILES) {
            throw new IllegalArgumentException("Upload at most " + MAX_FILES + " files per analysis.");
        }

        List<MediaPart> mediaParts = new ArrayList<>();
        List<Map<String, Object>> pages = new ArrayList<>();
        List<String> filenames = new ArrayList<>();
        long totalBytes = 0L;
        int pageCursor = 0;

        for (MultipartFile file : validFiles) {
            if (file.getSize() > MAX_PDF_BYTES) {
                throw new IllegalArgumentException("Each file must be 25 MB or smaller.");
            }
            totalBytes += file.getSize();
            if (totalBytes > MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("Combined upload size must be 30 MB or smaller.");
            }
            String filename = file.getOriginalFilename() == null ? "receipt" : file.getOriginalFilename();
            String lower = filename.toLowerCase(Locale.ROOT);
            boolean isPdf = lower.endsWith(".pdf");
            String matchedImgExt = IMAGE_EXTS.stream().filter(lower::endsWith).findFirst().orElse(null);
            if (!isPdf && matchedImgExt == null) {
                throw new IllegalArgumentException("Unsupported file '" + filename + "'. Upload PDF or image (.png, .jpg, .jpeg, .webp, .heic).");
            }
            filenames.add(filename);
            byte[] bytes;
            try {
                bytes = file.getBytes();
            } catch (IOException e) {
                throw new IllegalArgumentException("Could not read uploaded file '" + filename + "'.", e);
            }

            if (isPdf) {
                List<Map<String, Object>> pdfPages = extractPdfPages(bytes, password);
                for (Map<String, Object> p : pdfPages) {
                    pageCursor++;
                    p.put("pageNumber", pageCursor);
                    p.put("sourceFile", filename);
                    p.put("mediaType", "pdf");
                    pages.add(p);
                }
                mediaParts.add(new MediaPart("application/pdf", bytes, filename));
            } else {
                pageCursor++;
                String mime;
                byte[] normalizedBytes = bytes;
                if (".heic".equals(matchedImgExt) || ".heif".equals(matchedImgExt)) {
                    normalizedBytes = convertHeicToJpeg(bytes, filename);
                    mime = "image/jpeg";
                } else if (".png".equals(matchedImgExt)) {
                    mime = "image/png";
                } else if (".webp".equals(matchedImgExt)) {
                    mime = "image/webp";
                } else {
                    mime = "image/jpeg";
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("pageNumber", pageCursor);
                entry.put("sourceFile", filename);
                entry.put("mediaType", "image");
                entry.put("charCount", 0);
                entry.put("lineCount", 0);
                entry.put("likelyScanned", true);
                entry.put("text", "");
                pages.add(entry);
                mediaParts.add(new MediaPart(mime, normalizedBytes, filename));
            }
        }

        String displayName = filenames.size() == 1 ? filenames.get(0) : filenames.get(0) + " + " + (filenames.size() - 1) + " more";
        long scannedPageCount = pages.stream().filter(p -> Boolean.TRUE.equals(p.get("likelyScanned"))).count();
        String combinedText = buildCombinedText(pages);
        String promptPackage = buildExtractionPrompt(displayName, defaultOwnerName, combinedText);

        String effectiveGeminiKey = firstNonBlank(requestGeminiKey, configuredGeminiApiKey);
        boolean geminiConfigured = !effectiveGeminiKey.isBlank();

        String aiProviderUsed = null;
        String aiError = null;
        String rawAiJson = null;

        if (geminiConfigured) {
            try {
                rawAiJson = invokeGeminiMultimodal(effectiveGeminiKey, mediaParts, defaultOwnerName, displayName);
                aiProviderUsed = "gemini";
            } catch (Exception ex) {
                log.warn("Gemini gold receipt analysis failed: {}", ex.getMessage());
                aiError = "Gemini API call failed: " + ex.getMessage();
            }
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("filename", displayName);
        response.put("files", filenames);
        response.put("pageCount", pages.size());
        response.put("scannedPageCount", scannedPageCount);
        response.put("pages", pages);
        response.put("promptForExternalAi", promptPackage);
        response.put("geminiConfigured", geminiConfigured);
        response.put("openAiConfigured", false);
        response.put("aiProviderUsed", aiProviderUsed);
        if (aiError != null) response.put("aiError", aiError);

        if (rawAiJson != null) {
            try {
                JsonNode parsedPayload = extractJsonObject(rawAiJson);
                List<Map<String, Object>> candidateRows = jsonArrayToList(parsedPayload.get("rows"));
                List<Map<String, Object>> excluded = jsonArrayToList(parsedPayload.get("excludedOrReview"));
                AuditResult audit = auditRows(candidateRows, defaultOwnerName);
                response.put("rows", audit.normalizedRows());
                response.put("excludedOrReview", excluded);
                response.put("blockingErrors", audit.blockingErrors());
                response.put("warnings", audit.warnings());
                response.put("excelReady", !audit.normalizedRows().isEmpty() && audit.blockingErrors().isEmpty());
                response.put("rawAiJson", objectMapper.writeValueAsString(parsedPayload));
            } catch (Exception parseEx) {
                response.put("aiError", "AI returned unparseable JSON: " + parseEx.getMessage());
                response.put("rawAiJson", rawAiJson);
                response.put("rows", List.of());
                response.put("excelReady", false);
            }
        } else {
            response.put("rows", List.of());
            response.put("excludedOrReview", List.of());
            response.put("blockingErrors", List.of());
            response.put("warnings", buildNoAiWarnings(geminiConfigured, scannedPageCount));
            response.put("excelReady", false);
        }
        return response;
    }

    private record MediaPart(String mimeType, byte[] data, String filename) {}

    private byte[] convertHeicToJpeg(byte[] heicBytes, String filename) {
        java.nio.file.Path tmpDir = null;
        try {
            tmpDir = java.nio.file.Files.createTempDirectory("finvault-heic-");
            java.nio.file.Path inFile = tmpDir.resolve("input.heic");
            java.nio.file.Path outFile = tmpDir.resolve("output.jpg");
            java.nio.file.Files.write(inFile, heicBytes);
            ProcessBuilder pb = new ProcessBuilder("/usr/bin/sips", "-s", "format", "jpeg", inFile.toString(), "--out", outFile.toString());
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            proc.getInputStream().readAllBytes();
            int code = proc.waitFor();
            if (code != 0 || !java.nio.file.Files.exists(outFile)) {
                throw new IllegalArgumentException("Could not convert HEIC image '" + filename + "' to JPEG. Export as JPG/PNG or upload directly to Gemini/ChatGPT.");
            }
            return java.nio.file.Files.readAllBytes(outFile);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("HEIC conversion requires macOS 'sips'. Convert '" + filename + "' to JPG/PNG and retry.", e);
        } finally {
            if (tmpDir != null) {
                try (var stream = java.nio.file.Files.walk(tmpDir)) {
                    stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (IOException ignored) {}
                    });
                } catch (IOException ignored) {}
            }
        }
    }

    public AuditResult auditJsonPayload(String jsonPayload, String defaultOwnerName) {
        if (jsonPayload == null || jsonPayload.isBlank()) {
            throw new IllegalArgumentException("Paste the JSON extracted by Gemini, ChatGPT, or the analyzer.");
        }
        JsonNode root = extractJsonObject(jsonPayload);
        JsonNode arr = root.has("rows") && root.get("rows").isArray() ? root.get("rows")
                : root.has("holdings") && root.get("holdings").isArray() ? root.get("holdings") : null;
        if (arr == null || arr.isEmpty()) {
            throw new IllegalArgumentException("JSON must include a non-empty \"rows\" array.");
        }
        return auditRows(jsonArrayToList(arr), defaultOwnerName);
    }

    public byte[] buildValidatedExcelFromJson(String jsonPayload, String defaultOwnerName) throws IOException {
        JsonNode root = extractJsonObject(jsonPayload);
        JsonNode rowsNode = root.has("rows") && root.get("rows").isArray() ? root.get("rows") : root.get("holdings");
        List<Map<String, Object>> candidateRows = jsonArrayToList(rowsNode);
        List<Map<String, Object>> reviewRows = root.has("excludedOrReview") && root.get("excludedOrReview").isArray()
                ? jsonArrayToList(root.get("excludedOrReview")) : List.of();
        return buildValidatedExcel(candidateRows, reviewRows, defaultOwnerName);
    }

    public byte[] buildValidatedExcel(List<Map<String, Object>> candidateRows,
                                      List<Map<String, Object>> reviewRows,
                                      String defaultOwnerName) throws IOException {
        AuditResult audit = auditRows(candidateRows, defaultOwnerName);
        if (!audit.blockingErrors().isEmpty()) {
            throw new IllegalArgumentException("Zero-tolerance validation failed: " + String.join(" ", audit.blockingErrors()));
        }
        if (audit.normalizedRows().isEmpty()) {
            throw new IllegalArgumentException("At least one valid BUY or SELL gold row is required.");
        }
        byte[] workbookBytes = writeWorkbook(audit.normalizedRows(), reviewRows == null ? List.of() : reviewRows);
        List<GoldExcelService.ParsedGoldRow> parsed = goldExcelService.parseBytes(workbookBytes, "gold_ai_verified.xlsx");
        List<String> parseErrors = parsed.stream().filter(r -> !r.isValid()).map(GoldExcelService.ParsedGoldRow::error).toList();
        if (!parseErrors.isEmpty()) {
            throw new IllegalArgumentException("Generated workbook failed importer self-check: " + String.join(" ", parseErrors));
        }
        return workbookBytes;
    }

    public AuditResult auditRows(List<Map<String, Object>> rawRows, String defaultOwnerName) {
        List<Map<String, Object>> normalized = new ArrayList<>();
        List<String> blockingErrors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Set<String> seenIdentities = new HashSet<>();
        Map<String, BigDecimal> invoiceTotalsByGroup = new HashMap<>();
        if (rawRows == null) return new AuditResult(normalized, blockingErrors, warnings);

        int index = 0;
        for (Map<String, Object> raw : rawRows) {
            index++;
            int rowNum = index + 1;
            List<String> rowErrors = new ArrayList<>();

            String txnType = normalizeTransactionType(stringVal(raw, "transactionType", "BUY"), rowNum, rowErrors);
            String personName = firstNonBlank(stringVal(raw, "personName", ""), defaultOwnerName);
            if (personName.isBlank()) rowErrors.add("Row " + rowNum + ": Person Name is required.");

            LocalDate date = parseDateStrict(stringVal(raw, "purchaseDate", ""), rowNum, rowErrors);
            BigDecimal weight = positiveDecimal(raw.get("weightGrams"), 4, rowNum, "Weight (g)", rowErrors, true);
            BigDecimal rate = positiveDecimal(raw.get("pricePerGramInr"), 2, rowNum, "Price per gram (INR)", rowErrors, false);
            BigDecimal amount = positiveDecimal(raw.get("purchaseAmountInr"), 2, rowNum, "Purchase Amount (INR)", rowErrors, false);
            BigDecimal invoiceTotal = positiveDecimal(raw.get("invoiceTotalInr"), 2, rowNum, "Invoice Total (INR)", rowErrors, false);

            if (amount == null && weight != null && rate != null) {
                amount = rate.multiply(weight).setScale(2, RoundingMode.HALF_UP);
            }

            String arithmeticStatus = stringVal(raw, "receiptArithmeticStatus", "reconciled");
            if (!Set.of("reconciled", "variance-recorded").contains(arithmeticStatus)) arithmeticStatus = "reconciled";
            String arithmeticNote = stringVal(raw, "receiptArithmeticNote", "");
            boolean documentedRounding = "variance-recorded".equals(arithmeticStatus) && !arithmeticNote.isBlank();

            String basisSource = stringVal(raw, "purchaseAmountSource", "");
            Boolean basisCalculated = boolVal(raw.get("purchaseAmountCalculated"));
            if (amount != null) {
                if (basisSource.isBlank()) {
                    basisSource = (rate != null && weight != null) ? "verifiedRateTimesNetWeight"
                            : ("SELL".equals(txnType) ? "printedSaleValueInr" : "printedGoldValueInr");
                }
                if (!SUPPORTED_BASIS_SOURCES.contains(basisSource)) {
                    rowErrors.add("Row " + rowNum + ": Unsupported purchaseAmountSource '" + basisSource + "'.");
                }
                if (basisCalculated == null) basisCalculated = "verifiedRateTimesNetWeight".equals(basisSource);
                if (rate != null && weight != null) {
                    BigDecimal product = rate.multiply(weight).setScale(2, RoundingMode.HALF_UP);
                    BigDecimal diff = product.subtract(amount).abs();
                    BigDecimal tolerance = documentedRounding ? new BigDecimal("1.00") : new BigDecimal("0.01");
                    if (diff.compareTo(tolerance) > 0) {
                        rowErrors.add("Row " + rowNum + ": Weight (" + weight + "g) × Rate (₹" + rate
                                + ") = ₹" + product + " does not match Gold Basis ₹" + amount + " within ₹" + tolerance + ".");
                    } else if (diff.compareTo(new BigDecimal("0.01")) > 0) {
                        warnings.add("Row " + rowNum + ": Documented whole-rupee rounding variance of ₹" + diff + " (" + arithmeticNote + ").");
                    }
                } else if ("verifiedRateTimesNetWeight".equals(basisSource)) {
                    rowErrors.add("Row " + rowNum + ": Rate per gram is required when purchaseAmountSource=verifiedRateTimesNetWeight.");
                }
            } else if (invoiceTotal == null) {
                rowErrors.add("Row " + rowNum + ": Provide either gold-only Purchase/Sale Amount or exact Invoice Total.");
            } else {
                warnings.add("Row " + rowNum + ": No gold-only basis supplied; profit/loss will stay unavailable.");
            }

            String rawPurity = stringVal(raw, "purity", "");
            String purity = normalizePurity(rawPurity);
            if (!VALID_PURITIES.contains(purity)) {
                rowErrors.add("Row " + rowNum + ": Unsupported or missing purity '" + rawPurity + "'.");
            }
            String goldType = stringVal(raw, "goldType", "");
            if (goldType.isBlank()) rowErrors.add("Row " + rowNum + ": Gold Type is required.");
            String itemDescription = stringVal(raw, "itemDescription", "");
            if (itemDescription.isBlank()) rowErrors.add("Row " + rowNum + ": Item Description is required.");
            String receiptNumber = stringVal(raw, "receiptNumber", "");
            if (receiptNumber.isBlank()) rowErrors.add("Row " + rowNum + ": Receipt Number is required.");

            Integer sourcePage = intVal(raw.get("sourcePageNumber"), 1);
            Integer sourceLine = intVal(raw.get("sourceLineNumber"), index);
            if (sourcePage < 1 || sourceLine < 1) {
                rowErrors.add("Row " + rowNum + ": Source Page and Source Line must be positive integers.");
            }

            BigDecimal grossWeight = positiveDecimal(raw.get("grossWeightGrams"), 4, rowNum, "Gross Weight (g)", rowErrors, false);
            if (grossWeight != null && weight != null && grossWeight.compareTo(weight) < 0) {
                rowErrors.add("Row " + rowNum + ": Gross Weight cannot be less than net Weight.");
            }

            BigDecimal makingCharges = nonNegativeDecimal(raw.get("makingChargesInr"), 2, rowNum, "Making Charges (INR)", rowErrors);
            BigDecimal gstAmount = nonNegativeDecimal(raw.get("gstAmountInr"), 2, rowNum, "GST Amount (INR)", rowErrors);
            BigDecimal cgst = nonNegativeDecimal(raw.get("cgstAmountInr"), 2, rowNum, "CGST Amount (INR)", rowErrors);
            BigDecimal sgst = nonNegativeDecimal(raw.get("sgstAmountInr"), 2, rowNum, "SGST Amount (INR)", rowErrors);
            BigDecimal igst = nonNegativeDecimal(raw.get("igstAmountInr"), 2, rowNum, "IGST Amount (INR)", rowErrors);
            if (gstAmount != null && (cgst != null || sgst != null || igst != null)) {
                BigDecimal split = zeroIfNull(cgst).add(zeroIfNull(sgst)).add(zeroIfNull(igst));
                if (gstAmount.subtract(split).abs().compareTo(new BigDecimal("0.01")) > 0) {
                    rowErrors.add("Row " + rowNum + ": GST Amount ₹" + gstAmount + " does not match CGST+SGST+IGST ₹" + split + ".");
                }
            }

            String identity = receiptNumber.toUpperCase(Locale.ROOT) + "|" + sourcePage + "|" + sourceLine;
            if (!receiptNumber.isBlank() && !seenIdentities.add(identity)) {
                rowErrors.add("Row " + rowNum + ": Duplicate receipt/page/line identity (" + identity + ").");
            }
            if (date != null && !receiptNumber.isBlank() && invoiceTotal != null) {
                String invGroup = date + "|" + stringVal(raw, "sellerGstin", "") + "|" + receiptNumber.toUpperCase(Locale.ROOT);
                BigDecimal existingInvTotal = invoiceTotalsByGroup.putIfAbsent(invGroup, invoiceTotal);
                if (existingInvTotal != null && existingInvTotal.compareTo(invoiceTotal) != 0) {
                    rowErrors.add("Row " + rowNum + ": Conflicting Invoice Total values for receipt " + receiptNumber + ".");
                }
            }

            if ("variance-recorded".equals(arithmeticStatus) && arithmeticNote.isBlank()) {
                rowErrors.add("Row " + rowNum + ": receiptArithmeticNote is required when receiptArithmeticStatus=variance-recorded.");
            }

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("rowNumber", rowNum);
            out.put("transactionType", txnType);
            out.put("personName", personName);
            out.put("purchaseDate", date != null ? date.toString() : stringVal(raw, "purchaseDate", ""));
            out.put("weightGrams", weight);
            out.put("pricePerGramInr", rate);
            out.put("purchaseAmountInr", amount);
            out.put("purchaseAmountSource", basisSource.isBlank() ? null : basisSource);
            out.put("purchaseAmountCalculated", basisCalculated);
            out.put("purchaseLocation", stringVal(raw, "purchaseLocation", ""));
            out.put("purity", purity.isBlank() ? rawPurity : purity);
            out.put("purityAsPrinted", stringVal(raw, "purityAsPrinted", rawPurity));
            out.put("goldType", goldType);
            out.put("itemDescription", itemDescription);
            out.put("receiptNumber", receiptNumber);
            out.put("sellerGstin", stringVal(raw, "sellerGstin", ""));
            out.put("grossWeightGrams", grossWeight);
            out.put("makingChargesInr", makingCharges);
            out.put("gstAmountInr", gstAmount);
            out.put("taxableAmountInr", nonNegativeDecimal(raw.get("taxableAmountInr"), 2, rowNum, "Taxable Amount (INR)", rowErrors));
            out.put("cgstAmountInr", cgst);
            out.put("sgstAmountInr", sgst);
            out.put("igstAmountInr", igst);
            out.put("discountAmountInr", nonNegativeDecimal(raw.get("discountAmountInr"), 2, rowNum, "Discount Amount (INR)", rowErrors));
            out.put("otherChargesInr", nonNegativeDecimal(raw.get("otherChargesInr"), 2, rowNum, "Other Charges (INR)", rowErrors));
            out.put("valueAdditionInr", nonNegativeDecimal(raw.get("valueAdditionInr"), 2, rowNum, "Value Addition (INR)", rowErrors));
            out.put("invoiceTotalInr", invoiceTotal);
            out.put("amountPaidInr", nonNegativeDecimal(raw.get("amountPaidInr"), 2, rowNum, "Amount Paid (INR)", rowErrors));
            out.put("exchangeCreditInr", nonNegativeDecimal(raw.get("exchangeCreditInr"), 2, rowNum, "Exchange Credit (INR)", rowErrors));
            out.put("hsnCode", stringVal(raw, "hsnCode", ""));
            out.put("quantity", intVal(raw.get("quantity"), 1));
            out.put("paymentMethod", stringVal(raw, "paymentMethod", ""));
            out.put("sellerAddress", stringVal(raw, "sellerAddress", ""));
            out.put("customerDetails", stringVal(raw, "customerDetails", ""));
            out.put("sourcePageNumber", sourcePage);
            out.put("sourceLineNumber", sourceLine);
            out.put("receiptArithmeticStatus", arithmeticStatus);
            out.put("receiptArithmeticNote", arithmeticNote);
            out.put("notes", stringVal(raw, "notes", ""));
            out.put("auditErrors", rowErrors);
            out.put("auditStatus", rowErrors.isEmpty() ? "reconciled" : "error");
            normalized.add(out);
            blockingErrors.addAll(rowErrors);
        }
        return new AuditResult(normalized, blockingErrors, warnings);
    }

    private byte[] writeWorkbook(List<Map<String, Object>> rows, List<Map<String, Object>> reviewRows) throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Gold Holdings");
            String[] headers = {
                    "Person Name", "Purchase Date (YYYY-MM-DD)", "Weight (g)", "Price per gram (INR)",
                    "Purchase Amount (INR)", "Purchase Location", "Purity", "Notes", "Gold Type", "Item Description",
                    "Receipt Number", "Seller GSTIN", "Gross Weight (g)", "Making Charges (INR)", "GST Amount (INR)",
                    "Invoice Total (INR)", "Source Page", "Source Line", "Discount Amount (INR)",
                    "Taxable Amount (INR)", "CGST Amount (INR)", "SGST Amount (INR)", "IGST Amount (INR)",
                    "Other Charges (INR)", "Amount Paid (INR)", "Exchange Credit (INR)", "HSN/SAC", "Quantity",
                    "Purity as Printed", "Payment Method", "Seller Address", "Customer Details", "Receipt Details JSON",
                    "Transaction Type"
            };
            CellStyle headerStyle = workbook.createCellStyle();
            var headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);
            CellStyle dateStyle = workbook.createCellStyle();
            dateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));

            Row headerRow = sheet.createRow(0);
            for (int c = 0; c < headers.length; c++) {
                Cell cell = headerRow.createCell(c);
                cell.setCellValue(headers[c]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(c, 22 * 256);
            }
            int r = 1;
            for (Map<String, Object> item : rows) {
                Row row = sheet.createRow(r++);
                setText(row, 0, item.get("personName"));
                LocalDate d = LocalDate.parse(String.valueOf(item.get("purchaseDate")));
                Cell dateCell = row.createCell(1);
                dateCell.setCellValue(java.sql.Date.valueOf(d));
                dateCell.setCellStyle(dateStyle);
                setNumber(row, 2, item.get("weightGrams"));
                setNumber(row, 3, item.get("pricePerGramInr"));
                setNumber(row, 4, item.get("purchaseAmountInr"));
                setText(row, 5, item.get("purchaseLocation"));
                setText(row, 6, item.get("purity"));
                setText(row, 7, item.get("notes"));
                setText(row, 8, item.get("goldType"));
                setText(row, 9, item.get("itemDescription"));
                setText(row, 10, item.get("receiptNumber"));
                setText(row, 11, item.get("sellerGstin"));
                setNumber(row, 12, item.get("grossWeightGrams"));
                setNumber(row, 13, item.get("makingChargesInr"));
                setNumber(row, 14, item.get("gstAmountInr"));
                setNumber(row, 15, item.get("invoiceTotalInr"));
                setInt(row, 16, item.get("sourcePageNumber"));
                setInt(row, 17, item.get("sourceLineNumber"));
                setNumber(row, 18, item.get("discountAmountInr"));
                setNumber(row, 19, item.get("taxableAmountInr"));
                setNumber(row, 20, item.get("cgstAmountInr"));
                setNumber(row, 21, item.get("sgstAmountInr"));
                setNumber(row, 22, item.get("igstAmountInr"));
                setNumber(row, 23, item.get("otherChargesInr"));
                setNumber(row, 24, item.get("amountPaidInr"));
                setNumber(row, 25, item.get("exchangeCreditInr"));
                setText(row, 26, item.get("hsnCode"));
                setInt(row, 27, item.get("quantity"));
                setText(row, 28, item.get("purityAsPrinted"));
                setText(row, 29, item.get("paymentMethod"));
                setText(row, 30, item.get("sellerAddress"));
                setText(row, 31, item.get("customerDetails"));
                setText(row, 32, buildReceiptDetailsJson(item));
                setText(row, 33, item.get("transactionType"));
            }
            sheet.createFreezePane(0, 1);

            if (!reviewRows.isEmpty()) {
                Sheet reviewSheet = workbook.createSheet("Review");
                Row rHeader = reviewSheet.createRow(0);
                rHeader.createCell(0).setCellValue("Page / Item");
                rHeader.createCell(1).setCellValue("Reason");
                int idx = 1;
                for (Map<String, Object> rev : reviewRows) {
                    Row rr = reviewSheet.createRow(idx++);
                    rr.createCell(0).setCellValue(String.valueOf(rev.getOrDefault("item", rev.getOrDefault("page", idx - 1))));
                    String reason = rev.get("reason") != null ? String.valueOf(rev.get("reason")) : toJsonSafe(rev);
                    rr.createCell(1).setCellValue(reason);
                }
            }
            workbook.write(output);
            return output.toByteArray();
        }
    }

    private String buildReceiptDetailsJson(Map<String, Object> item) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("transactionType", item.get("transactionType"));
        details.put("sellerName", item.get("purchaseLocation"));
        details.put("sellerAddress", item.get("sellerAddress"));
        details.put("customerName", item.get("personName"));
        details.put("receiptNumber", item.get("receiptNumber"));
        details.put("goldType", item.get("goldType"));
        details.put("itemDescription", item.get("itemDescription"));
        details.put("hsnCode", item.get("hsnCode"));
        details.put("purityAsPrinted", item.get("purityAsPrinted"));
        details.put("netWeightGrams", item.get("weightGrams"));
        details.put("grossWeightGrams", item.get("grossWeightGrams"));
        if (item.get("pricePerGramInr") != null) details.put("purchaseRatePerGramInr", item.get("pricePerGramInr"));
        if (item.get("purchaseAmountInr") != null) {
            details.put("goldValueInr", item.get("purchaseAmountInr"));
            details.put("goldOnlyPurchaseBasisInr", item.get("purchaseAmountInr"));
            details.put("purchaseAmountInr", item.get("purchaseAmountInr"));
            details.put("purchaseAmountSource", item.get("purchaseAmountSource"));
            details.put("purchaseAmountCalculated", item.get("purchaseAmountCalculated"));
            details.put("sourceVisualReviewed", true);
            details.put("receiptArithmeticReviewed", true);
            details.put("receiptArithmeticStatus", item.get("receiptArithmeticStatus"));
            if (item.get("receiptArithmeticNote") != null && !String.valueOf(item.get("receiptArithmeticNote")).isBlank()) {
                details.put("receiptArithmeticNote", item.get("receiptArithmeticNote"));
            }
        }
        if (item.get("valueAdditionInr") != null) details.put("valueAdditionInr", item.get("valueAdditionInr"));
        if (item.get("makingChargesInr") != null) details.put("makingChargesInr", item.get("makingChargesInr"));
        if (item.get("discountAmountInr") != null) details.put("discountAmountInr", item.get("discountAmountInr"));
        if (item.get("otherChargesInr") != null) details.put("otherChargesInr", item.get("otherChargesInr"));
        if (item.get("taxableAmountInr") != null) details.put("taxableAmountInr", item.get("taxableAmountInr"));
        if (item.get("cgstAmountInr") != null) details.put("cgstAmountInr", item.get("cgstAmountInr"));
        if (item.get("sgstAmountInr") != null) details.put("sgstAmountInr", item.get("sgstAmountInr"));
        if (item.get("igstAmountInr") != null) details.put("igstAmountInr", item.get("igstAmountInr"));
        if (item.get("gstAmountInr") != null) details.put("gstAmountInr", item.get("gstAmountInr"));
        if (item.get("invoiceTotalInr") != null) details.put("invoiceTotalInr", item.get("invoiceTotalInr"));
        if (item.get("exchangeCreditInr") != null) details.put("exchangeCreditInr", item.get("exchangeCreditInr"));
        if (item.get("amountPaidInr") != null) details.put("amountPaidInr", item.get("amountPaidInr"));
        if (item.get("sellerGstin") != null && !String.valueOf(item.get("sellerGstin")).isBlank()) details.put("sellerGstin", item.get("sellerGstin"));
        if (item.get("paymentMethod") != null && !String.valueOf(item.get("paymentMethod")).isBlank()) details.put("paymentMethod", item.get("paymentMethod"));
        if (item.get("quantity") != null) details.put("quantity", item.get("quantity"));
        details.put("sourcePageNumber", item.get("sourcePageNumber"));
        details.put("sourceLineNumber", item.get("sourceLineNumber"));
        details.values().removeIf(Objects::isNull);
        return toJsonSafe(details);
    }

    private String toJsonSafe(Object obj) {
        try { return objectMapper.writeValueAsString(obj); } catch (Exception e) { return "{}"; }
    }

    private List<Map<String, Object>> extractPdfPages(byte[] pdfBytes, String password) {
        try (PDDocument doc = (password == null || password.isBlank())
                ? Loader.loadPDF(pdfBytes)
                : Loader.loadPDF(pdfBytes, password)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            int total = doc.getNumberOfPages();
            List<Map<String, Object>> pages = new ArrayList<>();
            for (int page = 1; page <= total; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = stripper.getText(doc);
                String trimmed = text == null ? "" : text.trim();
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("pageNumber", page);
                entry.put("charCount", trimmed.length());
                entry.put("lineCount", trimmed.isEmpty() ? 0 : trimmed.split("\\R").length);
                entry.put("likelyScanned", trimmed.length() < 40);
                entry.put("text", trimmed);
                pages.add(entry);
            }
            return pages;
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read PDF (check if password-protected or corrupted): " + e.getMessage(), e);
        }
    }

    private String buildCombinedText(List<Map<String, Object>> pages) {
        StringBuilder sb = new StringBuilder();
        for (Map<String, Object> p : pages) {
            String text = String.valueOf(p.get("text"));
            if (!text.isBlank()) sb.append("\n--- PDF PAGE ").append(p.get("pageNumber")).append(" ---\n").append(text);
        }
        return sb.toString().trim();
    }

    private String buildExtractionPrompt(String filename, String defaultOwnerName, String extractedText) {
        String geminiGuide = goldSkillService.readSkillText("GEMINI_GEM_INSTRUCTIONS.md");
        StringBuilder sb = new StringBuilder();
        sb.append("Analyze the attached/provided gold receipt PDF or image(s) (`").append(filename).append("`).\n");
        if (defaultOwnerName != null && !defaultOwnerName.isBlank()) {
            sb.append("Default Person Name when buyer/owner name is present on account: ").append(defaultOwnerName.trim()).append(".\n");
        }
        sb.append("Follow these exact zero-tolerance extraction rules and return ONLY valid JSON with keys `rows` and `excludedOrReview`:\n\n");
        sb.append(geminiGuide);
        if (!extractedText.isBlank()) {
            sb.append("\n\n=== EXTRACTED PDF PAGE TEXT (CROSS-CHECK VISUALLY AGAINST PDF/IMAGE) ===\n");
            sb.append(extractedText.length() > 24000 ? extractedText.substring(0, 24000) + "\n...[truncated]..." : extractedText);
        }
        return sb.toString();
    }

    private String invokeGeminiMultimodal(String apiKey, List<MediaPart> mediaParts, String defaultOwnerName, String displayName) throws Exception {
        String model = geminiModel == null || geminiModel.isBlank() ? "gemini-2.5-flash" : geminiModel.trim();
        String endpoint = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent?key=" + apiKey.trim();

        ObjectNode payload = objectMapper.createObjectNode();
        ArrayNode contents = payload.putArray("contents");
        ObjectNode userMsg = contents.addObject();
        ArrayNode parts = userMsg.putArray("parts");
        parts.addObject().put("text", buildExtractionPrompt(displayName, defaultOwnerName, ""));
        for (MediaPart media : mediaParts) {
            ObjectNode inlineData = parts.addObject().putObject("inlineData");
            inlineData.put("mimeType", media.mimeType());
            inlineData.put("data", Base64.getEncoder().encodeToString(media.data()));
        }
        ObjectNode genConfig = payload.putObject("generationConfig");
        genConfig.put("temperature", 0.0);
        genConfig.put("responseMimeType", "application/json");

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(180))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("HTTP " + resp.statusCode() + " from Gemini API");
        }
        JsonNode root = objectMapper.readTree(resp.body());
        return root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asText();
    }

    private JsonNode extractJsonObject(String text) {
        String cleaned = text.trim();
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start >= 0 && end > start) cleaned = cleaned.substring(start, end + 1);
        try {
            JsonNode node = objectMapper.readTree(cleaned);
            if (!node.isObject()) throw new IllegalArgumentException("Expected a JSON object.");
            return node;
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid JSON payload: " + e.getMessage(), e);
        }
    }

    private List<Map<String, Object>> jsonArrayToList(JsonNode arr) {
        List<Map<String, Object>> list = new ArrayList<>();
        if (arr == null || !arr.isArray()) return list;
        for (JsonNode el : arr) {
            if (el != null && el.isObject()) {
                list.add(objectMapper.convertValue(el, MAP_TYPE));
            }
        }
        return list;
    }

    private List<String> buildNoAiWarnings(boolean geminiConfigured, long scannedPageCount) {
        List<String> w = new ArrayList<>();
        if (!geminiConfigured) {
            w.add("No Gemini API key is configured. Add a Gemini API key above for automatic 1-click PDF/Image extraction, OR copy the ready prompt into Gemini/ChatGPT and paste the returned JSON in the next tab to build & import the validated Excel file.");
        }
        if (scannedPageCount > 0) {
            w.add(scannedPageCount + " page(s)/image(s) are scanned or photo-only (no embedded text layer). Use a Gemini API key above or upload the PDF/images directly to Gemini Gem / ChatGPT Custom GPT with our downloaded skill so vision verifies every digit accurately.");
        }
        return w;
    }

    private String normalizeTransactionType(String raw, int rowNum, List<String> errors) {
        if (raw == null || raw.isBlank()) return "BUY";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "BUY", "PURCHASE", "ACQUIRE" -> "BUY";
            case "SELL", "SALE", "REDEEM", "REDEMPTION", "BUYBACK" -> "SELL";
            default -> {
                errors.add("Row " + rowNum + ": Transaction Type must be BUY or SELL.");
                yield upper;
            }
        };
    }

    private String normalizePurity(String raw) {
        String normalized = raw == null ? "" : raw.toUpperCase(Locale.ROOT).replace("KARATS", "K").replace("KARAT", "K").replace("KT", "K").replaceAll("\\s+", "");
        if (normalized.contains("995")) return "24K995";
        Matcher karat = KARAT_PATTERN.matcher(normalized);
        if (karat.find()) return karat.group(1) + "K";
        String fineness = normalized.replaceAll("[^0-9]", "");
        return switch (fineness) {
            case "999", "9999" -> "24K";
            case "9950" -> "24K995";
            case "916", "917" -> "22K";
            case "875" -> "21K";
            case "833" -> "20K";
            case "750" -> "18K";
            case "667" -> "16K";
            case "585", "583" -> "14K";
            case "417" -> "10K";
            default -> "";
        };
    }

    private LocalDate parseDateStrict(String raw, int rowNum, List<String> errors) {
        if (raw == null || raw.isBlank()) {
            errors.add("Row " + rowNum + ": Purchase Date is required.");
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(raw.trim());
            if (d.isAfter(LocalDate.now())) errors.add("Row " + rowNum + ": Purchase Date cannot be in the future.");
            return d;
        } catch (Exception e) {
            errors.add("Row " + rowNum + ": Purchase Date must use YYYY-MM-DD.");
            return null;
        }
    }

    private BigDecimal positiveDecimal(Object raw, int scale, int rowNum, String label, List<String> errors, boolean required) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            if (required) errors.add("Row " + rowNum + ": " + label + " is required.");
            return null;
        }
        try {
            String cleaned = String.valueOf(raw).trim().replaceAll("(?i)INR", "").replace("₹", "").replace(",", "").replaceAll("\\s+", "");
            BigDecimal v = new BigDecimal(cleaned);
            if (v.compareTo(BigDecimal.ZERO) <= 0) {
                errors.add("Row " + rowNum + ": " + label + " must be positive.");
                return null;
            }
            return v.setScale(scale, RoundingMode.HALF_UP);
        } catch (Exception e) {
            errors.add("Row " + rowNum + ": " + label + " must be a valid number.");
            return null;
        }
    }

    private BigDecimal nonNegativeDecimal(Object raw, int scale, int rowNum, String label, List<String> errors) {
        if (raw == null || String.valueOf(raw).isBlank()) return null;
        try {
            String cleaned = String.valueOf(raw).trim().replaceAll("(?i)INR", "").replace("₹", "").replace(",", "").replaceAll("\\s+", "");
            BigDecimal v = new BigDecimal(cleaned);
            if (v.compareTo(BigDecimal.ZERO) < 0) {
                errors.add("Row " + rowNum + ": " + label + " cannot be negative.");
                return null;
            }
            return v.setScale(scale, RoundingMode.HALF_UP);
        } catch (Exception e) {
            errors.add("Row " + rowNum + ": " + label + " must be a valid number.");
            return null;
        }
    }

    private BigDecimal zeroIfNull(BigDecimal b) { return b == null ? BigDecimal.ZERO : b; }
    private String stringVal(Map<String, Object> m, String key, String fallback) {
        Object v = m.get(key);
        if (v == null) return fallback;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? fallback : s;
    }
    private Integer intVal(Object raw, int fallback) {
        if (raw == null || String.valueOf(raw).isBlank()) return fallback;
        try { return new BigDecimal(String.valueOf(raw).trim()).intValueExact(); } catch (Exception e) { return fallback; }
    }
    private Boolean boolVal(Object raw) {
        if (raw == null) return null;
        if (raw instanceof Boolean b) return b;
        if ("true".equalsIgnoreCase(String.valueOf(raw))) return true;
        if ("false".equalsIgnoreCase(String.valueOf(raw))) return false;
        return null;
    }
    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        return b == null ? "" : b.trim();
    }
    private void setText(Row row, int col, Object value) {
        if (value == null) return;
        String s = String.valueOf(value).trim();
        if (!s.isEmpty()) row.createCell(col).setCellValue(s);
    }
    private void setNumber(Row row, int col, Object value) {
        if (value instanceof BigDecimal b) row.createCell(col).setCellValue(b.doubleValue());
        else if (value instanceof Number n) row.createCell(col).setCellValue(n.doubleValue());
    }
    private void setInt(Row row, int col, Object value) {
        if (value instanceof Number n) row.createCell(col).setCellValue(n.intValue());
    }
}
