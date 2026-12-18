package com.finvault.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.config.AppProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

@Component
public class OllamaInsightProvider implements InsightProvider {

    private final RestClient restClient;
    private final AppProperties properties;
    private final ObjectMapper objectMapper;

    public OllamaInsightProvider(
            RestClient.Builder restClientBuilder,
            AppProperties properties,
            ObjectMapper objectMapper
    ) {
        this.restClient = restClientBuilder.baseUrl(properties.ollamaUrl()).build();
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String providerName() {
        return "ollama:" + properties.ollamaModel();
    }

    @Override
    public String answer(String systemPrompt, String userQuestion) {
        Map<String, Object> payload = Map.of(
                "model", properties.ollamaModel(),
                "stream", false,
                "keep_alive", properties.ollamaKeepAlive(),
                "options", Map.of("temperature", 0.0),
                "messages", List.of(
                        Map.of("role", "system", "content", systemPrompt),
                        Map.of("role", "user", "content", userQuestion)
                )
        );

        String rawBody = restClient.post()
                .uri("/api/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(String.class);

        if (rawBody == null || rawBody.isBlank()) {
            return "No response received from local Ollama instance.";
        }
        try {
            Map<String, Object> response = objectMapper.readValue(rawBody, new TypeReference<>() {});
            if (!(response.get("message") instanceof Map<?, ?> msg)) {
                return "No response message received from local Ollama instance.";
            }
            Object content = msg.get("content");
            return content != null ? content.toString() : "";
        } catch (Exception e) {
            throw new IllegalStateException("Failed to parse Ollama response: " + e.getMessage(), e);
        }
    }
}
