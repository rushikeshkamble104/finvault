package com.finvault.transactions;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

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
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "200") int limit
    ) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, txn_date, merchant, description, amount, txn_type, category, source, created_at FROM transactions WHERE 1=1"
        );
        List<Object> params = new ArrayList<>();
        if (category != null && !category.isBlank()) {
            sql.append(" AND category = ?");
            params.add(category);
        }
        if (txnType != null && !txnType.isBlank()) {
            sql.append(" AND txn_type = ?");
            params.add(txnType.toUpperCase());
        }
        if (source != null && !source.isBlank()) {
            sql.append(" AND source = ?");
            params.add(source.toUpperCase());
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (LOWER(merchant) LIKE ? OR LOWER(COALESCE(description, '')) LIKE ?)");
            String like = "%" + search.trim().toLowerCase() + "%";
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY txn_date DESC, id DESC LIMIT ?");
        params.add(Math.min(Math.max(limit, 1), 1000));

        return jdbc.queryForList(sql.toString(), params.toArray());
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> createManual(@Valid @RequestBody ManualTransactionRequest req) {
        boolean inserted = ingestionService.insertIfAbsent(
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
