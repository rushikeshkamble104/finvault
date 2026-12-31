package com.finvault.holdings;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
    private final ObjectMapper objectMapper;

    public HoldingController(
            HoldingRepository repository,
            SecurityAuditService audit,
            JdbcTemplate jdbc,
            PortfolioAiCommandService aiCommandService,
            ObjectMapper objectMapper
    ) {
        this.repository = repository;
        this.audit = audit;
        this.jdbc = jdbc;
        this.aiCommandService = aiCommandService;
        this.objectMapper = objectMapper;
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
        if ("MANUAL".equalsIgnoreCase(saved.getSource())) {
            markManualEdit(saved.getId(), saved.getCurrentValue());
        }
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
                    markManualEdit(saved.getId(), saved.getCurrentValue());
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

    @GetMapping("/review-prompts")
    public ResponseEntity<List<Map<String, Object>>> reviewPrompts(HttpServletRequest req) {
        Long userId = AuthController.extractUserId(req).orElse(null);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT id, asset_type, institution, name, account_ref, current_value, invested_value,
                       interest_rate, maturity_date, source, metadata::text AS metadata_text
                FROM holdings
                WHERE user_id = ?
                ORDER BY
                    CASE WHEN metadata->'mailReview' IS NOT NULL THEN 0 ELSE 1 END,
                    CASE asset_type WHEN 'FD' THEN 0 WHEN 'RD' THEN 1 WHEN 'STOCK' THEN 2 WHEN 'MF' THEN 3 ELSE 4 END,
                    current_value DESC, id ASC
                """,
                userId
        );

        LocalDate today = LocalDate.now();
        List<Map<String, Object>> prompts = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Long id = ((Number) r.get("id")).longValue();
            String assetType = String.valueOf(r.get("asset_type"));
            String institution = String.valueOf(r.get("institution"));
            String name = String.valueOf(r.get("name"));
            BigDecimal current = toBd(r.get("current_value"));
            BigDecimal invested = toBd(r.get("invested_value"));
            BigDecimal rate = r.get("interest_rate") == null ? null : toBd(r.get("interest_rate"));
            LocalDate maturity = r.get("maturity_date") instanceof Date d ? d.toLocalDate() : null;
            String source = String.valueOf(r.get("source"));
            Map<String, Object> meta = parseMeta(r.get("metadata_text"));

            Object mailReviewObj = meta.get("mailReview");
            if (mailReviewObj instanceof Map<?, ?> mr) {
                Map<String, Object> p = basePrompt(id, assetType, institution, name, current, invested, rate, maturity, source);
                BigDecimal prevVal = mr.get("previousValue") != null ? toBd(mr.get("previousValue")) : current;
                BigDecimal newVal = mr.get("newValue") != null ? toBd(mr.get("newValue")) : current;
                String period = mr.get("periodYm") != null ? String.valueOf(mr.get("periodYm")) : "";
                String reason = mr.get("reason") != null ? String.valueOf(mr.get("reason"))
                        : "Mail statement (" + period + ") changed this manually updated holding from ₹" + prevVal + " to ₹" + newVal + ".";
                p.put("kind", "MAIL_VALUE_CHANGED");
                p.put("priority", "high");
                p.put("title", "Review mail update: " + institution + " · " + name);
                p.put("question", reason);
                p.put("missingFields", List.of("currentValue"));
                p.put("previousValue", prevVal);
                p.put("mailValue", newVal);
                p.put("periodYm", period);
                prompts.add(p);
                continue;
            }

            if ("FD".equals(assetType) || "RD".equals(assetType)) {
                boolean missingRate = rate == null || rate.compareTo(BigDecimal.ZERO) <= 0;
                boolean missingMaturity = maturity == null;
                boolean expired = maturity != null && maturity.isBefore(today);

                if (expired) {
                    Map<String, Object> p = basePrompt(id, assetType, institution, name, current, invested, rate, maturity, source);
                    p.put("kind", "OUTDATED_MATURITY");
                    p.put("priority", "high");
                    p.put("title", institution + " · " + name + " matured on " + maturity);
                    p.put("question", "This " + assetType + " passed its maturity date (" + maturity + "). Update the renewed maturity date, interest rate (% p.a.), and current value.");
                    p.put("missingFields", List.of("maturityDate", "interestRate", "currentValue"));
                    prompts.add(p);
                } else if (missingRate || missingMaturity) {
                    List<String> fields = new ArrayList<>();
                    List<String> labels = new ArrayList<>();
                    if (missingRate) {
                        fields.add("interestRate");
                        labels.add("interest rate (% p.a.)");
                    }
                    if (missingMaturity) {
                        fields.add("maturityDate");
                        labels.add("maturity date");
                    }
                    Map<String, Object> p = basePrompt(id, assetType, institution, name, current, invested, rate, maturity, source);
                    p.put("kind", "MISSING_DEPOSIT_DETAILS");
                    p.put("priority", "medium");
                    p.put("title", "Add " + String.join(" & ", labels) + " for " + name);
                    p.put("question", "What is the " + String.join(" and ", labels) + " for " + institution + " · " + name + " (₹" + current.toPlainString() + ")?");
                    p.put("missingFields", fields);
                    prompts.add(p);
                }
            } else if ("STOCK".equals(assetType) || "MF".equals(assetType)) {
                boolean missingCost = (current.compareTo(BigDecimal.ZERO) > 0 && invested.compareTo(BigDecimal.ZERO) <= 0)
                        || ("CAS_PDF".equalsIgnoreCase(source) && current.compareTo(BigDecimal.ZERO) > 0 && invested.compareTo(current) == 0);
                if (missingCost) {
                    Map<String, Object> p = basePrompt(id, assetType, institution, name, current, invested, rate, maturity, source);
                    p.put("kind", "MISSING_COST_BASIS");
                    p.put("priority", "low");
                    p.put("title", "Add invested cost for " + name);
                    p.put("question", "What is the total invested amount for " + institution + " · " + name + " (current ₹" + current.toPlainString() + ") so returns (+/-) are accurate?");
                    p.put("missingFields", List.of("investedValue"));
                    prompts.add(p);
                }
            }
        }
        return ResponseEntity.ok(prompts);
    }

    @PostMapping("/{id}/resolve-review")
    public ResponseEntity<?> resolveReview(
            @PathVariable Long id,
            @RequestBody ResolveReviewRequest req,
            HttpServletRequest httpReq
    ) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        HoldingEntity entity = repository.findById(id)
                .filter(e -> Objects.equals(userId, e.getUserId()))
                .orElse(null);
        if (entity == null) return ResponseEntity.notFound().build();

        List<Map<String, Object>> metaRows = jdbc.queryForList(
                "SELECT metadata::text AS metadata_text FROM holdings WHERE id = ? AND user_id = ?",
                id, userId
        );
        Map<String, Object> meta = metaRows.isEmpty() ? Map.of() : parseMeta(metaRows.get(0).get("metadata_text"));
        String action = req.action() == null ? "SAVE" : req.action().trim().toUpperCase();

        if ("APPLY_MAIL".equals(action) && meta.get("mailReview") instanceof Map<?, ?> mr && mr.get("newValue") != null) {
            BigDecimal mailVal = toBd(mr.get("newValue"));
            entity.setCurrentValue(mailVal);
            if ("BANK".equals(entity.getAssetType()) || "FD".equals(entity.getAssetType()) || "RD".equals(entity.getAssetType())) {
                entity.setInvestedValue(mailVal);
            }
        } else if ("KEEP_PREVIOUS".equals(action) && meta.get("mailReview") instanceof Map<?, ?> mr && mr.get("previousValue") != null) {
            BigDecimal prevVal = toBd(mr.get("previousValue"));
            entity.setCurrentValue(prevVal);
            if ("BANK".equals(entity.getAssetType()) || "FD".equals(entity.getAssetType()) || "RD".equals(entity.getAssetType())) {
                entity.setInvestedValue(prevVal);
            }
        }

        if (req.currentValue() != null) entity.setCurrentValue(req.currentValue());
        if (req.investedValue() != null) entity.setInvestedValue(req.investedValue());
        if (req.interestRate() != null) entity.setInterestRate(req.interestRate());
        if (req.maturityDate() != null) entity.setMaturityDate(req.maturityDate());

        HoldingEntity saved = repository.save(entity);
        if ("APPLY_MAIL".equals(action)) {
            jdbc.update(
                    "UPDATE holdings SET metadata = COALESCE(metadata, '{}'::jsonb) - 'mailReview', updated_at = NOW() WHERE id = ? AND user_id = ?",
                    id, userId
            );
        } else {
            markManualEdit(id, saved.getCurrentValue());
        }
        audit.log(
                "HOLDING_UPDATED",
                actorOf(httpReq),
                clientModeOf(httpReq),
                "Portfolio Intelligence review (" + action + ") on " + saved.getAssetType() + " · " + saved.getInstitution()
                        + " — " + saved.getName()
                        + " (value=" + saved.getCurrentValue()
                        + ", invested=" + saved.getInvestedValue()
                        + (saved.getInterestRate() != null ? ", rate=" + saved.getInterestRate() + "%" : "")
                        + (saved.getMaturityDate() != null ? ", maturity=" + saved.getMaturityDate() : "") + ")"
        );
        return ResponseEntity.ok(saved);
    }

    private void markManualEdit(Long holdingId, BigDecimal currentValue) {
        try {
            jdbc.update(
                    """
                    UPDATE holdings
                    SET metadata = (COALESCE(metadata, '{}'::jsonb) - 'mailReview')
                        || jsonb_build_object('manualEditedAt', ?::text, 'lastManualValue', ?::numeric),
                        updated_at = NOW()
                    WHERE id = ?
                    """,
                    Instant.now().toString(), currentValue, holdingId
            );
        } catch (Exception ignored) {
        }
    }

    private Map<String, Object> basePrompt(
            Long id, String assetType, String institution, String name,
            BigDecimal current, BigDecimal invested, BigDecimal rate, LocalDate maturity, String source
    ) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("holdingId", id);
        p.put("assetType", assetType);
        p.put("institution", institution);
        p.put("name", name);
        p.put("currentValue", current);
        p.put("investedValue", invested);
        p.put("interestRate", rate);
        p.put("maturityDate", maturity == null ? null : maturity.toString());
        p.put("source", source);
        return p;
    }

    private Map<String, Object> parseMeta(Object raw) {
        if (raw == null) return Map.of();
        try {
            return objectMapper.readValue(String.valueOf(raw), new TypeReference<>() {});
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private BigDecimal toBd(Object o) {
        if (o instanceof BigDecimal bd) return bd;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        try {
            return new BigDecimal(String.valueOf(o).trim());
        } catch (Exception ignored) {
            return BigDecimal.ZERO;
        }
    }

    public record ResolveReviewRequest(
            String action,
            BigDecimal currentValue,
            BigDecimal investedValue,
            BigDecimal interestRate,
            LocalDate maturityDate
    ) {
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
