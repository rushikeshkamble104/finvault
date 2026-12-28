package com.finvault.reports;

import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private final JdbcTemplate jdbc;

    public ReportController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/export/{kind}")
    public ResponseEntity<byte[]> exportExcel(@PathVariable String kind, HttpServletRequest req) throws Exception {
        Long userId = AuthController.extractUserId(req).orElse(null);
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if ("gold".equalsIgnoreCase(kind)) {
                Sheet s = wb.createSheet("Gold Inventory");
                Row h = s.createRow(0);
                h.createCell(0).setCellValue("Date");
                h.createCell(1).setCellValue("Person");
                h.createCell(2).setCellValue("Type");
                h.createCell(3).setCellValue("Purity");
                h.createCell(4).setCellValue("Weight (g)");
                h.createCell(5).setCellValue("Amount (INR)");
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT purchase_date, person_name, transaction_type, purity, purchase_weight_grams, purchase_amount FROM gold_holdings WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) ORDER BY purchase_date DESC",
                        userId, userId
                );
                for (int i = 0; i < rows.size(); i++) {
                    Row r = s.createRow(i + 1);
                    r.createCell(0).setCellValue(String.valueOf(rows.get(i).get("purchase_date")));
                    r.createCell(1).setCellValue(String.valueOf(rows.get(i).get("person_name")));
                    r.createCell(2).setCellValue(String.valueOf(rows.get(i).get("transaction_type")));
                    r.createCell(3).setCellValue(String.valueOf(rows.get(i).get("purity")));
                    r.createCell(4).setCellValue(String.valueOf(rows.get(i).get("purchase_weight_grams")));
                    r.createCell(5).setCellValue(String.valueOf(rows.get(i).get("purchase_amount")));
                }
            } else if ("budget".equalsIgnoreCase(kind)) {
                Sheet s = wb.createSheet("Budget Plans");
                Row h = s.createRow(0);
                h.createCell(0).setCellValue("Month");
                h.createCell(1).setCellValue("Income");
                h.createCell(2).setCellValue("Needs");
                h.createCell(3).setCellValue("Wants");
                h.createCell(4).setCellValue("Investments");
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT month_key, monthly_income, needs_spent, wants_spent, investments_spent FROM budget_plans WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) ORDER BY month_key DESC",
                        userId, userId
                );
                for (int i = 0; i < rows.size(); i++) {
                    Row r = s.createRow(i + 1);
                    r.createCell(0).setCellValue(String.valueOf(rows.get(i).get("month_key")));
                    r.createCell(1).setCellValue(String.valueOf(rows.get(i).get("monthly_income")));
                    r.createCell(2).setCellValue(String.valueOf(rows.get(i).get("needs_spent")));
                    r.createCell(3).setCellValue(String.valueOf(rows.get(i).get("wants_spent")));
                    r.createCell(4).setCellValue(String.valueOf(rows.get(i).get("investments_spent")));
                }
            } else {
                Sheet s = wb.createSheet("Holdings & Assets");
                Row h = s.createRow(0);
                h.createCell(0).setCellValue("Type");
                h.createCell(1).setCellValue("Institution");
                h.createCell(2).setCellValue("Name");
                h.createCell(3).setCellValue("Current Value");
                h.createCell(4).setCellValue("Invested Value");
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT asset_type, institution, name, current_value, invested_value FROM holdings WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) ORDER BY asset_type, current_value DESC",
                        userId, userId
                );
                for (int i = 0; i < rows.size(); i++) {
                    Row r = s.createRow(i + 1);
                    r.createCell(0).setCellValue(String.valueOf(rows.get(i).get("asset_type")));
                    r.createCell(1).setCellValue(String.valueOf(rows.get(i).get("institution")));
                    r.createCell(2).setCellValue(String.valueOf(rows.get(i).get("name")));
                    r.createCell(3).setCellValue(String.valueOf(rows.get(i).get("current_value")));
                    r.createCell(4).setCellValue(String.valueOf(rows.get(i).get("invested_value")));
                }
            }
            wb.write(out);
            String filename = "finvault-" + kind.toLowerCase() + ".xlsx";
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                    .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(out.toByteArray());
        }
    }
}
