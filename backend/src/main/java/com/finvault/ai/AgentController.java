package com.finvault.ai;

import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final FinanceAgentService agentService;
    private final PortfolioBackgroundAiService backgroundAi;

    public AgentController(FinanceAgentService agentService, PortfolioBackgroundAiService backgroundAi) {
        this.agentService = agentService;
        this.backgroundAi = backgroundAi;
    }

    @PostMapping("/ask")
    public Map<String, Object> ask(@Valid @RequestBody AskRequest req, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        return agentService.ask(userId, req.question());
    }

    @GetMapping("/portfolio-insights")
    public Map<String, Object> portfolioInsights(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq)
                .orElseThrow(() -> new SecurityException("Authentication required."));
        return backgroundAi.getInsights(userId);
    }

    @PostMapping("/portfolio-insights/run")
    public ResponseEntity<Map<String, Object>> runPortfolioInsights(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq)
                .orElseThrow(() -> new SecurityException("Authentication required."));
        return ResponseEntity.accepted().body(backgroundAi.triggerAsync(userId));
    }

    @PostMapping("/portfolio-insights/stop")
    public ResponseEntity<Map<String, Object>> stopPortfolioInsights(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq)
                .orElseThrow(() -> new SecurityException("Authentication required."));
        return ResponseEntity.ok(backgroundAi.stopAudit(userId));
    }

    @PostMapping("/portfolio-insights/apply-fix")
    public ResponseEntity<?> applyPortfolioFix(@RequestBody Map<String, Object> body, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq)
                .orElseThrow(() -> new SecurityException("Authentication required."));
        try {
            return ResponseEntity.ok(backgroundAi.applyFix(userId, body));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PostMapping("/portfolio-insights/dismiss")
    public ResponseEntity<Map<String, Object>> dismissPortfolioInsight(@RequestBody Map<String, String> body, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq)
                .orElseThrow(() -> new SecurityException("Authentication required."));
        return ResponseEntity.ok(backgroundAi.dismissItem(
                userId,
                body == null ? "ANOMALY" : body.get("itemKind"),
                body == null ? "" : body.get("itemKey"),
                body == null ? "" : body.get("title")
        ));
    }

    @DeleteMapping("/portfolio-insights/dismiss")
    public ResponseEntity<Map<String, Object>> restorePortfolioInsight(
            @RequestParam(required = false) String itemKey,
            HttpServletRequest httpReq
    ) {
        Long userId = AuthController.extractUserId(httpReq)
                .orElseThrow(() -> new SecurityException("Authentication required."));
        return ResponseEntity.ok(backgroundAi.restoreItem(userId, itemKey));
    }

    public record AskRequest(@NotBlank String question) {
    }
}
