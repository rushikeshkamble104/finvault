package com.finvault.gold;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Detects online Digital Gold purchases/sales from archived emails and recurring
 * digital gold SIP transactions (CRED Gold, SafeGold, MMTC-PAMP, Gullak, Jar, etc.).
 *
 * - Exact receipt emails (e.g., Amazon Pay Digital Gold with order ID + grams + INR)
 *   are inserted individually with user_verified=TRUE and deduplicated by order ID.
 * - Daily/recurring SIP alerts without gram weights (e.g., CRED Gold daily SIP)
 *   are deduplicated across bank/UPI/card alerts on (date, amount) and consolidated
 *   into ONE single entry per platform (receipt_number = SIP-<PLATFORM>-GOLD), updated
 *   in place whenever new SIP payments arrive.
 */
@Service
public class GoldMailDetectorService {

    private static final Pattern AMAZON_ORDER_ID = Pattern.compile("Order\\s+Id\\s*:\\s*([A-Z0-9-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AMAZON_AMOUNT = Pattern.compile("Amount\\s+in\\s+INR\\s*:\\s*([0-9,]+(?:\\.\\d{1,2})?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AMAZON_QTY = Pattern.compile("Quantity(?:\\s+in\\s+gms)?\\s*:\\s*([0-9]+(?:\\.\\d{1,4})?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AMAZON_SELLER = Pattern.compile("Seller\\s*:\\s*([A-Za-z0-9 &.-]+?)(?=\\s+(?:ReferenceId|UPI|Your|Amount)|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCAPIA_CRED_GOLD_AMT = Pattern.compile("Amount\\s*(?:₹|Rs\\.?|INR)\\s*([0-9,]+(?:\\.\\d{1,2})?)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SCAPIA_DATE = Pattern.compile("payment\\s+on\\s+(\\d{2}-\\d{2}-\\d{4})", Pattern.CASE_INSENSITIVE);

    private static final List<String> PROMO_FRAGMENTS = List.of(
            "up to ₹", "up to rs", "get up to", "introducing digital gold", "gold loan",
            "golden opportunity", "shubh muhurat", "cashback", "gold pass", "gold vs nifty",
            "gold under pressure", "dhanteras", "delightful start", "luxury", "bond @",
            "gold etf", "gold fund", "goldman", "30% off", "save on", "mutual fund"
    );

    private final JdbcTemplate jdbc;
    private final GoldPriceService goldPriceService;
    private final ObjectMapper objectMapper;

    public GoldMailDetectorService(JdbcTemplate jdbc, GoldPriceService goldPriceService, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.goldPriceService = goldPriceService;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Map<String, Object> detectFromMail(Long userId, String ownerName) {
        String person = (ownerName == null || ownerName.isBlank()) ? "Owner" : ownerName.trim();
        Map<String, BigDecimal> rates = loadCurrentRatesSafe();
        BigDecimal rate24k = rates.getOrDefault("24K", BigDecimal.ZERO);

        List<Map<String, Object>> emails = jdbc.queryForList(
                """
                SELECT id, sender, subject, body_text, received_at
                FROM finance_emails
                WHERE user_id = ?
                  AND (
                      subject ILIKE '%digital gold%'
                      OR subject ILIKE '%gold purchase%'
                      OR subject ILIKE '%gold sale%'
                      OR body_text ILIKE '%cred digi gold%'
                      OR body_text ILIKE '%cred gold%'
                  )
                ORDER BY received_at ASC, id ASC
                """,
                userId
        );

        int scanned = emails.size();
        int skippedPromos = 0;
        int newlyDetected = 0;
        int alreadyImported = 0;
        int sipConsolidated = 0;

        // Collect unique SIP payments per platform keyed by (platform -> date|amount -> SipPayment)
        Map<String, Map<String, SipPayment>> sipByPlatform = new LinkedHashMap<>();

        for (Map<String, Object> em : emails) {
            Long emailId = em.get("id") instanceof Number n ? n.longValue() : null;
            String sender = str(em.get("sender"));
            String subject = str(em.get("subject"));
            String body = str(em.get("body_text"));
            LocalDate mailDate = em.get("received_at") instanceof Timestamp ts
                    ? ts.toInstant().atZone(ZoneOffset.UTC).toLocalDate()
                    : LocalDate.now();

            String subjLower = subject.toLowerCase(Locale.ROOT);
            if (isPromo(sender, subject)) {
                skippedPromos++;
                continue;
            }

            // 1. Exact Amazon Pay Digital Gold Buy/Sell confirmation
            if (sender.toLowerCase(Locale.ROOT).contains("amazonpay") && subjLower.contains("digital gold")
                    && (subjLower.contains("purchase") || subjLower.contains("sale"))) {
                Matcher orderM = AMAZON_ORDER_ID.matcher(body);
                Matcher amtM = AMAZON_AMOUNT.matcher(body);
                Matcher qtyM = AMAZON_QTY.matcher(body);
                if (orderM.find() && amtM.find() && qtyM.find()) {
                    String orderId = orderM.group(1).trim();
                    BigDecimal amount = parseMoney(amtM.group(1));
                    BigDecimal qty = parseMoney(qtyM.group(1));
                    if (amount != null && qty != null && qty.compareTo(BigDecimal.ZERO) > 0) {
                        Matcher sellerM = AMAZON_SELLER.matcher(body);
                        String seller = sellerM.find() ? sellerM.group(1).trim() : "SafeGold";
                        String txnType = subjLower.contains("sale") ? "SELL" : "BUY";
                        boolean exists = existsByReceipt(userId, orderId);
                        if (exists) {
                            alreadyImported++;
                        } else {
                            insertExactDigitalGold(userId, person, mailDate, qty, amount,
                                    "Amazon Pay (" + seller + ")", txnType, orderId, emailId, rate24k);
                            newlyDetected++;
                        }
                    }
                }
                continue;
            }

            // 2. Card/email alert for CRED Digi Gold / CRED Gold (no grams -> merge into SIP bucket!)
            if (body.toLowerCase(Locale.ROOT).contains("cred digi gold")
                    || body.toLowerCase(Locale.ROOT).contains("cred gold")) {
                Matcher amtM = SCAPIA_CRED_GOLD_AMT.matcher(body);
                if (amtM.find()) {
                    BigDecimal amt = parseMoney(amtM.group(1));
                    if (amt != null && amt.compareTo(BigDecimal.ZERO) > 0) {
                        LocalDate pDate = mailDate;
                        Matcher dM = SCAPIA_DATE.matcher(body);
                        if (dM.find()) {
                            String[] parts = dM.group(1).split("-");
                            if (parts.length == 3) {
                                pDate = LocalDate.of(Integer.parseInt(parts[2]), Integer.parseInt(parts[1]), Integer.parseInt(parts[0]));
                            }
                        }
                        String dedupKey = pDate + "|" + amt.setScale(2, RoundingMode.HALF_UP).toPlainString();
                        sipByPlatform.computeIfAbsent("CRED", k -> new LinkedHashMap<>())
                                .putIfAbsent(dedupKey, new SipPayment(pDate, amt.setScale(2, RoundingMode.HALF_UP), "Email Alert"));
                    }
                }
            }
        }

        // 3. Scan transactions table for online Digital Gold SIP debits (cross-source dedup by date|amount!)
        List<Map<String, Object>> goldTxns = jdbc.queryForList(
                """
                SELECT txn_date, amount, merchant
                FROM transactions
                WHERE user_id = ?
                  AND txn_type = 'DEBIT'
                  AND (
                      merchant ILIKE '%cred gold%'
                      OR merchant ILIKE '%cred digi gold%'
                      OR merchant ILIKE '%gold@axisb%'
                      OR merchant ILIKE '%safegold%'
                      OR merchant ILIKE '%mmtc-pamp%'
                      OR merchant ILIKE '%mmtcpamp%'
                      OR merchant ILIKE '%gullak%'
                      OR merchant ILIKE '%jar gold%'
                  )
                ORDER BY txn_date ASC, id ASC
                """,
                userId
        );
        for (Map<String, Object> t : goldTxns) {
            LocalDate d = t.get("txn_date") instanceof Date sd ? sd.toLocalDate() : LocalDate.now();
            BigDecimal amt = t.get("amount") instanceof BigDecimal bd ? bd.setScale(2, RoundingMode.HALF_UP) : null;
            if (amt == null || amt.compareTo(BigDecimal.ZERO) <= 0) continue;
            String merch = str(t.get("merchant"));
            String platform = inferPlatform(merch);
            String dedupKey = d + "|" + amt.toPlainString();
            sipByPlatform.computeIfAbsent(platform, k -> new LinkedHashMap<>())
                    .putIfAbsent(dedupKey, new SipPayment(d, amt, merch));
        }

        // 4. Upsert ONE consolidated entry per online SIP platform (e.g., SIP-CRED-GOLD)
        for (Map.Entry<String, Map<String, SipPayment>> entry : sipByPlatform.entrySet()) {
            String platform = entry.getKey();
            List<SipPayment> payments = new ArrayList<>(entry.getValue().values());
            if (payments.isEmpty()) continue;
            payments.sort(Comparator.comparing(SipPayment::date));

            BigDecimal totalAmount = payments.stream()
                    .map(SipPayment::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .setScale(2, RoundingMode.HALF_UP);
            LocalDate firstDate = payments.get(0).date();
            LocalDate latestDate = payments.get(payments.size() - 1).date();
            String receiptKey = "SIP-" + platform.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]+", "-") + "-GOLD";

            boolean wasExisting = upsertConsolidatedSip(
                    userId, person, platform, receiptKey,
                    firstDate, latestDate, payments.size(), totalAmount, rate24k
            );
            sipConsolidated++;
            if (wasExisting) alreadyImported++;
            else newlyDetected++;
        }

        return Map.of(
                "scannedEmails", scanned,
                "newlyDetected", newlyDetected,
                "alreadyImported", alreadyImported,
                "skippedPromotions", skippedPromos,
                "sipConsolidatedGroups", sipConsolidated
        );
    }

    private boolean upsertConsolidatedSip(
            Long userId,
            String person,
            String platform,
            String receiptKey,
            LocalDate firstDate,
            LocalDate latestDate,
            int count,
            BigDecimal totalAmount,
            BigDecimal rate24k
    ) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, purchase_weight_grams, purchase_amount, user_verified, notes FROM gold_holdings WHERE user_id = ? AND UPPER(receipt_number) = UPPER(?) LIMIT 1",
                userId, receiptKey
        );

        boolean hasRate = rate24k != null && rate24k.compareTo(BigDecimal.ZERO) > 0;
        BigDecimal estWeight = hasRate
                ? totalAmount.divide(rate24k, 3, RoundingMode.HALF_UP)
                : new BigDecimal("0.001");
        BigDecimal currentVal = hasRate ? estWeight.multiply(rate24k).setScale(2, RoundingMode.HALF_UP) : totalAmount;
        BigDecimal pnl = currentVal.subtract(totalAmount).setScale(2, RoundingMode.HALF_UP);
        BigDecimal pnlPct = totalAmount.compareTo(BigDecimal.ZERO) > 0
                ? pnl.multiply(BigDecimal.valueOf(100)).divide(totalAmount, 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        String desc = platform + " Digital Gold SIP (" + count + " payments, " + firstDate + " to " + latestDate + ")";
        String note = count + " deduplicated payment(s) totaling ₹" + totalAmount.toPlainString()
                + " (" + firstDate + " → " + latestDate + ")."
                + (hasRate ? " Grams estimated at ₹" + rate24k.toPlainString() + "/g — update with exact grams from your " + platform + " app & verify." : " Enter exact grams from your " + platform + " app.");

        String detailsJson = buildDetailsJson(totalAmount, true, "onlineGoldSipConsolidated");

        if (!existing.isEmpty()) {
            Map<String, Object> row = existing.get(0);
            Long id = ((Number) row.get("id")).longValue();
            boolean verified = Boolean.TRUE.equals(row.get("user_verified"));
            BigDecimal keepWeight = verified && row.get("purchase_weight_grams") instanceof BigDecimal bd && bd.compareTo(BigDecimal.ZERO) > 0
                    ? bd : estWeight;
            BigDecimal keepRate = hasRate ? rate24k : null;
            BigDecimal keepCur = hasRate ? keepWeight.multiply(rate24k).setScale(2, RoundingMode.HALF_UP) : null;
            BigDecimal keepPnl = keepCur != null ? keepCur.subtract(totalAmount).setScale(2, RoundingMode.HALF_UP) : null;
            BigDecimal keepPnlPct = (keepPnl != null && totalAmount.compareTo(BigDecimal.ZERO) > 0)
                    ? keepPnl.multiply(BigDecimal.valueOf(100)).divide(totalAmount, 2, RoundingMode.HALF_UP) : null;
            BigDecimal avgRate = keepWeight.compareTo(BigDecimal.ZERO) > 0
                    ? totalAmount.divide(keepWeight, 2, RoundingMode.HALF_UP) : null;

            jdbc.update(
                    """
                    UPDATE gold_holdings
                    SET purchase_date = ?, purchase_weight_grams = ?, purchase_price_per_gram = ?,
                        purchase_amount = ?, invoice_total = ?, item_description = ?, notes = ?,
                        receipt_details_json = ?, current_gold_rate = ?, current_value = ?,
                        profit_loss = ?, profit_loss_percentage = ?, updated_at = NOW()
                    WHERE id = ? AND user_id = ?
                    """,
                    Date.valueOf(latestDate), keepWeight, avgRate,
                    totalAmount, totalAmount, desc, note,
                    detailsJson, keepRate, keepCur, keepPnl, keepPnlPct,
                    id, userId
            );
            return true;
        }

        BigDecimal avgRate = hasRate ? rate24k : null;
        jdbc.update(
                """
                INSERT INTO gold_holdings (
                    user_id, person_name, purchase_date, purchase_weight_grams, purchase_price_per_gram,
                    purchase_location, purity, gold_type, transaction_type, item_description, receipt_number,
                    gross_weight_grams, making_charges, gst_amount, invoice_total, purchase_amount,
                    receipt_details_json, source_page_number, source_line_number,
                    current_gold_rate, current_value, profit_loss, profit_loss_percentage,
                    entry_method, source, user_verified, notes, created_at, updated_at
                ) VALUES (?,?,?,?,?,?,'24K','Digital Gold SIP','BUY',?,?,?,0,0,?,?,?,1,1,?,?,?,?,'MAIL_SIP','MAIL',FALSE,?,NOW(),NOW())
                """,
                userId, person, Date.valueOf(latestDate), estWeight, avgRate,
                platform + " Digital Gold (Consolidated SIP)", desc, receiptKey,
                estWeight, totalAmount, totalAmount, detailsJson,
                hasRate ? rate24k : null, hasRate ? currentVal : null,
                hasRate ? pnl : null, hasRate ? pnlPct : null, note
        );
        return false;
    }

    private void insertExactDigitalGold(
            Long userId,
            String person,
            LocalDate date,
            BigDecimal weight,
            BigDecimal amount,
            String location,
            String txnType,
            String orderId,
            Long emailId,
            BigDecimal rate24k
    ) {
        boolean hasRate = rate24k != null && rate24k.compareTo(BigDecimal.ZERO) > 0;
        BigDecimal unitRate = amount.divide(weight, 2, RoundingMode.HALF_UP);
        BigDecimal curVal = hasRate ? weight.multiply(rate24k).setScale(2, RoundingMode.HALF_UP) : null;
        BigDecimal pnl = (curVal != null && "BUY".equals(txnType)) ? curVal.subtract(amount).setScale(2, RoundingMode.HALF_UP) : null;
        BigDecimal pnlPct = (pnl != null && amount.compareTo(BigDecimal.ZERO) > 0)
                ? pnl.multiply(BigDecimal.valueOf(100)).divide(amount, 2, RoundingMode.HALF_UP) : null;
        String desc = location + " Digital Gold " + txnType + " (" + orderId + ")";
        String detailsJson = buildDetailsJson(amount, false, "digitalGoldEmailReceipt");

        jdbc.update(
                """
                INSERT INTO gold_holdings (
                    user_id, person_name, purchase_date, purchase_weight_grams, purchase_price_per_gram,
                    purchase_location, purity, gold_type, transaction_type, item_description, receipt_number,
                    gross_weight_grams, making_charges, gst_amount, invoice_total, purchase_amount,
                    receipt_details_json, source_page_number, source_line_number,
                    current_gold_rate, current_value, profit_loss, profit_loss_percentage,
                    entry_method, source, source_email_id, user_verified, notes, created_at, updated_at
                ) VALUES (?,?,?,?,?,?,'24K','Digital Gold',?,?,?,?,0,0,?,?,?,1,1,?,?,?,?,'MAIL','MAIL',?,TRUE,?,NOW(),NOW())
                """,
                userId, person, Date.valueOf(date), weight, unitRate,
                location, txnType, desc, orderId,
                weight, amount, amount, detailsJson,
                hasRate ? rate24k : null, curVal, pnl, pnlPct, emailId,
                "Detected from online Digital Gold confirmation email (" + orderId + ")."
        );
    }

    private boolean existsByReceipt(Long userId, String receiptNumber) {
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM gold_holdings WHERE user_id = ? AND UPPER(receipt_number) = UPPER(?)",
                Integer.class, userId, receiptNumber
        );
        return cnt != null && cnt > 0;
    }

    private String inferPlatform(String merch) {
        String u = merch.toUpperCase(Locale.ROOT);
        if (u.contains("CRED") || u.contains("GOLD@AXISB")) return "CRED";
        if (u.contains("SAFEGOLD")) return "SafeGold";
        if (u.contains("MMTC")) return "MMTC-PAMP";
        if (u.contains("GULLAK")) return "Gullak";
        if (u.contains("JAR")) return "Jar";
        return "Digital Gold";
    }

    private boolean isPromo(String sender, String subject) {
        String s = (subject == null ? "" : subject).toLowerCase(Locale.ROOT);
        String fr = (sender == null ? "" : sender).toLowerCase(Locale.ROOT);
        if (fr.contains("jupiter.money") || fr.contains("kotak") || fr.contains("commudle")
                || fr.contains("gripinvest") || fr.contains("crypto.com") || fr.contains("mfmail")) {
            return true;
        }
        return PROMO_FRAGMENTS.stream().anyMatch(s::contains);
    }

    private Map<String, BigDecimal> loadCurrentRatesSafe() {
        try {
            Map<String, BigDecimal> rates = goldPriceService.getCurrentGoldPrices();
            return rates == null ? Map.of() : rates;
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private String buildDetailsJson(BigDecimal basis, boolean calculated, String src) {
        try {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("entryMethod", calculated ? "mail_sip" : "mail");
            m.put("goldOnlyPurchaseBasisInr", basis);
            m.put("purchaseAmountInr", basis);
            m.put("purchaseAmountSource", src);
            m.put("purchaseAmountCalculated", calculated);
            m.put("gstAmountInr", BigDecimal.ZERO);
            return objectMapper.writeValueAsString(m);
        } catch (Exception e) {
            return "{}";
        }
    }

    private BigDecimal parseMoney(String raw) {
        if (raw == null) return null;
        try {
            return new BigDecimal(raw.replace(",", "").trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private record SipPayment(LocalDate date, BigDecimal amount, String source) {
    }
}
