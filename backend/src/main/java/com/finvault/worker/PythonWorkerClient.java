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
        String token = properties != null && properties.workerToken() != null ? properties.workerToken().trim() : "";
        RestClient.Builder configured = builder.baseUrl(properties.workerUrl());
        if (!token.isEmpty()) {
            configured.defaultHeader("X-FinVault-Token", token);
        }
        this.restClient = configured.build();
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

    public Map<String, Object> getMailCraftStatus() {
        return restClient.get()
                .uri("/mailcraft/status")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> startMailCraftInstall(String target) {
        return restClient.post()
                .uri("/mailcraft/install")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("target", (target == null || target.isBlank()) ? "app" : target.trim()))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> getMailCraftInstallStatus() {
        return restClient.get()
                .uri("/mailcraft/install/status")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> openMailCraft() {
        return restClient.post()
                .uri("/mailcraft/open")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> sendSelfMail(Map<String, Object> payload) {
        return restClient.post()
                .uri("/mailcraft/send-self-mail")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> imapProviders() {
        return restClient.get()
                .uri("/imap/providers")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> detectImap(String email) {
        return restClient.get()
                .uri(uriBuilder -> uriBuilder.path("/imap/detect").queryParam("email", email).build())
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> testImap(String email, String password, String host, Integer port, String folder) {
        return testImapInternal(email, password, null, host, port, folder);
    }

    public Map<String, Object> testImapOAuth(String email, String oauthAccessToken, String host, Integer port, String folder) {
        return testImapInternal(email, "", oauthAccessToken, host, port, folder);
    }

    private Map<String, Object> testImapInternal(
            String email, String password, String oauthAccessToken, String host, Integer port, String folder
    ) {
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("email", email);
        if (oauthAccessToken != null && !oauthAccessToken.isBlank()) {
            payload.put("oauth_access_token", oauthAccessToken);
        } else {
            payload.put("password", password);
        }
        if (host != null && !host.isBlank()) payload.put("host", host.trim());
        if (port != null && port > 0) payload.put("port", port);
        payload.put("folder", (folder == null || folder.isBlank()) ? "INBOX" : folder.trim());
        return restClient.post()
                .uri("/imap/test")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> syncImapStream(
            String email,
            String password,
            String host,
            Integer port,
            String folder,
            String afterDate,
            long lastUid,
            Long expectedUidValidity,
            int maxMessages,
            boolean includeBodies
    ) {
        return syncImapStream(email, password, null, host, port, folder, afterDate, lastUid, expectedUidValidity, maxMessages, includeBodies);
    }

    public Map<String, Object> syncImapStream(
            String email,
            String password,
            String oauthAccessToken,
            String host,
            Integer port,
            String folder,
            String afterDate,
            long lastUid,
            Long expectedUidValidity,
            int maxMessages,
            boolean includeBodies
    ) {
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("email", email);
        if (oauthAccessToken != null && !oauthAccessToken.isBlank()) {
            payload.put("oauth_access_token", oauthAccessToken);
        } else {
            payload.put("password", password);
        }
        if (host != null && !host.isBlank()) payload.put("host", host.trim());
        if (port != null && port > 0) payload.put("port", port);
        payload.put("folder", (folder == null || folder.isBlank()) ? "INBOX" : folder.trim());
        if (afterDate != null && !afterDate.isBlank()) payload.put("after_date", afterDate.trim());
        payload.put("last_uid", Math.max(0L, lastUid));
        if (expectedUidValidity != null) payload.put("expected_uid_validity", expectedUidValidity);
        payload.put("max_messages", maxMessages <= 0 ? 500 : Math.min(maxMessages, 2000));
        payload.put("include_bodies", includeBodies);
        return restClient.post()
                .uri("/imap/stream-sync")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }
}
