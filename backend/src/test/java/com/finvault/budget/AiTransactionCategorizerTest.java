package com.finvault.budget;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.ai.OllamaInsightProvider;
import com.finvault.transactions.TransactionCategorizerService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiTransactionCategorizerTest {

    @Test
    void processesAllActionableMerchantsWithout180CapAndMatchesById() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        TransactionCategorizerService rules = mock(TransactionCategorizerService.class);

        when(rules.recategorizeUser(1L)).thenReturn(Map.of("recategorized", 2));
        when(ollama.isReachable()).thenReturn(true);
        when(ollama.resolveActiveModel()).thenReturn("qwen3.5:4b");
        when(jdbc.queryForObject(contains("SELECT COUNT(*)"), eq(Integer.class), eq(1L))).thenReturn(500);

        List<Map<String, Object>> candidates = new ArrayList<>();
        // Add 220 real distinct merchants (exceeds old 180 cap) + 1 noise merchant row covering 200 txns
        candidates.add(Map.of("merchant", "customer", "txn_type", "DEBIT", "cnt", 200,
                "avg_amt", new BigDecimal("500"), "total_amt", new BigDecimal("100000")));
        for (int i = 1; i <= 220; i++) {
            candidates.add(Map.of("merchant", "Merchant " + i, "txn_type", "DEBIT", "cnt", 1,
                    "avg_amt", new BigDecimal("250"), "total_amt", new BigDecimal("250")));
        }
        when(jdbc.queryForList(contains("GROUP BY merchant, txn_type"), eq(1L))).thenReturn(candidates);
        when(ollama.answerJson(anyString(), anyString(), anyInt(), anyInt(), any()))
                .thenReturn("{\"items\":[{\"id\":0,\"category\":\"Groceries\"},{\"id\":1,\"category\":\"SKIP\"}]}");
        when(jdbc.update(contains("SET category = ?, category_status = 'AI'"), anyString(), eq(1L), anyString(), anyString()))
                .thenReturn(1);
        when(jdbc.update(contains("SET category = ?, category_status = ?"), anyString(), anyString(), eq(1L), anyString(), anyString()))
                .thenReturn(200);
        when(jdbc.update(contains("SET category = ?, category_status = 'AI_UNCERTAIN'"), anyString(), eq(1L), anyString(), anyString()))
                .thenReturn(1);

        AiTransactionCategorizerService svc = new AiTransactionCategorizerService(jdbc, ollama, rules, new ObjectMapper());
        svc.runCategorization(1L, 10_000);

        Map<String, Object> st = svc.getStatus();
        assertThat(st.get("status")).isEqualTo("COMPLETED");
        assertThat(st.get("progressPct")).isEqualTo(100);
        assertThat(st.get("merchantsTotal")).isEqualTo(220);
        assertThat(st.get("merchantsProcessed")).isEqualTo(220);
        assertThat(st.get("actionableTxnsTotal")).isEqualTo(220);
        assertThat(st.get("txnsProcessed")).isEqualTo(220);
        assertThat(st.get("skippedNoise")).isEqualTo(200);
        assertThat(st.get("rulesUpdated")).isEqualTo(2);
        assertThat((Integer) st.get("txnsUpdated")).isGreaterThan(2);
    }

    @Test
    void identifiesPlaceholderAndNoiseAlertMerchants() {
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("customer")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("AU Bank Card")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("ICICI Bank Card")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("every step")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("UPI: 1234567890")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("q476278488@ybl")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("*********tv94@ptys")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("paytmqr16tupwfb")).isTrue();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("Ather Energy Limited")).isFalse();
        assertThat(AiTransactionCategorizerService.isNoiseMerchant("HungerBox")).isFalse();
    }
}
