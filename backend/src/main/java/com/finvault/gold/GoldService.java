package com.finvault.gold;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class GoldService {
    private static final Logger log = LoggerFactory.getLogger(GoldService.class);
    private static final Set<String> VALID_PURITIES = Set.of("24K", "24K995", "22K", "21K", "20K", "18K", "16K", "14K", "10K", "9K");

    private final JdbcTemplate jdbc;
    private final GoldPriceService goldPriceService;
    private final GoldExcelService goldExcelService;
    private final ObjectMapper objectMapper;

    public GoldService(JdbcTemplate jdbc, GoldPriceService goldPriceService,
                       GoldExcelService goldExcelService, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.goldPriceService = goldPriceService;
        this.goldExcelService = goldExcelService;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public GoldResponse saveOrUpdateGold(Long userId, GoldRequest request) {
        if (request == null) throw new IllegalArgumentException("Gold holding details are required.");
        request.setUserId(userId);
        return saveOrUpdateGoldInternal(userId, request, null, null);
    }

    private GoldResponse saveOrUpdateGoldInternal(Long userId, GoldRequest request, Map<String, BigDecimal> rates, String rateError) {
        request.setUserId(userId);
        validateGoldRequest(request);
        assertReceiptIdentityAvailable(userId, request);
        assertManualDuplicateAvailable(userId, request);

        String purity = request.getPurity().trim().toUpperCase(Locale.ROOT);
        String txnType = normalizeTransactionType(request.getTransactionType());
        String entryMethod = cleanOptional(request.getEntryMethod());
        if (entryMethod == null) entryMethod = isManualEntry(request) ? "MANUAL" : "EXCEL";
        else entryMethod = entryMethod.toUpperCase(Locale.ROOT);

        ValuationResult val = computeValuation(txnType, request.getPurchaseWeightGrams(), purity, request.getPurchaseAmount(), rates, rateError);

        Long id;
        if (request.getId() == null) {
            id = jdbc.queryForObject(
                    """
                    INSERT INTO gold_holdings (
                        user_id, person_name, purchase_date, purchase_weight_grams, purchase_price_per_gram,
                        purchase_location, purity, gold_type, transaction_type, item_description, receipt_number,
                        seller_gstin, gross_weight_grams, making_charges, gst_amount, invoice_total,
                        purchase_amount, receipt_details_json, source_page_number, source_line_number,
                        current_gold_rate, current_value, profit_loss, profit_loss_percentage,
                        valuation_error, profit_loss_error, entry_method, source, user_verified,
                        notes, image_url, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, TRUE, ?, ?, NOW(), NOW())
                    RETURNING id
                    """,
                    Long.class,
                    userId, request.getPersonName().trim(), Date.valueOf(request.getPurchaseDate()),
                    request.getPurchaseWeightGrams(), request.getPurchasePricePerGram(),
                    cleanOptional(request.getPurchaseLocation()), purity, cleanOptional(request.getGoldType()),
                    txnType, cleanOptional(request.getItemDescription()), cleanOptional(request.getReceiptNumber()),
                    cleanOptional(request.getSellerGstin()), request.getGrossWeightGrams(),
                    request.getMakingCharges(), request.getGstAmount(), request.getInvoiceTotal(),
                    request.getPurchaseAmount(), request.getReceiptDetailsJson(),
                    request.getSourcePageNumber(), request.getSourceLineNumber(),
                    val.rate(), val.currentValue(), val.profitLoss(), val.profitLossPct(),
                    val.valuationError(), val.profitLossError(),
                    entryMethod, "EXCEL".equals(entryMethod) ? "EXCEL" : "MANUAL",
                    cleanOptional(request.getNotes()), cleanOptional(request.getImageUrl())
            );
        } else {
            int updated = jdbc.update(
                    """
                    UPDATE gold_holdings SET
                        person_name=?, purchase_date=?, purchase_weight_grams=?, purchase_price_per_gram=?,
                        purchase_location=?, purity=?, gold_type=?, transaction_type=?, item_description=?,
                        receipt_number=?, seller_gstin=?, gross_weight_grams=?, making_charges=?, gst_amount=?,
                        invoice_total=?, purchase_amount=?, receipt_details_json=?, source_page_number=?,
                        source_line_number=?, current_gold_rate=?, current_value=?, profit_loss=?,
                        profit_loss_percentage=?, valuation_error=?, profit_loss_error=?, entry_method=?,
                        source=?, notes=?, image_url=?, updated_at=NOW()
                    WHERE id = ? AND user_id = ?
                    """,
                    request.getPersonName().trim(), Date.valueOf(request.getPurchaseDate()),
                    request.getPurchaseWeightGrams(), request.getPurchasePricePerGram(),
                    cleanOptional(request.getPurchaseLocation()), purity, cleanOptional(request.getGoldType()),
                    txnType, cleanOptional(request.getItemDescription()), cleanOptional(request.getReceiptNumber()),
                    cleanOptional(request.getSellerGstin()), request.getGrossWeightGrams(),
                    request.getMakingCharges(), request.getGstAmount(), request.getInvoiceTotal(),
                    request.getPurchaseAmount(), request.getReceiptDetailsJson(),
                    request.getSourcePageNumber(), request.getSourceLineNumber(),
                    val.rate(), val.currentValue(), val.profitLoss(), val.profitLossPct(),
                    val.valuationError(), val.profitLossError(), entryMethod,
                    "EXCEL".equals(entryMethod) ? "EXCEL" : "MANUAL",
                    cleanOptional(request.getNotes()), cleanOptional(request.getImageUrl()),
                    request.getId(), userId
            );
            if (updated == 0) {
                throw new IllegalArgumentException("Gold entry not found.");
            }
            id = request.getId();
        }
        return getGoldById(userId, id);
    }

    @Transactional
    public Map<String, Object> importExcel(MultipartFile file, Long userId) {
        List<GoldExcelService.ParsedGoldRow> parsedRows = goldExcelService.parse(file);
        List<String> validationErrors = new ArrayList<>();
        Map<String, Integer> identitiesInWorkbook = new HashMap<>();
        for (GoldExcelService.ParsedGoldRow parsedRow : parsedRows) {
            if (!parsedRow.isValid()) {
                validationErrors.add(parsedRow.error());
                continue;
            }
            GoldRequest request = parsedRow.request();
            request.setUserId(userId);
            String identity = receiptIdentity(userId, request);
            Integer previousRow = identitiesInWorkbook.putIfAbsent(identity, parsedRow.rowNumber());
            if (previousRow != null) {
                validationErrors.add("Rows " + previousRow + " and " + parsedRow.rowNumber()
                        + " contain the same receipt, source page, and source line. Remove the duplicate line.");
            }
        }
        if (!validationErrors.isEmpty()) {
            throw new IllegalArgumentException("Workbook validation failed. No holdings were changed. " + String.join(" ", validationErrors));
        }

        Map<String, List<GoldExcelService.ParsedGoldRow>> receiptGroups = parsedRows.stream()
                .collect(Collectors.groupingBy(row -> invoiceGroupKey(userId, row.request()), LinkedHashMap::new, Collectors.toList()));
        for (List<GoldExcelService.ParsedGoldRow> group : receiptGroups.values()) {
            BigDecimal invoiceTotal = null;
            for (GoldExcelService.ParsedGoldRow row : group) {
                BigDecimal rowTotal = row.request().getInvoiceTotal();
                if (rowTotal == null) continue;
                if (invoiceTotal != null && invoiceTotal.compareTo(rowTotal) != 0) {
                    validationErrors.add("Rows for receipt " + row.request().getReceiptNumber()
                            + " contain different Invoice Total values. Use the exact same receipt total on each receipt line.");
                } else {
                    invoiceTotal = rowTotal;
                }
            }
        }
        if (!validationErrors.isEmpty()) {
            throw new IllegalArgumentException("Workbook validation failed. No holdings were changed. " + String.join(" ", validationErrors));
        }

        List<Map<String, Object>> rowResults = new ArrayList<>();
        int importedCount = 0;
        int updatedCount = 0;
        List<GoldResponse> existingForUser = getUserGoldHoldingsRaw(userId);
        Set<Long> claimedIds = new HashSet<>();
        Map<String, BigDecimal> importRates = Map.of();
        String importRateError = null;
        try {
            importRates = goldPriceService.getCurrentGoldPrices();
        } catch (RuntimeException e) {
            importRateError = e.getMessage();
        }

        for (GoldExcelService.ParsedGoldRow parsedRow : parsedRows) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("rowNumber", parsedRow.rowNumber());
            GoldRequest request = parsedRow.request();
            request.setUserId(userId);
            GoldResponse existing = findExistingImportMatch(request, existingForUser, claimedIds);
            if (existing != null) {
                request.setId(existing.getId());
                claimedIds.add(existing.getId());
            }
            GoldResponse saved;
            try {
                saved = saveOrUpdateGoldInternal(userId, request, importRates, importRateError);
            } catch (IllegalArgumentException e) {
                String msg = e.getMessage() == null ? "Invalid row." : e.getMessage();
                String prefixed = msg.startsWith("Row ") ? msg : "Row " + parsedRow.rowNumber() + ": " + msg;
                throw new IllegalArgumentException("Workbook validation failed. No holdings were changed. " + prefixed, e);
            }
            boolean updated = existing != null;
            result.put("status", updated ? "updated" : "imported");
            result.put("goldId", saved.getId());
            if (request.getNotes() != null && !request.getNotes().isBlank()) result.put("details", request.getNotes().trim());
            if (saved.getValuationError() != null) result.put("valuationError", saved.getValuationError());
            if (saved.getProfitLossError() != null) result.put("profitLossError", saved.getProfitLossError());
            if (updated) updatedCount++;
            else importedCount++;
            rowResults.add(result);
        }

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("totalRows", parsedRows.size());
        response.put("importedCount", importedCount);
        response.put("updatedCount", updatedCount);
        response.put("skippedCount", parsedRows.size() - importedCount - updatedCount);
        response.put("rows", rowResults);
        return response;
    }

    public byte[] createExcelTemplate() throws java.io.IOException {
        return goldExcelService.createTemplate();
    }

    public void deleteGold(Long userId, Long goldId) {
        int deleted = jdbc.update("DELETE FROM gold_holdings WHERE id = ? AND user_id = ?", goldId, userId);
        if (deleted == 0) throw new IllegalArgumentException("Gold entry not found.");
    }

    public GoldResponse verifyGold(Long userId, Long goldId) {
        int updated = jdbc.update("UPDATE gold_holdings SET user_verified = TRUE, updated_at = NOW() WHERE id = ? AND user_id = ?", goldId, userId);
        if (updated == 0) throw new IllegalArgumentException("Gold entry not found.");
        return getGoldById(userId, goldId);
    }

    public GoldResponse getGoldById(Long userId, Long goldId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM gold_holdings WHERE id = ? AND user_id = ?", goldId, userId);
        if (rows.isEmpty()) throw new IllegalArgumentException("Gold entry not found.");
        Map<String, BigDecimal> rates = Map.of();
        String rateError = null;
        try { rates = goldPriceService.getCurrentGoldPrices(); } catch (RuntimeException e) { rateError = e.getMessage(); }
        return mapAndValueRow(rows.get(0), rates, rateError);
    }

    public List<GoldResponse> getUserGoldHoldings(Long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM gold_holdings WHERE user_id = ? ORDER BY purchase_date DESC, id DESC", userId);
        Map<String, BigDecimal> rates = Map.of();
        String rateError = null;
        try { rates = goldPriceService.getCurrentGoldPrices(); } catch (RuntimeException e) { rateError = e.getMessage(); }
        final Map<String, BigDecimal> fRates = rates;
        final String fErr = rateError;
        return rows.stream().map(r -> mapAndValueRow(r, fRates, fErr)).toList();
    }

    private List<GoldResponse> getUserGoldHoldingsRaw(Long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM gold_holdings WHERE user_id = ? ORDER BY purchase_date DESC, id DESC", userId);
        return rows.stream().map(r -> mapAndValueRow(r, Map.of(), "skip")).toList();
    }

    public Map<String, Object> refreshPricesAndRevalueAll(Long userId) {
        Map<String, Object> snapshot = goldPriceService.refreshCurrentPriceSnapshot();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM gold_holdings WHERE user_id = ? ORDER BY purchase_date DESC, id DESC", userId);
        @SuppressWarnings("unchecked")
        Map<String, BigDecimal> rates = snapshot.get("rates") instanceof Map<?, ?> m
                ? (Map<String, BigDecimal>) m : Map.of();
        String rateError = rates.isEmpty() ? "The verified gold rate snapshot is unavailable." : null;
        List<Map<String, Object>> unpriced = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            GoldResponse r = mapAndValueRow(row, rates, rateError);
            jdbc.update(
                    """
                    UPDATE gold_holdings SET current_gold_rate=?, current_value=?, profit_loss=?,
                        profit_loss_percentage=?, valuation_error=?, profit_loss_error=?, updated_at=NOW()
                    WHERE id = ? AND user_id = ?
                    """,
                    r.getCurrentGoldRate(), r.getCurrentValue(), r.getProfitLoss(),
                    r.getProfitLossPercentage(), r.getValuationError(), r.getProfitLossError(),
                    r.getId(), userId
            );
            if (r.getValuationError() != null) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("goldId", r.getId());
                item.put("purity", r.getPurity());
                item.put("error", r.getValuationError());
                unpriced.add(item);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>(snapshot);
        result.put("holdingsUpdated", rows.size());
        result.put("unpricedHoldings", unpriced);
        return result;
    }

    private static String normalizePurityKey(String purity) {
        if (purity == null || purity.isBlank()) return "UNKNOWN";
        String key = purity.trim().toUpperCase(Locale.ROOT).replaceAll("[\\s().%_-]", "");
        if ("995".equals(key) || "9950".equals(key)) return "24K995";
        return key.isEmpty() ? "UNKNOWN" : key;
    }

    public Map<String, Object> getUserGoldSummary(Long userId) {
        List<GoldResponse> goldHoldings = getUserGoldHoldings(userId);
        Map<String, BigDecimal> rates = Map.of();
        try { rates = goldPriceService.getCurrentGoldPrices(); } catch (RuntimeException ignored) {}

        BigDecimal boughtWeight = BigDecimal.ZERO;
        BigDecimal soldWeight = BigDecimal.ZERO;
        BigDecimal totalPurchaseAmount = BigDecimal.ZERO;
        BigDecimal totalSellProceeds = BigDecimal.ZERO;
        BigDecimal matchedSellProceeds = BigDecimal.ZERO;
        Map<String, BigDecimal> netWeightByPurity = new LinkedHashMap<>();
        Map<String, BigDecimal> boughtWeightByPurity = new LinkedHashMap<>();
        int buyCount = 0;
        int buyValued = 0;
        boolean completePurchaseBasis = true;

        for (GoldResponse gold : goldHoldings) {
            boolean isSell = "SELL".equalsIgnoreCase(gold.getTransactionType());
            String purityKey = normalizePurityKey(gold.getPurity());
            BigDecimal weight = gold.getPurchaseWeightGrams() == null ? BigDecimal.ZERO : gold.getPurchaseWeightGrams();
            if (isSell) {
                soldWeight = soldWeight.add(weight);
                netWeightByPurity.merge(purityKey, weight.negate(), BigDecimal::add);
                if (gold.getPurchaseAmount() != null && gold.getPurchaseAmount().compareTo(BigDecimal.ZERO) > 0) {
                    totalSellProceeds = totalSellProceeds.add(gold.getPurchaseAmount());
                }
            } else {
                buyCount++;
                if (gold.getCurrentGoldRate() != null) buyValued++;
                boughtWeight = boughtWeight.add(weight);
                boughtWeightByPurity.merge(purityKey, weight, BigDecimal::add);
                netWeightByPurity.merge(purityKey, weight, BigDecimal::add);
                if (gold.getPurchaseAmount() == null || gold.getPurchaseAmount().compareTo(BigDecimal.ZERO) <= 0) {
                    completePurchaseBasis = false;
                } else {
                    totalPurchaseAmount = totalPurchaseAmount.add(gold.getPurchaseAmount());
                }
            }
        }
        // Only offset P&L with SELL proceeds for purities that also have BUY records.
        for (GoldResponse gold : goldHoldings) {
            if (!"SELL".equalsIgnoreCase(gold.getTransactionType())) continue;
            if (gold.getPurchaseAmount() == null || gold.getPurchaseAmount().compareTo(BigDecimal.ZERO) <= 0) continue;
            String purityKey = normalizePurityKey(gold.getPurity());
            if (boughtWeightByPurity.getOrDefault(purityKey, BigDecimal.ZERO).compareTo(BigDecimal.ZERO) > 0) {
                matchedSellProceeds = matchedSellProceeds.add(gold.getPurchaseAmount());
            }
        }

        boolean completeValuation = buyCount > 0 && buyValued == buyCount;
        BigDecimal totalWeight = boughtWeight.subtract(soldWeight);
        BigDecimal totalCurrentValue = BigDecimal.ZERO;
        if (completeValuation) {
            for (var entry : netWeightByPurity.entrySet()) {
                BigDecimal rem = entry.getValue().max(BigDecimal.ZERO);
                if (rem.compareTo(BigDecimal.ZERO) > 0) {
                    BigDecimal purityRate = goldPriceService.getPriceForPurity(entry.getKey(), rates);
                    totalCurrentValue = totalCurrentValue.add(rem.multiply(purityRate).setScale(2, RoundingMode.HALF_UP));
                }
            }
        }
        boolean completeFinancialSummary = completeValuation && completePurchaseBasis;
        BigDecimal totalProfitLoss = completeFinancialSummary
                ? totalCurrentValue.add(matchedSellProceeds).subtract(totalPurchaseAmount) : null;
        BigDecimal overallPct = (completeFinancialSummary && totalPurchaseAmount.compareTo(BigDecimal.ZERO) > 0)
                ? totalProfitLoss.divide(totalPurchaseAmount, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP)
                : null;

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalHoldings", goldHoldings.size());
        summary.put("totalWeightGrams", totalWeight);
        summary.put("grossBoughtWeightGrams", boughtWeight);
        summary.put("totalSoldWeightGrams", soldWeight);
        summary.put("totalSellProceeds", totalSellProceeds);
        summary.put("matchedSellProceeds", matchedSellProceeds);
        summary.put("totalPurchaseAmount", completePurchaseBasis ? totalPurchaseAmount : null);
        summary.put("totalCurrentValue", completeValuation ? totalCurrentValue : null);
        summary.put("totalProfitLoss", totalProfitLoss);
        summary.put("overallProfitLossPercentage", overallPct);
        summary.put("valuationAvailable", completeValuation);
        summary.put("purchaseBasisAvailable", completePurchaseBasis);
        summary.put("unpricedCount", buyCount - buyValued);
        return summary;
    }

    public Map<String, Object> getFinVaultSummary(Long userId) {
        List<GoldResponse> items = getUserGoldHoldings(userId);
        Map<String, Object> snap;
        try { snap = goldPriceService.getCurrentPriceSnapshot(); }
        catch (RuntimeException e) { snap = Map.of("available", false, "rates", Map.of(), "stale", true, "message", e.getMessage()); }
        Map<String, Object> diy = getUserGoldSummary(userId);

        BigDecimal making = BigDecimal.ZERO, gst = BigDecimal.ZERO;
        int unverified = 0;
        Map<String, BigDecimal> byPurityGrams = new LinkedHashMap<>();
        Map<String, BigDecimal> byPurityVal = new LinkedHashMap<>();
        for (GoldResponse h : items) {
            if (!Boolean.TRUE.equals(h.getUserVerified())) unverified++;
            if (!"SELL".equalsIgnoreCase(h.getTransactionType())) {
                if (h.getMakingCharges() != null) making = making.add(h.getMakingCharges());
                if (h.getGstAmount() != null) gst = gst.add(h.getGstAmount());
            }
            BigDecimal g = h.getPurchaseWeightGrams() != null ? h.getPurchaseWeightGrams() : BigDecimal.ZERO;
            String purity = h.getPurity() != null ? h.getPurity() : "24K";
            if ("SELL".equalsIgnoreCase(h.getTransactionType())) {
                byPurityGrams.merge(purity, g.negate(), BigDecimal::add);
            } else {
                byPurityGrams.merge(purity, g, BigDecimal::add);
                if (h.getCurrentValue() != null) byPurityVal.merge(purity, h.getCurrentValue(), BigDecimal::add);
            }
        }
        BigDecimal cost = diy.get("totalPurchaseAmount") instanceof BigDecimal b ? b : BigDecimal.ZERO;
        BigDecimal matchedSell = diy.get("matchedSellProceeds") instanceof BigDecimal b ? b : BigDecimal.ZERO;
        BigDecimal allInOutlay = cost.add(making).add(gst);
        BigDecimal curVal = diy.get("totalCurrentValue") instanceof BigDecimal b ? b : null;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("holdingsCount", items.size());
        out.put("unverifiedCount", unverified);
        out.put("boughtWeightGrams", diy.get("grossBoughtWeightGrams"));
        out.put("soldWeightGrams", diy.get("totalSoldWeightGrams"));
        out.put("netWeightGrams", diy.get("totalWeightGrams"));
        out.put("goldOnlyCostBasis", cost);
        out.put("sellProceeds", diy.get("totalSellProceeds"));
        out.put("matchedSellProceeds", matchedSell);
        out.put("allInOutlay", allInOutlay);
        out.put("totalMakingCharges", making);
        out.put("totalGst", gst);
        out.put("currentValue", curVal);
        out.put("profitLoss", diy.get("totalProfitLoss"));
        out.put("profitLossPercentage", diy.get("overallProfitLossPercentage"));
        out.put("allInProfitLoss", curVal != null ? curVal.add(matchedSell).subtract(allInOutlay) : null);
        out.put("completeValuation", Boolean.TRUE.equals(diy.get("valuationAvailable")) && !items.isEmpty());
        out.put("completeCostBasis", Boolean.TRUE.equals(diy.get("purchaseBasisAvailable")));
        out.put("purityBreakdown", byPurityGrams.entrySet().stream()
                .map(e -> Map.<String, Object>of("purity", e.getKey(), "netGrams", e.getValue(), "currentValue", byPurityVal.getOrDefault(e.getKey(), BigDecimal.ZERO)))
                .toList());
        out.put("ratesSnapshot", snap);
        return out;
    }

    private GoldResponse mapAndValueRow(Map<String, Object> r, Map<String, BigDecimal> rates, String rateError) {
        GoldResponse g = new GoldResponse();
        g.setId(((Number) r.get("id")).longValue());
        g.setUserId(r.get("user_id") == null ? null : ((Number) r.get("user_id")).longValue());
        g.setPersonName(str(r.get("person_name")));
        g.setPurchaseDate(toLocalDate(r.get("purchase_date")));
        g.setPurchaseWeightGrams(decOrNull(r.get("purchase_weight_grams")));
        g.setPurchasePricePerGram(decOrNull(r.get("purchase_price_per_gram")));
        g.setPurchaseLocation(str(r.get("purchase_location")));
        g.setPurity(str(r.get("purity")));
        g.setGoldType(str(r.get("gold_type")));
        g.setTransactionType(r.get("transaction_type") == null ? "BUY" : String.valueOf(r.get("transaction_type")));
        g.setItemDescription(str(r.get("item_description")));
        g.setReceiptNumber(str(r.get("receipt_number")));
        g.setSellerGstin(str(r.get("seller_gstin")));
        g.setGrossWeightGrams(decOrNull(r.get("gross_weight_grams")));
        g.setMakingCharges(decOrNull(r.get("making_charges")));
        g.setGstAmount(decOrNull(r.get("gst_amount")));
        g.setInvoiceTotal(decOrNull(r.get("invoice_total")));
        g.setReceiptDetailsJson(str(r.get("receipt_details_json")));
        g.setSourcePageNumber(r.get("source_page_number") == null ? null : ((Number) r.get("source_page_number")).intValue());
        g.setSourceLineNumber(r.get("source_line_number") == null ? null : ((Number) r.get("source_line_number")).intValue());
        g.setPurchaseAmount(decOrNull(r.get("purchase_amount")));
        g.setEntryMethod(r.get("entry_method") == null ? "MANUAL" : String.valueOf(r.get("entry_method")));
        g.setSource(r.get("source") == null ? "MANUAL" : String.valueOf(r.get("source")));
        g.setUserVerified(r.get("user_verified") == null || Boolean.TRUE.equals(r.get("user_verified")));
        g.setNotes(str(r.get("notes")));
        g.setImageUrl(str(r.get("image_url")));
        g.setCreatedAt(toLocalDate(r.get("created_at")));
        g.setUpdatedAt(toLocalDate(r.get("updated_at")));

        if (!"skip".equals(rateError)) {
            ValuationResult val = computeValuation(g.getTransactionType(), g.getPurchaseWeightGrams(), g.getPurity(), g.getPurchaseAmount(), rates, rateError);
            g.setCurrentGoldRate(val.rate());
            g.setCurrentValue(val.currentValue());
            g.setProfitLoss(val.profitLoss());
            g.setProfitLossPercentage(val.profitLossPct());
            g.setValuationError(val.valuationError());
            g.setProfitLossError(val.profitLossError());
        }
        return g;
    }

    private ValuationResult computeValuation(String txnType, BigDecimal weight, String purity, BigDecimal purchaseAmount,
                                             Map<String, BigDecimal> rates, String rateError) {
        if (rateError != null) {
            return new ValuationResult(null, null, null, null, rateError.isBlank() ? "Current valuation is unavailable." : rateError, null);
        }
        try {
            Map<String, BigDecimal> effectiveRates = (rates == null || rates.isEmpty()) ? goldPriceService.getCurrentGoldPrices() : rates;
            BigDecimal currentGoldRate = goldPriceService.getPriceForPurity(purity, effectiveRates);
            if ("SELL".equalsIgnoreCase(txnType)) {
                return new ValuationResult(currentGoldRate, BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP), null, null, null, null);
            }
            BigDecimal currentValue = weight.multiply(currentGoldRate).setScale(2, RoundingMode.HALF_UP);
            if (purchaseAmount == null || purchaseAmount.compareTo(BigDecimal.ZERO) <= 0) {
                return new ValuationResult(currentGoldRate, currentValue, null, null, null,
                        "A positive verified gold-only purchase basis is not recorded, so item-level profit/loss is unavailable. A bill total is not used as a substitute.");
            }
            BigDecimal pl = currentValue.subtract(purchaseAmount).setScale(2, RoundingMode.HALF_UP);
            BigDecimal plPct = pl.divide(purchaseAmount, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100)).setScale(2, RoundingMode.HALF_UP);
            return new ValuationResult(currentGoldRate, currentValue, pl, plPct, null, null);
        } catch (Exception e) {
            log.debug("Valuation unavailable for purity {}: {}", purity, e.getMessage());
            return new ValuationResult(null, null, null, null,
                    e.getMessage() == null ? "Current valuation is unavailable." : e.getMessage(), null);
        }
    }

    private void validateGoldRequest(GoldRequest request) {
        if (request.getPersonName() == null || request.getPersonName().isBlank()) throw new IllegalArgumentException("Person Name is required.");
        if (request.getPurchaseDate() == null) throw new IllegalArgumentException("Purchase Date is required.");
        if (request.getPurchaseDate().isAfter(LocalDate.now())) throw new IllegalArgumentException("Purchase Date cannot be in the future.");
        if (request.getPurchaseWeightGrams() == null || request.getPurchaseWeightGrams().compareTo(new BigDecimal("0.0001")) < 0) {
            throw new IllegalArgumentException("Net Weight must be at least 0.0001 grams.");
        }
        if (request.getPurchasePricePerGram() != null && request.getPurchasePricePerGram().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Purchase Rate per gram must be positive when supplied.");
        }
        if (request.getPurchaseAmount() != null && request.getPurchaseAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Purchase Amount must be positive when supplied.");
        }
        if (request.getInvoiceTotal() != null && request.getInvoiceTotal().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Invoice Total must be positive when supplied.");
        }
        if (request.getMakingCharges() != null && request.getMakingCharges().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Making Charges cannot be negative.");
        }
        if (request.getGstAmount() != null && request.getGstAmount().compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("GST Amount cannot be negative.");
        }
        boolean manualEntry = isManualEntry(request);
        if (request.getPurchaseAmount() == null && (manualEntry || request.getInvoiceTotal() == null)) {
            throw new IllegalArgumentException("Enter the verified gold-only purchase basis or the exact receipt Invoice Total. Invoice Total alone does not establish gold-only profit/loss.");
        }
        if (request.getPurity() == null || !VALID_PURITIES.contains(request.getPurity().trim().toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Purity must be explicitly stated and supported by the tracker.");
        }
        if (!manualEntry && (request.getReceiptNumber() == null || request.getReceiptNumber().isBlank()
                || Set.of("-", "n/a", "na", "unknown", "not provided", "not available")
                .contains(request.getReceiptNumber().trim().toLowerCase(Locale.ROOT)))) {
            throw new IllegalArgumentException("A real Receipt Number is required to prevent duplicate holdings.");
        }
        if (request.getGoldType() == null || request.getGoldType().isBlank()) throw new IllegalArgumentException("Gold Type is required.");
        normalizeTransactionType(request.getTransactionType());
        if (!manualEntry && (request.getItemDescription() == null || request.getItemDescription().isBlank())) {
            throw new IllegalArgumentException("Item Description is required.");
        }
        if (!manualEntry && (request.getSourcePageNumber() == null || request.getSourcePageNumber() < 1
                || request.getSourceLineNumber() == null || request.getSourceLineNumber() < 1)) {
            throw new IllegalArgumentException("Source Page and Source Line must be positive whole numbers to prevent duplicate holdings.");
        }
        if (manualEntry && (request.getSourcePageNumber() != null || request.getSourceLineNumber() != null)) {
            throw new IllegalArgumentException("Manual entries cannot claim PDF page or receipt line provenance.");
        }
        if (request.getGrossWeightGrams() != null && request.getGrossWeightGrams().compareTo(request.getPurchaseWeightGrams()) < 0) {
            throw new IllegalArgumentException("Gross Weight cannot be less than net Weight.");
        }
        if (manualEntry) validateManualPurchaseBasis(request);
        else validateGoldOnlyPurchaseBasis(request);
    }

    private boolean isManualEntry(GoldRequest request) {
        return request != null && "manual".equalsIgnoreCase(cleanOptional(request.getEntryMethod()));
    }

    private void validateManualPurchaseBasis(GoldRequest request) {
        if (request.getPurchaseAmount() == null) {
            throw new IllegalArgumentException("Enter a gold-only purchase amount or calculate it from the historical purchase rate and net weight. Invoice total alone cannot be used for profit/loss.");
        }
        if (request.getGstAmount() == null) {
            throw new IllegalArgumentException("Enter the printed GST amount or record the standard 3% GST calculation separately.");
        }
        JsonNode details = parseJsonObject(request.getReceiptDetailsJson(), "Manual entry basis details");
        if (!"manual".equalsIgnoreCase(text(details, "entryMethod"))) {
            throw new IllegalArgumentException("Manual entry provenance must be recorded as entryMethod=manual.");
        }
        if (!details.has("goldOnlyPurchaseBasisInr") || !details.has("purchaseAmountSource") || !details.has("purchaseAmountCalculated")) {
            throw new IllegalArgumentException("Manual entry must record the gold-only basis, its source, and whether it was calculated.");
        }
        BigDecimal basis = decimalField(details, "goldOnlyPurchaseBasisInr");
        if (request.getPurchaseAmount().subtract(basis).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw new IllegalArgumentException("Purchase Amount does not match the manual gold-only basis.");
        }
        String source = text(details, "purchaseAmountSource");
        if (!Set.of("manualGoldOnlyAmount", "manualRateTimesNetWeight").contains(source)) {
            throw new IllegalArgumentException("Manual purchase basis must come from a manually entered gold-only amount or historical rate times net weight.");
        }
        if (!details.get("purchaseAmountCalculated").isBoolean()) {
            throw new IllegalArgumentException("Manual purchaseAmountCalculated must be true or false.");
        }
        BigDecimal rate = request.getPurchasePricePerGram();
        if (rate != null && rate.multiply(request.getPurchaseWeightGrams()).setScale(2, RoundingMode.HALF_UP)
                .subtract(basis).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw new IllegalArgumentException("Gold-only purchase basis does not reconcile to purchase rate multiplied by net weight.");
        }
        if (source.equals("manualRateTimesNetWeight") && rate == null) {
            throw new IllegalArgumentException("Enter a historical gold rate when calculating the purchase basis from rate times net weight.");
        }
        BigDecimal jsonGst = decimalField(details, "gstAmountInr");
        if (request.getGstAmount().subtract(jsonGst).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw new IllegalArgumentException("GST Amount does not match the GST amount recorded in manual details.");
        }
        BigDecimal splitGst = BigDecimal.ZERO;
        boolean hasGstComponents = false;
        for (String component : List.of("cgstAmountInr", "sgstAmountInr", "igstAmountInr")) {
            if (details.has(component) && !details.get(component).isNull()) {
                splitGst = splitGst.add(decimalField(details, component));
                hasGstComponents = true;
            }
        }
        if (hasGstComponents && request.getGstAmount().subtract(splitGst).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw new IllegalArgumentException("GST Amount does not match the entered CGST, SGST, and IGST amounts.");
        }
        if (details.has("gstCalculated") && details.get("gstCalculated").isBoolean() && details.get("gstCalculated").asBoolean()) {
            BigDecimal gstRate = details.has("gstRatePercent") ? decimalField(details, "gstRatePercent") : BigDecimal.ZERO;
            BigDecimal gstBase = details.has("gstCalculationBaseInr") ? decimalField(details, "gstCalculationBaseInr") : null;
            BigDecimal expectedGstBase = details.has("taxableAmountInr") ? decimalField(details, "taxableAmountInr") : basis;
            if (gstRate.compareTo(new BigDecimal("3")) != 0 || gstBase == null
                    || gstBase.subtract(expectedGstBase).abs().compareTo(new BigDecimal("0.01")) > 0
                    || gstBase.multiply(new BigDecimal("0.03")).setScale(2, RoundingMode.HALF_UP)
                    .subtract(request.getGstAmount()).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw new IllegalArgumentException("Calculated GST must reconcile to the recorded 3% rate and taxable basis.");
            }
        }
    }

    private void validateGoldOnlyPurchaseBasis(GoldRequest request) {
        BigDecimal amount = request.getPurchaseAmount();
        if (amount == null) return;
        JsonNode details = parseJsonObject(request.getReceiptDetailsJson(), "Receipt Details JSON");
        if (!details.has("goldOnlyPurchaseBasisInr") || !details.has("purchaseAmountSource") || !details.has("purchaseAmountCalculated")) {
            throw new IllegalArgumentException("Purchase Amount must be a verified gold-only basis documented by goldOnlyPurchaseBasisInr, purchaseAmountSource, and purchaseAmountCalculated.");
        }
        if (!(details.has("sourceVisualReviewed") && details.get("sourceVisualReviewed").isBoolean() && details.get("sourceVisualReviewed").asBoolean())) {
            throw new IllegalArgumentException("Receipt arithmetic audit requires sourceVisualReviewed=true.");
        }
        if (!(details.has("receiptArithmeticReviewed") && details.get("receiptArithmeticReviewed").isBoolean() && details.get("receiptArithmeticReviewed").asBoolean())) {
            throw new IllegalArgumentException("Receipt arithmetic audit requires receiptArithmeticReviewed=true.");
        }
        String status = text(details, "receiptArithmeticStatus");
        if (!Set.of("reconciled", "variance-recorded").contains(status)) {
            throw new IllegalArgumentException("Receipt arithmetic audit status must be reconciled or variance-recorded.");
        }
        if (status.equals("variance-recorded") && text(details, "receiptArithmeticNote").isBlank()) {
            throw new IllegalArgumentException("Receipt arithmetic audit requires a note for every recorded variance.");
        }
        BigDecimal basis = decimalField(details, "goldOnlyPurchaseBasisInr");
        if (amount.subtract(basis).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw new IllegalArgumentException("Purchase Amount does not match goldOnlyPurchaseBasisInr in Receipt Details JSON.");
        }
        String source = text(details, "purchaseAmountSource");
        if (!Set.of("printedGoldValueInr", "printedGoldPriceInr", "printedSaleValueInr", "printedAmountB", "verifiedRateTimesNetWeight").contains(source)) {
            throw new IllegalArgumentException("purchaseAmountSource must identify a printed gold value/price/sale value/Amount (B), or a verified rate multiplied by net gold weight.");
        }
        if (!details.get("purchaseAmountCalculated").isBoolean()) {
            throw new IllegalArgumentException("purchaseAmountCalculated must be true or false in Receipt Details JSON.");
        }
        BigDecimal rate = request.getPurchasePricePerGram();
        if (rate == null && details.has("purchaseRatePerGramInr") && !details.get("purchaseRatePerGramInr").isNull()) {
            rate = decimalField(details, "purchaseRatePerGramInr");
        }
        if (rate == null && details.has("goldRatePerGramInr") && !details.get("goldRatePerGramInr").isNull()) {
            rate = decimalField(details, "goldRatePerGramInr");
        }
        boolean documentedRounding = "variance-recorded".equals(status) && !text(details, "receiptArithmeticNote").isBlank();
        BigDecimal tolerance = documentedRounding ? new BigDecimal("1.00") : new BigDecimal("0.01");
        if (rate != null) {
            if (rate.multiply(request.getPurchaseWeightGrams()).setScale(2, RoundingMode.HALF_UP)
                    .subtract(basis).abs().compareTo(tolerance) > 0) {
                throw new IllegalArgumentException("Purchase Amount does not reconcile to net gold weight multiplied by the historical gold rate.");
            }
        } else if ("verifiedRateTimesNetWeight".equals(source)) {
            throw new IllegalArgumentException("A rate is required when purchaseAmountSource is verifiedRateTimesNetWeight.");
        }
    }

    private void assertReceiptIdentityAvailable(Long userId, GoldRequest request) {
        if (request.getReceiptNumber() == null || request.getSourcePageNumber() == null || request.getSourceLineNumber() == null) return;
        List<Long> matches = jdbc.queryForList(
                "SELECT id FROM gold_holdings WHERE user_id = ? AND UPPER(receipt_number) = UPPER(?) AND source_page_number = ? AND source_line_number = ?",
                Long.class, userId, request.getReceiptNumber().trim(), request.getSourcePageNumber(), request.getSourceLineNumber());
        for (Long id : matches) {
            if (!id.equals(request.getId())) {
                throw new IllegalArgumentException("A holding already exists for receipt "
                        + request.getReceiptNumber() + ", source page " + request.getSourcePageNumber()
                        + ", line " + request.getSourceLineNumber() + ". Update the existing holding instead of adding a duplicate.");
            }
        }
    }

    private void assertManualDuplicateAvailable(Long userId, GoldRequest request) {
        if (!isManualEntry(request) || request.getId() != null) return;
        String receipt = cleanOptional(request.getReceiptNumber());
        String desc = cleanOptional(request.getItemDescription());
        List<GoldResponse> existing = getUserGoldHoldingsRaw(userId);
        boolean dup = existing.stream()
                .filter(e -> receipt == null || (e.getReceiptNumber() != null && e.getReceiptNumber().equalsIgnoreCase(receipt)))
                .filter(e -> request.getPurchaseDate().equals(e.getPurchaseDate()))
                .filter(e -> Objects.equals(norm(desc), norm(e.getItemDescription())))
                .filter(e -> e.getPersonName() != null && e.getPersonName().equalsIgnoreCase(request.getPersonName().trim()))
                .filter(e -> e.getGoldType() != null && e.getGoldType().equalsIgnoreCase(request.getGoldType().trim()))
                .anyMatch(e -> e.getPurchaseWeightGrams() != null && e.getPurchaseWeightGrams().compareTo(request.getPurchaseWeightGrams()) == 0
                        && e.getPurity() != null && e.getPurity().equalsIgnoreCase(request.getPurity())
                        && e.getPurchaseAmount() != null && e.getPurchaseAmount().compareTo(request.getPurchaseAmount()) == 0);
        if (dup) {
            throw new IllegalArgumentException("A holding with this receipt number, date, item, weight, purity, and gold-only basis already exists.");
        }
    }

    private GoldResponse findExistingImportMatch(GoldRequest request, List<GoldResponse> existing, Set<Long> claimedIds) {
        String reqReceipt = request.getReceiptNumber().trim();
        List<GoldResponse> matches = existing.stream()
                .filter(h -> !claimedIds.contains(h.getId()))
                .filter(h -> h.getReceiptNumber() != null && reqReceipt.equalsIgnoreCase(h.getReceiptNumber().trim()))
                .filter(h -> request.getSourcePageNumber().equals(h.getSourcePageNumber()))
                .filter(h -> request.getSourceLineNumber().equals(h.getSourceLineNumber()))
                .toList();
        if (matches.size() > 1) {
            throw new IllegalArgumentException("More than one saved holding has receipt identity " + receiptIdentity(request.getUserId(), request) + ".");
        }
        return matches.isEmpty() ? null : matches.get(0);
    }

    private String receiptIdentity(Long userId, GoldRequest r) {
        return userId + "|" + r.getReceiptNumber().trim().toUpperCase(Locale.ROOT) + "|" + r.getSourcePageNumber() + "|" + r.getSourceLineNumber();
    }

    private String invoiceGroupKey(Long userId, GoldRequest r) {
        return userId + "|" + r.getPurchaseDate() + "|" + cleanOptional(r.getSellerGstin()) + "|" + r.getReceiptNumber().trim().toUpperCase(Locale.ROOT);
    }

    private String normalizeTransactionType(String raw) {
        if (raw == null || raw.isBlank()) return "BUY";
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "BUY", "PURCHASE", "ACQUIRE" -> "BUY";
            case "SELL", "SALE", "REDEEM", "REDEMPTION", "BUYBACK" -> "SELL";
            default -> throw new IllegalArgumentException("Transaction Type must be BUY or SELL.");
        };
    }

    private JsonNode parseJsonObject(String raw, String label) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException(label + " must be a valid JSON object.");
        try {
            JsonNode n = objectMapper.readTree(raw);
            if (!n.isObject()) throw new IllegalArgumentException(label + " must be a valid JSON object.");
            return n;
        } catch (Exception e) {
            throw new IllegalArgumentException(label + " must be a valid JSON object.");
        }
    }

    private BigDecimal decimalField(JsonNode node, String key) {
        if (!node.has(key) || node.get(key).isNull()) {
            throw new IllegalArgumentException("Missing numeric field " + key + " in details JSON.");
        }
        try { return new BigDecimal(node.get(key).asText().trim()); }
        catch (Exception e) { throw new IllegalArgumentException("Field " + key + " in details JSON must be a valid number."); }
    }

    private String text(JsonNode node, String key) {
        return node.has(key) && node.get(key).isTextual() ? node.get(key).asText().trim() : "";
    }

    private String cleanOptional(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private String norm(String v) { String c = cleanOptional(v); return c == null ? null : c.toLowerCase(Locale.ROOT); }
    private String str(Object o) { return o == null ? null : String.valueOf(o); }
    private BigDecimal decOrNull(Object o) {
        if (o == null) return null;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try { return new BigDecimal(o.toString().trim()); } catch (Exception e) { return null; }
    }
    private LocalDate toLocalDate(Object o) {
        if (o == null) return null;
        if (o instanceof LocalDate d) return d;
        if (o instanceof Date d) return d.toLocalDate();
        if (o instanceof Timestamp ts) return ts.toLocalDateTime().toLocalDate();
        if (o instanceof OffsetDateTime odt) return odt.toLocalDate();
        try { return LocalDate.parse(o.toString().substring(0, 10)); } catch (Exception e) { return null; }
    }

    private record ValuationResult(BigDecimal rate, BigDecimal currentValue, BigDecimal profitLoss,
                                   BigDecimal profitLossPct, String valuationError, String profitLossError) {}
}
