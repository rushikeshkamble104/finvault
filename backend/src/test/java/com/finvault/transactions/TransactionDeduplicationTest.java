package com.finvault.transactions;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class TransactionDeduplicationTest {

    @Test
    void dedupHashNormalizesWhitespaceCaseAndTrailingZeros() {
        String h1 = TransactionIngestionService.computeDedupHash(
                LocalDate.of(2026, 12, 16),
                "Swiggy",
                new BigDecimal("640.00"),
                "debit",
                "pdf"
        );
        String h2 = TransactionIngestionService.computeDedupHash(
                LocalDate.of(2026, 12, 16),
                "SWIGGY",
                new BigDecimal("640"),
                "DEBIT",
                "PDF"
        );
        assertThat(h1).isEqualTo(h2).hasSize(64);
    }
}
