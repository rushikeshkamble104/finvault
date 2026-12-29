package com.finvault.holdings;

import com.finvault.security.AuthController;
import com.finvault.security.AuthFilter;
import com.finvault.security.AuthService;
import com.finvault.security.SecurityAuditService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@RestController
@RequestMapping("/api/holdings")
public class HoldingController {

    private static final Set<String> VALID_TYPES = Set.of("BANK", "FD", "RD", "STOCK", "MF");
    private final HoldingRepository repository;
    private final SecurityAuditService audit;
    private final JdbcTemplate jdbc;
    private final PortfolioAiCommandService aiCommandService;

    public HoldingController(
            HoldingRepository repository,
            SecurityAuditService audit,
            JdbcTemplate jdbc,
            PortfolioAiCommandService aiCommandService
    ) {
        this.repository = repository;
        this.audit = audit;
        this.jdbc = jdbc;
        this.aiCommandService = aiCommandService;
    }

    @GetMapping
    public List<HoldingEntity> list(@RequestParam(required = false) String assetType, HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        boolean hasType = assetType != null && !assetType.isBlank();
        if (userId != null) {
            return hasType
                    ? repository.findByUserIdAndAssetTypeOrderByCurrentValueDesc(userId, assetType.toUpperCase())
                    : repository.findByUserIdOrderByAssetTypeAscCurrentValueDesc(userId);
        }
        return hasType
                ? repository.findByAssetTypeOrderByCurrentValueDesc(assetType.toUpperCase())
                : repository.findAllByOrderByAssetTypeAscCurrentValueDesc();
    }

