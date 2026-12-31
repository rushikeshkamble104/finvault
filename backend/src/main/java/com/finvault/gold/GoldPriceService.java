package com.finvault.gold;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

@Service
public class GoldPriceService {
    private static final Logger log = LoggerFactory.getLogger(GoldPriceService.class);
    private static final Duration MAX_PROVIDER_QUOTE_AGE = Duration.ofHours(24);
    private static final BigDecimal MAX_QUOTE_CHANGE_PERCENT = new BigDecimal("15");
    private static final BigDecimal MIN_PLAUSIBLE_RATE = new BigDecimal("50");
    private static final BigDecimal MAX_PLAUSIBLE_RATE = new BigDecimal("100000");
    private static final ZoneId MARKET_TIME_ZONE = ZoneId.of("Asia/Kolkata");
    private static final TypeReference<Map<String, BigDecimal>> RATE_MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final String goldPriceApiUrl;
    private Instant lastRefreshAttemptAt;
    private String lastRefreshError;

    public GoldPriceService(JdbcTemplate jdbc, ObjectMapper objectMapper, AppProperties properties) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        String configured = properties != null && properties.gold() != null ? properties.gold().priceApiUrl() : null;
        this.goldPriceApiUrl = (configured == null || configured.isBlank())
                ? "https://goldpriceeditor.droidinfinity.com/api/external/metal-prices/1085"
                : configured.trim();
    }

    public synchronized Map<String, Object> getCurrentPriceSnapshot() {
        Optional<SnapshotRow> saved = findLatestSnapshot();
        if (saved.isEmpty()) {
            throw new IllegalStateException(lastRefreshError == null
                    ? "No verified gold rate snapshot is available yet. Refresh rates manually or wait for the daily 11:00 AM India-time update."
                    : lastRefreshError);
        }
        return toView(saved.get(), lastRefreshError);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedOrRefreshStaleSnapshotOnStartup() {
        Optional<SnapshotRow> existing = findLatestSnapshot();
        if (existing.isPresent() && !isStale(existing.get())) return;
        Thread.ofVirtual().name("gold-rate-seed").start(() -> {
            try {
                refreshCurrentPriceSnapshot();
                log.info("Refreshed verified gold rate snapshot on startup from configured feed.");
            } catch (RuntimeException e) {
                log.warn("Could not refresh gold rate snapshot on startup: {}", e.getMessage());
            }
        });
    }

    @Scheduled(cron = "0 5 11 * * *", zone = "Asia/Kolkata")
    public void scheduledDailyRefresh() {
        try {
            refreshCurrentPriceSnapshot();
            log.info("Completed scheduled daily gold rate refresh.");
        } catch (RuntimeException e) {
            log.warn("Scheduled daily gold rate refresh failed: {}", e.getMessage());
        }
    }

    public synchronized Map<String, Object> refreshCurrentPriceSnapshot() {
        try {
            return toView(refreshAndRecordAttempt(), null);
        } catch (RuntimeException error) {
            lastRefreshError = error.getMessage();
            log.error("Gold price feed refresh failed: {}", lastRefreshError);
            Optional<SnapshotRow> saved = findLatestSnapshot();
            if (saved.isPresent()) return toView(saved.get(), lastRefreshError);
            throw error;
        }
    }

    public synchronized Map<String, Object> saveManualPrices(Map<String, Double> incoming) {
        Map<String, BigDecimal> cleaned = new LinkedHashMap<>();
        if (incoming != null) {
            for (var entry : incoming.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                BigDecimal val = BigDecimal.valueOf(entry.getValue()).setScale(2, RoundingMode.HALF_UP);
                if (val.signum() > 0) {
                    cleaned.put(entry.getKey().trim().toUpperCase(Locale.ROOT), val);
                }
            }
        }
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("Provide at least one positive gold rate per gram.");
        }
        try {
            String json = objectMapper.writeValueAsString(cleaned);
            Instant now = Instant.now();
            jdbc.update(
                    "INSERT INTO gold_rate_snapshots (market_date, rates_json, source, provider_updated_at, fetched_at, raw_response) VALUES (?, ?, 'MANUAL', ?, ?, ?)",
                    Date.valueOf(LocalDate.now(MARKET_TIME_ZONE)), json, Timestamp.from(now), Timestamp.from(now), json
            );
            lastRefreshError = null;
            return getCurrentPriceSnapshot();
        } catch (IOException e) {
            throw new IllegalStateException("Could not save manual gold rates.", e);
        }
    }

    private SnapshotRow refreshAndRecordAttempt() {
        lastRefreshAttemptAt = Instant.now();
        SnapshotRow saved = fetchAndStore();
        lastRefreshError = null;
        return saved;
    }

    public Map<String, BigDecimal> getCurrentGoldPrices() {
        Map<String, Object> snapshot = getCurrentPriceSnapshot();
        @SuppressWarnings("unchecked")
        Map<String, BigDecimal> rates = (Map<String, BigDecimal>) snapshot.get("rates");
        return rates;
    }

    public BigDecimal getPriceForPurity(String purity) {
        return getPriceForPurity(purity, getCurrentGoldPrices());
    }

    public BigDecimal getPriceForPurity(String purity, Map<String, BigDecimal> prices) {
        if (purity == null || purity.isBlank()) throw new IllegalArgumentException("Gold purity is required.");
        if (prices == null || prices.isEmpty()) throw new IllegalStateException("No verified gold rates are available.");
        String key = purity.toUpperCase(Locale.ROOT).replaceAll("[\\s().%_-]", "");
        if (key.equals("995") || key.equals("99.5")) key = "24K995";
        BigDecimal price = prices.get(key);
        if (price == null) {
            throw new IllegalArgumentException("The gold rate source does not publish an exact rate for purity " + purity + "; no rate was inferred.");
        }
        return price;
    }

    public Map<String, Object> getPriceHistory(int days) {
        if (days < 7 || days > 365) {
            throw new IllegalArgumentException("Price history must cover between 7 and 365 days.");
        }
        Instant from = LocalDate.now(MARKET_TIME_ZONE).minusDays(days - 1L)
                .atStartOfDay(MARKET_TIME_ZONE).toInstant();
        Instant to = Instant.now().plus(Duration.ofMinutes(5));
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT id, fetched_at, provider_updated_at, market_date, rates_json
                FROM gold_rate_snapshots
                WHERE COALESCE(provider_updated_at, fetched_at) BETWEEN ? AND ?
                ORDER BY COALESCE(provider_updated_at, fetched_at) ASC
                """,
                Timestamp.from(from), Timestamp.from(to)
        );
        List<Map<String, Object>> points = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Instant ts = toInstant(row.get("provider_updated_at"));
            if (ts == null) ts = toInstant(row.get("fetched_at"));
            String ratesJson = row.get("rates_json") == null ? null : String.valueOf(row.get("rates_json"));
            if (ts == null || ratesJson == null) continue;
            try {
                Map<String, BigDecimal> storedRates = objectMapper.readValue(ratesJson, RATE_MAP_TYPE);
                if (storedRates == null || storedRates.isEmpty()) continue;
                Map<String, BigDecimal> rates = new LinkedHashMap<>();
                storedRates.forEach((purity, rate) -> {
                    if (purity != null && !purity.isBlank() && rate != null && rate.signum() > 0) {
                        rates.put(purity, rate);
                    }
                });
                if (rates.isEmpty()) continue;
                Map<String, Object> point = new LinkedHashMap<>();
                point.put("timestamp", ts.toString());
                point.put("marketDate", ts.atZone(MARKET_TIME_ZONE).toLocalDate().toString());
                point.put("rates", rates);
                points.add(point);
            } catch (Exception invalidSnapshot) {
                log.warn("Skipping malformed gold price history snapshot {}", row.get("id"));
            }
        }
        Map<String, Object> history = new LinkedHashMap<>();
        history.put("days", days);
        history.put("points", points);
        return history;
    }

    public List<DailyPrice> loadDaily24KPrices(int historyDays) {
        Instant from = LocalDate.now(MARKET_TIME_ZONE).minusDays(historyDays)
                .atStartOfDay(MARKET_TIME_ZONE).toInstant();
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT id, fetched_at, provider_updated_at, rates_json
                FROM gold_rate_snapshots
                WHERE COALESCE(provider_updated_at, fetched_at) BETWEEN ? AND ?
                ORDER BY COALESCE(provider_updated_at, fetched_at) ASC
                """,
                Timestamp.from(from), Timestamp.from(Instant.now().plus(Duration.ofMinutes(5)))
        );
        Map<LocalDate, Double> byDate = new TreeMap<>();
        for (Map<String, Object> row : rows) {
            Instant ts = toInstant(row.get("provider_updated_at"));
            if (ts == null) ts = toInstant(row.get("fetched_at"));
            String ratesJson = row.get("rates_json") == null ? null : String.valueOf(row.get("rates_json"));
            if (ts == null || ratesJson == null) continue;
            try {
                Map<String, BigDecimal> stored = objectMapper.readValue(ratesJson, RATE_MAP_TYPE);
                BigDecimal rate = stored == null ? null : stored.get("24K");
                if (rate == null) rate = stored == null ? null : stored.get("24K995");
                if (rate == null || rate.signum() <= 0) continue;
                LocalDate day = ts.atZone(MARKET_TIME_ZONE).toLocalDate();
                byDate.put(day, rate.doubleValue());
            } catch (Exception malformed) {
                log.warn("Skipping malformed snapshot in analytics history: {}", row.get("id"));
            }
        }
        List<DailyPrice> out = new ArrayList<>();
        byDate.forEach((d, p) -> out.add(new DailyPrice(d, p)));
        return out;
    }

    private SnapshotRow fetchAndStore() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) URI.create(goldPriceApiUrl).toURL().openConnection();
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);

            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException("The gold rate source returned HTTP " + status + ".");
            }
            String raw = new String(connection.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode response = objectMapper.readTree(raw);
            if (!response.path("success").asBoolean(false)) {
                throw new IllegalStateException("The gold rate source did not confirm a successful update.");
            }
            JsonNode tsNode = response.get("timestamp");
            if (tsNode == null || tsNode.isNull()) {
                throw new IllegalStateException("The gold rate source response has no quote timestamp; rates were not updated.");
            }
            Instant providerUpdatedAt;
            try {
                providerUpdatedAt = Instant.parse(tsNode.asText());
            } catch (RuntimeException timestampError) {
                throw new IllegalStateException("The gold rate source returned an invalid quote timestamp; rates were not updated.", timestampError);
            }
            Instant now = Instant.now();
            if (providerUpdatedAt.isAfter(now.plus(Duration.ofMinutes(5)))) {
                throw new IllegalStateException("The gold rate source returned a future quote timestamp; rates were not updated.");
            }
            JsonNode sourceRates = response.get("rates");
            if (sourceRates == null || !sourceRates.isObject()) {
                throw new IllegalStateException("The gold rate source response has no rates object.");
            }

            Map<String, BigDecimal> rates = new LinkedHashMap<>();
            putRate(sourceRates, rates, "24K", "goldPrice24K", true);
            putRate(sourceRates, rates, "24K995", "goldPrice24K995", false);
            putRate(sourceRates, rates, "22K", "goldPrice22K", true);
            putRate(sourceRates, rates, "18K", "goldPrice18K", true);
            putRate(sourceRates, rates, "14K", "goldPrice14K", true);
            putRate(sourceRates, rates, "9K", "goldPrice9K", false);
            if (rates.isEmpty()) throw new IllegalStateException("The gold rate source returned no usable gold rates.");

            Optional<SnapshotRow> previous = findLatestSnapshot();
            if (previous.isPresent()) {
                validateAgainstPreviousQuote(rates, previous.get());
            }
            if (previous.isPresent() && previous.get().providerUpdatedAt() != null
                    && !providerUpdatedAt.isAfter(previous.get().providerUpdatedAt())) {
                throw new IllegalStateException("The rate source has not published a newer quote; keeping the last available rate.");
            }

            String ratesJson = objectMapper.writeValueAsString(rates);
            Instant fetchedAt = Instant.now();
            LocalDate marketDate = providerUpdatedAt.atZone(MARKET_TIME_ZONE).toLocalDate();
            Long id = jdbc.queryForObject(
                    "INSERT INTO gold_rate_snapshots (market_date, rates_json, source, provider_updated_at, fetched_at, raw_response) VALUES (?, ?, ?, ?, ?, ?) RETURNING id",
                    Long.class,
                    Date.valueOf(marketDate), ratesJson, goldPriceApiUrl, Timestamp.from(providerUpdatedAt), Timestamp.from(fetchedAt), raw
            );
            return new SnapshotRow(id, goldPriceApiUrl, providerUpdatedAt, fetchedAt, ratesJson);
        } catch (IOException | RuntimeException error) {
            if (error instanceof IllegalStateException stateError) throw stateError;
            throw new IllegalStateException("Could not read the gold rate source: " + error.getMessage(), error);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void validateAgainstPreviousQuote(Map<String, BigDecimal> rates, SnapshotRow previous) {
        for (Map.Entry<String, BigDecimal> entry : rates.entrySet()) {
            BigDecimal rate = entry.getValue();
            if (rate.compareTo(MIN_PLAUSIBLE_RATE) < 0 || rate.compareTo(MAX_PLAUSIBLE_RATE) > 0) {
                throw new IllegalStateException("The gold rate source returned an implausible " + entry.getKey() + " rate; rates were not updated.");
            }
        }
        if (previous.ratesJson() == null) return;
        Map<String, BigDecimal> previousRates;
        try {
            previousRates = objectMapper.readValue(previous.ratesJson(), RATE_MAP_TYPE);
        } catch (Exception malformed) {
            return;
        }
        if (previousRates == null) return;
        for (Map.Entry<String, BigDecimal> entry : rates.entrySet()) {
            BigDecimal before = previousRates.get(entry.getKey());
            if (before == null || before.signum() <= 0) continue;
            BigDecimal changePercent = entry.getValue().subtract(before)
                    .abs().multiply(new BigDecimal("100"))
                    .divide(before, 4, RoundingMode.HALF_UP);
            if (changePercent.compareTo(MAX_QUOTE_CHANGE_PERCENT) > 0) {
                throw new IllegalStateException("The gold rate source moved " + entry.getKey()
                        + " by " + changePercent.setScale(2, RoundingMode.HALF_UP)
                        + "%, beyond the accepted limit; rates were not updated.");
            }
        }
    }

    private void putRate(JsonNode sourceRates, Map<String, BigDecimal> output, String key, String sourceKey, boolean required) {
        JsonNode value = sourceRates.get(sourceKey);
        if (value == null || value.isNull()) {
            if (required) throw new IllegalStateException("The gold rate source is missing " + sourceKey + ".");
            return;
        }
        BigDecimal price = value.decimalValue();
        if (price.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalStateException("The gold rate source returned an invalid " + sourceKey + " value.");
        }
        output.put(key, price.setScale(2, RoundingMode.HALF_UP));
    }

    private Optional<SnapshotRow> findLatestSnapshot() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, source, provider_updated_at, fetched_at, rates_json FROM gold_rate_snapshots ORDER BY fetched_at DESC, id DESC LIMIT 1"
        );
        if (rows.isEmpty()) return Optional.empty();
        Map<String, Object> r = rows.get(0);
        Instant fetchedAt = toInstant(r.get("fetched_at"));
        Instant providerUpdatedAt = toInstant(r.get("provider_updated_at"));
        return Optional.of(new SnapshotRow(
                ((Number) r.get("id")).longValue(),
                r.get("source") == null ? "MANUAL" : String.valueOf(r.get("source")),
                providerUpdatedAt != null ? providerUpdatedAt : fetchedAt,
                fetchedAt,
                r.get("rates_json") == null ? "{}" : String.valueOf(r.get("rates_json"))
        ));
    }

    private Map<String, Object> toView(SnapshotRow snapshot, String fetchError) {
        Map<String, BigDecimal> rates;
        try {
            rates = objectMapper.readValue(snapshot.ratesJson(), RATE_MAP_TYPE);
        } catch (Exception e) {
            rates = Map.of();
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("success", true);
        view.put("available", !rates.isEmpty());
        view.put("rates", rates);
        view.put("source", snapshot.source());
        view.put("sourceUpdatedAt", snapshot.providerUpdatedAt() == null ? null : snapshot.providerUpdatedAt().toString());
        view.put("fetchedAt", snapshot.fetchedAt() == null ? null : snapshot.fetchedAt().toString());
        Instant checked = lastRefreshAttemptAt == null ? snapshot.fetchedAt() : lastRefreshAttemptAt;
        view.put("lastCheckedAt", checked == null ? null : checked.toString());
        view.put("stale", isStale(snapshot));
        if (fetchError != null) view.put("fetchError", fetchError);
        return view;
    }

    private boolean isStale(SnapshotRow snapshot) {
        Instant providerUpdatedAt = snapshot.providerUpdatedAt();
        return providerUpdatedAt == null
                || providerUpdatedAt.isBefore(Instant.now().minus(MAX_PROVIDER_QUOTE_AGE))
                || providerUpdatedAt.isAfter(Instant.now().plus(Duration.ofMinutes(5)))
                || !isForCurrentMarketDate(providerUpdatedAt);
    }

    private boolean isForCurrentMarketDate(Instant providerUpdatedAt) {
        LocalDate quoteDate = providerUpdatedAt.atZone(MARKET_TIME_ZONE).toLocalDate();
        return quoteDate.equals(LocalDate.now(MARKET_TIME_ZONE));
    }

    private Instant toInstant(Object val) {
        if (val == null) return null;
        if (val instanceof Instant i) return i;
        if (val instanceof Timestamp ts) return ts.toInstant();
        if (val instanceof java.time.OffsetDateTime odt) return odt.toInstant();
        try { return Instant.parse(val.toString()); } catch (Exception e) { return null; }
    }

    public record SnapshotRow(Long id, String source, Instant providerUpdatedAt, Instant fetchedAt, String ratesJson) {}
    public record DailyPrice(LocalDate date, double price) {}
}
