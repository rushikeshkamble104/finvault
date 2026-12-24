package com.finvault.health;

import com.finvault.config.AppProperties;
import com.finvault.security.AuthFilter;
import com.finvault.vault.VaultCryptoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/health")
public class SystemHealthController {

    private final JdbcTemplate jdbc;
    private final RestClient restClient;
    private final AppProperties properties;
    private final VaultCryptoService vaultCrypto;

    public SystemHealthController(
            JdbcTemplate jdbc,
            RestClient.Builder restClientBuilder,
            AppProperties properties,
            VaultCryptoService vaultCrypto
    ) {
        this.jdbc = jdbc;
        this.restClient = restClientBuilder.build();
        this.properties = properties;
        this.vaultCrypto = vaultCrypto;
    }

    @GetMapping
    public Map<String, Object> systemHealth(HttpServletRequest req) {
        if (req.getAttribute(AuthFilter.PRINCIPAL_ATTR) == null) {
            // Never expose internal paths, service URLs, or Vault state before sign-in
            return Map.of("status", "UP");
        }
        Map<String, Object> components = new LinkedHashMap<>();
        components.put("postgres", checkPostgres());
        components.put("worker", checkHttp(properties.workerUrl() + "/health"));
        if (properties.vaultServiceUrl() != null && !properties.vaultServiceUrl().isBlank()) {
            components.put("vaultService", checkHttp(properties.vaultServiceUrl() + "/health"));
        }
        components.put("ollama", checkHttp(properties.ollamaUrl() + "/api/tags"));
        components.put("vault", Map.of(
                "initialized", vaultCrypto.isInitialized(),
                "unlocked", vaultCrypto.isUnlocked()
        ));

        return Map.of(
                "status", "UP",
                "service", "finvault-backend",
                "storageRoot", properties.storageRoot(),
                "ollamaModel", properties.ollamaModel(),
                "components", components
        );
    }

    private Map<String, Object> checkPostgres() {
        try {
            Integer one = jdbc.queryForObject("SELECT 1", Integer.class);
            return Map.of("status", one != null && one == 1 ? "UP" : "DOWN");
        } catch (Exception ex) {
            return Map.of("status", "DOWN", "error", ex.getMessage());
        }
    }

    private Map<String, Object> checkHttp(String url) {
        try {
            restClient.get().uri(url).retrieve().toBodilessEntity();
            return Map.of("status", "UP", "url", url);
        } catch (Exception ex) {
            return Map.of("status", "DOWN", "url", url, "error", ex.getClass().getSimpleName());
        }
    }
}
