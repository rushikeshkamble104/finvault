package com.finvault.budget;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.ai.OllamaInsightProvider;
import com.finvault.transactions.TransactionCategorizerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Background local-Ollama AI transaction categorizer.
 * - Processes ALL actionable uncategorized merchants (no 180/400 truncation).
 * - Reports exact accounting: totalUncatStart, rulesUpdated, actionableTxnsTotal, txnsProcessed,
 *   merchantsProcessed/merchantsTotal, skippedNoise (generic alert labels needing mail re-sync).
 * - Sends small indexed JSON batches with think:false + format:json and abortable HTTP cancel.
 * - Updates progress 1 merchant at a time so UI shows live 1%, 2%, 3%... percentage ticks.
 */
@Service
public class AiTransactionCategorizerService {

    private static final Logger log = LoggerFactory.getLogger(AiTransactionCategorizerService.class);
    private static final int BATCH_SIZE = 6;
    private static final int OLLAMA_TIMEOUT_SECONDS = 40;
    private static final Pattern REF_DIGITS_PAT = Pattern.compile("\\b\\d{8,}\\b");

    private static final Set<String> NOISE_MERCHANTS = Set.of(
            "customer", "dear customer", "valued customer", "cardmember", "cardholder",
            "bank/card alert", "au bank card", "icici bank card", "idfc first bank",
            "credit card bill payment", "every step", "every step of the way",
            "upi transfer", "bank", "cash", "unknown", "first", "dev", "n/a", "ltd",
            "hdfc bank", "icici bank", "axis bank"
    );

