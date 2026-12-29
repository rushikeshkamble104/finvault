package com.finvault.transactions;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TransactionDeduplicationTest {

    @Test
    void dedupHashNormalizesWhitespaceCaseAndTrailingZeros() {
        String h1 = TransactionIngestionService.computeDedupHash(
                1L,
                LocalDate.of(2026, 12, 16),
                "  Swiggy   India  ",
                new BigDecimal("640.00"),
                "debit",
                "pdf"
        );
        String h2 = TransactionIngestionService.computeDedupHash(
                1L,
                LocalDate.of(2026, 12, 16),
                "SWIGGY INDIA",
                new BigDecimal("640"),
                "DEBIT",
                "PDF"
        );
        assertThat(h1).isEqualTo(h2).hasSize(64);
        String otherUser = TransactionIngestionService.computeDedupHash(
                2L,
                LocalDate.of(2026, 12, 16),
                "SWIGGY INDIA",
                new BigDecimal("640"),
                "DEBIT",
                "PDF"
        );
        assertThat(otherUser).isNotEqualTo(h1);
    }

    @Test
    void blocksPlaceholderEmailAlertWhenAuthoritativePdfExists() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionCategorizerService cat = mock(TransactionCategorizerService.class);
        when(jdbc.queryForObject(contains("source = 'PDF'"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(1);

        TransactionIngestionService svc = new TransactionIngestionService(jdbc, cat);
        boolean inserted = svc.insertIfAbsent(
                1L, null, null, "msg-1",
                LocalDate.of(2026, 6, 11),
                "customer",
                "Transaction alert for your ICICI Bank Credit Card",
                new BigDecimal("768.52"),
                "DEBIT",
                "EMAIL_BODY",
                "{}"
        );
        assertThat(inserted).isFalse();
        verify(jdbc, never()).update(contains("INSERT INTO transactions"), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void preventsDuplicatePlaceholderEmailAlertAndUpgradesRicherDescription() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionCategorizerService cat = mock(TransactionCategorizerService.class);
        when(cat.categorize(anyString(), anyString(), anyString())).thenReturn("Shopping");
        when(jdbc.queryForObject(contains("source = 'PDF'"), eq(Integer.class), any(), any(), any(), any()))
                .thenReturn(0);
        when(jdbc.queryForList(contains("source = 'EMAIL_BODY'"), eq(1L), eq(LocalDate.of(2026, 10, 13)), eq(new BigDecimal("352.00")), eq("DEBIT")))
                .thenReturn(List.of(Map.of(
                        "id", 42L,
                        "merchant", "every step",
                        "description", "You have done a UPI txn."
                )));

        TransactionIngestionService svc = new TransactionIngestionService(jdbc, cat);
        boolean inserted = svc.insertIfAbsent(
                1L, null, null, "msg-2",
                LocalDate.of(2026, 10, 13),
                "Bank/Card Alert",
                "Payment successful for Meesho",
                new BigDecimal("352.00"),
                "DEBIT",
                "EMAIL_BODY",
                "{}"
        );
        assertThat(inserted).isFalse();
        verify(jdbc).update(contains("UPDATE transactions SET merchant = ?"), eq("Bank/Card Alert"), eq("Payment successful for Meesho"), anyString(), anyString(), eq(42L));
    }

    @Test
    void deletesMatchingPlaceholderEmailAlertWhenPdfArrives() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionCategorizerService cat = mock(TransactionCategorizerService.class);
        when(cat.categorize(anyString(), anyString(), anyString())).thenReturn("Shopping");
        when(jdbc.update(contains("INSERT INTO transactions"), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);

        TransactionIngestionService svc = new TransactionIngestionService(jdbc, cat);
        boolean inserted = svc.insertIfAbsent(
                1L, 10L, null, "msg-pdf",
                LocalDate.of(2026, 6, 11),
                "AMAZON PAY IN E COMMERC",
                "Amazon Pay order",
                new BigDecimal("768.52"),
                "DEBIT",
                "PDF",
                "{}"
        );
        assertThat(inserted).isTrue();
        verify(jdbc).update(contains("DELETE FROM transactions"), eq(1L), eq(LocalDate.of(2026, 6, 11)), eq(new BigDecimal("768.52")), eq("DEBIT"));
    }
}
