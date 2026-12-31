package com.finvault.loans;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure, deterministic reducing-balance amortization, prepayment, extra-EMI,
 * and foreclosure calculator. Keeps all arithmetic out of the LLM so every
 * displayed rupee and month count is mathematically exact.
 */
public final class LoanCalculator {

    private static final int MAX_MONTHS = 600;
    private static final double GST_RATE = 0.18;

    private LoanCalculator() {
    }

    public record ScenarioInput(
            double extraMonthly,
            double extraAnnual,
            double lumpSum,
            double penaltyPct,
            boolean isCreditCardEmi
    ) {
    }

    public record SimulationResult(
            boolean valid,
            String error,
            int months,
            double totalInterest,
            double totalPaid,
            String payoffDate,
            List<Map<String, Object>> curve
    ) {
    }

    public static Map<String, Object> buildFullReport(
            BigDecimal balanceBd,
            BigDecimal annualRateBd,
            BigDecimal emiBd,
            Integer remainingMonthsHint,
            boolean isCreditCardEmi,
            ScenarioInput custom,
            LocalDate today
    ) {
        Map<String, Object> out = new LinkedHashMap<>();
        double balance = balanceBd == null ? 0.0 : balanceBd.doubleValue();
        double rate = annualRateBd == null ? 0.0 : annualRateBd.doubleValue();
        double emi = emiBd == null ? 0.0 : emiBd.doubleValue();
        LocalDate start = today != null ? today : LocalDate.now();

        if (balance <= 0) {
            out.put("valid", false);
            out.put("error", "Enter an outstanding balance above ₹0 to run calculations.");
            return out;
        }
        if (emi <= 0) {
            out.put("valid", false);
            out.put("error", "Enter a monthly EMI amount to run calculations.");
            return out;
        }

        double extraMonthly = Math.max(0.0, custom.extraMonthly());
        double extraAnnual = Math.max(0.0, custom.extraAnnual());
        double lumpSum = Math.max(0.0, Math.min(balance, custom.lumpSum()));
        double penaltyPct = Math.max(0.0, Math.min(15.0, custom.penaltyPct()));

        // On credit card EMIs, GST (18%) applies on top of the interest component each month
        double effectiveRatePct = isCreditCardEmi ? round2(rate * (1.0 + GST_RATE)) : round2(rate);

        SimulationResult baseline = simulate(balance, rate, emi, 0, 0, 0, start, true);
        SimulationResult accel = simulate(balance, rate, emi, extraMonthly, extraAnnual, lumpSum, start, true);
        SimulationResult oneExtraEmi = simulate(balance, rate, emi, 0, emi, 0, start, false);
        SimulationResult plus10Pct = simulate(balance, rate, emi, round2(emi * 0.10), 0, 0, start, false);
        SimulationResult plus20Pct = simulate(balance, rate, emi, round2(emi * 0.20), 0, 0, start, false);

        out.put("valid", baseline.valid());
        if (!baseline.valid()) {
            out.put("error", baseline.error());
            return out;
        }

        double baselineGstOnInterest = isCreditCardEmi ? round2(baseline.totalInterest() * GST_RATE) : 0.0;
        double accelGstOnInterest = isCreditCardEmi ? round2(accel.totalInterest() * GST_RATE) : 0.0;
        double baselineTotalCost = round2(baseline.totalInterest() + baselineGstOnInterest);
        double accelTotalCost = round2(accel.totalInterest() + accelGstOnInterest);

        // Full foreclosure today (optional penalty + 18% GST on penalty)
        double closureFee = round2(balance * (penaltyPct / 100.0));
        double closureFeeGst = round2(closureFee * GST_RATE);
        double closureTotalFee = round2(closureFee + closureFeeGst);
        double closureNetSavings = round2(baselineTotalCost - closureTotalFee);
        // Break-even FD/investment yield needed to beat foreclosing (rough annualized comparison)
        double breakEvenPostTaxFd = round2(effectiveRatePct);

        out.put("balance", round2(balance));
        out.put("statedRatePct", round2(rate));
        out.put("effectiveRatePct", effectiveRatePct);
        out.put("isCreditCardEmi", isCreditCardEmi);
        out.put("emi", round2(emi));
        out.put("remainingMonthsHint", remainingMonthsHint);

        out.put("baseline", Map.of(
                "months", baseline.months(),
                "totalInterest", round2(baseline.totalInterest()),
                "gstOnInterest", baselineGstOnInterest,
                "totalInterestPlusGst", baselineTotalCost,
                "totalPayable", round2(balance + baselineTotalCost),
                "payoffDate", baseline.payoffDate()
        ));

        Map<String, Object> customOut = new LinkedHashMap<>();
        customOut.put("extraMonthly", round2(extraMonthly));
        customOut.put("extraAnnual", round2(extraAnnual));
        customOut.put("lumpSum", round2(lumpSum));
        customOut.put("months", accel.months());
        customOut.put("monthsSaved", Math.max(0, baseline.months() - accel.months()));
        customOut.put("totalInterest", round2(accel.totalInterest()));
        customOut.put("gstOnInterest", accelGstOnInterest);
        customOut.put("interestSaved", round2(Math.max(0.0, baselineTotalCost - accelTotalCost)));
        customOut.put("payoffDate", accel.payoffDate());
        out.put("custom", customOut);

        out.put("foreclosure", Map.of(
                "penaltyPct", round2(penaltyPct),
                "penaltyFee", closureFee,
                "gstOnPenalty", closureFeeGst,
                "totalClosurePayable", round2(balance + closureTotalFee),
                "netSavingsVsHolding", closureNetSavings,
                "worthClosing", closureNetSavings > 0,
                "breakEvenPostTaxYieldPct", breakEvenPostTaxFd
        ));

        List<Map<String, Object>> presets = new ArrayList<>();
        presets.add(presetRow("1 Extra EMI / year", 0, round2(emi), 0, baseline, oneExtraEmi, isCreditCardEmi));
        presets.add(presetRow("+10% EMI / month", round2(emi * 0.10), 0, 0, baseline, plus10Pct, isCreditCardEmi));
        presets.add(presetRow("+20% EMI / month", round2(emi * 0.20), 0, 0, baseline, plus20Pct, isCreditCardEmi));
        out.put("presets", presets);

        // Build aligned balance curve sampled down to <= 36 points for smooth Recharts rendering
        int maxLen = Math.max(baseline.curve().size(), accel.curve().size());
        int step = Math.max(1, (int) Math.ceil(maxLen / 36.0));
        List<Map<String, Object>> chart = new ArrayList<>();
        for (int i = 0; i < maxLen; i += step) {
            addCurvePoint(chart, baseline.curve(), accel.curve(), i);
        }
        if ((maxLen - 1) % step != 0 && maxLen > 0) {
            addCurvePoint(chart, baseline.curve(), accel.curve(), maxLen - 1);
        }
        out.put("curve", chart);
        return out;
    }