    private static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "Mutual Funds", "Stocks & Equity", "FD Deposit", "RD Deposit", "Gold & Metals", "PPF & NPS", "Investments",
            "Rent & Housing", "EMI & Loans", "Utilities & Telecom", "Groceries", "Healthcare", "Insurance", "Education",
            "Transport", "Fuel", "Food & Dining", "Shopping", "Travel", "Entertainment", "Personal Care",
            "Credit Card Payment", "Self Transfer", "Salary & Income", "Fees & Charges", "Other Expense"
    );

    private final JdbcTemplate jdbc;
    private final OllamaInsightProvider ollama;
    private final TransactionCategorizerService rulesCategorizer;
    private final ObjectMapper objectMapper;

    private final AtomicReference<String> status = new AtomicReference<>("IDLE");
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final AtomicInteger totalUncatStart = new AtomicInteger(0);
    private final AtomicInteger rulesUpdatedCount = new AtomicInteger(0);
    private final AtomicInteger merchantsTotal = new AtomicInteger(0);
    private final AtomicInteger merchantsProcessed = new AtomicInteger(0);
    private final AtomicInteger actionableTxnsTotal = new AtomicInteger(0);
    private final AtomicInteger txnsProcessed = new AtomicInteger(0);
    private final AtomicInteger batchesTotal = new AtomicInteger(0);
    private final AtomicInteger batchesDone = new AtomicInteger(0);
    private final AtomicInteger txnsUpdated = new AtomicInteger(0);
    private final AtomicInteger skippedNoise = new AtomicInteger(0);
    private final AtomicInteger skippedUncertain = new AtomicInteger(0);
    private final AtomicInteger failedBatches = new AtomicInteger(0);
    private final AtomicReference<String> currentMerchant = new AtomicReference<>("");
    private final AtomicReference<String> currentStage = new AtomicReference<>("");
    private final AtomicReference<String> activeModel = new AtomicReference<>("");
    private final AtomicReference<String> lastError = new AtomicReference<>(null);
    private final AtomicLong startedAtMs = new AtomicLong(0);
    private final AtomicLong finishedAtMs = new AtomicLong(0);
    private final AtomicReference<Runnable> cancelHttp = new AtomicReference<>(() -> {});
    private final AtomicReference<Thread> workerThread = new AtomicReference<>(null);
    private final CopyOnWriteArrayList<Map<String, Object>> recentMappings = new CopyOnWriteArrayList<>();

    public AiTransactionCategorizerService(
            JdbcTemplate jdbc,
            OllamaInsightProvider ollama,
            TransactionCategorizerService rulesCategorizer,
            ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.ollama = ollama;
        this.rulesCategorizer = rulesCategorizer;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> health() {
        List<String> models = ollama.listInstalledModels();
        boolean connected = !models.isEmpty();
        return Map.of(
                "connected", connected,
                "loopbackOnly", true,
                "availableModels", models,
                "selectedModel", connected ? ollama.resolveActiveModel() : ""
        );
    }

    public Map<String, Object> getStatus() {
        String st = status.get();
        int mTotal = merchantsTotal.get();
        int mDone = mTotal > 0 ? Math.min(merchantsProcessed.get(), mTotal) : merchantsProcessed.get();
        int tTotal = actionableTxnsTotal.get();
        int tDone = tTotal > 0 ? Math.min(txnsProcessed.get(), tTotal) : txnsProcessed.get();
        int bTotal = batchesTotal.get();
        int bDone = bTotal > 0 ? Math.min(batchesDone.get(), bTotal) : batchesDone.get();
        int pct;
        if ("COMPLETED".equals(st)) {
            pct = 100;
        } else if (mTotal > 0) {
            pct = Math.min(99, (int) Math.floor((mDone * 100.0) / mTotal));
        } else if ("RUNNING".equals(st)) {
            pct = 1;
        } else {
            pct = 0;
        }
        long startMs = startedAtMs.get();
        long endMs = "RUNNING".equals(st)
                ? System.currentTimeMillis()
                : (finishedAtMs.get() > 0 ? finishedAtMs.get() : System.currentTimeMillis());
        long elapsedSec = startMs > 0 && ("RUNNING".equals(st) || "COMPLETED".equals(st) || "STOPPED".equals(st) || "FAILED".equals(st))
                ? Math.max(0, (endMs - startMs) / 1000)
                : 0;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", st);
        out.put("connectionVerified", ollama.isReachable());
        out.put("model", activeModel.get().isBlank() ? ollama.resolveActiveModel() : activeModel.get());
        out.put("totalUncatStart", totalUncatStart.get());
        out.put("rulesUpdated", rulesUpdatedCount.get());
        out.put("merchantsTotal", mTotal);
        out.put("merchantsProcessed", mDone);
        out.put("actionableTxnsTotal", tTotal);
        out.put("txnsProcessed", tDone);
        out.put("batchesTotal", bTotal);
        out.put("batchesDone", bDone);
        out.put("progressPct", pct);
        out.put("txnsUpdated", txnsUpdated.get());
        out.put("skippedNoise", skippedNoise.get());
        out.put("skippedUncertain", skippedUncertain.get());
        out.put("failedBatches", failedBatches.get());
        out.put("currentMerchant", currentMerchant.get());
        out.put("currentStage", currentStage.get());
        out.put("elapsedSec", elapsedSec);
        out.put("recentMappings", new ArrayList<>(recentMappings));
        out.put("error", lastError.get());
        return out;
    }

    public Map<String, Object> stop() {
        stopRequested.set(true);
        Runnable abort = cancelHttp.getAndSet(() -> {});
        if (abort != null) {
            try { abort.run(); } catch (Exception ignored) {}
        }
        Thread t = workerThread.get();
        if (t != null) t.interrupt();
        if ("RUNNING".equals(status.get())) {
            finishedAtMs.set(System.currentTimeMillis());
            currentStage.set("Stopped by user");
            status.set("STOPPED");
        }
        return getStatus();
    }

    private final Object startLock = new Object();

    public Map<String, Object> start(Long userId, int maxMerchants) {
        synchronized (startLock) {
            if ("RUNNING".equals(status.get())) {
                return getStatus();
            }
            stopRequested.set(false);
            lastError.set(null);
            recentMappings.clear();
            totalUncatStart.set(0);
            rulesUpdatedCount.set(0);
            merchantsTotal.set(0);
            merchantsProcessed.set(0);
            actionableTxnsTotal.set(0);
            txnsProcessed.set(0);
            batchesTotal.set(0);
            batchesDone.set(0);
            txnsUpdated.set(0);
            skippedNoise.set(0);
            skippedUncertain.set(0);
            failedBatches.set(0);
            currentMerchant.set("");
            currentStage.set("Scanning uncategorized transactions…");
            startedAtMs.set(System.currentTimeMillis());
            finishedAtMs.set(0);
            status.set("RUNNING");

            // 0 or negative means process ALL actionable uncategorized merchants (safety ceiling 10,000)
            int safeMax = maxMerchants <= 0 ? 10_000 : Math.max(6, Math.min(maxMerchants, 10_000));
            Thread t = Thread.ofVirtual().name("finvault-ai-categorizer").start(() -> runCategorization(userId, safeMax));
            workerThread.set(t);
            return getStatus();
        }
    }

    void runCategorization(Long userId, int maxMerchants) {
        try {
            Integer startCnt = userId != null
                    ? jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE user_id = ? AND category = 'Uncategorized'", Integer.class, userId)
                    : jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE category = 'Uncategorized'", Integer.class);
            totalUncatStart.set(startCnt != null ? startCnt : 0);

            // Pass 1: apply deterministic rules instantaneously first
            currentStage.set("Applying deterministic rules…");
            Map<String, Object> ruleRes = rulesCategorizer.recategorizeUser(userId);
            int ruleUpdated = ruleRes.get("recategorized") instanceof Number n ? n.intValue() : 0;
            rulesUpdatedCount.set(ruleUpdated);
            txnsUpdated.addAndGet(ruleUpdated);

            if (stopRequested.get()) {
                status.set("STOPPED");
                return;
            }
            if (!ollama.isReachable()) {
                activeModel.set("rules-only");
                currentStage.set("Rules pass complete (Ollama offline)");
                lastError.set("Local Ollama is not running — applied deterministic rules (" + ruleUpdated + " txns updated).");
                status.set("COMPLETED");
                return;
            }
            activeModel.set(ollama.resolveActiveModel());

            // Gather ALL distinct uncategorized PENDING merchants ordered by total spend impact
            List<Map<String, Object>> candidates = userId != null
                    ? jdbc.queryForList(
                            """
                            SELECT merchant, txn_type, COUNT(*) AS cnt, ROUND(AVG(amount), 0) AS avg_amt, ROUND(SUM(amount), 0) AS total_amt
                            FROM transactions
                            WHERE user_id = ? AND category = 'Uncategorized'
                              AND COALESCE(category_status, 'PENDING') = 'PENDING'
                              AND merchant IS NOT NULL AND TRIM(merchant) <> ''
                            GROUP BY merchant, txn_type
                            ORDER BY total_amt DESC
                            """,
                            userId
                    )
                    : jdbc.queryForList(
                            """
                            SELECT merchant, txn_type, COUNT(*) AS cnt, ROUND(AVG(amount), 0) AS avg_amt, ROUND(SUM(amount), 0) AS total_amt
                            FROM transactions
                            WHERE category = 'Uncategorized'
                              AND COALESCE(category_status, 'PENDING') = 'PENDING'
                              AND merchant IS NOT NULL AND TRIM(merchant) <> ''
                            GROUP BY merchant, txn_type
                            ORDER BY total_amt DESC
                            """
                    );

            List<Map<String, Object>> actionable = new ArrayList<>();
            int noise = 0;
            int actionTxns = 0;
            for (Map<String, Object> row : candidates) {
                String m = String.valueOf(row.get("merchant")).trim();
                String tt = String.valueOf(row.get("txn_type"));
                int cnt = ((Number) row.get("cnt")).intValue();
                if (isNoiseMerchant(m)) {
                    // Move unidentifiable generic/opaque rows to Other Expense/Income once so they aren't re-reviewed forever.
                    String fallbackCat = "CREDIT".equalsIgnoreCase(tt) ? "Other Income" : "Other Expense";
                    String st = isNoMerchantAlert(m) ? "NO_MERCHANT_IN_ALERT" : "AI_UNCERTAIN";
                    if (userId != null) {
                        jdbc.update(
                                "UPDATE transactions SET category = ?, category_status = ? WHERE user_id = ? AND merchant = ? AND txn_type = ? AND category = 'Uncategorized' AND COALESCE(category_status, 'PENDING') = 'PENDING'",
                                fallbackCat, st, userId, m, tt
                        );
                    } else {
                        jdbc.update(
                                "UPDATE transactions SET category = ?, category_status = ? WHERE merchant = ? AND txn_type = ? AND category = 'Uncategorized' AND COALESCE(category_status, 'PENDING') = 'PENDING'",
                                fallbackCat, st, m, tt
                        );
                    }
                    noise += cnt;
                    continue;
                }
                if (actionable.size() < maxMerchants) {
                    actionable.add(row);
                    actionTxns += cnt;
                }
            }
            skippedNoise.set(noise);
            merchantsTotal.set(actionable.size());
            actionableTxnsTotal.set(actionTxns);
            int totalBatches = (actionable.size() + BATCH_SIZE - 1) / BATCH_SIZE;
            batchesTotal.set(totalBatches);

            if (actionable.isEmpty()) {
                currentStage.set(noise > 0
                        ? "Completed — moved " + noise + " generic/opaque alert(s) to Other (won't re-review)"
                        : "All transactions categorized");
                status.set("COMPLETED");
                return;
            }

            String systemPrompt = """
                    You are a strict Indian personal finance transaction categorizer.
                    Classify each item ONLY into one of these exact categories:
                    Mutual Funds, Stocks & Equity, FD Deposit, RD Deposit, Gold & Metals, PPF & NPS, Investments,
                    Rent & Housing, EMI & Loans, Utilities & Telecom, Groceries, Healthcare, Insurance, Education,
                    Transport, Fuel, Food & Dining, Shopping, Travel, Entertainment, Personal Care,
                    Credit Card Payment, Self Transfer, Salary & Income, Fees & Charges, Other Expense.
                    If truly uncertain (generic code, opaque UPI QR handle, or person name with no business hint), return "SKIP".
                    Return STRICT JSON object with schema: {"items":[{"id":0,"category":"<category or SKIP>"}]}.
                    Match every input id exactly. No prose, no markdown fences.
                    """;

            for (int start = 0; start < actionable.size(); start += BATCH_SIZE) {
                if (stopRequested.get()) {
                    currentStage.set("Stopped by user");
                    status.set("STOPPED");
                    return;
                }
                List<Map<String, Object>> batch = actionable.subList(start, Math.min(start + BATCH_SIZE, actionable.size()));
                List<Map<String, Object>> sanitized = new ArrayList<>(batch.size());
                Map<Integer, Map<String, Object>> byId = new HashMap<>();
                Map<String, Map<String, Object>> byName = new HashMap<>();
                for (int i = 0; i < batch.size(); i++) {
                    Map<String, Object> row = batch.get(i);
                    String orig = String.valueOf(row.get("merchant")).trim();
                    String clean = REF_DIGITS_PAT.matcher(orig).replaceAll("#");
                    if (clean.length() > 64) clean = clean.substring(0, 64);
                    byId.put(i, row);
                    byName.put(clean.toLowerCase(Locale.ROOT), row);
                    byName.put(orig.toLowerCase(Locale.ROOT), row);
                    sanitized.add(Map.of(
                            "id", i,
                            "merchant", clean,
                            "type", String.valueOf(row.get("txn_type")),
                            "count", row.get("cnt"),
                            "avgInr", row.get("avg_amt") instanceof BigDecimal bd ? bd.setScale(0, RoundingMode.HALF_UP) : row.get("avg_amt")
                    ));
                }

                String firstLabel = String.valueOf(batch.get(0).get("merchant"));
                currentMerchant.set(firstLabel.length() > 40 ? firstLabel.substring(0, 40) : firstLabel);
                currentStage.set("Analyzing batch " + (batchesDone.get() + 1) + "/" + totalBatches + " (" + actionable.size() + " real merchants)");

                Map<Integer, String> resolvedCats = new HashMap<>();
                boolean batchSucceeded = false;
                try {
                    String reply = ollama.answerJson(
                            systemPrompt,
                            objectMapper.writeValueAsString(sanitized),
                            OLLAMA_TIMEOUT_SECONDS,
                            360,
                            abort -> cancelHttp.set(abort)
                    );
                    cancelHttp.set(() -> {});
                    if (stopRequested.get()) {
                        currentStage.set("Stopped by user");
                        status.set("STOPPED");
                        return;
                    }
                    JsonNode root = objectMapper.readTree(stripFences(reply));
                    JsonNode arr = root.isArray() ? root : root.path("items");
                    if (arr.isArray()) {
                        batchSucceeded = true;
                        for (JsonNode item : arr) {
                            String cat = item.path("category").asText("").trim();
                            if (cat.isEmpty() || "SKIP".equalsIgnoreCase(cat) || !ALLOWED_CATEGORIES.contains(cat)) {
                                continue;
                            }
                            if (item.has("id") && item.get("id").canConvertToInt()) {
                                int id = item.get("id").asInt();
                                if (byId.containsKey(id)) resolvedCats.put(id, cat);
                            } else {
                                String rawMerch = item.path("merchant").asText("").trim().toLowerCase(Locale.ROOT);
                                Map<String, Object> match = byName.get(rawMerch);
                                if (match != null) {
                                    for (Map.Entry<Integer, Map<String, Object>> e : byId.entrySet()) {
                                        if (e.getValue() == match) {
                                            resolvedCats.put(e.getKey(), cat);
                                            break;
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        failedBatches.incrementAndGet();
                    }
                } catch (Exception ex) {
                    cancelHttp.set(() -> {});
                    if (stopRequested.get()) {
                        currentStage.set("Stopped by user");
                        status.set("STOPPED");
                        return;
                    }
                    failedBatches.incrementAndGet();
                    lastError.set(ex.getMessage());
                    log.warn("AI categorizer batch {} failed: {}", batchesDone.get() + 1, ex.getMessage());
                }

                // Commit and advance progress 1 merchant at a time so UI updates smoothly (1%, 2%, 3%...)
                for (int i = 0; i < batch.size(); i++) {
                    if (stopRequested.get()) {
                        currentStage.set("Stopped by user");
                        status.set("STOPPED");
                        return;
                    }
                    Map<String, Object> originalRow = byId.get(i);
                    String dbMerchant = String.valueOf(originalRow.get("merchant"));
                    String txnType = String.valueOf(originalRow.get("txn_type"));
                    int cnt = ((Number) originalRow.get("cnt")).intValue();
                    currentMerchant.set(dbMerchant.length() > 40 ? dbMerchant.substring(0, 40) : dbMerchant);

                    String cat = resolvedCats.get(i);
                    if (cat != null) {
                        int updated = userId != null
                                ? jdbc.update(
                                        "UPDATE transactions SET category = ?, category_status = 'AI' WHERE user_id = ? AND merchant = ? AND txn_type = ? AND category = 'Uncategorized'",
                                        cat, userId, dbMerchant, txnType
                                )
                                : jdbc.update(
                                        "UPDATE transactions SET category = ?, category_status = 'AI' WHERE merchant = ? AND txn_type = ? AND category = 'Uncategorized'",
                                        cat, dbMerchant, txnType
                                );
                        if (updated > 0) {
                            txnsUpdated.addAndGet(updated);
                            if (recentMappings.size() >= 18) recentMappings.remove(recentMappings.size() - 1);
                            recentMappings.add(0, Map.of("merchant", dbMerchant, "category", cat, "txns", updated));
                        }
                    } else if (batchSucceeded) {
                        // Persist AI_UNCERTAIN resolution into Other Expense/Income so users don't re-review the same rows forever.
                        // Only persist when Ollama actually returned a valid JSON batch response (never on network timeout/error).
                        String fallbackCat = "CREDIT".equalsIgnoreCase(txnType) ? "Other Income" : "Other Expense";
                        if (userId != null) {
                            jdbc.update(
                                    "UPDATE transactions SET category = ?, category_status = 'AI_UNCERTAIN' WHERE user_id = ? AND merchant = ? AND txn_type = ? AND category = 'Uncategorized' AND COALESCE(category_status, 'PENDING') = 'PENDING'",
                                    fallbackCat, userId, dbMerchant, txnType
                            );
                        } else {
                            jdbc.update(
                                    "UPDATE transactions SET category = ?, category_status = 'AI_UNCERTAIN' WHERE merchant = ? AND txn_type = ? AND category = 'Uncategorized' AND COALESCE(category_status, 'PENDING') = 'PENDING'",
                                    fallbackCat, dbMerchant, txnType
                            );
                        }
                        skippedUncertain.addAndGet(cnt);
                    }
                    merchantsProcessed.incrementAndGet();
                    txnsProcessed.addAndGet(cnt);
                }

                batchesDone.incrementAndGet();
            }

            if (!stopRequested.get()) {
                currentMerchant.set("");
                currentStage.set("Completed — " + txnsUpdated.get() + " transaction(s) categorized");
                status.set("COMPLETED");
            }
        } catch (Exception ex) {
            if (stopRequested.get()) {
                status.set("STOPPED");
                return;
            }
            lastError.set(ex.getMessage());
            currentStage.set("Failed");
            status.set("FAILED");
        } finally {
            if (finishedAtMs.get() == 0 && startedAtMs.get() > 0) {
                finishedAtMs.set(System.currentTimeMillis());
            }
            cancelHttp.set(() -> {});
            workerThread.set(null);
        }
    }

    static boolean isNoMerchantAlert(String raw) {
        if (raw == null) return true;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.length() < 3
                || NOISE_MERCHANTS.contains(lower)
                || lower.startsWith("our toll-free")
                || lower.startsWith("every step")
                || lower.startsWith("nav of ")
                || lower.startsWith("mail to ");
    }

    static boolean isNoiseMerchant(String raw) {
        if (isNoMerchantAlert(raw)) return true;
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.matches("^upi[:\\s-]*\\d+.*")
                || lower.matches("^(?:upi:\\s*)?q\\d+@[a-z0-9]+$")
                || lower.matches("^(?:upi:\\s*)?\\d{8,}@[a-z0-9]*$")
                || lower.matches("^(?:upi:\\s*)?paytm(?:-|\\s)?\\d+@?.*")
                || lower.matches("^(?:upi:\\s*)?paytmqr[a-z0-9]+.*")
                || lower.matches("^(?:upi:\\s*)?gpay-\\d+.*")
                || lower.matches("^\\*{3,}.*@.*")
                || lower.startsWith("bharatpe")
                || lower.matches("^pay\\d+@.*")
                || lower.matches("^bank/\\d+.*")
                || lower.matches("^\\d{2}[/-]\\d{2}[/-]\\d{2,4}$");
    }

    private String stripFences(String raw) {
        if (raw == null) return "{}";
        String c = raw.trim();
        if (c.startsWith("```")) {
            c = c.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        int s = c.indexOf('{');
        int a = c.indexOf('[');
        if (a >= 0 && (s < 0 || a < s)) {
            int e = c.lastIndexOf(']');
            return e > a ? c.substring(a, e + 1) : c;
        }
        int e = c.lastIndexOf('}');
        return (s >= 0 && e > s) ? c.substring(s, e + 1) : c;
    }
}
