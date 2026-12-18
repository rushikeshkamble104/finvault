package com.finvault.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.analytics.AnalyticsService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class FinanceAgentService {

    private final AnalyticsService analyticsService;
    private final InsightProvider insightProvider;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;

    public FinanceAgentService(
            AnalyticsService analyticsService,
            InsightProvider insightProvider,
            ObjectMapper objectMapper,
            JdbcTemplate jdbc
    ) {
        this.analyticsService = analyticsService;
        this.insightProvider = insightProvider;
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
    }

    public Map<String, Object> ask(String question) {
        List<Map<String, Object>> topHoldings = jdbc.queryForList(
                "SELECT asset_type, institution, name, current_value, invested_value, maturity_date FROM holdings ORDER BY current_value DESC LIMIT 25"
        );
        List<Map<String, Object>> recentTxns = jdbc.queryForList(
                "SELECT txn_date, merchant, amount, txn_type, category FROM transactions ORDER BY txn_date DESC LIMIT 25"
        );

        Map<String, Object> snapshot = Map.of(
                "portfolio", analyticsService.getPortfolioSummary(),
                "trends", analyticsService.getTrendsOverview(),
                "topHoldings", topHoldings,
                "recentTransactions", recentTxns
        );

        String contextJson;
        try {
            contextJson = objectMapper.writeValueAsString(snapshot);
        } catch (JsonProcessingException e) {
            contextJson = "{}";
        }

        String systemPrompt = """
                You are FinVault's strictly local personal finance assistant.
                Answer ONLY using the deterministic PostgreSQL JSON metrics provided below.
                Do not invent numbers or assume data that is missing. If a metric is 0 or empty, state that clearly.
                Be concise, structured, and factual.

                PORTFOLIO_AND_TRENDS_JSON:
                """ + contextJson;

        try {
            String answer = insightProvider.answer(systemPrompt, question);
            return Map.of(
                    "provider", insightProvider.providerName(),
                    "answer", answer,
                    "grounded", true
            );
        } catch (Exception ex) {
            return Map.of(
                    "provider", insightProvider.providerName(),
                    "answer", "Local Ollama model is unreachable at the configured loopback URL. Ensure Ollama is running and the model is pulled.",
                    "error", ex.getMessage(),
                    "grounded", false
            );
        }
    }
}