    @GetMapping("/logs")
    public List<Map<String, Object>> logs(@RequestParam(defaultValue = "50") int limit, HttpServletRequest req) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        AuthService.SessionPrincipal principal = (AuthService.SessionPrincipal) req.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        if (principal != null && principal.email() != null && !principal.email().isBlank()) {
            return jdbc.queryForList(
                    """
                    SELECT id, event_type, actor, client_mode, detail, created_at
                    FROM security_audit_logs
                    WHERE event_type LIKE 'HOLDING_%' AND actor = ?
                    ORDER BY id DESC
                    LIMIT ?
                    """,
                    principal.email(),
                    safeLimit
            );
        }
        return jdbc.queryForList(
                """
                SELECT id, event_type, actor, client_mode, detail, created_at
                FROM security_audit_logs
                WHERE event_type LIKE 'HOLDING_%'
                ORDER BY id DESC
                LIMIT ?
                """,
                safeLimit
        );
    }

    @PostMapping
    public ResponseEntity<?> create(@Valid @RequestBody HoldingRequest req, HttpServletRequest httpReq) {
        String type = req.assetType().toUpperCase();
        if (!VALID_TYPES.contains(type)) {
            return ResponseEntity.badRequest().body("assetType must be one of " + VALID_TYPES);
        }
        HoldingEntity entity = new HoldingEntity();
        entity.setUserId(AuthController.extractUserId(httpReq).orElse(null));
        applyFields(entity, type, req);
        entity.setSource(req.source() == null || req.source().isBlank() ? "MANUAL" : req.source().toUpperCase());
        HoldingEntity saved = repository.save(entity);
        audit.log(
                "HOLDING_CREATED",
                actorOf(httpReq),
                clientModeOf(httpReq),
                "Added " + saved.getAssetType() + " · " + saved.getInstitution() + " — " + saved.getName()
                        + " (value=" + saved.getCurrentValue() + ", basis=" + saved.getInvestedValue()
                        + (saved.getInterestRate() != null ? ", rate=" + saved.getInterestRate() + "%" : "")
                        + (saved.getMaturityDate() != null ? ", maturity=" + saved.getMaturityDate() : "") + ")"
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @Valid @RequestBody HoldingRequest req, HttpServletRequest httpReq) {
        String type = req.assetType().toUpperCase();
        if (!VALID_TYPES.contains(type)) {
            return ResponseEntity.badRequest().body("assetType must be one of " + VALID_TYPES);
        }
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        return repository.findById(id)
                .filter(e -> userId == null || Objects.equals(userId, e.getUserId()))
                .map(entity -> {
                    String before = entity.getCurrentValue() + "/" + entity.getInvestedValue()
                            + (entity.getInterestRate() != null ? " @" + entity.getInterestRate() + "%" : "")
                            + (entity.getMaturityDate() != null ? " mat " + entity.getMaturityDate() : "");
                    applyFields(entity, type, req);
                    HoldingEntity saved = repository.save(entity);
                    String after = saved.getCurrentValue() + "/" + saved.getInvestedValue()
                            + (saved.getInterestRate() != null ? " @" + saved.getInterestRate() + "%" : "")
                            + (saved.getMaturityDate() != null ? " mat " + saved.getMaturityDate() : "");
                    audit.log(
                            "HOLDING_UPDATED",
                            actorOf(httpReq),
                            clientModeOf(httpReq),
                            "Edited " + saved.getAssetType() + " · " + saved.getInstitution() + " — " + saved.getName()
                                    + " (" + before + " -> " + after + ")"
                    );
                    return ResponseEntity.ok(saved);
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        return repository.findById(id)
                .filter(e -> userId == null || Objects.equals(userId, e.getUserId()))
                .map(e -> {
                    repository.deleteById(id);
                    audit.log(
                            "HOLDING_DELETED",
                            actorOf(httpReq),
                            clientModeOf(httpReq),
                            "Deleted " + e.getAssetType() + " · " + e.getInstitution() + " — " + e.getName()
                                    + " (value=" + e.getCurrentValue() + ")"
                    );
                    return ResponseEntity.noContent().<Void>build();
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private String actorOf(HttpServletRequest req) {
        AuthService.SessionPrincipal p = (AuthService.SessionPrincipal) req.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        return p != null && p.email() != null && !p.email().isBlank() ? p.email() : "user";
    }

    private String clientModeOf(HttpServletRequest req) {
        String ct = req.getHeader("X-Client-Type");
        return ct == null || ct.isBlank() ? "WEB" : ct.trim().toUpperCase();
    }

    private void applyFields(HoldingEntity entity, String type, HoldingRequest req) {
        entity.setAssetType(type);
        entity.setInstitution(req.institution().trim());
        entity.setName(req.name().trim());
        entity.setAccountRef(req.accountRef());
        entity.setCurrentValue(req.currentValue());
        entity.setInvestedValue(req.investedValue() != null ? req.investedValue() : req.currentValue());
        entity.setInterestRate(req.interestRate());
        entity.setMaturityDate(req.maturityDate());
    }

    @PostMapping("/ai-command")
    public ResponseEntity<?> aiCommand(@RequestBody AiCommandRequest req, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        try {
            return ResponseEntity.ok(aiCommandService.executeCommand(
                    userId,
                    req.command(),
                    Boolean.TRUE.equals(req.previewOnly()),
                    req.holdingIdHint(),
                    actorOf(httpReq),
                    clientModeOf(httpReq)
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/ai-command/undo")
    public ResponseEntity<?> undoAiCommand(@RequestBody UndoCommandRequest req, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        try {
            return ResponseEntity.ok(aiCommandService.undo(
                    userId,
                    req.undoToken(),
                    actorOf(httpReq),
                    clientModeOf(httpReq)
            ));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    public record AiCommandRequest(String command, Boolean previewOnly, Long holdingIdHint) {
    }

    public record UndoCommandRequest(String undoToken) {
    }

    public record HoldingRequest(
            @NotBlank String assetType,
            @NotBlank String institution,
            @NotBlank String name,
            String accountRef,
            @NotNull BigDecimal currentValue,
            BigDecimal investedValue,
            BigDecimal interestRate,
            LocalDate maturityDate,
            String source
    ) {
    }
}
