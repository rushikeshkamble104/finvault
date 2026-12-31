package com.finvault.companion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.analytics.AnalyticsService;
import com.finvault.budget.BudgetInsightsService;
import com.finvault.gold.GoldService;
import com.finvault.holdings.HoldingRepository;
import com.finvault.transactions.TransactionBankSql;
import com.finvault.vault.VaultCryptoService;
import com.finvault.vault.VaultDiscoveryService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * End-to-end AES-256-GCM encrypted LAN Wi-Fi device sync service (`finvault-sync-v1`).
 * Works natively with Android and future iOS clients without requiring TLS certs or
 * weakening Android's network_security_config.xml cleartext HTTP block.
 *
 * Protocol:
 *  - Pairing: 6-digit single-use code (5 min TTL, max 5 failed attempts) -> PBKDF2-HMAC-SHA256
 *    (100,000 rounds) -> AES-256-GCM encrypted exchange issuing a 256-bit persistent device key.
 *  - Sync: Client authenticates with deviceId + AES-256-GCM encrypted timestamp (±5 min replay guard);
 *    server returns full encrypted snapshot (holdings, cards, transactions, gold, budget plans).
 */
@Service
public class LanDeviceSyncService {

    public static final String PROTOCOL_VERSION = "finvault-sync-v1";
    private static final int PBKDF2_ITERS = 100_000;
    private static final int MAX_FRAME_CHARS = 512 * 1024;
    private static final int MAX_PAIR_FAILS = 5;

    private static final Logger log = LoggerFactory.getLogger(LanDeviceSyncService.class);
    private final SecureRandom rng = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final AnalyticsService analyticsService;
    private final HoldingRepository holdingRepository;
    private final VaultDiscoveryService discoveryService;
    private final VaultCryptoService vaultCrypto;
    private final GoldService goldService;
    private final BudgetInsightsService budgetInsights;

    @Value("${finvault.sync.lan-enabled:true}")
    private boolean lanEnabled;

    @Value("${finvault.sync.lan-port:8086}")
    private int lanPort;

    private final AtomicReference<PairingSession> activePairing = new AtomicReference<>(null);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile ServerSocket serverSocket;
    private volatile boolean currentEnabled = true;
    private volatile int currentPort = 8086;
    private volatile String lastBindError = null;

