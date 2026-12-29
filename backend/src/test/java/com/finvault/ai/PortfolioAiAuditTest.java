package com.finvault.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.analytics.AnalyticsService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PortfolioAiAuditTest {

    @Test
    void orphanedRunningRowAutoRecoversToStopped() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AnalyticsService analytics = mock(AnalyticsService.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        when(ollama.listInstalledModels()).thenReturn(List.of("qwen3.5:4b"));
        when(ollama.resolveActiveModel()).thenReturn("qwen3.5:4b");
        when(jdbc.queryForMap(anyString(), eq(1L))).thenReturn(Map.of("c", 1));
        when(jdbc.queryForMap(contains("gold_rate_snapshots"))).thenReturn(Map.of("m", 1));

        Map<String, Object> staleRow = new HashMap<>();
        staleRow.put("user_id", 1L);
        staleRow.put("status", "RUNNING");
        staleRow.put("progress_pct", 70);
        staleRow.put("current_step", "Running local AI (qwen3.5:4b) refinement…");
        staleRow.put("provider", "ollama:qwen3.5:4b");
        staleRow.put("data_fingerprint", "old");
        staleRow.put("updated_at", Timestamp.from(Instant.now().minusSeconds(10)));
        when(jdbc.queryForList(contains("FROM portfolio_ai_insights"), eq(1L))).thenReturn(List.of(staleRow));

        PortfolioBackgroundAiService svc = new PortfolioBackgroundAiService(jdbc, analytics, ollama, new ObjectMapper());
        Map<String, Object> res = svc.getInsights(1L);

        assertThat(res.get("status")).isEqualTo("STOPPED");
        assertThat(String.valueOf(res.get("currentStep"))).contains("interrupted");
        verify(jdbc).update(contains("SET status='STOPPED'"), eq(1L));
    }

    @Test
    void stopAuditTransitionsRunningRowToStopped() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        AnalyticsService analytics = mock(AnalyticsService.class);
        OllamaInsightProvider ollama = mock(OllamaInsightProvider.class);
        when(ollama.listInstalledModels()).thenReturn(List.of());
        when(jdbc.queryForMap(anyString(), eq(1L))).thenReturn(Map.of("c", 0));
        when(jdbc.queryForMap(contains("gold_rate_snapshots"))).thenReturn(Map.of("m", 0));

        Map<String, Object> stoppedRow = new HashMap<>();
        stoppedRow.put("user_id", 1L);
        stoppedRow.put("status", "STOPPED");
        stoppedRow.put("progress_pct", 70);
        stoppedRow.put("current_step", "Stopped by user.");
        stoppedRow.put("provider", "deterministic-local");
        stoppedRow.put("data_fingerprint", "abc");
        when(jdbc.queryForList(contains("FROM portfolio_ai_insights"), eq(1L))).thenReturn(List.of(stoppedRow));

        PortfolioBackgroundAiService svc = new PortfolioBackgroundAiService(jdbc, analytics, ollama, new ObjectMapper());
        Map<String, Object> res = svc.stopAudit(1L);

        assertThat(res.get("status")).isEqualTo("STOPPED");
        verify(jdbc).update(contains("SET status='STOPPED', current_step='Stopped by user.'"), eq(1L));
    }
}
