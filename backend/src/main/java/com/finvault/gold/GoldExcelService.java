package com.finvault.gold;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

@Service
public class GoldExcelService {
    private static final long MAX_WORKBOOK_SIZE_BYTES = 10L * 1024 * 1024;
    private static final long MAX_XLSX_UNPACKED_BYTES = 64L * 1024 * 1024;
    private static final int MAX_IMPORT_ROWS = 5000;
    private static final Set<String> VALID_PURITIES = Set.of("24K", "24K995", "22K", "21K", "20K", "18K", "16K", "14K", "10K", "9K");
    private static final Pattern KARAT_PATTERN = Pattern.compile("(?<!\\d)(24|22|21|20|18|16|14|10|9)(?:K)?(?!\\d)");
    private static final DateTimeFormatter[] TEXT_DATE_FORMATS = new DateTimeFormatter[]{
            DateTimeFormatter.ISO_LOCAL_DATE,
            DateTimeFormatter.ofPattern("uuuu/M/d"),
            DateTimeFormatter.ofPattern("d/M/uuuu"),
            DateTimeFormatter.ofPattern("d-M-uuuu"),
            DateTimeFormatter.ofPattern("d.M.uuuu"),
            DateTimeFormatter.ofPattern("d/M/uu"),
            DateTimeFormatter.ofPattern("d-M-uu"),
            DateTimeFormatter.ofPattern("d-MMM-uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d-MMM-uu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMM d, uuuu", Locale.ENGLISH)
    };
    private static final Pattern DATE_TYPED_CELL_PATTERN = Pattern.compile("(?s)(<((?:[A-Za-z_][\\w.-]*:)?)c\\b[^>]*?)\\s+t=(['\"])d\\3([^>]*>)(.*?)</\\2c>");
    private static final Pattern EMPTY_DATE_TYPED_CELL_PATTERN = Pattern.compile("(<(?:[A-Za-z_][\\w.-]*:)?c\\b[^>]*?)\\s+t=(['\"])d\\2([^>]*/>)");
    private static final Pattern XML_CELL_VALUE_PATTERN = Pattern.compile("(?s)<((?:[A-Za-z_][\\w.-]*:)?)v>(.*?)</\\1v>");
    private static final BigDecimal MAX_MONEY_AMOUNT = new BigDecimal("999999999999.99");

    private final ObjectMapper objectMapper;

