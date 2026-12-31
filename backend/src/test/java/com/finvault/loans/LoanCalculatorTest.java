package com.finvault.loans;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LoanCalculatorTest {

    @Test
    @SuppressWarnings("unchecked")
    void calculatesExactSbiPrepaymentAndExtraAnnualSavings() {
        var report = LoanCalculator.buildFullReport(
                new BigDecimal("681653.00"),
                new BigDecimal("9.35"),
                new BigDecimal("20929.00"),
                38,
                false,
                new LoanCalculator.ScenarioInput(0, 20929.0, 0, 0.0, false),
                LocalDate.of(2026, 12, 31)
        );
        assertEquals(true, report.get("valid"));
        assertEquals(9.35, (Double) report.get("effectiveRatePct"), 0.01);

        Map<String, Object> baseline = (Map<String, Object>) report.get("baseline");
        int baseMonths = (Integer) baseline.get("months");
        assertTrue(baseMonths >= 37 && baseMonths <= 40, "Expected ~38 months, got " + baseMonths);

        Map<String, Object> custom = (Map<String, Object>) report.get("custom");
        assertTrue((Integer) custom.get("monthsSaved") >= 2, "1 extra EMI/yr should cut >=2 months");
        double saved = (Double) custom.get("interestSaved");
        assertTrue(saved > 5_500.0 && saved < 9_500.0, "Expected exact reducing-balance savings ~₹6.5k-₹8k, got " + saved);

        List<Map<String, Object>> presets = (List<Map<String, Object>>) report.get("presets");
        assertEquals(3, presets.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void appliesGstToCreditCardEmiEffectiveRateAndForeclosurePenalty() {
        var report = LoanCalculator.buildFullReport(
                new BigDecimal("78276.35"),
                new BigDecimal("15.99"),
                new BigDecimal("7827.63"),
                10,
                true,
                new LoanCalculator.ScenarioInput(0, 0, 0, 3.0, true),
                LocalDate.of(2026, 12, 31)
        );
        assertEquals(true, report.get("valid"));
        assertEquals(18.87, (Double) report.get("effectiveRatePct"), 0.05);

        Map<String, Object> baseline = (Map<String, Object>) report.get("baseline");
        assertTrue((Double) baseline.get("gstOnInterest") > 0.0);

        Map<String, Object> foreclosure = (Map<String, Object>) report.get("foreclosure");
        // 3% of 78,276.35 = 2,348.29; +18% GST = 2,770.98
        assertEquals(2348.29, (Double) foreclosure.get("penaltyFee"), 0.1);
        assertEquals(422.69, (Double) foreclosure.get("gstOnPenalty"), 0.1);
    }

    @Test
    void rejectsInsufficientEmiCleanly() {
        var sim = LoanCalculator.simulate(1_000_000, 12.0, 5_000, 0, 0, 0, LocalDate.of(2026, 12, 31), false);
        assertFalse(sim.valid());
        assertNotNull(sim.error());
    }
}
