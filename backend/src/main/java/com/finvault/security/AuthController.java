package com.finvault.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finvault.config.AppProperties;
import com.finvault.storage.VaultStorageService;
import com.finvault.vault.VaultCryptoService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api")
public class AuthController {

    private final AuthService authService;
    private final SecurityAuditService audit;
    private final VaultCryptoService vaultCrypto;
    private final VaultStorageService storageService;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;
    private final boolean secureCookieConfig;

    public AuthController(
            AuthService authService,
            SecurityAuditService audit,
            VaultCryptoService vaultCrypto,
            VaultStorageService storageService,
            ObjectMapper objectMapper,
            AppProperties properties,
            @Value("${finvault.security.secure-cookie:false}") boolean secureCookieConfig
    ) {
        this.authService = authService;
        this.audit = audit;
        this.vaultCrypto = vaultCrypto;
        this.storageService = storageService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.secureCookieConfig = secureCookieConfig;
    }

    public static Optional<Long> extractUserId(HttpServletRequest req) {
        Object attr = req.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        if (attr instanceof AuthService.SessionPrincipal p) {
            return Optional.ofNullable(p.userId());
        }
        return Optional.empty();
    }

    @GetMapping("/auth/status")
    public Map<String, Object> status(HttpServletRequest req) {
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) req.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        Map<String, Object> st = authService.toAuthStatus(principal, authService.hasAnyAccount());
        st.put("authRequired", properties.isAuthRequired());
        st.put("allowSignup", properties.isAllowSignup());
        return st;
    }

    @PostMapping({"/auth/register", "/auth/signup"})
    public ResponseEntity<?> register(
            @RequestBody RegisterRequest req,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        if (!properties.isAllowSignup()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "New registration is disabled."));
        }
        try {
            String id = (req.email() != null && !req.email().isBlank()) ? req.email() : req.username();
            AuthService.AuthResult res = authService.registerOwner(
                    id,
                    req.displayName(),
                    req.password(),
                    req.pin(),
                    req.preferredMailSource(),
                    req.clientMode(),
                    req.wrappedKey(),
                    req.kdfParams()
            );
            setSessionCookie(httpReq, httpResp, res.accessToken());
            return ResponseEntity.status(HttpStatus.CREATED).body(authPayload(res));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/auth/login")
    public ResponseEntity<?> login(
            @RequestBody LoginRequest req,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        try {
            String identifier = (req.email() != null && !req.email().isBlank()) ? req.email() : req.username();
            AuthService.AuthResult res = authService.loginWithPassword(identifier, req.password(), req.clientMode());
            setSessionCookie(httpReq, httpResp, res.accessToken());
            return ResponseEntity.ok(authPayload(res));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/auth/pin-login")
    public ResponseEntity<?> pinLogin(
            @RequestBody PinLoginRequest req,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        try {
            String identifier = (req.email() != null && !req.email().isBlank()) ? req.email() : req.username();
            AuthService.AuthResult res = authService.loginWithPin(identifier, req.pin(), "APP");
            setSessionCookie(httpReq, httpResp, res.accessToken());
            return ResponseEntity.ok(authPayload(res));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            int status = e.getMessage() != null && e.getMessage().startsWith("PIN locked")
                    ? HttpStatus.TOO_MANY_REQUESTS.value()
                    : HttpStatus.BAD_REQUEST.value();
            return ResponseEntity.status(status).body(Map.of("error", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/auth/pin-unlock")
    public ResponseEntity<?> pinUnlock(@RequestBody PinLoginRequest req, HttpServletRequest httpReq) {
        Long userId = extractUserId(httpReq).orElse(null);
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
        }
        try {
            boolean ok = authService.verifyPinForUser(userId, req.pin());
            return ResponseEntity.ok(Map.of("unlocked", ok));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            int status = e.getMessage() != null && e.getMessage().startsWith("PIN locked")
                    ? HttpStatus.TOO_MANY_REQUESTS.value()
                    : HttpStatus.BAD_REQUEST.value();
            return ResponseEntity.status(status).body(Map.of("error", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/auth/refresh")
    public ResponseEntity<?> refresh(
            @RequestBody Map<String, String> body,
            @RequestHeader(value = "X-Client-Type", required = false) String clientType,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        try {
            AuthService.AuthResult res = authService.refreshSession(body.get("refreshToken"), clientType);
            setSessionCookie(httpReq, httpResp, res.accessToken());
            return ResponseEntity.ok(authPayload(res));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    private Map<String, Object> authPayload(AuthService.AuthResult res) {
        Map<String, Object> out = authService.toAuthStatus(res.principal(), true);
        out.put("accessToken", res.accessToken());
        out.put("refreshToken", res.refreshToken());
        out.put("user", Map.of(
                "id", res.principal().userId(),
                "username", res.principal().username(),
                "displayName", res.principal().displayName(),
                "role", "USER",
                "hasPin", res.principal().hasPin(),
                "retentionMode", authService.getRetentionMode(res.principal().userId()),
                "vaultInitialized", false
        ));
        return out;
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<?> logout(HttpServletRequest httpReq, HttpServletResponse httpResp) {
        AuthFilter.extractRawToken(httpReq).ifPresent(authService::revokeAccessToken);
        ResponseCookie clear = ResponseCookie.from(AuthFilter.SESSION_COOKIE, "")
                .httpOnly(true)
                .sameSite("Strict")
                .path("/")
                .maxAge(0)
                .build();
        httpResp.addHeader(HttpHeaders.SET_COOKIE, clear.toString());
        return ResponseEntity.ok(Map.of("authenticated", false));
    }

    @PostMapping("/security/pin")
    public ResponseEntity<?> updatePin(@RequestBody UpdatePinRequest req, HttpServletRequest httpReq) {
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
        }
        try {
            authService.updatePin(principal.userId(), req.currentPassword(), req.pin());
            return ResponseEntity.ok(Map.of("hasPin", req.pin() != null && !req.pin().isBlank()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/security/change-password")
    public ResponseEntity<?> changePassword(@RequestBody ChangePasswordRequest req, HttpServletRequest httpReq, HttpServletResponse httpResp) {
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
        }
        try {
            authService.changePassword(principal.userId(), req.currentPassword(), req.newPassword());
            clearCookie(httpResp);
            return ResponseEntity.ok(Map.of("updated", true));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/security/lockdown")
    public ResponseEntity<?> lockdown(HttpServletRequest httpReq, HttpServletResponse httpResp) {
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        vaultCrypto.lockVault(principal != null ? principal.userId() : null);
        authService.emergencyLockdown(principal != null ? principal.userId() : null, principal != null ? principal.email() : "user");
        clearCookie(httpResp);
        return ResponseEntity.ok(Map.of("lockedDown", true));
    }

    @PostMapping("/security/delete-account")
    public ResponseEntity<?> deleteAccount(
            @RequestBody DeleteAccountRequest req,
            HttpServletRequest httpReq,
            HttpServletResponse httpResp
    ) {
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in required."));
        }
        try {
            AuthService.DeleteAccountResult res = authService.deleteAccount(
                    principal.userId(),
                    req.currentPassword(),
                    req.confirmation()
            );
            int filesRemoved;
            boolean vaultWiped;
            if (res.isLastUser()) {
                vaultWiped = vaultCrypto.wipeVault();
                filesRemoved = wipeStorageRootContents();
            } else {
                vaultWiped = vaultCrypto.wipeVaultForUser(principal.userId());
                filesRemoved = deleteFilesInsideRoot(res.filePathsToDelete());
            }
            clearCookie(httpResp);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("deleted", true);
            body.put("isLastUser", res.isLastUser());
            body.put("filesRemoved", filesRemoved);
            body.put("vaultWiped", vaultWiped);
            return ResponseEntity.ok(body);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", e.getMessage()));
        }
    }

    private int wipeStorageRootContents() {
        int removed = 0;
        try {
            Path root = storageService.getRootPath().toRealPath();
            List<Path> toDelete;
            try (var walk = Files.walk(root)) {
                toDelete = walk
                        .filter(p -> !p.equals(root))
                        .sorted(Comparator.reverseOrder())
                        .toList();
            }
            for (Path p : toDelete) {
                try {
                    Path safe = storageService.assertInsideRoot(p);
                    if (!safe.equals(root) && Files.deleteIfExists(safe)) {
                        removed++;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        return removed;
    }

    private int deleteFilesInsideRoot(List<String> paths) {
        int removed = 0;
        for (String raw : paths) {
            if (raw == null || raw.isBlank()) continue;
            try {
                Path safe = storageService.assertInsideRoot(Path.of(raw));
                if (Files.isRegularFile(safe) && Files.deleteIfExists(safe)) {
                    removed++;
                }
            } catch (Exception ignored) {
            }
        }
        return removed;
    }

    @GetMapping("/security/audit")
    public List<Map<String, Object>> auditLog(@RequestParam(defaultValue = "40") int limit) {
        return audit.recent(limit);
    }

    @PostMapping("/security/backup")
    public ResponseEntity<?> createBackup(@RequestBody Map<String, String> body, HttpServletRequest httpReq) {
        try {
            AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) httpReq.getAttribute(AuthFilter.PRINCIPAL_ATTR);
            Long userId = principal != null ? principal.userId() : null;
            Map<String, Object> bundle = vaultCrypto.exportEncryptedBundle(userId);
            byte[] jsonBytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(bundle);
            Path backupDir = backupDirFor(userId);
            Files.createDirectories(backupDir);
            String stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.now());
            String fileName = "finvault-backup-" + stamp + ".fvault";
            Path out = storageService.assertInsideRoot(backupDir.resolve(fileName));
            Files.write(out, jsonBytes);
            String sha = PasswordPinHasher.sha256Hex(new String(jsonBytes, StandardCharsets.UTF_8));
            audit.log("SECURITY_BACKUP", principal != null ? principal.email() : "user", "", "Created " + fileName);
            return ResponseEntity.ok(Map.of(
                    "fileName", fileName,
                    "sizeBytes", jsonBytes.length,
                    "sha256", sha,
                    "createdAt", Instant.now().toString()
            ));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage() != null ? e.getMessage() : "Unable to create backup"));
        }
    }

    @GetMapping("/security/backups")
    public List<Map<String, Object>> listBackups(HttpServletRequest httpReq) {
        try {
            Long userId = extractUserId(httpReq).orElse(null);
            Path backupDir = backupDirFor(userId);
            if (!Files.isDirectory(backupDir)) return List.of();
            List<Map<String, Object>> out = new ArrayList<>();
            try (var stream = Files.list(backupDir)) {
                stream.filter(Files::isRegularFile).sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        byte[] b = Files.readAllBytes(p);
                        String sha = PasswordPinHasher.sha256Hex(new String(b, StandardCharsets.UTF_8));
                        out.add(Map.of(
                                "fileName", p.getFileName().toString(),
                                "sizeBytes", b.length,
                                "modifiedAt", Files.getLastModifiedTime(p).toInstant().toString(),
                                "sha256Prefix", sha.substring(0, 12)
                        ));
                    } catch (Exception ignored) {
                    }
                });
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    private Path backupDirFor(Long userId) throws java.io.IOException {
        Path root = storageService.getRootPath().resolve("_backups");
        return vaultCrypto.isPrimaryUser(userId) ? root : root.resolve("user_" + userId);
    }

    private void setSessionCookie(HttpServletRequest req, HttpServletResponse resp, String token) {
        boolean secure = secureCookieConfig || req.isSecure() || "https".equalsIgnoreCase(req.getHeader("X-Forwarded-Proto"));
        ResponseCookie cookie = ResponseCookie.from(AuthFilter.SESSION_COOKIE, token)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path("/")
                .maxAge(Duration.ofHours(24))
                .build();
        resp.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearCookie(HttpServletResponse resp) {
        ResponseCookie clear = ResponseCookie.from(AuthFilter.SESSION_COOKIE, "")
                .httpOnly(true)
                .sameSite("Strict")
                .path("/")
                .maxAge(0)
                .build();
        resp.addHeader(HttpHeaders.SET_COOKIE, clear.toString());
    }

    public record RegisterRequest(
            String email,
            String username,
            String displayName,
            String password,
            String pin,
            String preferredMailSource,
            String clientMode,
            String wrappedKey,
            String kdfParams
    ) {
    }

    public record LoginRequest(String email, String username, String password, String clientMode) {
    }

    public record PinLoginRequest(String email, String username, String pin) {
    }

    public record UpdatePinRequest(String currentPassword, String pin) {
    }

    public record ChangePasswordRequest(String currentPassword, String newPassword) {
    }

    public record DeleteAccountRequest(String currentPassword, String confirmation) {
    }
}
