package com.finvault.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.config.AppProperties;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class OllamaInsightProvider implements InsightProvider {

    private static final List<String> PREFERRED_MODELS = List.of("qwen3.5:4b", "gemma4:e2b", "qwen2.5-coder:3b");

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
        return "ollama:" + resolveActiveModel();
    }

    public List<String> listInstalledModels() {
        try {
            String base = properties.ollamaUrl().replaceAll("/$", "");
            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(400)).build();
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/api/tags"))
                    .timeout(Duration.ofMillis(700))
                    .GET()
                    .build();
            HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) return List.of();
            Map<String, Object> parsed = objectMapper.readValue(resp.body(), new TypeReference<>() {});
            Object modelsObj = parsed.get("models");
            if (!(modelsObj instanceof List<?> list)) return List.of();
            List<String> out = new ArrayList<>();
            for (Object m : list) {
                if (m instanceof Map<?, ?> map && map.get("name") != null) {
                    out.add(String.valueOf(map.get("name")));
                }
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    public boolean isReachable() {
        return !listInstalledModels().isEmpty();
    }

    public String resolveActiveModel() {
        String configured = properties.ollamaModel() == null ? "" : properties.ollamaModel().trim();
        List<String> installed = listInstalledModels();
        if (installed.isEmpty()) return configured.isEmpty() ? "unconfigured" : configured;
        if (!configured.isEmpty() && installed.contains(configured)) return configured;
        for (String pref : PREFERRED_MODELS) {
            if (installed.contains(pref)) return pref;
        }
        return installed.get(0);
    }

    @Override
    public String answer(String systemPrompt, String userQuestion) {
        String model = resolveActiveModel();
        Map<String, Object> payload = Map.of(
                "model", model,
                "stream", false,
                "keep_alive", properties.ollamaKeepAlive(),
                "options", Map.of("temperature", 0.1),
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