    public LanDeviceSyncService(
            JdbcTemplate jdbc,
            ObjectMapper objectMapper,
            AnalyticsService analyticsService,
            HoldingRepository holdingRepository,
            VaultDiscoveryService discoveryService,
            VaultCryptoService vaultCrypto,
            GoldService goldService,
            BudgetInsightsService budgetInsights
    ) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.analyticsService = analyticsService;
        this.holdingRepository = holdingRepository;
        this.discoveryService = discoveryService;
        this.vaultCrypto = vaultCrypto;
        this.goldService = goldService;
        this.budgetInsights = budgetInsights;
    }

    private static final class PairingSession {
        final long userId;
        final String code;
        final byte[] salt;
        final byte[] pairKey;
        final Instant expiresAt;
        int failedAttempts = 0;

        PairingSession(long userId, String code, byte[] salt, byte[] pairKey, Instant expiresAt) {
            this.userId = userId;
            this.code = code;
            this.salt = salt;
            this.pairKey = pairKey;
            this.expiresAt = expiresAt;
        }

        boolean isExpired() {
            return Instant.now().isAfter(expiresAt);
        }
    }

    @PostConstruct
    public void start() {
        loadPersistedSettings();
        if (!currentEnabled || currentPort <= 0) {
            log.info("FinVault LAN sync is disabled in settings.");
            return;
        }
        startListener(currentPort);
    }

    private synchronized void startListener(int port) {
        stopListener();
        if (port <= 0) return;
        running.set(true);
        currentPort = port;
        Thread.ofVirtual().name("finvault-lan-sync").start(() -> {
            try (ServerSocket ss = new ServerSocket(port, 16, InetAddress.getByName("0.0.0.0"))) {
                serverSocket = ss;
                lastBindError = null;
                log.info("FinVault encrypted LAN sync listening on 0.0.0.0:{} ({})", port, PROTOCOL_VERSION);
                while (running.get() && serverSocket == ss) {
                    Socket client = ss.accept();
                    Thread.ofVirtual().name("finvault-lan-client").start(() -> handleClient(client));
                }
            } catch (Exception ex) {
                if (running.get()) {
                    lastBindError = "Port " + port + " is busy or unavailable (" + ex.getMessage() + ").";
                    log.warn("LAN sync listener stopped on port {}: {}", port, ex.getMessage());
                }
            }
        });
    }

    private synchronized void stopListener() {
        running.set(false);
        activePairing.set(null);
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (Exception ignored) {}
        }
    }

    @PreDestroy
    public void stop() {
        stopListener();
    }

    private void loadPersistedSettings() {
        currentEnabled = lanEnabled;
        currentPort = lanPort > 0 ? lanPort : 8086;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT setting_key, setting_value FROM app_settings WHERE setting_key IN ('mobile_sync_enabled','mobile_sync_port')"
            );
            for (Map<String, Object> r : rows) {
                String k = String.valueOf(r.get("setting_key"));
                String v = String.valueOf(r.get("setting_value"));
                if ("mobile_sync_enabled".equals(k)) currentEnabled = Boolean.parseBoolean(v);
                if ("mobile_sync_port".equals(k)) {
                    int parsed = Integer.parseInt(v);
                    if (parsed >= 1024 && parsed <= 65535) currentPort = parsed;
                }
            }
        } catch (Exception ex) {
            log.debug("Using default mobile sync settings: {}", ex.getMessage());
        }
    }

    private void saveSetting(String key, String value) {
        jdbc.update(
                """
                INSERT INTO app_settings (setting_key, setting_value, updated_at)
                VALUES (?, ?, NOW())
                ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value, updated_at = NOW()
                """,
                key, value
        );
    }

    public synchronized Map<String, Object> getSettings() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", currentEnabled);
        out.put("lanPort", currentPort);
        out.put("lanIp", detectLanIp());
        out.put("running", running.get() && serverSocket != null && !serverSocket.isClosed());
        out.put("protocol", PROTOCOL_VERSION);
        if (lastBindError != null) out.put("bindError", lastBindError);
        return out;
    }

    public synchronized Map<String, Object> updateSettings(Boolean enabled, Integer port) {
        boolean nextEnabled = enabled != null ? enabled : currentEnabled;
        int nextPort = port != null ? port : currentPort;
        if (nextPort < 1024 || nextPort > 65535) {
            throw new IllegalArgumentException("Wi-Fi sync port must be between 1024 and 65535.");
        }
        boolean portChanged = nextPort != currentPort;
        currentEnabled = nextEnabled;
        currentPort = nextPort;

        saveSetting("mobile_sync_enabled", Boolean.toString(currentEnabled));
        saveSetting("mobile_sync_port", Integer.toString(currentPort));

        if (!currentEnabled) {
            stopListener();
            log.info("FinVault Wi-Fi sync disabled and port closed.");
        } else if (!running.get() || serverSocket == null || serverSocket.isClosed() || portChanged) {
            startListener(currentPort);
        }
        return getSettings();
    }

    public boolean isEnabled() {
        return currentEnabled;
    }

    public Map<String, Object> createPairingSession(long userId) {
        if (!currentEnabled) {
            throw new IllegalStateException("Mobile Sync is disabled. Turn it on in Settings first.");
        }
        int codeNum = rng.nextInt(1_000_000);
        String code = String.format(Locale.ROOT, "%06d", codeNum);
        byte[] salt = new byte[16];
        rng.nextBytes(salt);
        byte[] pairKey = derivePairKey(code, salt);
        Instant expiresAt = Instant.now().plusSeconds(300);
        activePairing.set(new PairingSession(userId, code, salt, pairKey, expiresAt));
        try {
            jdbc.update(
                    """
                    INSERT INTO lan_pairing_sessions (id, user_id, salt_b64, pair_key_b64, expires_at, failed_attempts, created_at)
                    VALUES (1, ?, ?, ?, ?, 0, NOW())
                    ON CONFLICT (id) DO UPDATE SET
                        user_id = EXCLUDED.user_id,
                        salt_b64 = EXCLUDED.salt_b64,
                        pair_key_b64 = EXCLUDED.pair_key_b64,
                        expires_at = EXCLUDED.expires_at,
                        failed_attempts = 0,
                        created_at = NOW()
                    """,
                    userId,
                    Base64.getEncoder().encodeToString(salt),
                    Base64.getEncoder().encodeToString(pairKey),
                    java.sql.Timestamp.from(expiresAt)
            );
        } catch (Exception ex) {
            log.warn("Could not persist LAN pairing session: {}", ex.getMessage());
        }

        Map<String, Object> account = loadAccountMeta(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("protocol", PROTOCOL_VERSION);
        out.put("pairingCode", code);
        out.put("lanIp", detectLanIp());
        out.put("syncPort", currentPort);
        out.put("expiresAt", expiresAt.toString());
        out.put("expiresInSeconds", 300);
        out.put("username", account.getOrDefault("username", ""));
        out.put("email", account.getOrDefault("email", ""));
        out.put("displayName", account.getOrDefault("displayName", ""));
        out.put("lanEnabled", currentEnabled);
        return out;
    }

    public List<Map<String, Object>> listPairedDevices(long userId) {
        return jdbc.queryForList(
                """
                SELECT id, device_id, device_name, platform, paired_at, last_synced_at
                FROM paired_sync_devices
                WHERE user_id = ? AND revoked_at IS NULL
                ORDER BY paired_at DESC
                """,
                userId
        );
    }

    public boolean revokeDevice(long userId, long id) {
        return jdbc.update(
                "UPDATE paired_sync_devices SET revoked_at = NOW() WHERE id = ? AND user_id = ? AND revoked_at IS NULL",
                id, userId
        ) > 0;
    }

    public Map<String, Object> buildUserSnapshot(Long userId) {
        return buildUserSnapshot(userId, false);
    }

    public Map<String, Object> buildUserSnapshot(Long userId, boolean includeSecuritySync) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("protocol", PROTOCOL_VERSION);
        out.put("syncedAt", Instant.now().toString());
        if (userId != null) {
            out.put("account", loadAccountMeta(userId));
        }
        out.put("portfolio", analyticsService.getPortfolioSummary(userId));
        out.put("trends", analyticsService.getTrendsOverview(userId, null, null, null, null, null));
        out.put("holdings", userId != null
                ? holdingRepository.findByUserIdOrderByAssetTypeAscCurrentValueDesc(userId)
                : holdingRepository.findAllByOrderByAssetTypeAscCurrentValueDesc());
        out.put("cards", discoveryService.discoverCreditCards(userId));
        out.put("transactions", jdbc.queryForList(
                "SELECT t.id, t.txn_date, t.merchant, t.description, t.amount, t.txn_type, t.category, t.category_status, t.source, "
                        + TransactionBankSql.EFFECTIVE_BANK_EXPR + " AS bank_name, "
                        + TransactionBankSql.IS_CREDIT_CARD_EXPR + " AS is_credit_card, "
                        + TransactionBankSql.SOURCE_LABEL_EXPR + " AS source_label "
                        + "FROM transactions t "
                        + TransactionBankSql.JOINS_SQL
                        + " WHERE (?::BIGINT IS NULL OR t.user_id = ?) "
                        + "ORDER BY t.txn_date DESC, t.id DESC "
                        + "LIMIT 5000",
                userId, userId
        ));
        if (userId != null) {
            try {
                out.put("goldHoldings", goldService.getUserGoldHoldings(userId));
                out.put("goldSummary", goldService.getFinVaultSummary(userId));
            } catch (Exception ex) {
                log.warn("Gold snapshot skipped: {}", ex.getMessage());
                out.put("goldHoldings", List.of());
            }
            try {
                out.put("budgetPlans", jdbc.queryForList(
                        """
                        SELECT month_key, monthly_income, needs_pct, wants_pct, investments_pct,
                               COALESCE(needs_amount, 0) AS needs_target,
                               COALESCE(wants_amount, 0) AS wants_target,
                               COALESCE(investments_amount, 0) AS investments_target,
                               needs_spent, wants_spent, investments_spent,
                               COALESCE(cash_balance, 0) AS cash_balance,
                               source, updated_at
                        FROM budget_plans
                        WHERE user_id = ?
                        ORDER BY month_key DESC
                        """,
                        userId
                ));
            } catch (Exception ex) {
                log.warn("Budget snapshot skipped: {}", ex.getMessage());
                out.put("budgetPlans", List.of());
            }
            try {
                List<Map<String, Object>> piRows = jdbc.queryForList(
                        """
                        SELECT status, summary_text, suggestions_json, anomalies_json, analyzed_at
                        FROM portfolio_ai_insights
                        WHERE user_id = ?
                        ORDER BY updated_at DESC
                        LIMIT 1
                        """,
                        userId
                );
                if (!piRows.isEmpty()) {
                    out.put("portfolioInsights", piRows.get(0));
                }
            } catch (Exception ex) {
                log.debug("Portfolio insights skipped: {}", ex.getMessage());
            }
            try {
                String latestMonth = jdbc.queryForObject(
                        "SELECT COALESCE((SELECT month_key FROM budget_plans WHERE user_id = ? ORDER BY month_key DESC LIMIT 1), TO_CHAR(CURRENT_DATE, 'YYYY-MM'))",
                        String.class, userId
                );
                Map<String, Object> bi = budgetInsights.computeDeepInsights(userId, latestMonth);
                if (bi != null && !bi.isEmpty()) {
                    out.put("budgetInsights", bi);
                }
            } catch (Exception ex) {
                log.debug("Budget insights skipped: {}", ex.getMessage());
            }
            // Only over the encrypted finvault-sync-v1 Wi-Fi channel: include zero-plaintext
            // fvault-v1 encrypted bundle (master passphrase verifier + encrypted secrets)
            // and PBKDF2-hashed Quick PIN verifier (never plaintext!).
            if (includeSecuritySync) {
                try {
                    if (vaultCrypto != null && vaultCrypto.isInitialized(userId)) {
                        out.put("vaultBundle", vaultCrypto.exportEncryptedBundle(userId));
                    }
                } catch (Exception ex) {
                    log.debug("Vault bundle skipped in Wi-Fi sync: {}", ex.getMessage());
                }
                try {
                    List<Map<String, Object>> pinRows = jdbc.queryForList(
                            "SELECT pin_hash, pin_salt_b64, pin_iterations FROM app_users WHERE id = ? AND pin_hash IS NOT NULL AND pin_hash <> ''",
                            userId
                    );
                    if (!pinRows.isEmpty()) {
                        Map<String, Object> pr = pinRows.get(0);
                        Map<String, Object> verifier = new LinkedHashMap<>();
                        verifier.put("hashB64", pr.get("pin_hash"));
                        verifier.put("saltB64", pr.get("pin_salt_b64"));
                        verifier.put("iterations", pr.get("pin_iterations"));
                        out.put("pinVerifier", verifier);
                    }
                } catch (Exception ex) {
                    log.debug("PIN verifier skipped in Wi-Fi sync: {}", ex.getMessage());
                }
            }
        }
        return out;
    }

    public String detectLanIp() {
        try {
            String fallback = null;
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback() || iface.isVirtual()) continue;
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                    if (addr.isSiteLocalAddress()) {
                        String host = addr.getHostAddress();
                        if ("en0".equalsIgnoreCase(iface.getName())) return host;
                        if (fallback == null) fallback = host;
                    }
                }
            }
            return fallback != null ? fallback : "127.0.0.1";
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

    public int getLanPort() {
        return currentPort;
    }

    private void handleClient(Socket socket) {
        try (socket;
             BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))) {
            socket.setSoTimeout(15_000);
            String line = readBoundedLine(in);
            if (line == null || line.isBlank()) return;
            JsonNode req = objectMapper.readTree(line);
            String cmd = req.path("cmd").asText("").toUpperCase(Locale.ROOT);

            Map<String, Object> reply = switch (cmd) {
                case "PAIR_HELLO" -> handlePairHello();
                case "PAIR_FINISH" -> handlePairFinish(req);
                case "SYNC" -> handleSync(req);
                case "UNPAIR" -> handleUnpair(req);
                default -> Map.of("ok", false, "error", "Unsupported command.");
            };

            out.write(objectMapper.writeValueAsString(reply));
            out.write('\n');
            out.flush();
        } catch (Exception ex) {
            log.debug("LAN sync client error: {}", ex.getMessage());
        }
    }

    private PairingSession loadActivePairingSession() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT user_id, salt_b64, pair_key_b64, expires_at, failed_attempts FROM lan_pairing_sessions WHERE id = 1"
            );
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                Instant expiresAt = r.get("expires_at") instanceof java.sql.Timestamp ts
                        ? ts.toInstant() : Instant.EPOCH;
                if (Instant.now().isAfter(expiresAt)) {
                    clearPairingSession();
                    return null;
                }
                long uid = ((Number) r.get("user_id")).longValue();
                byte[] salt = Base64.getDecoder().decode(String.valueOf(r.get("salt_b64")));
                byte[] key = Base64.getDecoder().decode(String.valueOf(r.get("pair_key_b64")));
                PairingSession ps = new PairingSession(uid, "", salt, key, expiresAt);
                ps.failedAttempts = r.get("failed_attempts") instanceof Number n ? n.intValue() : 0;
                return ps;
            }
        } catch (Exception ex) {
            log.debug("Falling back to in-memory pairing session: {}", ex.getMessage());
        }
        PairingSession mem = activePairing.get();
        if (mem == null || mem.isExpired()) {
            activePairing.set(null);
            return null;
        }
        return mem;
    }

    private void clearPairingSession() {
        activePairing.set(null);
        try {
            jdbc.update("DELETE FROM lan_pairing_sessions WHERE id = 1");
        } catch (Exception ignored) {
        }
    }

    private Map<String, Object> handlePairHello() {
        PairingSession session = loadActivePairingSession();
        if (session == null || session.isExpired()) {
            clearPairingSession();
            return Map.of("ok", false, "error", "No active pairing code. Generate a 6-digit code in FinVault Settings.");
        }
        long ttl = Math.max(0, session.expiresAt.getEpochSecond() - Instant.now().getEpochSecond());
        return Map.of(
                "ok", true,
                "protocol", PROTOCOL_VERSION,
                "saltB64", Base64.getEncoder().encodeToString(session.salt),
                "iterations", PBKDF2_ITERS,
                "expiresInSeconds", ttl
        );
    }

    private Map<String, Object> handlePairFinish(JsonNode req) {
        PairingSession session = loadActivePairingSession();
        if (session == null || session.isExpired()) {
            clearPairingSession();
            return Map.of("ok", false, "error", "Pairing code expired. Generate a new code in FinVault Settings.");
        }
        try {
            byte[] iv = Base64.getDecoder().decode(req.path("ivB64").asText(""));
            byte[] ct = Base64.getDecoder().decode(req.path("ctB64").asText(""));
            String decrypted = aesGcmDecrypt(session.pairKey, iv, ct);
            JsonNode payload = objectMapper.readTree(decrypted);
            String deviceName = sanitizeLabel(payload.path("deviceName").asText("Mobile Device"));
            String platform = sanitizePlatform(payload.path("platform").asText("ANDROID"));

            // Single-use: burn persisted + in-memory code immediately after valid decryption
            clearPairingSession();

            String deviceId = UUID.randomUUID().toString();
            byte[] deviceKey = new byte[32];
            rng.nextBytes(deviceKey);
            String deviceKeyB64 = Base64.getEncoder().encodeToString(deviceKey);
            jdbc.update(
                    """
                    INSERT INTO paired_sync_devices (user_id, device_id, device_name, platform, sync_key_b64, last_synced_at)
                    VALUES (?, ?, ?, ?, ?, NOW())
                    """,
                    session.userId, deviceId, deviceName, platform, deviceKeyB64
            );

            Map<String, Object> responseBody = new LinkedHashMap<>();
            responseBody.put("deviceId", deviceId);
            responseBody.put("deviceKeyB64", deviceKeyB64);
            responseBody.put("account", loadAccountMeta(session.userId));
            responseBody.put("snapshot", buildUserSnapshot(session.userId, true));

            String plainResp = objectMapper.writeValueAsString(responseBody);
            byte[][] enc = aesGcmEncrypt(session.pairKey, plainResp.getBytes(StandardCharsets.UTF_8));
            return Map.of(
                    "ok", true,
                    "protocol", PROTOCOL_VERSION,
                    "ivB64", Base64.getEncoder().encodeToString(enc[0]),
                    "ctB64", Base64.getEncoder().encodeToString(enc[1])
            );
        } catch (Exception ex) {
            try {
                Integer fails = jdbc.queryForObject(
                        "UPDATE lan_pairing_sessions SET failed_attempts = failed_attempts + 1 WHERE id = 1 RETURNING failed_attempts",
                        Integer.class
                );
                if (fails != null && fails >= MAX_PAIR_FAILS) {
                    clearPairingSession();
                    return Map.of("ok", false, "error", "Too many wrong pairing attempts. Generate a new code.");
                }
            } catch (Exception ignored) {
                synchronized (session) {
                    session.failedAttempts++;
                    if (session.failedAttempts >= MAX_PAIR_FAILS) {
                        clearPairingSession();
                        return Map.of("ok", false, "error", "Too many wrong pairing attempts. Generate a new code.");
                    }
                }
            }
            return Map.of("ok", false, "error", "Invalid 6-digit pairing code.");
        }
    }

    private Map<String, Object> handleSync(JsonNode req) {
        String deviceId = req.path("deviceId").asText("").trim();
        if (deviceId.isEmpty()) return Map.of("ok", false, "error", "Missing deviceId.");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, user_id, sync_key_b64 FROM paired_sync_devices WHERE device_id = ? AND revoked_at IS NULL",
                deviceId
        );
        if (rows.isEmpty()) return Map.of("ok", false, "error", "Device not paired or revoked. Re-pair with a 6-digit code.");
        Map<String, Object> row = rows.get(0);
        long userId = ((Number) row.get("user_id")).longValue();
        byte[] deviceKey = Base64.getDecoder().decode(String.valueOf(row.get("sync_key_b64")));

        try {
            byte[] iv = Base64.getDecoder().decode(req.path("ivB64").asText(""));
            byte[] ct = Base64.getDecoder().decode(req.path("ctB64").asText(""));
            JsonNode inner = objectMapper.readTree(aesGcmDecrypt(deviceKey, iv, ct));
            long ts = inner.path("ts").asLong(0L);
            if (Math.abs(System.currentTimeMillis() - ts) > 300_000L) {
                return Map.of("ok", false, "error", "Clock skew exceeds 5 minutes.");
            }
            jdbc.update("UPDATE paired_sync_devices SET last_synced_at = NOW() WHERE id = ?", row.get("id"));
            String plainSnap = objectMapper.writeValueAsString(buildUserSnapshot(userId, true));
            byte[][] enc = aesGcmEncrypt(deviceKey, plainSnap.getBytes(StandardCharsets.UTF_8));
            return Map.of(
                    "ok", true,
                    "protocol", PROTOCOL_VERSION,
                    "ivB64", Base64.getEncoder().encodeToString(enc[0]),
                    "ctB64", Base64.getEncoder().encodeToString(enc[1])
            );
        } catch (Exception ex) {
            return Map.of("ok", false, "error", "Encrypted sync authentication failed.");
        }
    }

    private Map<String, Object> handleUnpair(JsonNode req) {
        String deviceId = req.path("deviceId").asText("").trim();
        if (deviceId.isEmpty()) return Map.of("ok", false, "error", "Missing deviceId.");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, sync_key_b64 FROM paired_sync_devices WHERE device_id = ? AND revoked_at IS NULL",
                deviceId
        );
        if (rows.isEmpty()) return Map.of("ok", true, "unpaired", true);
        Map<String, Object> row = rows.get(0);
        byte[] deviceKey = Base64.getDecoder().decode(String.valueOf(row.get("sync_key_b64")));
        try {
            byte[] iv = Base64.getDecoder().decode(req.path("ivB64").asText(""));
            byte[] ct = Base64.getDecoder().decode(req.path("ctB64").asText(""));
            JsonNode inner = objectMapper.readTree(aesGcmDecrypt(deviceKey, iv, ct));
            long ts = inner.path("ts").asLong(0L);
            if (Math.abs(System.currentTimeMillis() - ts) > 300_000L) {
                return Map.of("ok", false, "error", "Clock skew exceeds 5 minutes.");
            }
            jdbc.update("UPDATE paired_sync_devices SET revoked_at = NOW() WHERE id = ?", row.get("id"));
            return Map.of("ok", true, "unpaired", true);
        } catch (Exception ex) {
            return Map.of("ok", false, "error", "Encrypted disconnect authentication failed.");
        }
    }

    private Map<String, Object> loadAccountMeta(long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, email, username, display_name, (pin_hash IS NOT NULL AND pin_hash <> '') AS has_pin FROM app_users WHERE id = ?",
                userId
        );
        if (rows.isEmpty()) return Map.of();
        Map<String, Object> r = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.get("id"));
        out.put("email", r.get("email"));
        out.put("username", r.get("username"));
        out.put("displayName", r.get("display_name"));
        out.put("hasPin", Boolean.TRUE.equals(r.get("has_pin")));
        return out;
    }

    private byte[] derivePairKey(String code, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(code.toCharArray(), salt, PBKDF2_ITERS, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("Key derivation failed", e);
        }
    }

    private byte[][] aesGcmEncrypt(byte[] key, byte[] plaintext) throws Exception {
        byte[] iv = new byte[12];
        rng.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return new byte[][]{iv, cipher.doFinal(plaintext)};
    }

    private String aesGcmDecrypt(byte[] key, byte[] iv, byte[] ciphertext) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    private String readBoundedLine(BufferedReader reader) throws Exception {
        StringBuilder sb = new StringBuilder();
        int ch;
        while ((ch = reader.read()) != -1) {
            if (ch == '\n') break;
            if (ch != '\r') {
                sb.append((char) ch);
                if (sb.length() > MAX_FRAME_CHARS) throw new IllegalArgumentException("Frame too large");
            }
        }
        return sb.length() == 0 && ch == -1 ? null : sb.toString();
    }

    private String sanitizeLabel(String s) {
        String c = s == null ? "" : s.trim().replaceAll("[^A-Za-z0-9 ._()-]", "");
        return c.isEmpty() ? "Mobile Device" : (c.length() > 64 ? c.substring(0, 64) : c);
    }

    private String sanitizePlatform(String s) {
        String u = s == null ? "ANDROID" : s.trim().toUpperCase(Locale.ROOT);
        return Set.of("ANDROID", "IOS", "DESKTOP").contains(u) ? u : "ANDROID";
    }
}
