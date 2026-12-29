package com.finvault.reports;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.gold.GoldPriceService;
import com.finvault.gold.GoldResponse;
import com.finvault.gold.GoldService;
import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private static final String[] GOLD_HEADERS = {
            "Person Name", "Purchase Date (YYYY-MM-DD)", "Weight (g)", "Price per gram (INR)",
            "Purchase Amount (INR)", "Purchase Location", "Purity", "Notes", "Gold Type", "Item Description",
            "Receipt Number", "Seller GSTIN", "Gross Weight (g)", "Making Charges (INR)", "GST Amount (INR)",
            "Invoice Total (INR)", "Source Page", "Source Line", "Discount Amount (INR)",
            "Taxable Amount (INR)", "CGST Amount (INR)", "SGST Amount (INR)", "IGST Amount (INR)",
            "Other Charges (INR)", "Amount Paid (INR)", "Exchange Credit (INR)", "HSN/SAC", "Quantity",
            "Purity as Printed", "Payment Method", "Seller Address", "Customer Details", "Receipt Details JSON",
            "Transaction Type", "Current Gold Rate (INR/g)", "Current Melt Value (INR)",
            "Gold-Only P&L (INR)", "Gold-Only P&L (%)", "Valuation Status"
    };

    private final JdbcTemplate jdbc;
    private final GoldService goldService;
    private final GoldPriceService goldPriceService;
    private final ObjectMapper objectMapper;

    public ReportController(JdbcTemplate jdbc,
                            GoldService goldService,
                            GoldPriceService goldPriceService,
                            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.goldService = goldService;
        this.goldPriceService = goldPriceService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/export/{kind}")
    public ResponseEntity<byte[]> exportExcel(@PathVariable String kind, HttpServletRequest req) throws Exception {
        Long userId = AuthController.extractUserId(req).orElse(null);
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String today = LocalDate.now().toString();
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle headerStyle = wb.createCellStyle();
            Font headerFont = wb.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);

            if ("gold".equalsIgnoreCase(kind)) {
                List<GoldResponse> goldItems = goldService.getUserGoldHoldings(userId);
                Map<String, Object> goldSummary = goldService.getFinVaultSummary(userId);
                writeGoldSheet(wb, "Gold Holdings", goldItems, headerStyle);
                writeSummarySheet(wb, "Summary", List.of(), goldSummary, Map.of(), today, headerStyle, false);
            } else if ("budget".equalsIgnoreCase(kind)) {
                Sheet s = wb.createSheet("Budget Plans");
                String[] headers = {"Month", "Income", "Needs", "Wants", "Investments"};
                writeHeaderRow(s, headers, headerStyle);
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT month_key, monthly_income, needs_spent, wants_spent, investments_spent FROM budget_plans WHERE user_id = ? ORDER BY month_key DESC",
                        userId
                );
                for (int i = 0; i < rows.size(); i++) {
                    Row r = s.createRow(i + 1);
                    Map<String, Object> row = rows.get(i);
                    setTextCell(r, 0, str(row.get("month_key")), false);
                    setNumberCell(r, 1, toDecimal(row.get("monthly_income")));
                    setNumberCell(r, 2, toDecimal(row.get("needs_spent")));
                    setNumberCell(r, 3, toDecimal(row.get("wants_spent")));
                    setNumberCell(r, 4, toDecimal(row.get("investments_spent")));
                }
                finalizeSheet(s, headers.length, rows.size());
            } else {
                // Portfolio export: Holdings & Assets (sheet 1 for round-trip import compatibility),
                // Gold Inventory (sheet 2), and Summary rollup (sheet 3).
                Sheet s = wb.createSheet("Holdings & Assets");
                String[] headers = {
                        "Type", "Institution", "Name", "Current Value", "Invested Value",
                        "P&L (INR)", "P&L (%)", "Interest Rate", "Maturity Date",
                        "Account Ref", "Source", "Updated At"
                };
                writeHeaderRow(s, headers, headerStyle);
                List<Map<String, Object>> holdings = jdbc.queryForList(
                        "SELECT asset_type, institution, name, current_value, invested_value, interest_rate, maturity_date, account_ref, source, updated_at " +
                        "FROM holdings WHERE user_id = ? ORDER BY asset_type, current_value DESC",
                        userId
                );
                Map<String, BigDecimal> byTypeCurrent = new LinkedHashMap<>();
                for (int i = 0; i < holdings.size(); i++) {
                    Row r = s.createRow(i + 1);
                    Map<String, Object> row = holdings.get(i);
                    String type = str(row.get("asset_type"));
                    BigDecimal cur = toDecimal(row.get("current_value"));
                    BigDecimal inv = toDecimal(row.get("invested_value"));
                    BigDecimal pnl = (cur != null && inv != null) ? cur.subtract(inv) : null;
                    BigDecimal pnlPct = (pnl != null && inv != null && inv.compareTo(BigDecimal.ZERO) > 0)
                            ? pnl.divide(inv, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP)
                            : null;
                    byTypeCurrent.merge(type, cur != null ? cur : BigDecimal.ZERO, BigDecimal::add);

                    setTextCell(r, 0, type, false);
                    setTextCell(r, 1, str(row.get("institution")), false);
                    setTextCell(r, 2, str(row.get("name")), false);
                    setNumberCell(r, 3, cur);
                    setNumberCell(r, 4, inv);
                    setNumberCell(r, 5, pnl);
                    setNumberCell(r, 6, pnlPct);
                    setNumberCell(r, 7, toDecimal(row.get("interest_rate")));
                    setTextCell(r, 8, dateStr(row.get("maturity_date")), false);
                    setTextCell(r, 9, str(row.get("account_ref")), false);
                    setTextCell(r, 10, str(row.get("source")), false);
                    setTextCell(r, 11, dateStr(row.get("updated_at")), false);
                }
                finalizeSheet(s, headers.length, holdings.size());

                List<GoldResponse> goldItems = goldService.getUserGoldHoldings(userId);
                Map<String, Object> goldSummary = goldService.getFinVaultSummary(userId);
                writeGoldSheet(wb, "Gold Inventory", goldItems, headerStyle);
                writeSummarySheet(wb, "Summary", holdings, goldSummary, byTypeCurrent, today, headerStyle, true);
            }

            wb.write(out);
            String normalizedKind = kind.toLowerCase().replaceAll("[^a-z0-9_-]", "");
            String filename = "finvault-" + (normalizedKind.isEmpty() ? "assets" : normalizedKind) + "-" + today + ".xlsx";
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(out.toByteArray());
        }
    }

    private void writeGoldSheet(XSSFWorkbook wb, String sheetName, List<GoldResponse> goldItems, CellStyle headerStyle) {
        Sheet s = wb.createSheet(sheetName);
        writeHeaderRow(s, GOLD_HEADERS, headerStyle);
        for (int i = 0; i < goldItems.size(); i++) {
            GoldResponse g = goldItems.get(i);
            JsonNode d = parseJson(g.getReceiptDetailsJson());
            String txnType = "SELL".equalsIgnoreCase(g.getTransactionType()) ? "SELL" : "BUY";
            String status = g.getValuationError() != null && !g.getValuationError().isBlank()
                    ? g.getValuationError()
                    : "SELL".equals(txnType) ? "Realized SELL" : g.getCurrentValue() != null ? "Valued (Live)" : "Unpriced";

            Row r = s.createRow(i + 1);
            setTextCell(r, 0, g.getPersonName(), false);
            setTextCell(r, 1, g.getPurchaseDate() != null ? g.getPurchaseDate().toString() : "", false);
            setNumberCell(r, 2, g.getPurchaseWeightGrams());
            setNumberCell(r, 3, g.getPurchasePricePerGram());
            setNumberCell(r, 4, g.getPurchaseAmount());
            setTextCell(r, 5, firstNonBlank(g.getPurchaseLocation(), jsonText(d, "sellerName")), false);
            setTextCell(r, 6, g.getPurity(), false);
            setTextCell(r, 7, firstNonBlank(g.getNotes(), jsonText(d, "notes")), false);
            setTextCell(r, 8, firstNonBlank(g.getGoldType(), jsonText(d, "goldType")), false);
            setTextCell(r, 9, firstNonBlank(g.getItemDescription(), jsonText(d, "itemDescription")), false);
            setTextCell(r, 10, firstNonBlank(g.getReceiptNumber(), jsonText(d, "receiptNumber")), false);
            setTextCell(r, 11, firstNonBlank(g.getSellerGstin(), jsonText(d, "sellerGstin")), false);
            setNumberCell(r, 12, g.getGrossWeightGrams() != null ? g.getGrossWeightGrams() : jsonDec(d, "grossWeightGrams"));
            setNumberCell(r, 13, g.getMakingCharges() != null ? g.getMakingCharges() : jsonDec(d, "makingChargesInr"));
            setNumberCell(r, 14, g.getGstAmount() != null ? g.getGstAmount() : jsonDec(d, "gstAmountInr"));
            setNumberCell(r, 15, g.getInvoiceTotal() != null ? g.getInvoiceTotal() : jsonDec(d, "invoiceTotalInr"));
            setIntCell(r, 16, g.getSourcePageNumber() != null ? g.getSourcePageNumber() : jsonInt(d, "sourcePageNumber"));
            setIntCell(r, 17, g.getSourceLineNumber() != null ? g.getSourceLineNumber() : jsonInt(d, "sourceLineNumber"));
            setNumberCell(r, 18, jsonDec(d, "discountAmountInr"));
            setNumberCell(r, 19, jsonDec(d, "taxableAmountInr"));
            setNumberCell(r, 20, jsonDec(d, "cgstAmountInr"));
            setNumberCell(r, 21, jsonDec(d, "sgstAmountInr"));
            setNumberCell(r, 22, jsonDec(d, "igstAmountInr"));
            setNumberCell(r, 23, jsonDec(d, "otherChargesInr"));
            setNumberCell(r, 24, jsonDec(d, "amountPaidInr"));
            setNumberCell(r, 25, jsonDec(d, "exchangeCreditInr"));
            setTextCell(r, 26, firstNonBlank(jsonText(d, "hsnCode"), jsonText(d, "hsn")), false);
            setIntCell(r, 27, jsonInt(d, "quantity"));
            setTextCell(r, 28, jsonText(d, "purityAsPrinted"), false);
            setTextCell(r, 29, jsonText(d, "paymentMethod"), false);
            setTextCell(r, 30, jsonText(d, "sellerAddress"), false);
            setTextCell(r, 31, firstNonBlank(jsonText(d, "customerDetails"), jsonText(d, "buyerName")), false);
            setTextCell(r, 32, g.getReceiptDetailsJson(), true);
            setTextCell(r, 33, txnType, false);
            setNumberCell(r, 34, g.getCurrentGoldRate());
            setNumberCell(r, 35, g.getCurrentValue());
            setNumberCell(r, 36, g.getProfitLoss());
            setNumberCell(r, 37, g.getProfitLossPercentage());
            setTextCell(r, 38, status, false);
        }
        finalizeSheet(s, GOLD_HEADERS.length, goldItems.size());
    }

    private void writeSummarySheet(XSSFWorkbook wb,
                                   String sheetName,
                                   List<Map<String, Object>> holdings,
                                   Map<String, Object> goldSummary,
                                   Map<String, BigDecimal> byTypeCurrent,
                                   String today,
                                   CellStyle headerStyle,
                                   boolean includePortfolio) {
        Sheet s = wb.createSheet(sheetName);
        writeHeaderRow(s, new String[]{"Metric", "Value", "Notes"}, headerStyle);
        int rowIdx = 1;
        addSummaryRow(s, rowIdx++, "Export Date", today, "Generated by FinVault");

        BigDecimal goldCur = toDecimal(goldSummary.get("currentValue"));
        BigDecimal goldBasis = toDecimal(goldSummary.get("goldOnlyCostBasis"));
        BigDecimal goldSell = toDecimal(goldSummary.get("sellProceeds"));
        BigDecimal goldMatchedSell = toDecimal(goldSummary.get("matchedSellProceeds"));
        BigDecimal goldNetWeight = toDecimal(goldSummary.get("netWeightGrams"));
        BigDecimal goldPnl = toDecimal(goldSummary.get("profitLoss"));
        BigDecimal goldPnlPct = toDecimal(goldSummary.get("profitLossPercentage"));
        BigDecimal goldActiveBasis = (goldNetWeight != null && goldNetWeight.compareTo(BigDecimal.ZERO) > 0 && goldBasis != null)
                ? goldBasis.subtract(goldMatchedSell != null ? goldMatchedSell : BigDecimal.ZERO).max(BigDecimal.ZERO)
                : BigDecimal.ZERO;

        if (includePortfolio) {
            BigDecimal hCur = BigDecimal.ZERO;
            BigDecimal hInv = BigDecimal.ZERO;
            for (Map<String, Object> h : holdings) {
                BigDecimal c = toDecimal(h.get("current_value"));
                BigDecimal inv = toDecimal(h.get("invested_value"));
                if (c != null) hCur = hCur.add(c);
                if (inv != null) hInv = hInv.add(inv);
            }
            BigDecimal gCurSafe = goldCur != null ? goldCur : BigDecimal.ZERO;
            BigDecimal gPnlSafe = goldPnl != null ? goldPnl : BigDecimal.ZERO;
            addSummaryNumRow(s, rowIdx++, "Holdings Count", BigDecimal.valueOf(holdings.size()), "Bank, FD, RD, MF, Stocks");
            addSummaryNumRow(s, rowIdx++, "Holdings Current Value (INR)", hCur, "Excludes gold inventory");
            addSummaryNumRow(s, rowIdx++, "Holdings Invested Value (INR)", hInv, "Excludes gold inventory");
            addSummaryNumRow(s, rowIdx++, "Combined Net Worth (INR)", hCur.add(gCurSafe), "Holdings + Gold live melt value");
            addSummaryNumRow(s, rowIdx++, "Combined Active Basis (INR)", hInv.add(goldActiveBasis), "Holdings invested + active gold basis");
            addSummaryNumRow(s, rowIdx++, "Combined P&L (INR)", hCur.subtract(hInv).add(gPnlSafe), "Holdings gain + Gold P&L");
            rowIdx++;
            for (var entry : byTypeCurrent.entrySet()) {
                addSummaryNumRow(s, rowIdx++, "Asset Class: " + entry.getKey(), entry.getValue(), "Current value (INR)");
            }
            if (gCurSafe.compareTo(BigDecimal.ZERO) > 0) {
                addSummaryNumRow(s, rowIdx++, "Asset Class: GOLD", gCurSafe, "Live melt value (INR)");
            }
            rowIdx++;
        }

        addSummaryNumRow(s, rowIdx++, "Gold Entries Count", toDecimal(goldSummary.get("holdingsCount")), "BUY + SELL rows");
        addSummaryNumRow(s, rowIdx++, "Gold Net Weight (g)", goldNetWeight, "Bought minus sold");
        addSummaryNumRow(s, rowIdx++, "Gold Bought Weight (g)", toDecimal(goldSummary.get("boughtWeightGrams")), "");
        addSummaryNumRow(s, rowIdx++, "Gold Sold Weight (g)", toDecimal(goldSummary.get("soldWeightGrams")), "");
        addSummaryNumRow(s, rowIdx++, "Gold-Only Buy Basis (INR)", goldBasis, "Excludes making & GST");
        addSummaryNumRow(s, rowIdx++, "Gold Realized Sell Proceeds (INR)", goldSell, "All SELL rows");
        addSummaryNumRow(s, rowIdx++, "Gold Matched Sell Proceeds (INR)", goldMatchedSell, "Purities with BUY history");
        addSummaryNumRow(s, rowIdx++, "Gold Current Melt Value (INR)", goldCur, "Live melt value of held gold");
        addSummaryNumRow(s, rowIdx++, "Gold-Only P&L (INR)", goldPnl, "Current + matched sells - buy basis");
        addSummaryNumRow(s, rowIdx++, "Gold-Only P&L (%)", goldPnlPct, "On gold-only buy basis");
        addSummaryNumRow(s, rowIdx++, "Gold Making Charges (INR)", toDecimal(goldSummary.get("totalMakingCharges")), "BUY rows");
        addSummaryNumRow(s, rowIdx++, "Gold GST (INR)", toDecimal(goldSummary.get("totalGst")), "BUY rows");
        addSummaryNumRow(s, rowIdx++, "Gold All-In Outlay (INR)", toDecimal(goldSummary.get("allInOutlay")), "Basis + making + GST");
        addSummaryNumRow(s, rowIdx++, "Gold All-In P&L (INR)", toDecimal(goldSummary.get("allInProfitLoss")), "Current + matched sells - all-in");

        Map<String, BigDecimal> rates = Map.of();
        try { rates = goldPriceService.getCurrentGoldPrices(); } catch (RuntimeException ignored) {}
        if (!rates.isEmpty()) {
            rowIdx++;
            Row rh = s.createRow(rowIdx++);
            String[] rHeaders = {"Purity", "Live Spot Rate (INR/g)", "Source"};
            for (int c = 0; c < rHeaders.length; c++) {
                Cell cell = rh.createCell(c);
                cell.setCellValue(rHeaders[c]);
                cell.setCellStyle(headerStyle);
            }
            for (String p : List.of("24K", "24K995", "22K", "18K", "14K", "10K", "9K")) {
                BigDecimal val = rates.get(p);
                if (val != null && val.compareTo(BigDecimal.ZERO) > 0) {
                    addSummaryNumRow(s, rowIdx++, p, val, "Verified snapshot");
                }
            }
        }

        s.setColumnWidth(0, 34 * 256);
        s.setColumnWidth(1, 22 * 256);
        s.setColumnWidth(2, 38 * 256);
        s.createFreezePane(0, 1);
    }

    private void addSummaryRow(Sheet s, int rowIdx, String metric, String value, String note) {
        Row r = s.createRow(rowIdx);
        setTextCell(r, 0, metric, false);
        setTextCell(r, 1, value, false);
        setTextCell(r, 2, note, false);
    }

    private void addSummaryNumRow(Sheet s, int rowIdx, String metric, BigDecimal value, String note) {
        Row r = s.createRow(rowIdx);
        setTextCell(r, 0, metric, false);
        setNumberCell(r, 1, value);
        setTextCell(r, 2, note, false);
    }

    private void writeHeaderRow(Sheet s, String[] headers, CellStyle headerStyle) {
        Row h = s.createRow(0);
        for (int c = 0; c < headers.length; c++) {
            Cell cell = h.createCell(c);
            cell.setCellValue(headers[c]);
            cell.setCellStyle(headerStyle);
        }
    }

    private void finalizeSheet(Sheet s, int colCount, int dataRows) {
        for (int c = 0; c < colCount; c++) {
            s.setColumnWidth(c, c == 32 ? 36 * 256 : 20 * 256);
        }
        s.createFreezePane(0, 1);
        s.setAutoFilter(new CellRangeAddress(0, Math.max(0, dataRows), 0, colCount - 1));
    }

    private void setTextCell(Row r, int col, String value, boolean allowRawJson) {
        Cell cell = r.createCell(col);
        if (value == null || value.isEmpty()) {
            cell.setCellValue("");
            return;
        }
        if (!allowRawJson) {
            char first = value.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                value = "'" + value;
            }
        }
        cell.setCellValue(value.length() > 32000 ? value.substring(0, 32000) : value);
    }

    private void setNumberCell(Row r, int col, BigDecimal value) {
        Cell cell = r.createCell(col);
        if (value != null) {
            cell.setCellValue(value.doubleValue());
        } else {
            cell.setCellValue("");
        }
    }

    private void setIntCell(Row r, int col, Integer value) {
        Cell cell = r.createCell(col);
        if (value != null) {
            cell.setCellValue(value);
        } else {
            cell.setCellValue("");
        }
    }

    private JsonNode parseJson(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return objectMapper.readTree(raw); } catch (Exception e) { return null; }
    }

    private String jsonText(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) return "";
        JsonNode v = node.get(field);
        return v.isTextual() ? v.asText() : v.isValueNode() ? v.asText() : "";
    }

    private BigDecimal jsonDec(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) return null;
        return toDecimal(node.get(field).isNumber() ? node.get(field).decimalValue() : node.get(field).asText());
    }

    private Integer jsonInt(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) return null;
        try { return Integer.valueOf(node.get(field).asText().trim()); } catch (Exception e) { return null; }
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        return b == null ? "" : b;
    }

    private String str(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private String dateStr(Object value) {
        if (value == null) return "";
        String s = String.valueOf(value);
        return s.length() >= 10 ? s.substring(0, 10) : s;
    }

    private BigDecimal toDecimal(Object value) {
        if (value == null) return null;
        if (value instanceof BigDecimal b) return b;
        if (value instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        String s = String.valueOf(value).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return null;
        try { return new BigDecimal(s); } catch (NumberFormatException e) { return null; }
    }
}
