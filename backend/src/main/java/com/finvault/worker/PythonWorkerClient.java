package com.finvault.worker;

import com.finvault.config.AppProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Component
public class PythonWorkerClient {

    private final RestClient restClient;

    public PythonWorkerClient(RestClient.Builder builder, AppProperties properties) {
        this.restClient = builder.baseUrl(properties.workerUrl()).build();
    }

    public Map<String, Object> unlockAndExtract(
            Path inputLockedPath,
            Path outputUnlockedPath,
            List<String> candidatePasswords
    ) {
        Map<String, Object> payload = Map.of(
                "input_path", inputLockedPath.toAbsolutePath().toString(),
                "output_path", outputUnlockedPath.toAbsolutePath().toString(),
                "candidate_passwords", candidatePasswords == null ? List.of() : candidatePasswords
        );
        return restClient.post()
                .uri("/pdf/unlock-and-extract")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> extract(Path pdfPath) {
        return restClient.post()
                .uri("/pdf/extract")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("pdf_path", pdfPath.toAbsolutePath().toString()))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> discoverLocalMailboxes() {
        return restClient.get()
                .uri("/mailbox/discover")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> getMailboxProgress() {
        return restClient.get()
                .uri("/mailbox/progress")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> openMailboxSession(
            String sourcePath,
            String afterDate,
            List<String> knownPdfHashes,
            List<String> knownMsgIds
    ) {
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("source_path", sourcePath);
        if (afterDate != null && !afterDate.isBlank()) {
            payload.put("after_date", afterDate.trim());
        }
        payload.put("known_pdf_hashes", knownPdfHashes == null ? List.of() : knownPdfHashes);
        payload.put("known_msg_ids", knownMsgIds == null ? List.of() : knownMsgIds);
        return restClient.post()
                .uri("/mailbox/session/open")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> readMailboxBatch(int offset, int limit) {
        return restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/mailbox/session/batch")
                        .queryParam("offset", offset)
                        .queryParam("limit", limit)
                        .build())
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public void closeMailboxSession() {
        restClient.post()
                .uri("/mailbox/session/close")
                .retrieve()
                .toBodilessEntity();
    }

    public Map<String, Object> extractLocalMailbox(String sourcePath, String afterDate, int maxMessages) {
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("source_path", sourcePath);
        if (afterDate != null && !afterDate.isBlank()) {
            payload.put("after_date", afterDate.trim());
        }
        payload.put("max_messages", maxMessages);
        return restClient.post()
                .uri("/mailbox/extract")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> testImap(Map<String, Object> payload) {
        return restClient.post()
                .uri("/imap/test")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> startImapSync(Map<String, Object> payload) {
        return restClient.post()
                .uri("/imap/sync")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> getImapProgress() {
        return restClient.get()
                .uri("/imap/progress")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> stopImapSync() {
        return restClient.post()
                .uri("/imap/stop")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }
}
