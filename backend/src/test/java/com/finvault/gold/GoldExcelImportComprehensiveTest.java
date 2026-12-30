package com.finvault.gold;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GoldExcelImportComprehensiveTest {

    private static final String[] TEMPLATE_HEADERS = {
            "Person Name", "Purchase Date (YYYY-MM-DD)", "Weight (g)", "Price per gram (INR)",
            "Purchase Amount (INR)", "Purchase Location", "Purity", "Notes", "Gold Type", "Item Description",
            "Receipt Number", "Seller GSTIN", "Gross Weight (g)", "Making Charges (INR)", "GST Amount (INR)",
            "Invoice Total (INR)", "Source Page", "Source Line", "Discount Amount (INR)",
            "Taxable Amount (INR)", "CGST Amount (INR)", "SGST Amount (INR)", "IGST Amount (INR)",
            "Other Charges (INR)", "Amount Paid (INR)", "Exchange Credit (INR)", "HSN/SAC", "Quantity",
            "Purity as Printed", "Payment Method", "Seller Address", "Customer Details", "Receipt Details JSON",
            "Transaction Type"
    };

    private final ObjectMapper mapper = new ObjectMapper();
    private final GoldExcelService excelService = new GoldExcelService(mapper);

    private static String reconciledJson(double basis, String source, boolean calc) {
        return """
                {"goldOnlyPurchaseBasisInr":%s,"purchaseAmountSource":"%s","purchaseAmountCalculated":%s,"sourceVisualReviewed":true,"receiptArithmeticReviewed":true,"receiptArithmeticStatus":"reconciled"}
                """.formatted(BigDecimal.valueOf(basis).toPlainString(), source, calc).trim();
    }

    private static String varianceJson(double basis, String source, boolean calc, String note, Double extraRateKey) {
        String rateField = extraRateKey != null ? ",\"goldRatePerGramInr\":" + BigDecimal.valueOf(extraRateKey).toPlainString() : "";
        return """
                {"goldOnlyPurchaseBasisInr":%s,"purchaseAmountSource":"%s","purchaseAmountCalculated":%s,"sourceVisualReviewed":true,"receiptArithmeticReviewed":true,"receiptArithmeticStatus":"variance-recorded","receiptArithmeticNote":"%s"%s}
                """.formatted(BigDecimal.valueOf(basis).toPlainString(), source, calc, note, rateField).trim();
    }

    private static byte[] buildWorkbook(String sheetName, List<Object[]> rows, int leadingBlankRows, boolean prependSummarySheet) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (prependSummarySheet) {
                Sheet summary = wb.createSheet("Summary");
                summary.createRow(0).createCell(0).setCellValue("Metric");
                summary.createRow(1).createCell(0).setCellValue("Total Entries");
            }
            Sheet sheet = wb.createSheet(sheetName);
            int rIdx = leadingBlankRows;
            Row header = sheet.createRow(rIdx++);
            for (int c = 0; c < TEMPLATE_HEADERS.length; c++) {
                header.createCell(c).setCellValue(TEMPLATE_HEADERS[c]);
            }
            for (Object[] values : rows) {
                Row row = sheet.createRow(rIdx++);
                for (int c = 0; c < values.length; c++) {
                    Object v = values[c];
                    if (v == null) continue;
                    Cell cell = row.createCell(c);
                    if (v instanceof Number n) cell.setCellValue(n.doubleValue());
                    else if (v instanceof LocalDate d) {
                        CellStyle ds = wb.createCellStyle();
                        ds.setDataFormat(wb.getCreationHelper().createDataFormat().getFormat("yyyy-mm-dd"));
                        cell.setCellValue(Date.valueOf(d));
                        cell.setCellStyle(ds);
                    } else if (v instanceof FormulaCell fc) {
                        cell.setCellFormula(fc.formula());
                    } else {
                        cell.setCellValue(String.valueOf(v));
                    }
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    private record FormulaCell(String formula) {}

    private static Object[] sampleRow(Object date, double weight, Double rate, Double amount, String purity,
                                      String receipt, int page, int line, Double invoiceTotal, String json, String txnType) {
        Object[] row = new Object[TEMPLATE_HEADERS.length];
        row[0] = "Test Owner";
        row[1] = date;
        row[2] = weight;
        row[3] = rate;
        row[4] = amount;
        row[5] = "PNG Jewellers";
        row[6] = purity;
        row[7] = "Unit test row";
        row[8] = "Jewellery";
        row[9] = "Gold Chain";
        row[10] = receipt;
        row[12] = weight;
        row[13] = 0;
        row[14] = 0;
        row[15] = invoiceTotal;
        row[16] = page;
        row[17] = line;
        row[32] = json;
        row[33] = txnType;
        return row;
    }

    private GoldService createInMemoryGoldService(List<Map<String, Object>> store) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        GoldPriceService priceService = mock(GoldPriceService.class);
        when(priceService.getCurrentGoldPrices()).thenReturn(Map.of(
                "24K", new BigDecimal("14000.00"),
                "24K995", new BigDecimal("13930.00"),
                "22K", new BigDecimal("12830.00"),
                "21K", new BigDecimal("12250.00"),
                "20K", new BigDecimal("11660.00"),
                "18K", new BigDecimal("10500.00")
        ));
        when(priceService.getPriceForPurity(anyString(), anyMap())).thenAnswer(inv -> {
            Map<String, BigDecimal> m = inv.getArgument(1);
            return m.getOrDefault(inv.getArgument(0), new BigDecimal("12830.00"));
        });
        AtomicLong seq = new AtomicLong(1);

        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenAnswer(inv -> {
            Object[] a = inv.getArguments();
            // args start at index 2 (after sql, Long.class)
            long id = seq.getAndIncrement();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", id);
            r.put("user_id", a[2]);
            r.put("person_name", a[3]);
            r.put("purchase_date", a[4]);
            r.put("purchase_weight_grams", a[5]);
            r.put("purchase_price_per_gram", a[6]);
            r.put("purchase_location", a[7]);
            r.put("purity", a[8]);
            r.put("gold_type", a[9]);
            r.put("transaction_type", a[10]);
            r.put("item_description", a[11]);
            r.put("receipt_number", a[12]);
            r.put("seller_gstin", a[13]);
            r.put("gross_weight_grams", a[14]);
            r.put("making_charges", a[15]);
            r.put("gst_amount", a[16]);
            r.put("invoice_total", a[17]);
            r.put("purchase_amount", a[18]);
            r.put("receipt_details_json", a[19]);
            r.put("source_page_number", a[20]);
            r.put("source_line_number", a[21]);
            r.put("entry_method", a[28]);
            r.put("source", a[29]);
            r.put("user_verified", true);
            r.put("notes", a[30]);
            r.put("image_url", a[31]);
            store.add(r);
            return id;
        });

        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(inv -> {
            Object[] a = inv.getArguments();
            String sql = (String) a[0];
            if (sql.contains("UPDATE gold_holdings SET")) {
                Long id = (Long) a[a.length - 2];
                Long userId = (Long) a[a.length - 1];
                for (Map<String, Object> r : store) {
                    if (id.equals(r.get("id")) && userId.equals(r.get("user_id"))) {
                        r.put("person_name", a[1]);
                        r.put("purchase_date", a[2]);
                        r.put("purchase_weight_grams", a[3]);
                        r.put("purchase_price_per_gram", a[4]);
                        r.put("purity", a[6]);
                        r.put("transaction_type", a[8]);
                        r.put("receipt_number", a[10]);
                        r.put("purchase_amount", a[16]);
                        r.put("receipt_details_json", a[17]);
                        r.put("entry_method", a[26]);
                        r.put("source", a[27]);
                        return 1;
                    }
                }
                return 0;
            }
            return 1;
        });

        when(jdbc.queryForList(anyString(), eq(Long.class), any(Object[].class))).thenAnswer(inv -> {
            Object[] a = inv.getArguments();
            Long userId = (Long) a[2];
            String rcpt = String.valueOf(a[3]).trim();
            Integer pg = (Integer) a[4];
            Integer ln = (Integer) a[5];
            List<Long> matches = new ArrayList<>();
            for (Map<String, Object> r : store) {
                if (userId.equals(r.get("user_id"))
                        && rcpt.equalsIgnoreCase(String.valueOf(r.get("receipt_number")).trim())
                        && pg.equals(r.get("source_page_number"))
                        && ln.equals(r.get("source_line_number"))) {
                    matches.add((Long) r.get("id"));
                }
            }
            return matches;
        });

        when(jdbc.queryForList(anyString(), any(Object[].class))).thenAnswer(inv -> {
            Object[] a = inv.getArguments();
            String sql = (String) a[0];
            if (sql.contains("WHERE id = ? AND user_id = ?")) {
                Long id = (Long) a[1];
                Long userId = (Long) a[2];
                return store.stream().filter(r -> id.equals(r.get("id")) && userId.equals(r.get("user_id"))).toList();
            }
            Long userId = (Long) a[1];
            return store.stream().filter(r -> userId.equals(r.get("user_id"))).toList();
        });

        return new GoldService(jdbc, priceService, excelService, mapper);
    }

    @Test
    void importsRealGoldPurchases14RowsAndReimportsIdempotently() throws Exception {
        Path file = Path.of("/Users/rushikeshkamble/Documents/gold_purchases_verified_2026-12-29.xlsx");
        if (!Files.exists(file)) return;
        byte[] bytes = Files.readAllBytes(file);
        List<Map<String, Object>> store = new ArrayList<>();
        GoldService service = createInMemoryGoldService(store);

        MockMultipartFile mp = new MockMultipartFile("file", file.getFileName().toString(),
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);
        Map<String, Object> first = service.importExcel(mp, 42L);
        assertThat(first.get("totalRows")).isEqualTo(14);
        assertThat(first.get("importedCount")).isEqualTo(14);
        assertThat(first.get("updatedCount")).isEqualTo(0);
        assertThat(store).hasSize(14);

        Map<String, Object> second = service.importExcel(mp, 42L);
        assertThat(second.get("totalRows")).isEqualTo(14);
        assertThat(second.get("importedCount")).isEqualTo(0);
        assertThat(second.get("updatedCount")).isEqualTo(14);
        assertThat(store).hasSize(14);
        assertThat(store).allSatisfy(r -> assertThat(r.get("source")).isEqualTo("EXCEL"));
    }

    @Test
    void importsRealPng3RowsAndReimportsIdempotently() throws Exception {
        Path file = Path.of("/Users/rushikeshkamble/Downloads/FinVault_Gold_PNG_2026-12-12.xlsx");
        if (!Files.exists(file)) return;
        byte[] bytes = Files.readAllBytes(file);
        List<Map<String, Object>> store = new ArrayList<>();
        GoldService service = createInMemoryGoldService(store);

        MockMultipartFile mp = new MockMultipartFile("file", file.getFileName().toString(),
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes);
        Map<String, Object> first = service.importExcel(mp, 42L);
        assertThat(first.get("importedCount")).isEqualTo(3);
        Map<String, Object> second = service.importExcel(mp, 42L);
        assertThat(second.get("updatedCount")).isEqualTo(3);
    }

    @Test
    void supportsAllDateEncodingsIncludingOoxmlTypeDAndEmptySelfClosingCell() throws Exception {
        List<Object[]> rows = List.of(
                sampleRow("2025-01-10", 1.0, 10000.0, 10000.0, "24K", "D-1", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow("10/02/2025", 1.0, 10000.0, 10000.0, "24K", "D-2", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow("10-03-2025", 1.0, 10000.0, 10000.0, "24K", "D-3", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow("10.04.2025", 1.0, 10000.0, 10000.0, "24K", "D-4", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow("10-May-25", 1.0, 10000.0, 10000.0, "24K", "D-5", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow("2025/06/10", 1.0, 10000.0, 10000.0, "24K", "D-6", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow("'2025-07-10", 1.0, 10000.0, 10000.0, "24K", "D-7", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow("2025-08-10T00:00:00Z", 1.0, 10000.0, 10000.0, "24K", "D-8", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow(LocalDate.of(2025, 9, 10), 1.0, 10000.0, 10000.0, "24K", "D-9", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow(new FormulaCell("DATE(2025,10,10)"), 1.0, 10000.0, 10000.0, "24K", "D-10", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY"),
                sampleRow(new FormulaCell("\"2025-11-10\""), 1.0, 10000.0, 10000.0, "24K", "D-11", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY")
        );
        byte[] xlsx = buildWorkbook("Gold Holdings", rows, 0, false);
        // Rewrite row 2 cell B2 into OOXML t="d" ISO date AND rename zip entry uppercase + inject empty <c r="Z99" t="d"/>
        byte[] patched = patchSheet1Xml(xlsx, xml -> xml
                .replaceFirst("<c r=\"B2\"[^>]*><v>[^<]*</v></c>", "<c r=\"B2\" t=\"d\"><v>2025-01-10T00:00:00Z</v></c>")
                .replace("</sheetData>", "<row r=\"99\"><c r=\"Z99\" t=\"d\"/></row></sheetData>"),
                true);

        List<GoldExcelService.ParsedGoldRow> parsed = excelService.parseBytes(patched, "dates.xlsx");
        assertThat(parsed).hasSize(11);
        assertThat(parsed).allMatch(GoldExcelService.ParsedGoldRow::isValid);
        assertThat(parsed.get(0).request().getPurchaseDate()).isEqualTo(LocalDate.of(2025, 1, 10));
        assertThat(parsed.get(3).request().getPurchaseDate()).isEqualTo(LocalDate.of(2025, 4, 10));
        assertThat(parsed.get(4).request().getPurchaseDate()).isEqualTo(LocalDate.of(2025, 5, 10));
        assertThat(parsed.get(9).request().getPurchaseDate()).isEqualTo(LocalDate.of(2025, 10, 10));
        assertThat(parsed.get(10).request().getPurchaseDate()).isEqualTo(LocalDate.of(2025, 11, 10));
    }

    @Test
    void handlesBlankLeadingRowsSummaryFirstSheetCurrencySymbolsAndFormulaAmounts() throws Exception {
        Object[] row = sampleRow("2025-05-01", 3.7425, 11822.0, null, "24K995", "F-1", 1, 1, 45572.62,
                reconciledJson(44243.84, "printedGoldValueInr", false), "BUY");
        row[3] = "₹11,822.00";
        row[4] = new FormulaCell("ROUND(3.7425*11822,2)");
        row[13] = "INR 0";
        row[14] = "₹0.00";
        byte[] xlsx = buildWorkbook("Gold Holdings", List.<Object[]>of(row), 2, true);

        List<GoldExcelService.ParsedGoldRow> parsed = excelService.parseBytes(xlsx, "styled.xlsx");
        assertThat(parsed).hasSize(1);
        assertThat(parsed.get(0).isValid()).as(parsed.get(0).error()).isTrue();
        assertThat(parsed.get(0).rowNumber()).isEqualTo(4); // 2 blank rows + header row 3 -> data row 4
        assertThat(parsed.get(0).request().getPurchaseWeightGrams()).isEqualByComparingTo("3.7425");
        assertThat(parsed.get(0).request().getPurchaseAmount()).isEqualByComparingTo("44243.84");
    }

    @Test
    void goldServiceHonorsGoldRatePerGramInrFallbackAndDocumentedRoundingButRejectsExcessVariance() throws Exception {
        List<Map<String, Object>> store = new ArrayList<>();
        GoldService service = createInMemoryGoldService(store);

        Object[] okRounding = sampleRow("2025-07-26", 10.74, null, 142284.0, "22K", "VR-1", 1, 1, 142284.0,
                varianceJson(142284.0, "printedSaleValueInr", false, "Whole-rupee rounding +0.48", 13248.0), "SELL");
        byte[] okBytes = buildWorkbook("Gold Holdings", List.<Object[]>of(okRounding), 0, false);
        Map<String, Object> okRes = service.importExcel(new MockMultipartFile("file", "ok.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", okBytes), 7L);
        assertThat(okRes.get("importedCount")).isEqualTo(1);

        Object[] tooLargeVariance = sampleRow("2025-07-26", 10.74, 13248.0, 142286.0, "22K", "VR-2", 1, 1, 142286.0,
                varianceJson(142286.0, "printedSaleValueInr", false, "Trying to hide 2.48 variance", null), "SELL");
        byte[] badBytes = buildWorkbook("Gold Holdings", List.<Object[]>of(tooLargeVariance), 0, false);
        assertThatThrownBy(() -> service.importExcel(new MockMultipartFile("file", "bad.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", badBytes), 7L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Row 2:");
    }

    @Test
    void rejectsDuplicatesConflictingInvoiceTotalsBadTaxSplitMissingNoteAndBadFiles() throws Exception {
        Object[] dup1 = sampleRow("2025-01-01", 1.0, 10000.0, 10000.0, "24K", "DUP-1", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY");
        Object[] dup2 = sampleRow("2025-01-01", 1.0, 10000.0, 10000.0, "24K", "DUP-1", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY");
        byte[] dupBytes = buildWorkbook("Gold Holdings", List.of(dup1, dup2), 0, false);
        GoldService service = createInMemoryGoldService(new ArrayList<>());
        assertThatThrownBy(() -> service.importExcel(new MockMultipartFile("file", "dup.xlsx", "application/octet-stream", dupBytes), 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same receipt, source page, and source line");

        Object[] inv1 = sampleRow("2025-01-01", 1.0, 10000.0, 10000.0, "24K", "INV-1", 1, 1, 10300.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY");
        Object[] inv2 = sampleRow("2025-01-01", 1.0, 10000.0, 10000.0, "24K", "INV-1", 1, 2, 10400.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY");
        byte[] invBytes = buildWorkbook("Gold Holdings", List.of(inv1, inv2), 0, false);
        assertThatThrownBy(() -> service.importExcel(new MockMultipartFile("file", "inv.xlsx", "application/octet-stream", invBytes), 1L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("different Invoice Total");

        Object[] badGst = sampleRow("2025-01-01", 1.0, 10000.0, 10000.0, "24K", "GST-1", 1, 1, 10300.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY");
        badGst[14] = 300.0;
        badGst[20] = 100.0;
        badGst[21] = 100.0;
        assertThat(excelService.parseBytes(buildWorkbook("Gold Holdings", List.<Object[]>of(badGst), 0, false), "g.xlsx").get(0).error())
                .contains("CGST + SGST + IGST");

        Object[] noNote = sampleRow("2025-07-26", 3.02, 11252.0, 33981.0, "22K", "NN-1", 1, 1, 33981.0,
                "{\"goldOnlyPurchaseBasisInr\":33981,\"purchaseAmountSource\":\"printedSaleValueInr\",\"purchaseAmountCalculated\":false,\"sourceVisualReviewed\":true,\"receiptArithmeticReviewed\":true,\"receiptArithmeticStatus\":\"variance-recorded\"}", "SELL");
        assertThat(excelService.parseBytes(buildWorkbook("Gold Holdings", List.<Object[]>of(noNote), 0, false), "nn.xlsx").get(0).error())
                .contains("receiptArithmeticNote");

        Object[] placeholder = sampleRow("2025-01-01", 1.0, 10000.0, 10000.0, "24K", "N/A", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY");
        assertThat(excelService.parseBytes(buildWorkbook("Gold Holdings", List.<Object[]>of(placeholder), 0, false), "na.xlsx").get(0).error())
                .contains("real Receipt Number");

        Object[] futureDate = sampleRow(LocalDate.now().plusDays(2), 1.0, 10000.0, 10000.0, "24K", "FUT-1", 1, 1, 10000.0, reconciledJson(10000, "printedGoldValueInr", false), "BUY");
        assertThat(excelService.parseBytes(buildWorkbook("Gold Holdings", List.<Object[]>of(futureDate), 0, false), "fut.xlsx").get(0).error())
                .contains("future");

        Object[] badJson = sampleRow("2025-01-01", 1.0, 10000.0, 10000.0, "24K", "BJ-1", 1, 1, 10000.0, "[1,2,3]", "BUY");
        assertThat(excelService.parseBytes(buildWorkbook("Gold Holdings", List.<Object[]>of(badJson), 0, false), "bj.xlsx").get(0).error())
                .contains("valid JSON object");

        Object[] overflow = sampleRow("2025-01-01", 1.0, 10000.0, 1_000_000_000_000.00, "24K", "OV-1", 1, 1, 1_000_000_000_000.00,
                reconciledJson(1_000_000_000_000.00, "printedGoldValueInr", false), "BUY");
        assertThat(excelService.parseBytes(buildWorkbook("Gold Holdings", List.<Object[]>of(overflow), 0, false), "ov.xlsx").get(0).error())
                .contains("too large");

        assertThatThrownBy(() -> excelService.parseBytes("a,b\n1,2".getBytes(StandardCharsets.UTF_8), "bad.csv"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(".xlsx or .xls");

        assertThatThrownBy(() -> excelService.parseBytes(buildWorkbook("Gold Holdings", List.of(), 0, false), "empty.xlsx"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("No data rows");
    }

    private static byte[] patchSheet1Xml(byte[] original, java.util.function.UnaryOperator<String> patcher, boolean uppercaseEntry) throws Exception {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(original));
             ByteArrayOutputStream bos = new ByteArrayOutputStream();
             ZipOutputStream out = new ZipOutputStream(bos)) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                byte[] content = in.readAllBytes();
                String name = entry.getName();
                if (name.equalsIgnoreCase("xl/worksheets/sheet1.xml")) {
                    content = patcher.apply(new String(content, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
                    if (uppercaseEntry) name = "XL/WORKSHEETS/SHEET1.XML";
                }
                out.putNextEntry(new ZipEntry(name));
                out.write(content);
                out.closeEntry();
            }
            out.finish();
            return bos.toByteArray();
        }
    }
}
