package com.finvault.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.config.AppProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

@Component
public class OllamaInsightProvider implements InsightProvider {

    private static final List<String> PREFERRED_MODELS = List.of("qwen3.5:4b", "gemma4:e2b", "qwen2.5-coder:3b");
    private static final int DEFAULT_CHAT_TIMEOUT_SECONDS = 300;
    private static final int DEFAULT_MAX_TOKENS = 600;

    private final HttpClient httpClient;
    private final AppProperties properties;
    private final ObjectMapper objectMapper;

    public OllamaInsightProvider(
            AppProperties properties,
            ObjectMapper objectMapper
    ) {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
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
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/api/tags"))
                    .timeout(Duration.ofMillis(700))
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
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
        return chat(systemPrompt, userQuestion, false, DEFAULT_CHAT_TIMEOUT_SECONDS, DEFAULT_MAX_TOKENS, null);
    }

    public String answerJson(
            String systemPrompt,
            String userQuestion,
            int timeoutSeconds,
            int maxTokens,
            Consumer<Runnable> cancelHandleConsumer
    ) {
        return chat(systemPrompt, userQuestion, true, timeoutSeconds, maxTokens, cancelHandleConsumer);
    }

    private String chat(
            String systemPrompt,
            String userQuestion,
            boolean jsonFormat,
            int timeoutSeconds,
            int maxTokens,
            Consumer<Runnable> cancelHandleConsumer
    ) {
        String model = resolveActiveModel();
        String base = properties.ollamaUrl().replaceAll("/$", "");
        int effectiveTimeout = Math.max(5, timeoutSeconds);

        Map<String, Object> options = new LinkedHashMap<>();
        options.put("temperature", 0.1);
        options.put("num_predict", Math.max(64, maxTokens));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("model", model);
        payload.put("stream", false);
        // Disable extended reasoning mode on thinking models (e.g. qwen3.5:4b, gemma4:e2b)
        // so structured audits return in seconds rather than stalling for minutes.
        payload.put("think", false);
        payload.put("keep_alive", properties.ollamaKeepAlive());
        if (jsonFormat) {
            payload.put("format", "json");
        }
        payload.put("options", options);
        payload.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userQuestion)
        ));

        String requestJson;
        try {
            requestJson = objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize Ollama request", e);
        }

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(base + "/api/chat"))
                .timeout(Duration.ofSeconds(effectiveTimeout))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(requestJson, StandardCharsets.UTF_8))
                .build();

        CompletableFuture<HttpResponse<String>> future = httpClient.sendAsync(
                req,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
        if (cancelHandleConsumer != null) {
            cancelHandleConsumer.accept(() -> future.cancel(true));
        }

        HttpResponse<String> resp;
        try {
            resp = future.get(effectiveTimeout, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new IllegalStateException("Ollama timed out after " + effectiveTimeout + "s", e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Ollama request cancelled", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalStateException("Ollama request failed: " + cause.getMessage(), cause);
        } catch (java.util.concurrent.CancellationException e) {
            throw new IllegalStateException("Ollama request cancelled", e);
        } finally {
            if (cancelHandleConsumer != null) {
                cancelHandleConsumer.accept(() -> {});
            }
        }

        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("Ollama returned HTTP " + resp.statusCode());
        }

        String rawBody = resp.body();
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
