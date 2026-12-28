package com.finvault.gold;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@RestController
@RequestMapping("/api/gold")
public class GoldController {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public GoldController(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    public List<Map<String, Object>> list(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        Map<String, Double> rates = currentRatesMap();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM gold_holdings WHERE (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL) ORDER BY purchase_date DESC, id DESC",
                userId, userId
        );
        return rows.stream().map(r -> enrich(r, rates)).toList();
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(HttpServletRequest req) {
        List<Map<String, Object>> items = list(req);
        Map<String, Object> snap = currentPrices();
        BigDecimal boughtG = BigDecimal.ZERO, soldG = BigDecimal.ZERO, cost = BigDecimal.ZERO, sells = BigDecimal.ZERO, making = BigDecimal.ZERO, gst = BigDecimal.ZERO, curVal = BigDecimal.ZERO;
        int unverified = 0;
        boolean completeVal = !items.isEmpty();
        Map<String, BigDecimal> byPurityGrams = new LinkedHashMap<>();
        Map<String, BigDecimal> byPurityVal = new LinkedHashMap<>();

        for (Map<String, Object> h : items) {
            if (!Boolean.TRUE.equals(h.get("userVerified"))) unverified++;
            BigDecimal g = dec(h.get("purchaseWeightGrams"));
            String purity = String.valueOf(h.getOrDefault("purity", "24K"));
            boolean isSell = "SELL".equalsIgnoreCase(String.valueOf(h.get("transactionType")));
            making = making.add(dec(h.get("makingCharges")));
            gst = gst.add(dec(h.get("gstAmount")));
            if (isSell) {
                soldG = soldG.add(g);
                sells = sells.add(dec(h.get("purchaseAmount")));
                byPurityGrams.merge(purity, g.negate(), BigDecimal::add);
            } else {
                boughtG = boughtG.add(g);
                cost = cost.add(dec(h.get("purchaseAmount")));
                byPurityGrams.merge(purity, g, BigDecimal::add);
                if (h.get("currentValue") != null) {
                    BigDecimal cv = dec(h.get("currentValue"));
                    curVal = curVal.add(cv);
                    byPurityVal.merge(purity, cv, BigDecimal::add);
                } else {
                    completeVal = false;
                }
            }
        }
        BigDecimal netG = boughtG.subtract(soldG);
        BigDecimal pl = completeVal ? curVal.subtract(cost) : null;
        BigDecimal plPct = (pl != null && cost.signum() > 0) ? pl.multiply(BigDecimal.valueOf(100)).divide(cost, 2, RoundingMode.HALF_UP) : null;
        List<Map<String, Object>> breakdown = byPurityGrams.entrySet().stream()
                .map(e -> Map.<String, Object>of("purity", e.getKey(), "netGrams", e.getValue(), "currentValue", byPurityVal.getOrDefault(e.getKey(), BigDecimal.ZERO)))
                .toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("holdingsCount", items.size());
        out.put("unverifiedCount", unverified);
        out.put("boughtWeightGrams", boughtG);
        out.put("soldWeightGrams", soldG);
        out.put("netWeightGrams", netG);
        out.put("goldOnlyCostBasis", cost);
        out.put("sellProceeds", sells);
        out.put("allInOutlay", cost.add(making).add(gst));
        out.put("totalMakingCharges", making);
        out.put("totalGst", gst);
        out.put("currentValue", completeVal ? curVal : null);
        out.put("profitLoss", pl);
        out.put("profitLossPercentage", plPct);
        out.put("allInProfitLoss", completeVal ? curVal.subtract(cost.add(making).add(gst)) : null);
        out.put("completeValuation", completeVal);
        out.put("completeCostBasis", true);
        out.put("purityBreakdown", breakdown);
        out.put("ratesSnapshot", snap);
        return out;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        LocalDate d = body.get("purchaseDate") != null ? LocalDate.parse(String.valueOf(body.get("purchaseDate"))) : LocalDate.now();
        BigDecimal weight = dec(body.get("purchaseWeightGrams"));
        if (weight.signum() <= 0) throw new IllegalArgumentException("purchaseWeightGrams must be > 0");
        BigDecimal ppg = body.get("purchasePricePerGram") != null ? dec(body.get("purchasePricePerGram")) : null;
        BigDecimal amt = body.get("purchaseAmount") != null ? dec(body.get("purchaseAmount")) : (ppg != null ? ppg.multiply(weight) : BigDecimal.ZERO);

        Long id = jdbc.queryForObject(
                """
                INSERT INTO gold_holdings (user_id, person_name, purchase_date, purchase_weight_grams, purchase_price_per_gram,
                    purchase_location, purity, gold_type, transaction_type, item_description, receipt_number, seller_gstin,
                    making_charges, gst_amount, invoice_total, purchase_amount, entry_method, source, user_verified, notes)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """,
                Long.class,
                userId, str(body.get("personName"), "Owner"), Date.valueOf(d), weight, ppg,
                body.get("purchaseLocation"), str(body.get("purity"), "24K").toUpperCase(Locale.ROOT),
                body.get("goldType"), str(body.get("transactionType"), "BUY").toUpperCase(Locale.ROOT),
                body.get("itemDescription"), body.get("receiptNumber"), body.get("sellerGstin"),
                dec(body.get("makingCharges")), dec(body.get("gstAmount")),
                body.get("invoiceTotal") != null ? dec(body.get("invoiceTotal")) : amt,
                amt, str(body.get("entryMethod"), "MANUAL"), str(body.get("source"), "MANUAL"),
                body.get("userVerified") == null || Boolean.TRUE.equals(body.get("userVerified")), body.get("notes")
        );
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM gold_holdings WHERE id = ?", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(enrich(row, currentRatesMap()));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        LocalDate d = body.get("purchaseDate") != null ? LocalDate.parse(String.valueOf(body.get("purchaseDate"))) : LocalDate.now();
        BigDecimal weight = dec(body.get("purchaseWeightGrams"));
        BigDecimal ppg = body.get("purchasePricePerGram") != null ? dec(body.get("purchasePricePerGram")) : null;
        BigDecimal amt = body.get("purchaseAmount") != null ? dec(body.get("purchaseAmount")) : (ppg != null ? ppg.multiply(weight) : BigDecimal.ZERO);
        int updated = jdbc.update(
                """
                UPDATE gold_holdings SET person_name=?, purchase_date=?, purchase_weight_grams=?, purchase_price_per_gram=?,
                    purchase_location=?, purity=?, gold_type=?, transaction_type=?, item_description=?, receipt_number=?,
                    making_charges=?, gst_amount=?, purchase_amount=?, notes=?, updated_at=NOW()
                WHERE id = ? AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)
                """,
                str(body.get("personName"), "Owner"), Date.valueOf(d), weight, ppg, body.get("purchaseLocation"),
                str(body.get("purity"), "24K").toUpperCase(Locale.ROOT), body.get("goldType"),
                str(body.get("transactionType"), "BUY").toUpperCase(Locale.ROOT), body.get("itemDescription"),
                body.get("receiptNumber"), dec(body.get("makingCharges")), dec(body.get("gstAmount")), amt, body.get("notes"),
                id, userId, userId
        );
        if (updated == 0) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(enrich(jdbc.queryForMap("SELECT * FROM gold_holdings WHERE id = ?", id), currentRatesMap()));
    }

    @PostMapping("/{id}/verify")
    public ResponseEntity<Map<String, Object>> verify(@PathVariable Long id, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        int updated = jdbc.update("UPDATE gold_holdings SET user_verified = TRUE, updated_at = NOW() WHERE id = ? AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)", id, userId, userId);
        if (updated == 0) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(enrich(jdbc.queryForMap("SELECT * FROM gold_holdings WHERE id = ?", id), currentRatesMap()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        int deleted = jdbc.update("DELETE FROM gold_holdings WHERE id = ? AND (?::BIGINT IS NULL OR user_id = ? OR user_id IS NULL)", id, userId, userId);
        return deleted > 0 ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @GetMapping("/current-prices")
    public Map<String, Object> currentPrices() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM gold_rate_snapshots ORDER BY id DESC LIMIT 1");
        if (rows.isEmpty()) {
            return Map.of("available", false, "rates", Map.of(), "stale", true, "message", "Enter manual gold rates or configure rate feed.");
        }
        Map<String, Object> row = rows.get(0);
        return Map.of(
                "available", true,
                "rates", parseRatesJson((String) row.get("rates_json")),
                "source", row.get("source"),
                "fetchedAt", String.valueOf(row.get("fetched_at")),
                "stale", false
        );
    }

    @PostMapping("/current-prices/refresh")
    public Map<String, Object> refreshPrices() { return currentPrices(); }

    @PostMapping("/current-prices/manual")
    public Map<String, Object> saveManualPrices(@RequestBody Map<String, Double> rates) throws Exception {
        String json = objectMapper.writeValueAsString(rates == null ? Map.of() : rates);
        jdbc.update("INSERT INTO gold_rate_snapshots (market_date, rates_json, source) VALUES (CURRENT_DATE, ?, 'MANUAL')", json);
        return currentPrices();
    }

    @GetMapping("/price-history")
    public Map<String, Object> priceHistory(@RequestParam(defaultValue = "30") int days) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT fetched_at, market_date, rates_json FROM gold_rate_snapshots ORDER BY id DESC LIMIT ?",
                Math.max(1, Math.min(days, 365))
        );
        List<Map<String, Object>> pts = rows.stream().map(r -> Map.<String, Object>of(
                "timestamp", String.valueOf(r.get("fetched_at")),
                "marketDate", String.valueOf(r.get("market_date")),
                "rates", parseRatesJson((String) r.get("rates_json"))
        )).toList();
        return Map.of("days", days, "points", pts);
    }

    @GetMapping("/analytics")
    public Map<String, Object> analytics() {
        return Map.of("available", false, "message", "Add daily rate snapshots to build gold timing analytics.");
    }

    @PostMapping("/detect-from-mail")
    public Map<String, Object> detectFromMail() {
        return Map.of("scannedEmails", 0, "newlyDetected", 0, "alreadyImported", 0, "skippedPromotions", 0);
    }

    @GetMapping("/duplicates")
    public List<Map<String, Object>> duplicates() { return List.of(); }

    private Map<String, Double> currentRatesMap() {
        Object r = currentPrices().get("rates");
        if (r instanceof Map<?, ?> m) {
            Map<String, Double> out = new LinkedHashMap<>();
            m.forEach((k, v) -> { if (v instanceof Number n) out.put(String.valueOf(k), n.doubleValue()); });
            return out;
        }
        return Map.of();
    }

    private Map<String, Double> parseRatesJson(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try { return objectMapper.readValue(json, new TypeReference<>() {}); } catch (Exception e) { return Map.of(); }
    }

    private Map<String, Object> enrich(Map<String, Object> r, Map<String, Double> rates) {
        String purity = String.valueOf(r.getOrDefault("purity", "24K"));
        BigDecimal w = dec(r.get("purchase_weight_grams"));
        BigDecimal cost = dec(r.get("purchase_amount"));
        Double rate = rates.get(purity);
        BigDecimal cv = rate != null ? w.multiply(BigDecimal.valueOf(rate)).setScale(2, RoundingMode.HALF_UP) : null;
        BigDecimal pl = cv != null ? cv.subtract(cost) : null;
        BigDecimal plPct = (pl != null && cost.signum() > 0) ? pl.multiply(BigDecimal.valueOf(100)).divide(cost, 2, RoundingMode.HALF_UP) : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("personName", r.get("person_name"));
        out.put("purchaseDate", String.valueOf(r.get("purchase_date")));
        out.put("purchaseWeightGrams", w);
        out.put("purchasePricePerGram", r.get("purchase_price_per_gram"));
        out.put("purchaseLocation", r.get("purchase_location"));
        out.put("purity", purity);
        out.put("goldType", r.get("gold_type"));
        out.put("transactionType", r.get("transaction_type"));
        out.put("itemDescription", r.get("item_description"));
        out.put("receiptNumber", r.get("receipt_number"));
        out.put("sellerGstin", r.get("seller_gstin"));
        out.put("makingCharges", r.get("making_charges"));
        out.put("gstAmount", r.get("gst_amount"));
        out.put("invoiceTotal", r.get("invoice_total"));
        out.put("purchaseAmount", cost);
        out.put("currentGoldRate", rate);
        out.put("currentValue", cv);
        out.put("profitLoss", pl);
        out.put("profitLossPercentage", plPct);
        out.put("entryMethod", r.get("entry_method"));
        out.put("source", r.get("source"));
        out.put("userVerified", r.get("user_verified"));
        out.put("notes", r.get("notes"));
        return out;
    }

    private BigDecimal dec(Object o) {
        if (o == null) return BigDecimal.ZERO;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try { return new BigDecimal(o.toString().trim()); } catch (Exception e) { return BigDecimal.ZERO; }
    }

    private String str(Object o, String def) {
        return o == null || o.toString().isBlank() ? def : o.toString().trim();
    }
}
