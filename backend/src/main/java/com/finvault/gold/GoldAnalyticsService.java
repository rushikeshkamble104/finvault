package com.finvault.gold;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;

/**
 * Buy/sell signal engine ported verbatim from diy-tools GoldAnalyticsService.
 */
@Service
public class GoldAnalyticsService {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final int HISTORY_DAYS = 120;
    private static final int MIN_HISTORY_POINTS = 35;

    private static final double WEIGHT_MA7 = 25.0;
    private static final double WEIGHT_MA30 = 25.0;
    private static final double WEIGHT_MOMENTUM = 20.0;
    private static final double WEIGHT_SR = 15.0;
    private static final double WEIGHT_PREMIUM = 15.0;

    private final GoldPriceService goldPriceService;

    public GoldAnalyticsService(GoldPriceService goldPriceService) {
        this.goldPriceService = goldPriceService;
    }

    public Map<String, Object> analyze() {
        Map<String, BigDecimal> rates = goldPriceService.getCurrentGoldPrices();
        BigDecimal spot = rates.get("24K");
        if (spot == null) spot = rates.get("24K995");
        if (spot == null || spot.signum() <= 0) {
            throw new IllegalStateException("No usable 24K gold rate is available for analysis.");
        }
        double currentPrice = spot.doubleValue();

        List<Double> prices = new ArrayList<>(
                goldPriceService.loadDaily24KPrices(HISTORY_DAYS).stream()
                        .map(GoldPriceService.DailyPrice::price)
                        .toList()
        );
        if (prices.isEmpty() || Math.abs(prices.get(prices.size() - 1) - currentPrice) > 0.0001) {
            prices.add(currentPrice);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("available", true);
        result.put("currentPrice", currentPrice);
        result.put("observations", prices.size());

        Double ma7 = movingAverage(prices, 7);
        Double ma30 = movingAverage(prices, 30);
        Double momentum = momentum(prices, 5);

        SrResult sr = supportResistance(prices, currentPrice);
        MarketContext market = marketContext();

        Contribution cMa7 = evaluateMa(currentPrice, ma7, 7, WEIGHT_MA7, 3.0);
        Contribution cMa30 = evaluateMa(currentPrice, ma30, 30, WEIGHT_MA30, 3.5);
        Contribution cMomentum = evaluateMomentum(momentum, sr, cMa30);
        Contribution cSr = evaluateSr(sr);
        Contribution cPremium = Contribution.neutral("Retail premium vs jeweller price",
                WEIGHT_PREMIUM, "No jeweller retail feed is connected; this signal stays neutral.");

        double rawScore = cMa7.score + cMa30.score + cMomentum.score + cSr.score + cPremium.score;
        double adjusted = rawScore + market.modifier;
        int buyScore = (int) Math.round(clamp(adjusted, 0.0, 100.0));
        int sellScore = 100 - buyScore;

        result.put("buyScore", buyScore);
        result.put("sellScore", sellScore);
        result.put("buyLabel", buyLabel(buyScore));
        result.put("sellLabel", sellLabel(sellScore));
        result.put("ma7", ma7);
        result.put("ma30", ma30);
        result.put("momentum", momentum);
        result.put("nearestSupport", sr.nearestSupport);
        result.put("nearestResistance", sr.nearestResistance);
        result.put("atSupport", sr.atSupport);
        result.put("atResistance", sr.atResistance);
        result.put("marketSession", market.session);
        result.put("marketReason", market.reason);
        result.put("contributions", List.of(
                contributionView(cMa7), contributionView(cMa30),
                contributionView(cMomentum), contributionView(cSr),
                contributionView(cPremium)));
        if (prices.size() < MIN_HISTORY_POINTS) {
            result.put("note", "Limited history (" + prices.size()
                    + " daily observations); the signal becomes more reliable after about "
                    + MIN_HISTORY_POINTS + " days of recorded rates.");
        }
        return result;
    }

    private Double movingAverage(List<Double> prices, int window) {
        if (prices.size() < window) return null;
        double sum = 0;
        for (int i = prices.size() - window; i < prices.size(); i++) sum += prices.get(i);
        return Math.round(sum / window * 100.0) / 100.0;
    }

    private Double momentum(List<Double> prices, int window) {
        if (prices.size() < window + 1) return null;
        double sum = 0;
        int count = 0;
        for (int i = prices.size() - window; i < prices.size(); i++) {
            double prev = prices.get(i - 1);
            if (prev <= 0) continue;
            sum += ((prices.get(i) - prev) / prev) * 100.0;
            count++;
        }
        return count == 0 ? null : Math.round(sum / count * 10000.0) / 10000.0;
    }

    private Contribution evaluateMa(double currentPrice, Double ma,
                                    int windowDays, double weight, double halfRangePct) {
        String name = windowDays + "-Day Moving Average (MA" + windowDays + ")";
        if (ma == null || currentPrice <= 0) {
            return Contribution.neutral(name, weight,
                    "Not enough history for a " + windowDays + "-day average yet.");
        }
        double diffPct = ((currentPrice - ma) / ma) * 100.0;
        double norm = clamp(-diffPct / halfRangePct, -1.0, 1.0);
        String influence = diffPct < -0.5 ? "Supports BUY"
                : diffPct <= 0.5 ? "Neutral" : "Supports SELL";
        return new Contribution(name, weight,
                String.format("₹%.2f (%+.2f%% vs spot)", ma, diffPct),
                ((norm + 1.0) / 2.0) * weight, norm, influence,
                String.format("Spot is %+.2f%% vs the %d-day average.", diffPct, windowDays));
    }

    private Contribution evaluateMomentum(Double momentum, SrResult sr, Contribution ma30) {
        if (momentum == null) {
            return Contribution.neutral("5-Period Price Momentum", WEIGHT_MOMENTUM,
                    "Not enough consecutive daily observations for momentum.");
        }
        boolean dip = sr.atSupport || ma30.normalizedScore > 0.2;
        double norm;
        String influence;
        String reason;
        if (momentum < -0.3) {
            if (dip) { norm = 0.85; reason = "Recent decline looks like a pullback into support — favours dip buyers."; }
            else { norm = 0.5; reason = "Negative short-term momentum shows downside selling pressure."; }
            influence = "Supports BUY";
        } else if (momentum < -0.05) {
            norm = 0.4; influence = "Supports BUY";
            reason = "Mildly negative momentum — short-term consolidation.";
        } else if (momentum <= 0.05) {
            norm = 0.0; influence = "Neutral";
            reason = "Momentum is flat — price equilibrium.";
        } else if (momentum <= 0.3) {
            norm = -0.4; influence = "Supports SELL";
            reason = "Positive short-term momentum — prices drifting higher.";
        } else {
            norm = -0.85; influence = "Supports SELL";
            reason = "Strong upward momentum — caution against chasing rallies.";
        }
        return new Contribution("5-Period Price Momentum", WEIGHT_MOMENTUM,
                String.format("%+.2f%% / period", momentum),
                ((norm + 1.0) / 2.0) * WEIGHT_MOMENTUM, norm, influence, reason);
    }

    private Contribution evaluateSr(SrResult sr) {
        if (sr.nearestSupport == null && sr.nearestResistance == null) {
            return Contribution.neutral("Support / Resistance Proximity", WEIGHT_SR,
                    "Not enough history to cluster support and resistance levels.");
        }
        double norm = clamp(sr.modifier / 6.0, -1.0, 1.0);
        String influence = norm > 0.15 ? "Supports BUY" : norm < -0.15 ? "Supports SELL" : "Neutral";
        String levels = (sr.nearestSupport != null && sr.nearestResistance != null)
                ? String.format("S: ₹%.0f | R: ₹%.0f", sr.nearestSupport, sr.nearestResistance)
                : String.format("Level: ₹%.0f",
                sr.nearestSupport != null ? sr.nearestSupport : sr.nearestResistance);
        return new Contribution("Support / Resistance Proximity", WEIGHT_SR, levels,
                ((norm + 1.0) / 2.0) * WEIGHT_SR, norm, influence, sr.reasoning);
    }

    private SrResult supportResistance(List<Double> prices, double currentPrice) {
        if (prices.size() < 15 || currentPrice <= 0) {
            return new SrResult(null, null, null, null, false, false, 0.0,
                    "insufficient historical depth for support/resistance clustering");
        }
        List<Double> sorted = new ArrayList<>(prices);
        Collections.sort(sorted);
        double baseRef = sorted.get(sorted.size() / 2);
        double binWidth = Math.max(20.0, baseRef * 0.005);

        Map<Long, Integer> binCounts = new LinkedHashMap<>();
        for (double price : prices) {
            long bin = Math.round(price / binWidth);
            binCounts.merge(bin, 1, Integer::sum);
        }
        double avgVisits = binCounts.values().stream().mapToInt(Integer::intValue).average().orElse(0);
        int minVisits = Math.max(2, (int) Math.ceil(avgVisits * 0.75));

        List<Double> significant = binCounts.entrySet().stream()
                .filter(e -> e.getValue() >= minVisits)
                .map(e -> e.getKey() * binWidth)
                .sorted().toList();
        if (significant.isEmpty()) {
            significant = binCounts.keySet().stream().map(k -> k * binWidth).sorted().toList();
        }

        List<Double> supportCandidates = significant.stream().filter(p -> p <= baseRef).toList();
        List<Double> resistCandidates = significant.stream().filter(p -> p >= baseRef).toList();
        double strongestSupport = supportCandidates.isEmpty() ? significant.get(0)
                : supportCandidates.stream().max(Double::compare).orElse(significant.get(0));
        double strongestResist = resistCandidates.isEmpty() ? significant.get(significant.size() - 1)
                : resistCandidates.stream().min(Double::compare).orElse(significant.get(significant.size() - 1));

        Double nearestSupport = significant.stream().filter(p -> p <= currentPrice).reduce((a, b) -> b).orElse(null);
        Double nearestResist = significant.stream().filter(p -> p >= currentPrice).findFirst().orElse(null);
        if (nearestSupport == null) nearestSupport = significant.get(0);
        if (nearestResist == null) nearestResist = significant.get(significant.size() - 1);

        double sigma = Math.max(20.0, currentPrice * 0.008);
        double modifier;
        if (strongestResist > strongestSupport) {
            double range = strongestResist - strongestSupport;
            double pos = (currentPrice - strongestSupport) / range;
            if (currentPrice < strongestSupport) {
                modifier = 6.0 * Math.exp(-(strongestSupport - currentPrice) / (sigma * 2.0));
            } else if (currentPrice > strongestResist) {
                modifier = -6.0 * Math.exp(-(currentPrice - strongestResist) / (sigma * 2.0));
            } else {
                double u = clamp(pos, 0.0, 1.0);
                modifier = 6.0 * (1.0 - 2.0 * (3.0 * u * u - 2.0 * u * u * u));
            }
        } else {
            double dist = currentPrice - strongestSupport;
            modifier = dist <= 0
                    ? 6.0 * Math.exp(-(dist * dist) / (2.0 * sigma * sigma))
                    : -6.0 * Math.exp(-(dist * dist) / (2.0 * sigma * sigma));
        }
        modifier = clamp(modifier, -6.0, 6.0);

        boolean atSupport = Math.abs(currentPrice - nearestSupport) <= sigma;
        boolean atResistance = Math.abs(currentPrice - nearestResist) <= sigma;
        String reasoning = String.format(
                "Price sits between support ₹%.0f and resistance ₹%.0f (%s).",
                nearestSupport, nearestResist,
                atSupport ? "at support" : atResistance ? "at resistance" : "mid-channel");
        return new SrResult(nearestSupport, nearestResist, strongestSupport, strongestResist,
                atSupport, atResistance, modifier, reasoning);
    }

    private MarketContext marketContext() {
        ZonedDateTime now = ZonedDateTime.now(IST);
        double t = now.getHour() + now.getMinute() / 60.0;
        double modifier = 0.0;
        String session = "normal";
        String reason = "standard market session";

        if (t < 9.0 || t >= 23.5) {
            modifier = -4.0; session = "off-hours";
            reason = "off-hours — low volume, prices may reflect overnight lag";
        } else if (t < 9.5) {
            modifier = -2.0; session = "mcx-open";
            reason = "MCX open — opening price discovery and initial volatility";
        } else if (t >= 19.5 && t < 20.0) {
            modifier = -2.0; session = "us-open";
            reason = "US market open — heightened international liquidity";
        } else if (t >= 23.0 && t < 23.5) {
            modifier = -2.0; session = "mcx-close";
            reason = "MCX close — possible end-of-day position unwinding";
        } else {
            boolean mcx = t >= 9.0 && t <= 23.5;
            boolean us = t >= 19.5 || t <= 2.0;
            if (mcx && us) { modifier = 2.0; session = "peak"; reason = "peak window — active MCX and international liquidity"; }
            else if (mcx) { modifier = 1.0; session = "mcx"; reason = "MCX session — price discovery reliable"; }
            else if (us) { modifier = 1.0; session = "us"; reason = "US session — spot gold moving on global volume"; }
        }

        double[] dayMods = { -2.0, 1.0, -1.0, 1.0, -2.0, -4.0, -4.0 };
        modifier += dayMods[now.getDayOfWeek().getValue() - 1];
        return new MarketContext(session, modifier, reason + " · " + now.getDayOfWeek());
    }

    private String buyLabel(int score) {
        if (score >= 75) return "PERFECT TIME TO BUY";
        if (score >= 55) return "GOOD TIME TO BUY";
        if (score >= 35) return "WAIT A BIT MORE";
        return "BAD TIME TO BUY";
    }

    private String sellLabel(int score) {
        if (score >= 75) return "PERFECT TIME TO SELL";
        if (score >= 55) return "GOOD TIME TO SELL";
        if (score >= 35) return "HOLD FOR NOW";
        return "BAD TIME TO SELL";
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private Map<String, Object> contributionView(Contribution c) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", c.name);
        view.put("weight", c.weight);
        view.put("rawValue", c.rawValue);
        view.put("score", Math.round(c.score * 100.0) / 100.0);
        view.put("influence", c.influence);
        view.put("reason", c.reason);
        return view;
    }

    private record Contribution(String name, double weight, String rawValue,
                                double score, double normalizedScore,
                                String influence, String reason) {
        static Contribution neutral(String name, double weight, String reason) {
            return new Contribution(name, weight, "N/A", weight * 0.5, 0.0, "Neutral", reason);
        }
    }

    private record SrResult(Double nearestSupport, Double nearestResistance,
                            Double strongestSupport, Double strongestResist,
                            boolean atSupport, boolean atResistance,
                            double modifier, String reasoning) {}

    private record MarketContext(String session, double modifier, String reason) {}
}
