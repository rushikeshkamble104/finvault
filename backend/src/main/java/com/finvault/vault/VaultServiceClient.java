package com.finvault.vault;

import com.finvault.config.AppProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

@Component
public class VaultServiceClient {

    private final RestClient restClient;
    private final boolean enabled;

    @Autowired
    public VaultServiceClient(RestClient.Builder builder, AppProperties properties) {
        String url = properties != null ? properties.vaultServiceUrl() : null;
        String token = properties != null && properties.vaultToken() != null ? properties.vaultToken().trim() : "";
        this.enabled = url != null && !url.isBlank();
        if (this.enabled) {
            RestClient.Builder configured = builder.baseUrl(url);
            if (!token.isEmpty()) {
                configured.defaultHeader("X-FinVault-Token", token);
            }
            this.restClient = configured.build();
        } else {
            this.restClient = null;
        }
    }

    public boolean isAvailable() {
        if (!enabled || restClient == null) return false;
        try {
            restClient.get().uri("/health").retrieve().toBodilessEntity();
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    public Map<String, Object> status() {
        return restClient.get()
                .uri("/api/vault/status")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> init(String passphrase) {
        return restClient.post()
                .uri("/api/vault/init")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("passphrase", passphrase))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public boolean unlock(String passphrase) {
        Map<String, Object> res = restClient.post()
                .uri("/api/vault/unlock")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("passphrase", passphrase))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return res != null && Boolean.TRUE.equals(res.get("unlocked"));
    }

    public void lock() {
        restClient.post().uri("/api/vault/lock").retrieve().toBodilessEntity();
    }

    public void wipe() {
        restClient.post().uri("/api/vault/wipe").retrieve().toBodilessEntity();
    }

    public Map<String, Object> encrypt(String plaintext) {
        return restClient.post()
                .uri("/api/vault/crypto/encrypt")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("plaintext", plaintext))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public String decrypt(String cipherB64, String ivB64) {
        Map<String, Object> res = restClient.post()
                .uri("/api/vault/crypto/decrypt")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("cipherB64", cipherB64, "ivB64", ivB64))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
        return res != null && res.get("plaintext") != null ? res.get("plaintext").toString() : "";
    }

    public Map<String, Object> readiness() {
        return restClient.get()
                .uri("/api/vault/readiness")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public List<Map<String, Object>> listSecrets() {
        return restClient.get()
                .uri("/api/vault/secrets")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public List<Map<String, Object>> listDecryptedAll() {
        return restClient.get()
                .uri("/api/vault/secrets/decrypted")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> upsertSecret(String label, String bankName, String productName, String secretJson) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("label", label);
        body.put("bankName", bankName);
        body.put("productName", productName);
        body.put("secretJson", secretJson);
        return restClient.post()
                .uri("/api/vault/secrets")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> revealSecret(Long id) {
        return restClient.get()
                .uri("/api/vault/secrets/{id}/reveal", id)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public void deleteSecret(Long id) {
        restClient.delete().uri("/api/vault/secrets/{id}", id).retrieve().toBodilessEntity();
    }

    public Map<String, Object> mergeSecret(String label, String bankName, String productName, Map<String, Object> patch) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("label", label);
        body.put("bankName", bankName);
        body.put("productName", productName);
        body.put("patch", patch);
        return restClient.post()
                .uri("/api/vault/secrets/merge")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> syncDocuments(List<Map<String, Object>> documents) {
        return restClient.post()
                .uri("/api/vault/documents/sync")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("documents", documents))
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public List<Map<String, Object>> listVaultDocuments(String status, int limit) {
        String qs = status != null && !status.isBlank()
                ? "?status=" + status + "&limit=" + limit
                : "?limit=" + limit;
        return restClient.get()
                .uri("/api/vault/documents" + qs)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> vaultDocumentsSummary() {
        return restClient.get()
                .uri("/api/vault/documents/summary")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public void updateVaultDocumentStatus(Long externalDocId, String status, String filePathUnlocked) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("status", status);
        body.put("filePathUnlocked", filePathUnlocked);
        restClient.put()
                .uri("/api/vault/documents/{id}", externalDocId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity();
    }

    public Map<String, Object> exportEncryptedBundle() {
        return restClient.get()
                .uri("/api/vault/export")
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }

    public Map<String, Object> migrateFromLegacy(Map<String, Object> payload) {
        return restClient.post()
                .uri("/api/vault/migrate-from-legacy")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .body(new ParameterizedTypeReference<>() {});
    }
}