    public GoldExcelService(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public record ParsedGoldRow(int rowNumber, GoldRequest request, String error) {
        public boolean isValid() {
            return request != null;
        }
    }

    public byte[] createTemplate() throws IOException {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Gold Holdings");
            Row header = sheet.createRow(0);
            String[] headers = {
                    "Person Name", "Purchase Date (YYYY-MM-DD)", "Weight (g)", "Price per gram (INR)",
                    "Purchase Amount (INR)", "Purchase Location", "Purity", "Notes", "Gold Type", "Item Description",
                    "Receipt Number", "Seller GSTIN", "Gross Weight (g)", "Making Charges (INR)", "GST Amount (INR)",
                    "Invoice Total (INR)", "Source Page", "Source Line", "Discount Amount (INR)",
                    "Taxable Amount (INR)", "CGST Amount (INR)", "SGST Amount (INR)", "IGST Amount (INR)",
                    "Other Charges (INR)", "Amount Paid (INR)", "Exchange Credit (INR)", "HSN/SAC", "Quantity",
                    "Purity as Printed", "Payment Method", "Seller Address", "Customer Details", "Receipt Details JSON", "Transaction Type"
            };

            var headerStyle = workbook.createCellStyle();
            var headerFont = workbook.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);
            for (int column = 0; column < headers.length; column++) {
                Cell cell = header.createCell(column);
                cell.setCellValue(headers[column]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(column, column == 0 || column > 4 ? 24 * 256 : 22 * 256);
            }
            var purchaseDateStyle = workbook.createCellStyle();
            purchaseDateStyle.setDataFormat(workbook.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
            sheet.setDefaultColumnStyle(1, purchaseDateStyle);
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, 0, 0, headers.length - 1));

            Sheet instructions = workbook.createSheet("Instructions");
            instructions.createRow(0).createCell(0).setCellValue("Use one row per distinct gold line item. Repeat invoice-level fields on each gold line from the same receipt.");
            instructions.createRow(1).createCell(0).setCellValue("Required: Person Name, Purchase Date, net Weight (g), Purity, Gold Type, Item Description, Receipt Number, Source Page, Source Line, and either a verified gold-only Purchase Amount or exact Invoice Total. Invoice Total is never used as the gold purchase basis; if Purchase Amount is blank, profit/loss stays unavailable.");
            instructions.createRow(2).createCell(0).setCellValue("A populated Purchase Amount must be the gold-only basis, supported by Receipt Details JSON fields goldOnlyPurchaseBasisInr, purchaseAmountSource, and purchaseAmountCalculated. Also set sourceVisualReviewed=true, receiptArithmeticReviewed=true, receiptArithmeticStatus=reconciled or variance-recorded, and a receiptArithmeticNote for every variance. The basis must match the sheet value and net weight x historical rate to the nearest paise. Keep making, stones, discounts, GST, advances, exchange credits, and invoice totals separate.");
            instructions.createRow(3).createCell(0).setCellValue("When receipt GST is absent, calculate standard 3% only when the receipt supports the applicable taxable basis; state that calculation in Notes and Receipt Details JSON. Never allocate invoice totals to the gold basis.");
            instructions.createRow(4).createCell(0).setCellValue("Record making charges exactly as printed, including an explicit zero. If the receipt has no making-charge field, leave it blank and explain that it was not stated. Keep value addition in Other Charges and label it as value addition in Receipt Details JSON.");
            instructions.createRow(5).createCell(0).setCellValue("Gold Type can be Jewellery, Coin, Bar, Vedhani, or the exact supported receipt term.");
            instructions.createRow(6).createCell(0).setCellValue("Fill all known receipt fields. Put other useful invoice details in Receipt Details JSON as a JSON object. Never guess unreadable or absent values. Preserve provider-reported gold weights to four decimal places.");
            instructions.createRow(7).createCell(0).setCellValue("For 99.50% gold use Purity 24K995 so the tracker uses the provider's specific 24K 995 rate. For 24K/999 use 24K.");
            instructions.createRow(8).createCell(0).setCellValue("Receipt Number + Source Page + Source Line uniquely identify a gold line. Repeated imports update that holding; duplicate lines within one workbook are rejected.");
            instructions.createRow(9).createCell(0).setCellValue("Enter Purchase Date as an Excel date or ISO date text YYYY-MM-DD. Dates cannot be in the future. Recognized source purities: 24K, 24K995, 22K, 21K, 20K, 18K, 16K, 14K, 10K, and 9K.");
            instructions.createRow(10).createCell(0).setCellValue("Transaction Type supports BUY (default) and SELL. For SELL rows, enter the sold net Weight (g), gold sale rate per gram, and gold-only sale proceeds in Purchase Amount (INR).");
            instructions.setColumnWidth(0, 110 * 256);

            workbook.write(output);
            return output.toByteArray();
        }
    }

    public List<ParsedGoldRow> parse(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Choose a non-empty Excel workbook.");
        }
        if (file.getSize() > MAX_WORKBOOK_SIZE_BYTES) {
            throw new IllegalArgumentException("Excel workbook must be 10 MB or smaller.");
        }
        try {
            return parseBytes(file.getBytes(), file.getOriginalFilename());
        } catch (IOException e) {
            throw new IllegalArgumentException("Could not read the Excel workbook.", e);
        }
    }

    public List<ParsedGoldRow> parseBytes(byte[] bytes, String filename) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("Choose a non-empty Excel workbook.");
        }
        if (bytes.length > MAX_WORKBOOK_SIZE_BYTES) {
            throw new IllegalArgumentException("Excel workbook must be 10 MB or smaller.");
        }
        if (filename == null || !(filename.toLowerCase(Locale.ROOT).endsWith(".xlsx") || filename.toLowerCase(Locale.ROOT).endsWith(".xls"))) {
            throw new IllegalArgumentException("Upload an .xlsx or .xls workbook.");
        }

        try (Workbook workbook = WorkbookFactory.create(new ByteArrayInputStream(normalizeXlsxDateCellTypes(bytes, filename)))) {
            if (workbook.getNumberOfSheets() == 0) {
                throw new IllegalArgumentException("The workbook has no sheets.");
            }
            DataFormatter formatter = new DataFormatter(Locale.US);
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            Sheet sheet = workbook.getSheetAt(0);
            int headerRowIndex = findHeaderRowIndex(sheet, formatter, evaluator);
            if (headerRowIndex < 0) {
                Sheet named = findHoldingsSheet(workbook);
                if (named != null) {
                    sheet = named;
                    headerRowIndex = findHeaderRowIndex(sheet, formatter, evaluator);
                }
            }
            if (headerRowIndex < 0) {
                throw new IllegalArgumentException("The first sheet is empty.");
            }

            Map<String, Integer> columns = readHeaders(sheet.getRow(headerRowIndex), formatter, evaluator);
            if (!hasAllRequiredHeaders(columns) && workbook.getNumberOfSheets() > 1) {
                Sheet named = findHoldingsSheet(workbook);
                if (named != null && named != sheet) {
                    int candidateHeaderIdx = findHeaderRowIndex(named, formatter, evaluator);
                    if (candidateHeaderIdx >= 0) {
                        Map<String, Integer> candidateCols = readHeaders(named.getRow(candidateHeaderIdx), formatter, evaluator);
                        if (hasAllRequiredHeaders(candidateCols)) {
                            sheet = named;
                            headerRowIndex = candidateHeaderIdx;
                            columns = candidateCols;
                        }
                    }
                }
            }
            validateHeaders(columns);

            List<ParsedGoldRow> rows = new ArrayList<>();
            int lastRow = sheet.getLastRowNum();
            if (lastRow - headerRowIndex > MAX_IMPORT_ROWS) {
                throw new IllegalArgumentException("A workbook can contain at most " + MAX_IMPORT_ROWS + " data rows.");
            }
            for (int rowIndex = headerRowIndex + 1; rowIndex <= lastRow; rowIndex++) {
                Row row = sheet.getRow(rowIndex);
                if (isBlank(row, formatter, evaluator)) continue;
                int displayedRow = rowIndex + 1;
                try {
                    rows.add(new ParsedGoldRow(displayedRow, parseRow(row, displayedRow, columns, formatter, evaluator), null));
                } catch (IllegalArgumentException e) {
                    rows.add(new ParsedGoldRow(displayedRow, null, e.getMessage()));
                }
            }
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("No data rows were found below the header.");
            }
            return rows;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Could not read the Excel workbook. Please use the provided template and check that the file is not damaged.", e);
        }
    }

    private Sheet findHoldingsSheet(Workbook workbook) {
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            String name = workbook.getSheetName(i);
            if (name != null && name.trim().equalsIgnoreCase("Gold Holdings")) {
                return workbook.getSheetAt(i);
            }
        }
        return null;
    }

    private int findHeaderRowIndex(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (sheet == null) return -1;
        int first = Math.max(sheet.getFirstRowNum(), 0);
        int limit = Math.min(sheet.getLastRowNum(), first + 4);
        for (int r = first; r <= limit; r++) {
            Row row = sheet.getRow(r);
            if (!isBlank(row, formatter, evaluator)) return r;
        }
        return -1;
    }

    private boolean hasAllRequiredHeaders(Map<String, Integer> columns) {
        return columns.containsKey("personName")
                && columns.containsKey("purchaseDate")
                && columns.containsKey("weight")
                && columns.containsKey("purity")
                && columns.containsKey("goldType")
                && columns.containsKey("itemDescription")
                && columns.containsKey("receiptNumber")
                && columns.containsKey("sourcePage")
                && columns.containsKey("sourceLine")
                && (columns.containsKey("purchaseAmount") || columns.containsKey("invoiceTotal"));
    }

    private Map<String, Integer> readHeaders(Row header, DataFormatter formatter, FormulaEvaluator evaluator) {
        Map<String, Integer> columns = new HashMap<>();
        for (Cell cell : header) {
            String field = mapHeader(normalizeHeader(formatter.formatCellValue(cell, evaluator)));
            if (field == null) continue;
            if (columns.putIfAbsent(field, cell.getColumnIndex()) != null) {
                throw new IllegalArgumentException("The header row contains more than one column for " + field + ".");
            }
        }
        return columns;
    }

    private void validateHeaders(Map<String, Integer> columns) {
        List<String> missing = new ArrayList<>();
        if (!columns.containsKey("personName")) missing.add("Person Name");
        if (!columns.containsKey("purchaseDate")) missing.add("Purchase Date");
        if (!columns.containsKey("weight")) missing.add("Weight (g)");
        if (!columns.containsKey("purity")) missing.add("Purity");
        if (!columns.containsKey("goldType")) missing.add("Gold Type");
        if (!columns.containsKey("itemDescription")) missing.add("Item Description");
        if (!columns.containsKey("receiptNumber")) missing.add("Receipt Number");
        if (!columns.containsKey("sourcePage")) missing.add("Source Page");
        if (!columns.containsKey("sourceLine")) missing.add("Source Line");
        if (!columns.containsKey("purchaseAmount") && !columns.containsKey("invoiceTotal")) {
            missing.add("Purchase Amount (INR) or Invoice Total (INR)");
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Missing required Excel columns: " + String.join(", ", missing) + ".");
        }
    }

    private GoldRequest parseRow(Row row, int rowNumber, Map<String, Integer> columns,
                                 DataFormatter formatter, FormulaEvaluator evaluator) {
        String personName = value(row, columns, "personName", formatter, evaluator);
        if (personName.isBlank()) throw rowError(rowNumber, "Person Name is required.");
        if (personName.length() > 255) throw rowError(rowNumber, "Person Name must be 255 characters or fewer.");

        LocalDate purchaseDate = parseDate(row, columns.get("purchaseDate"), formatter, evaluator, rowNumber);
        if (purchaseDate.isAfter(LocalDate.now())) throw rowError(rowNumber, "Purchase Date cannot be in the future.");

        BigDecimal weight = parseDecimal(value(row, columns, "weight", formatter, evaluator), rowNumber, "Weight (g)");
        if (weight.compareTo(new BigDecimal("0.0001")) < 0) throw rowError(rowNumber, "Weight (g) must be at least 0.0001.");
        if (weight.compareTo(new BigDecimal("9999999.9999")) > 0) throw rowError(rowNumber, "Weight (g) is too large for the tracker.");
        validateScale(weight, 4, rowNumber, "Weight (g)");

        BigDecimal amount = optionalDecimal(value(row, columns, "purchaseAmount", formatter, evaluator), rowNumber, "Purchase Amount (INR)");
        BigDecimal invoiceTotal = optionalDecimal(value(row, columns, "invoiceTotal", formatter, evaluator), rowNumber, "Invoice Total (INR)");
        BigDecimal pricePerGram = optionalDecimal(value(row, columns, "pricePerGram", formatter, evaluator), rowNumber, "Price per gram (INR)");
        if (amount == null && invoiceTotal == null) {
            throw rowError(rowNumber, "Enter a verified gold-only Purchase Amount or the exact receipt Invoice Total. Invoice Total alone will not be used as the gold purchase basis.");
        }
        if (pricePerGram != null && pricePerGram.compareTo(BigDecimal.ZERO) <= 0) throw rowError(rowNumber, "Price per gram (INR) must be positive when supplied.");
        if (pricePerGram != null && pricePerGram.compareTo(new BigDecimal("99999999.99")) > 0) throw rowError(rowNumber, "Price per gram (INR) is too large for the tracker.");
        if (amount != null && amount.compareTo(BigDecimal.ZERO) <= 0) throw rowError(rowNumber, "Purchase Amount (INR) must be positive when supplied.");
        if (amount != null && amount.compareTo(MAX_MONEY_AMOUNT) > 0) throw rowError(rowNumber, "Purchase Amount (INR) is too large for the tracker.");
        if (amount != null) validateScale(amount, 2, rowNumber, "Purchase Amount (INR)");
        if (pricePerGram != null) validateScale(pricePerGram, 2, rowNumber, "Price per gram (INR)");

        String purity = normalizePurity(value(row, columns, "purity", formatter, evaluator));
        if (!VALID_PURITIES.contains(purity)) {
            throw rowError(rowNumber, "Purity must be an explicitly stated source value supported by the tracker: 24K, 24K995, 22K, 21K, 20K, 18K, 16K, 14K, 10K, or 9K.");
        }

        String transactionType = normalizeTransactionType(value(row, columns, "transactionType", formatter, evaluator), rowNumber);

        GoldRequest request = new GoldRequest();
        request.setPersonName(personName);
        request.setTransactionType(transactionType);
        request.setPurchaseDate(purchaseDate);
        request.setPurchaseWeightGrams(weight);
        request.setPurchasePricePerGram(pricePerGram);
        request.setPurchaseAmount(amount);
        String purchaseLocation = value(row, columns, "purchaseLocation", formatter, evaluator);
        if (purchaseLocation.length() > 255) throw rowError(rowNumber, "Purchase Location must be 255 characters or fewer.");
        request.setPurchaseLocation(purchaseLocation);
        request.setPurity(purity);
        request.setNotes(value(row, columns, "notes", formatter, evaluator));
        request.setEntryMethod("EXCEL");

        String goldType = optionalText(row, columns, "goldType", formatter, evaluator, 120, rowNumber, "Gold Type");
        String itemDescription = optionalText(row, columns, "itemDescription", formatter, evaluator, 2000, rowNumber, "Item Description");
        String receiptNumber = optionalText(row, columns, "receiptNumber", formatter, evaluator, 120, rowNumber, "Receipt Number");
        if (goldType == null) throw rowError(rowNumber, "Gold Type is required; use the printed type or a clear type such as Jewellery, Coin, Bar, or Vedhani.");
        if (itemDescription == null) throw rowError(rowNumber, "Item Description is required; enter the wording printed on the receipt.");
        if (receiptNumber == null || isPlaceholder(receiptNumber)) throw rowError(rowNumber, "A real Receipt Number is required to prevent duplicate imports.");
        request.setGoldType(goldType);
        request.setItemDescription(itemDescription);
        request.setReceiptNumber(receiptNumber);
        request.setSellerGstin(optionalText(row, columns, "sellerGstin", formatter, evaluator, 30, rowNumber, "Seller GSTIN"));
        request.setGrossWeightGrams(optionalDecimal(value(row, columns, "grossWeight", formatter, evaluator), rowNumber, "Gross Weight (g)"));
        request.setMakingCharges(optionalDecimal(value(row, columns, "makingCharges", formatter, evaluator), rowNumber, "Making Charges (INR)"));
        request.setGstAmount(optionalDecimal(value(row, columns, "gstAmount", formatter, evaluator), rowNumber, "GST Amount (INR)"));
        request.setInvoiceTotal(invoiceTotal);
        request.setSourcePageNumber(optionalInteger(value(row, columns, "sourcePage", formatter, evaluator), rowNumber, "Source Page"));
        request.setSourceLineNumber(optionalInteger(value(row, columns, "sourceLine", formatter, evaluator), rowNumber, "Source Line"));
        if (request.getSourcePageNumber() == null || request.getSourcePageNumber() < 1) throw rowError(rowNumber, "Source Page must be a positive whole number.");
        if (request.getSourceLineNumber() == null || request.getSourceLineNumber() < 1) throw rowError(rowNumber, "Source Line must be a positive whole number.");
        if (request.getGrossWeightGrams() != null) {
            if (request.getGrossWeightGrams().compareTo(BigDecimal.ZERO) <= 0) throw rowError(rowNumber, "Gross Weight (g) must be positive when supplied.");
            if (request.getGrossWeightGrams().compareTo(new BigDecimal("9999999.9999")) > 0) throw rowError(rowNumber, "Gross Weight (g) is too large for the tracker.");
            if (request.getGrossWeightGrams().compareTo(weight) < 0) throw rowError(rowNumber, "Gross Weight (g) cannot be less than net Weight (g).");
            validateScale(request.getGrossWeightGrams(), 4, rowNumber, "Gross Weight (g)");
        }
        validateNonNegative(request.getMakingCharges(), rowNumber, "Making Charges (INR)");
        validateNonNegative(request.getGstAmount(), rowNumber, "GST Amount (INR)");
        validateNonNegative(request.getInvoiceTotal(), rowNumber, "Invoice Total (INR)");
        if (request.getMakingCharges() != null && request.getMakingCharges().compareTo(MAX_MONEY_AMOUNT) > 0) throw rowError(rowNumber, "Making Charges (INR) is too large for the tracker.");
        if (request.getGstAmount() != null && request.getGstAmount().compareTo(MAX_MONEY_AMOUNT) > 0) throw rowError(rowNumber, "GST Amount (INR) is too large for the tracker.");
        if (request.getInvoiceTotal() != null && request.getInvoiceTotal().compareTo(MAX_MONEY_AMOUNT) > 0) throw rowError(rowNumber, "Invoice Total (INR) is too large for the tracker.");
        if (request.getInvoiceTotal() != null && request.getInvoiceTotal().compareTo(BigDecimal.ZERO) <= 0) {
            throw rowError(rowNumber, "Invoice Total (INR) must be positive when supplied.");
        }
        validateScale(request.getMakingCharges(), 2, rowNumber, "Making Charges (INR)");
        validateScale(request.getGstAmount(), 2, rowNumber, "GST Amount (INR)");
        validateScale(request.getInvoiceTotal(), 2, rowNumber, "Invoice Total (INR)");

        BigDecimal cgst = optionalDecimal(value(row, columns, "cgstAmount", formatter, evaluator), rowNumber, "CGST Amount (INR)");
        BigDecimal sgst = optionalDecimal(value(row, columns, "sgstAmount", formatter, evaluator), rowNumber, "SGST Amount (INR)");
        BigDecimal igst = optionalDecimal(value(row, columns, "igstAmount", formatter, evaluator), rowNumber, "IGST Amount (INR)");
        if (request.getGstAmount() != null && (cgst != null || sgst != null || igst != null)) {
            BigDecimal splitSum = (cgst != null ? cgst : BigDecimal.ZERO)
                    .add(sgst != null ? sgst : BigDecimal.ZERO)
                    .add(igst != null ? igst : BigDecimal.ZERO);
            if (request.getGstAmount().subtract(splitSum).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw rowError(rowNumber, "GST Amount (INR) does not match CGST + SGST + IGST.");
            }
        }

        ObjectNode receiptDetails;
        String rawJson = value(row, columns, "receiptDetailsJson", formatter, evaluator);
        try {
            if (rawJson.isBlank()) {
                receiptDetails = objectMapper.createObjectNode();
            } else {
                JsonNode parsed = objectMapper.readTree(rawJson);
                if (!parsed.isObject()) throw new IllegalArgumentException("not object");
                receiptDetails = (ObjectNode) parsed;
            }
        } catch (Exception e) {
            throw rowError(rowNumber, "Receipt Details JSON must contain a valid JSON object.");
        }
        String jsonTxnType = jsonString(receiptDetails, "transactionType");
        if (!jsonTxnType.isBlank() && !normalizeTransactionType(jsonTxnType, rowNumber).equals(transactionType)) {
            throw rowError(rowNumber, "transactionType in Receipt Details JSON does not match the Transaction Type column.");
        }
        if (hasNonNull(receiptDetails, "netWeightGrams")) {
            BigDecimal jsonNetWeight = asBigDecimal(receiptDetails.get("netWeightGrams"), rowNumber, "netWeightGrams");
            if (jsonNetWeight.subtract(weight).abs().compareTo(new BigDecimal("0.0001")) > 0) {
                throw rowError(rowNumber, "netWeightGrams in Receipt Details JSON does not match Weight (g).");
            }
        }
        String jsonPurity = jsonString(receiptDetails, "purity");
        if (!jsonPurity.isBlank() && !normalizePurity(jsonPurity).equals(purity)) {
            throw rowError(rowNumber, "purity in Receipt Details JSON does not match the Purity column.");
        }
        validateGoldOnlyPurchaseBasis(receiptDetails, amount, pricePerGram, weight, rowNumber);
        collapseEquivalentJsonField(receiptDetails, "goldRatePerGramInr", "purchaseRatePerGramInr");
        collapseEquivalentJsonField(receiptDetails, "netGoldWeightGrams", "netWeightGrams");
        collapseEquivalentJsonField(receiptDetails, "purchaseLocation", "sellerName");
        collapseEquivalentJsonField(receiptDetails, "sellerAddress", "sellerName");
        collapseEquivalentJsonField(receiptDetails, "customerDetails", "customerName");
        addTextDetail(receiptDetails, "transactionType", transactionType);
        addTextDetail(receiptDetails, "sellerName", request.getPurchaseLocation());
        addTextDetail(receiptDetails, "customerName", request.getPersonName());
        addTextDetail(receiptDetails, "purchaseDate", request.getPurchaseDate().toString());
        addTextDetail(receiptDetails, "purity", request.getPurity());
        addNumberDetail(receiptDetails, "netWeightGrams", request.getPurchaseWeightGrams());
        addNumberDetail(receiptDetails, "purchaseRatePerGramInr", request.getPurchasePricePerGram());
        addNumberDetail(receiptDetails, "purchaseAmountInr", request.getPurchaseAmount());
        addTextDetail(receiptDetails, "goldType", request.getGoldType());
        addTextDetail(receiptDetails, "itemDescription", request.getItemDescription());
        addTextDetail(receiptDetails, "receiptNumber", request.getReceiptNumber());
        addTextDetail(receiptDetails, "sellerGstin", request.getSellerGstin());
        addNumberDetail(receiptDetails, "grossWeightGrams", request.getGrossWeightGrams());
        addNumberDetail(receiptDetails, "makingChargesInr", request.getMakingCharges());
        addNumberDetail(receiptDetails, "gstAmountInr", request.getGstAmount());
        addNumberDetail(receiptDetails, "invoiceTotalInr", request.getInvoiceTotal());
        if (request.getSourcePageNumber() != null) receiptDetails.put("sourcePageNumber", request.getSourcePageNumber());
        if (request.getSourceLineNumber() != null) receiptDetails.put("sourceLineNumber", request.getSourceLineNumber());
        addColumnNumberDetail(receiptDetails, "discountAmount", "discountAmountInr", row, columns, formatter, evaluator, rowNumber);
        addColumnNumberDetail(receiptDetails, "taxableAmount", "taxableAmountInr", row, columns, formatter, evaluator, rowNumber);
        addColumnNumberDetail(receiptDetails, "cgstAmount", "cgstAmountInr", row, columns, formatter, evaluator, rowNumber);
        addColumnNumberDetail(receiptDetails, "sgstAmount", "sgstAmountInr", row, columns, formatter, evaluator, rowNumber);
        addColumnNumberDetail(receiptDetails, "igstAmount", "igstAmountInr", row, columns, formatter, evaluator, rowNumber);
        addColumnNumberDetail(receiptDetails, "otherCharges", "otherChargesInr", row, columns, formatter, evaluator, rowNumber);
        addColumnNumberDetail(receiptDetails, "amountPaid", "amountPaidInr", row, columns, formatter, evaluator, rowNumber);
        addColumnNumberDetail(receiptDetails, "exchangeCredit", "exchangeCreditInr", row, columns, formatter, evaluator, rowNumber);
        addColumnTextDetail(receiptDetails, "hsn", "hsnCode", row, columns, formatter, evaluator);
        addColumnIntegerDetail(receiptDetails, "quantity", "quantity", row, columns, formatter, evaluator, rowNumber);
        addColumnTextDetail(receiptDetails, "purityAsPrinted", "purityAsPrinted", row, columns, formatter, evaluator);
        addColumnTextDetail(receiptDetails, "paymentMethod", "paymentMethod", row, columns, formatter, evaluator);
        String sellerAddress = value(row, columns, "sellerAddress", formatter, evaluator);
        String sellerName = receiptDetails.has("sellerName") ? receiptDetails.get("sellerName").asText("") : "";
        if (!sellerAddress.isBlank() && !sellerAddress.equals(sellerName)) {
            addColumnTextDetail(receiptDetails, "sellerAddress", "sellerAddress", row, columns, formatter, evaluator);
        }
        String customerDetails = value(row, columns, "customerDetails", formatter, evaluator);
        if (!customerDetails.isBlank() && !customerDetails.equalsIgnoreCase(request.getPersonName())) {
            addColumnTextDetail(receiptDetails, "customerDetails", "customerDetails", row, columns, formatter, evaluator);
        }
        request.setReceiptDetailsJson(receiptDetails.isEmpty() ? null : receiptDetails.toString());
        return request;
    }

    private void validateGoldOnlyPurchaseBasis(ObjectNode details, BigDecimal amount, BigDecimal sheetRate,
                                               BigDecimal netWeight, int rowNumber) {
        if (amount == null) return;
        if (!details.has("goldOnlyPurchaseBasisInr") || !details.has("purchaseAmountSource")
                || !details.has("purchaseAmountCalculated")) {
            throw rowError(rowNumber, "Purchase Amount must be a verified gold-only basis. Add goldOnlyPurchaseBasisInr, purchaseAmountSource, and purchaseAmountCalculated to Receipt Details JSON; do not use the invoice total.");
        }
        validateReceiptArithmeticAudit(details, rowNumber);
        BigDecimal basis = asBigDecimal(details.get("goldOnlyPurchaseBasisInr"), rowNumber, "goldOnlyPurchaseBasisInr");
        if (amount.subtract(basis).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw rowError(rowNumber, "Purchase Amount does not match goldOnlyPurchaseBasisInr in Receipt Details JSON.");
        }
        String source = jsonString(details, "purchaseAmountSource");
        Set<String> supportedSources = Set.of("printedGoldValueInr", "printedGoldPriceInr", "printedSaleValueInr", "printedAmountB", "verifiedRateTimesNetWeight");
        if (!supportedSources.contains(source)) {
            throw rowError(rowNumber, "purchaseAmountSource must identify a printed gold value/price/sale value/Amount (B), or a verified rate multiplied by net gold weight.");
        }
        if (!details.get("purchaseAmountCalculated").isBoolean()) {
            throw rowError(rowNumber, "purchaseAmountCalculated must be true or false in Receipt Details JSON.");
        }
        if (hasNonNull(details, "purchaseAmountInr")) {
            BigDecimal jsonAmt = asBigDecimal(details.get("purchaseAmountInr"), rowNumber, "purchaseAmountInr");
            if (amount.subtract(jsonAmt).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw rowError(rowNumber, "purchaseAmountInr in Receipt Details JSON does not match the Purchase Amount column.");
            }
        }
        if (hasNonNull(details, "goldValueInr")) {
            BigDecimal goldVal = asBigDecimal(details.get("goldValueInr"), rowNumber, "goldValueInr");
            if (basis.subtract(goldVal).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw rowError(rowNumber, "goldValueInr does not match the verified gold-only purchase basis.");
            }
        }
        BigDecimal historicalRate = sheetRate;
        if (historicalRate == null && hasNonNull(details, "purchaseRatePerGramInr")) {
            historicalRate = asBigDecimal(details.get("purchaseRatePerGramInr"), rowNumber, "purchaseRatePerGramInr");
        }
        if (historicalRate == null && hasNonNull(details, "goldRatePerGramInr")) {
            historicalRate = asBigDecimal(details.get("goldRatePerGramInr"), rowNumber, "goldRatePerGramInr");
        }
        if (historicalRate != null) {
            BigDecimal rateTimesWeight = historicalRate.multiply(netWeight).setScale(2, RoundingMode.HALF_UP);
            boolean documentedRounding = "variance-recorded".equals(jsonString(details, "receiptArithmeticStatus"))
                    && !jsonString(details, "receiptArithmeticNote").isBlank();
            BigDecimal tolerance = documentedRounding ? new BigDecimal("1.00") : new BigDecimal("0.01");
            if (rateTimesWeight.subtract(basis).abs().compareTo(tolerance) > 0) {
                throw rowError(rowNumber, "Purchase Amount does not reconcile to net gold weight multiplied by the printed historical gold rate.");
            }
        } else if (source.equals("verifiedRateTimesNetWeight")) {
            throw rowError(rowNumber, "A rate is required when purchaseAmountSource is verifiedRateTimesNetWeight.");
        }
    }

    private void validateReceiptArithmeticAudit(ObjectNode details, int rowNumber) {
        if (!isJsonTrue(details, "sourceVisualReviewed")) {
            throw rowError(rowNumber, "Visually review the source receipt and set sourceVisualReviewed=true before importing a gold-only purchase basis.");
        }
        if (!isJsonTrue(details, "receiptArithmeticReviewed")) {
            throw rowError(rowNumber, "Review the receipt arithmetic and set receiptArithmeticReviewed=true before importing a gold-only purchase basis.");
        }
        String status = jsonString(details, "receiptArithmeticStatus");
        if (!Set.of("reconciled", "variance-recorded").contains(status)) {
            throw rowError(rowNumber, "receiptArithmeticStatus must be reconciled or variance-recorded.");
        }
        if (status.equals("variance-recorded") && jsonString(details, "receiptArithmeticNote").isBlank()) {
            throw rowError(rowNumber, "A receiptArithmeticNote is required when receiptArithmeticStatus is variance-recorded.");
        }
        boolean hasComponents = details.has("listedProductComponentsTotalInr");
        boolean hasTaxable = details.has("printedTaxableAmountInr");
        boolean hasDifference = details.has("componentReconciliationDifferenceInr");
        if (hasComponents || hasTaxable || hasDifference) {
            if (!(hasComponents && hasTaxable && hasDifference)) {
                throw rowError(rowNumber, "Receipt component reconciliation fields must include components total, taxable amount, and difference together.");
            }
            BigDecimal components = asBigDecimal(details.get("listedProductComponentsTotalInr"), rowNumber, "listedProductComponentsTotalInr");
            BigDecimal taxable = asBigDecimal(details.get("printedTaxableAmountInr"), rowNumber, "printedTaxableAmountInr");
            BigDecimal difference = asBigDecimal(details.get("componentReconciliationDifferenceInr"), rowNumber, "componentReconciliationDifferenceInr");
            if (components.subtract(taxable).subtract(difference).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw rowError(rowNumber, "componentReconciliationDifferenceInr does not match the printed component and taxable totals.");
            }
        }
    }

    private boolean hasNonNull(JsonNode node, String key) {
        return node.has(key) && !node.get(key).isNull();
    }

    private BigDecimal asBigDecimal(JsonNode node, int rowNumber, String label) {
        try {
            return new BigDecimal(node.asText().trim());
        } catch (Exception e) {
            throw rowError(rowNumber, label + " in Receipt Details JSON must be a valid number.");
        }
    }

    private boolean isJsonTrue(JsonNode details, String key) {
        return details.has(key) && details.get(key).isBoolean() && details.get(key).booleanValue();
    }

    private String jsonString(JsonNode details, String key) {
        return details.has(key) && details.get(key).isTextual() ? details.get(key).asText().trim() : "";
    }

    private void addColumnNumberDetail(ObjectNode details, String field, String jsonKey, Row row,
                                       Map<String, Integer> columns, DataFormatter formatter,
                                       FormulaEvaluator evaluator, int rowNumber) {
        String raw = value(row, columns, field, formatter, evaluator);
        if (raw.isBlank()) return;
        BigDecimal number = optionalDecimal(raw, rowNumber, field);
        if (!details.has(jsonKey)) details.put(jsonKey, number);
    }

    private void addColumnIntegerDetail(ObjectNode details, String field, String jsonKey, Row row,
                                        Map<String, Integer> columns, DataFormatter formatter,
                                        FormulaEvaluator evaluator, int rowNumber) {
        String raw = value(row, columns, field, formatter, evaluator);
        if (raw.isBlank()) return;
        Integer number = optionalInteger(raw, rowNumber, field);
        if (!details.has(jsonKey)) details.put(jsonKey, number);
    }

    private void addColumnTextDetail(ObjectNode details, String field, String jsonKey, Row row,
                                     Map<String, Integer> columns, DataFormatter formatter,
                                     FormulaEvaluator evaluator) {
        String raw = value(row, columns, field, formatter, evaluator);
        if (!raw.isBlank() && !details.has(jsonKey)) details.put(jsonKey, raw);
    }

    private void collapseEquivalentJsonField(ObjectNode details, String duplicateKey, String preferredKey) {
        if (!details.has(duplicateKey)) return;
        if (!details.has(preferredKey)) {
            details.set(preferredKey, details.get(duplicateKey));
            details.remove(duplicateKey);
            return;
        }
        if (details.get(duplicateKey).equals(details.get(preferredKey))) {
            details.remove(duplicateKey);
        }
    }

    private String optionalText(Row row, Map<String, Integer> columns, String field, DataFormatter formatter,
                                FormulaEvaluator evaluator, int maxLength, int rowNumber, String label) {
        String val = value(row, columns, field, formatter, evaluator);
        if (val.length() > maxLength) throw rowError(rowNumber, label + " must be " + maxLength + " characters or fewer.");
        return val.isBlank() ? null : val;
    }

    private Integer optionalInteger(String raw, int rowNumber, String label) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return new BigDecimal(raw.trim()).intValueExact();
        } catch (RuntimeException e) {
            throw rowError(rowNumber, label + " must be a whole number.");
        }
    }

    private void validateNonNegative(BigDecimal value, int rowNumber, String label) {
        if (value != null && value.compareTo(BigDecimal.ZERO) < 0) {
            throw rowError(rowNumber, label + " cannot be negative.");
        }
    }

    private void validateScale(BigDecimal value, int maxScale, int rowNumber, String label) {
        if (value != null && Math.max(value.stripTrailingZeros().scale(), 0) > maxScale) {
            throw rowError(rowNumber, label + " supports at most " + maxScale + " decimal places.");
        }
    }

    private boolean isPlaceholder(String value) {
        return Set.of("-", "n/a", "na", "unknown", "not provided", "not available")
                .contains(value.trim().toLowerCase(Locale.ROOT));
    }

    private void addTextDetail(ObjectNode details, String name, String value) {
        if (value != null && !value.isBlank()) details.put(name, value);
    }

    private void addNumberDetail(ObjectNode details, String name, BigDecimal value) {
        if (value != null) details.put(name, value);
    }

    private LocalDate parseDate(Row row, Integer column, DataFormatter formatter, FormulaEvaluator evaluator, int rowNumber) {
        Cell cell = column == null ? null : row.getCell(column);
        if (cell == null || cell.getCellType() == CellType.BLANK) {
            throw rowError(rowNumber, "Purchase Date is required.");
        }
        try {
            CellType effectiveType = cell.getCellType();
            if (effectiveType == CellType.FORMULA) {
                CellValue evaluated = evaluator.evaluate(cell);
                if (evaluated == null) throw rowError(rowNumber, "Purchase Date formula returned no value.");
                if (evaluated.getCellType() == CellType.NUMERIC) {
                    double serial = evaluated.getNumberValue();
                    if (DateUtil.isCellDateFormatted(cell) || (serial >= 1 && DateUtil.isValidExcelDate(serial))) {
                        return DateUtil.getLocalDateTime(serial).toLocalDate();
                    }
                }
                if (evaluated.getCellType() == CellType.STRING) {
                    LocalDate parsed = parseTextDate(evaluated.getStringValue());
                    if (parsed != null) return parsed;
                }
            } else if (effectiveType == CellType.NUMERIC) {
                double serial = cell.getNumericCellValue();
                if (DateUtil.isCellDateFormatted(cell) || (serial >= 1 && DateUtil.isValidExcelDate(serial))) {
                    return DateUtil.getLocalDateTime(serial).toLocalDate();
                }
            }
            String raw = formatter.formatCellValue(cell, evaluator).trim();
            LocalDate parsed = parseTextDate(raw);
            if (parsed != null) return parsed;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException ignored) {
        }
        throw rowError(rowNumber, "Purchase Date must be a real Excel date or use YYYY-MM-DD / DD-MM-YYYY.");
    }

    private LocalDate parseTextDate(String rawInput) {
        if (rawInput == null) return null;
        String raw = rawInput.trim();
        if (raw.startsWith("'")) raw = raw.substring(1).trim();
        if (raw.isEmpty()) return null;
        try {
            return OffsetDateTime.parse(raw).toLocalDate();
        } catch (DateTimeParseException ignored) {
        }
        try {
            return LocalDateTime.parse(raw).toLocalDate();
        } catch (DateTimeParseException ignored) {
        }
        for (DateTimeFormatter dateFormat : TEXT_DATE_FORMATS) {
            try {
                return LocalDate.parse(raw, dateFormat);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }

    private byte[] normalizeXlsxDateCellTypes(byte[] original, String filename) throws IOException {
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".xlsx")) return original;
        boolean changed = false;
        long unpackedBytes = 0;
        int entryCount = 0;
        try (ZipInputStream input = new ZipInputStream(new ByteArrayInputStream(original));
             ByteArrayOutputStream normalizedBytes = new ByteArrayOutputStream();
             ZipOutputStream output = new ZipOutputStream(normalizedBytes)) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = input.getNextEntry()) != null) {
                if (++entryCount > 2000) {
                    throw new IllegalArgumentException("Excel workbook contains too many internal files to process safely.");
                }
                ByteArrayOutputStream entryBytes = new ByteArrayOutputStream();
                int count;
                while ((count = input.read(buffer)) != -1) {
                    unpackedBytes += count;
                    if (unpackedBytes > MAX_XLSX_UNPACKED_BYTES) {
                        throw new IllegalArgumentException("Excel workbook contents exceed the 64 MB processing limit.");
                    }
                    entryBytes.write(buffer, 0, count);
                }
                byte[] content = entryBytes.toByteArray();
                if (entry.getName().matches("(?i)xl/worksheets/sheet[0-9]+\\.xml")) {
                    String xml = new String(content, StandardCharsets.UTF_8);
                    String normalized = normalizeDateTypedCells(xml);
                    if (!normalized.equals(xml)) {
                        content = normalized.getBytes(StandardCharsets.UTF_8);
                        changed = true;
                    }
                }
                ZipEntry outputEntry = new ZipEntry(entry.getName());
                if (entry.getTime() >= 0) outputEntry.setTime(entry.getTime());
                output.putNextEntry(outputEntry);
                output.write(content);
                output.closeEntry();
                input.closeEntry();
            }
            output.finish();
            return changed ? normalizedBytes.toByteArray() : original;
        }
    }

    private String normalizeDateTypedCells(String xml) {
        String withoutEmptyDateTypes = EMPTY_DATE_TYPED_CELL_PATTERN.matcher(xml).replaceAll("$1$3");
        Matcher cells = DATE_TYPED_CELL_PATTERN.matcher(withoutEmptyDateTypes);
        StringBuffer normalized = new StringBuffer();
        while (cells.find()) {
            Matcher val = XML_CELL_VALUE_PATTERN.matcher(cells.group(5));
            if (!val.find()) {
                throw new IllegalArgumentException("A date cell in the workbook is missing its value. Save it as an Excel date or YYYY-MM-DD text and try again.");
            }
            String serial = excelSerialFromIsoDate(val.group(2));
            String cellValueElement = "<" + val.group(1) + "v>" + serial + "</" + val.group(1) + "v>";
            String cellContents = val.replaceFirst(Matcher.quoteReplacement(cellValueElement));
            String replacement = cells.group(1) + " t=" + cells.group(3) + "n" + cells.group(3)
                    + cells.group(4) + cellContents + "</" + cells.group(2) + "c>";
            cells.appendReplacement(normalized, Matcher.quoteReplacement(replacement));
        }
        cells.appendTail(normalized);
        return normalized.toString();
    }

    private String excelSerialFromIsoDate(String rawDate) {
        try {
            String value = rawDate.trim();
            LocalDateTime dateTime;
            try {
                dateTime = OffsetDateTime.parse(value).toLocalDateTime();
            } catch (DateTimeParseException noOffset) {
                try {
                    dateTime = LocalDateTime.parse(value);
                } catch (DateTimeParseException noTime) {
                    dateTime = LocalDate.parse(value).atStartOfDay();
                }
            }
            long days = ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), dateTime.toLocalDate());
            BigDecimal fraction = BigDecimal.valueOf(dateTime.toLocalTime().toNanoOfDay())
                    .divide(BigDecimal.valueOf(86_400_000_000_000L), 15, RoundingMode.HALF_UP);
            return BigDecimal.valueOf(days).add(fraction).stripTrailingZeros().toPlainString();
        } catch (DateTimeParseException | ArithmeticException e) {
            throw new IllegalArgumentException("A workbook date is not in a recognized Excel date format. Use an Excel date or YYYY-MM-DD text.", e);
        }
    }

    private BigDecimal parseDecimal(String raw, int rowNumber, String label) {
        BigDecimal value = optionalDecimal(raw, rowNumber, label);
        if (value == null) throw rowError(rowNumber, label + " is required.");
        return value;
    }

    private BigDecimal optionalDecimal(String raw, int rowNumber, String label) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.trim().replaceAll("(?i)INR", "").replace("₹", "").replace(",", "").replaceAll("\\s+", "");
        if (!cleaned.matches("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?")) throw rowError(rowNumber, label + " is not a valid number.");
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException e) {
            throw rowError(rowNumber, label + " is not a valid number.");
        }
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

    private String value(Row row, Map<String, Integer> columns, String field, DataFormatter formatter, FormulaEvaluator evaluator) {
        Integer column = columns.get(field);
        if (column == null || row == null) return "";
        Cell cell = row.getCell(column);
        return cell == null ? "" : formatter.formatCellValue(cell, evaluator).trim();
    }

    private boolean isBlank(Row row, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (row == null) return true;
        for (Cell cell : row) {
            if (!formatter.formatCellValue(cell, evaluator).isBlank()) return false;
        }
        return true;
    }

    private String normalizeHeader(String header) {
        return header == null ? "" : header.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private String mapHeader(String header) {
        return switch (header) {
            case "personname", "name", "owner" -> "personName";
            case "transactiontype", "txntype", "txtype", "side", "buysell" -> "transactionType";
            case "purchasedate", "date", "purchasedateyyyymmdd", "transactiondate", "txndate", "saledate", "selldate" -> "purchaseDate";
            case "weight", "weightg", "weightgrams", "purchaseweightgrams", "netweight", "netweightg", "netweightgrams", "netgoldweight", "netgoldweightg", "netgoldweightgrams" -> "weight";
            case "pricepergram", "pricepergraminr", "ratepergram", "purchasepricepergram", "salepricepergram", "sellratepergram" -> "pricePerGram";
            case "purchaseamount", "purchaseamountinr", "totalpurchaseamount", "saleamount", "saleamountinr", "sellamount", "saleproceeds", "salevalue", "salevalueinr" -> "purchaseAmount";
            case "purchaselocation", "location", "jeweller", "jeweler", "vendor" -> "purchaseLocation";
            case "purity", "goldpurity" -> "purity";
            case "notes", "note", "comments" -> "notes";
            case "goldtype", "type" -> "goldType";
            case "itemdescription", "particulars", "item" -> "itemDescription";
            case "receiptnumber", "invoicenumber", "invoiceno", "docno", "billno" -> "receiptNumber";
            case "sellergstin", "supplergstin", "gstin" -> "sellerGstin";
            case "grossweight", "grossweightg", "grossweightgrams" -> "grossWeight";
            case "makingcharges", "makingchargesinr", "makingcharge" -> "makingCharges";
            case "gstamount", "gstamountinr", "totalgst" -> "gstAmount";
            case "invoicetotal", "invoicetotalinr", "billtotal", "finalamount", "billamount" -> "invoiceTotal";
            case "sourcepage", "sourcepagenumber", "pdfpage", "page" -> "sourcePage";
            case "sourceline", "sourcelinenumber", "itemlinenumber", "lineno" -> "sourceLine";
            case "discountamount", "discountamountinr", "discount" -> "discountAmount";
            case "taxableamount", "taxableamountinr", "taxablevalue" -> "taxableAmount";
            case "cgstamount", "cgstamountinr", "cgst" -> "cgstAmount";
            case "sgstamount", "sgstamountinr", "sgst" -> "sgstAmount";
            case "igstamount", "igstamountinr", "igst" -> "igstAmount";
            case "othercharges", "otherchargesinr", "othercharge" -> "otherCharges";
            case "amountpaid", "amountpaidinr", "paidamount", "netpayable" -> "amountPaid";
            case "exchangecredit", "exchangecreditinr", "oldgoldcredit", "oldexamount" -> "exchangeCredit";
            case "hsn", "hsncode", "hsnsac", "sac" -> "hsn";
            case "quantity", "qty", "pcs", "pieces" -> "quantity";
            case "purityasprinted", "originalpurity", "puritymark", "fineness" -> "purityAsPrinted";
            case "paymentmethod", "paymentmode" -> "paymentMethod";
            case "selleraddress", "supplieraddress", "vendoraddress" -> "sellerAddress";
            case "customerdetails", "buyer", "buyername", "customername", "buyeraddress" -> "customerDetails";
            case "receiptdetailsjson", "detailsjson", "receiptjson" -> "receiptDetailsJson";
            default -> null;
        };
    }

    private String normalizeTransactionType(String raw, int rowNumber) {
        if (raw == null || raw.isBlank()) return "BUY";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "BUY", "PURCHASE", "ACQUIRE" -> "BUY";
            case "SELL", "SALE", "REDEEM", "REDEMPTION", "BUYBACK" -> "SELL";
            default -> throw rowError(rowNumber, "Transaction Type must be BUY or SELL.");
        };
    }

    private IllegalArgumentException rowError(int rowNumber, String message) {
        return new IllegalArgumentException("Row " + rowNumber + ": " + message);
    }
}
