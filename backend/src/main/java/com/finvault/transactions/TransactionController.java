package com.finvault.transactions;

import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

    private static final Pattern FY_PATTERN = Pattern.compile("^FY\\s+(\\d{4})-\\d{2}$");
    private static final Pattern YEAR_PATTERN = Pattern.compile("^(\\d{4})$");
    private static final Pattern MONTH_PATTERN = Pattern.compile("^(0[1-9]|1[0-2])$");

    private final JdbcTemplate jdbc;
    private final TransactionIngestionService ingestionService;

    public TransactionController(JdbcTemplate jdbc, TransactionIngestionService ingestionService) {
        this.jdbc = jdbc;
        this.ingestionService = ingestionService;
    }

    @GetMapping
    public List<Map<String, Object>> list(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String txnType,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String bank,
            @RequestParam(required = false) String accountType,
            @RequestParam(required = false) String card,
            @RequestParam(required = false) String year,
            @RequestParam(required = false) String month,
            @RequestParam(required = false) String dateFrom,
            @RequestParam(required = false) String dateTo,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int limit,
            HttpServletRequest req
    ) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        String sourceLabelExpr =
                """
                COALESCE(
                    NULLIF(c.card_name, ''),
                    CASE
                        WHEN d.bank_name IS NOT NULL THEN REPLACE(d.bank_name, '_', ' ') || ' · ' || REPLACE(d.product_name, '_', ' ')
                        WHEN t.source = 'MANUAL' THEN 'Manual Entry'
                        ELSE 'Email Alert'
                    END
                )
                """;
        StringBuilder sql = new StringBuilder(
                """
                SELECT t.id, t.txn_date, t.merchant, t.description, t.amount, t.txn_type, t.category, t.source, t.created_at,
                       d.bank_name, d.product_name,
                """
                        + sourceLabelExpr + " AS source_label "
                        + """
                FROM transactions t
                LEFT JOIN documents d ON d.id = t.document_id
                LEFT JOIN (
                    SELECT DISTINCT ON (document_id) document_id, card_name
                    FROM credit_card_cycles
                    WHERE document_id IS NOT NULL
                    ORDER BY document_id, id DESC
                ) c ON c.document_id = d.id
                WHERE 1=1
                """
        );
        List<Object> params = new ArrayList<>();
        if (userId != null) {
            sql.append(" AND (t.user_id = ? OR t.user_id IS NULL)");
            params.add(userId);
        }
        if (category != null && !category.isBlank()) {
            sql.append(" AND t.category = ?");
            params.add(category);
        }
        if (txnType != null && !txnType.isBlank()) {
            sql.append(" AND t.txn_type = ?");
            params.add(txnType.toUpperCase());
        }
        if (source != null && !source.isBlank()) {
            sql.append(" AND t.source = ?");
            params.add(source.toUpperCase());
        }
        if (bank != null && !bank.isBlank()) {
            sql.append(" AND LOWER(COALESCE(d.bank_name, '')) = ?");
            params.add(bank.trim().toLowerCase());
        }
        if (accountType != null && !accountType.isBlank()) {
            if ("CREDIT_CARD".equalsIgnoreCase(accountType.trim())) {
                sql.append(" AND (UPPER(COALESCE(d.product_name, '')) LIKE '%CREDIT%' OR c.document_id IS NOT NULL)");
            } else if ("BANK_ACCOUNT".equalsIgnoreCase(accountType.trim())) {
                sql.append(" AND UPPER(COALESCE(d.product_name, '')) LIKE '%BANK%' AND c.document_id IS NULL");
            }
        }
        if (card != null && !card.isBlank()) {
            sql.append(" AND LOWER(").append(sourceLabelExpr).append(") = ?");
            params.add(card.trim().toLowerCase());
        }
        if (year != null && !year.isBlank()) {
            String trimmed = year.trim();
            Matcher fy = FY_PATTERN.matcher(trimmed);
            Matcher cal = YEAR_PATTERN.matcher(trimmed);
            if (fy.matches()) {
                int startYear = Integer.parseInt(fy.group(1));
                sql.append(" AND t.txn_date >= ? AND t.txn_date <= ?");
                params.add(Date.valueOf(LocalDate.of(startYear, 4, 1)));
                params.add(Date.valueOf(LocalDate.of(startYear + 1, 3, 31)));
            } else if (cal.matches()) {
                sql.append(" AND EXTRACT(YEAR FROM t.txn_date) = ?");
                params.add(Integer.parseInt(cal.group(1)));
            }
        }
        if (month != null && !month.isBlank()) {
            Matcher m = MONTH_PATTERN.matcher(month.trim());
            if (m.matches()) {
                sql.append(" AND EXTRACT(MONTH FROM t.txn_date) = ?");
                params.add(Integer.parseInt(m.group(1)));
            }
        }
        if (dateFrom != null && !dateFrom.isBlank()) {
            sql.append(" AND t.txn_date >= ?");
            params.add(Date.valueOf(LocalDate.parse(dateFrom.trim())));
        }
        if (dateTo != null && !dateTo.isBlank()) {
            sql.append(" AND t.txn_date <= ?");
            params.add(Date.valueOf(LocalDate.parse(dateTo.trim())));
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (LOWER(t.merchant) LIKE ? OR LOWER(COALESCE(t.description, '')) LIKE ?)");
            String like = "%" + search.trim().toLowerCase() + "%";
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY t.txn_date DESC, t.id DESC");
        if (limit > 0) {
            sql.append(" LIMIT ?");
            params.add(Math.min(limit, 100000));
        } else {
            sql.append(" LIMIT 100000");
        }

        return jdbc.queryForList(sql.toString(), params.toArray());
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> createManual(@Valid @RequestBody ManualTransactionRequest req, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        boolean inserted = ingestionService.insertIfAbsent(
                userId,
                null,
                null,
                null,
                req.txnDate(),
                req.merchant(),
                req.description(),
                req.amount(),
                req.txnType(),
                "MANUAL",
                "{}"
        );
        return ResponseEntity.status(inserted ? HttpStatus.CREATED : HttpStatus.OK)
                .body(Map.of("inserted", inserted));
    }

    public record ManualTransactionRequest(
            @NotNull LocalDate txnDate,
            @NotBlank String merchant,
            String description,
            @NotNull BigDecimal amount,
            @NotBlank String txnType
    ) {
    }
}