    private static void addCurvePoint(
            List<Map<String, Object>> chart,
            List<Map<String, Object>> baseCurve,
            List<Map<String, Object>> accelCurve,
            int idx
    ) {
        Map<String, Object> src = idx < baseCurve.size() ? baseCurve.get(idx) : accelCurve.get(idx);
        double baseBal = idx < baseCurve.size() ? ((Number) baseCurve.get(idx).get("balance")).doubleValue() : 0.0;
        double accBal = idx < accelCurve.size() ? ((Number) accelCurve.get(idx).get("balance")).doubleValue() : 0.0;
        Map<String, Object> pt = new LinkedHashMap<>();
        pt.put("month", src.get("month"));
        pt.put("label", src.get("label"));
        pt.put("Baseline", round2(baseBal));
        pt.put("Accelerated", round2(accBal));
        chart.add(pt);
    }

    private static Map<String, Object> presetRow(
            String label,
            double extraMonthly,
            double extraAnnual,
            double lumpSum,
            SimulationResult baseline,
            SimulationResult sim,
            boolean isCardEmi
    ) {
        double mult = isCardEmi ? (1.0 + GST_RATE) : 1.0;
        double saved = round2(Math.max(0.0, (baseline.totalInterest() - sim.totalInterest()) * mult));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("label", label);
        row.put("extraMonthly", extraMonthly);
        row.put("extraAnnual", extraAnnual);
        row.put("lumpSum", lumpSum);
        row.put("months", sim.months());
        row.put("monthsSaved", Math.max(0, baseline.months() - sim.months()));
        row.put("interestSaved", saved);
        row.put("payoffDate", sim.payoffDate());
        return row;
    }

    public static SimulationResult simulate(
            double startingBalance,
            double annualRatePct,
            double emi,
            double extraMonthly,
            double extraAnnual,
            double lumpSum,
            LocalDate startDate,
            boolean includeCurve
    ) {
        double monthlyRate = annualRatePct / 12.0 / 100.0;
        double bal = Math.max(0.0, startingBalance - lumpSum);
        double totalInterest = 0.0;
        double totalPaid = lumpSum;
        List<Map<String, Object>> curve = new ArrayList<>();
        if (includeCurve) {
            curve.add(Map.of("month", 0, "label", startDate.toString().substring(0, 7), "balance", round2(bal)));
        }

        if (bal > 0 && monthlyRate > 0 && emi + extraMonthly <= bal * monthlyRate) {
            return new SimulationResult(false,
                    "EMI (₹" + round2(emi) + ") does not exceed monthly interest (₹" + round2(bal * monthlyRate) + ").",
                    0, 0, 0, startDate.toString(), List.of());
        }

        int month = 0;
        while (bal > 0.01 && month < MAX_MONTHS) {
            month++;
            double interest = bal * monthlyRate;
            double payment = emi + extraMonthly + (extraAnnual > 0 && month % 12 == 0 ? extraAnnual : 0.0);
            double principalPay = payment - interest;
            if (principalPay <= 0) {
                return new SimulationResult(false, "Monthly payment is too low to amortize this loan.", 0, 0, 0, startDate.toString(), List.of());
            }
            if (principalPay >= bal) {
                totalPaid += bal + interest;
                totalInterest += interest;
                bal = 0.0;
            } else {
                totalPaid += payment;
                totalInterest += interest;
                bal -= principalPay;
            }
            if (includeCurve) {
                curve.add(Map.of("month", month, "label", startDate.plusMonths(month).toString().substring(0, 7), "balance", round2(bal)));
            }
        }

        return new SimulationResult(true, null, month, round2(totalInterest), round2(totalPaid),
                startDate.plusMonths(month).toString(), curve);
    }

    public static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}
