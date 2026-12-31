package com.finvault.loans;

import com.finvault.security.AuthController;
import com.finvault.security.AuthFilter;
import com.finvault.security.AuthService;
import com.finvault.security.SecurityAuditService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/loans")
public class LoanController {

    private final LoanService loanService;
    private final SecurityAuditService audit;

    public LoanController(LoanService loanService, SecurityAuditService audit) {
        this.loanService = loanService;
        this.audit = audit;
    }

    @GetMapping
    public ResponseEntity<List<Map<String, Object>>> list(HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(loanService.listLoans(userId));
    }

    @GetMapping("/summary")
    public ResponseEntity<Map<String, Object>> summary(HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(loanService.getSummary(userId));
    }

    @PostMapping("/detect-from-mail")
    public ResponseEntity<?> detectFromMail(HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String email = actorEmail(req);
        Map<String, Object> result = loanService.detectFromMail(userId, email);
        audit.log("LOAN_MAIL_SCAN", email, clientMode(req), "Scanned loan emails: " + result);
        return ResponseEntity.ok(result);
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody LoanService.LoanInput input, HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            Map<String, Object> created = loanService.createLoan(userId, input);
            audit.log("LOAN_CREATED", actorEmail(req), clientMode(req),
                    "Added loan " + created.get("lender") + " (" + created.get("account_ref") + ")");
            return ResponseEntity.status(HttpStatus.CREATED).body(created);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @RequestBody LoanService.LoanInput input, HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            return loanService.updateLoan(userId, id, input)
                    .<ResponseEntity<?>>map(updated -> {
                        audit.log("LOAN_UPDATED", actorEmail(req), clientMode(req),
                                "Updated loan #" + id + " " + updated.get("lender")
                                        + " (balance=" + updated.get("outstanding_balance")
                                        + ", emi=" + updated.get("emi_amount")
                                        + ", rate=" + updated.get("interest_rate") + ")");
                        return ResponseEntity.ok(updated);
                    })
                    .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Loan not found")));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/{id}/verify")
    public ResponseEntity<?> verify(@PathVariable Long id, HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return loanService.verifyLoan(userId, id)
                .<ResponseEntity<?>>map(updated -> {
                    audit.log("LOAN_VERIFIED", actorEmail(req), clientMode(req),
                            "Verified loan #" + id + " " + updated.get("lender"));
                    return ResponseEntity.ok(updated);
                })
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Loan not found")));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<?> delete(@PathVariable Long id, HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!loanService.deleteLoan(userId, id)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Loan not found"));
        }
        audit.log("LOAN_DELETED", actorEmail(req), clientMode(req), "Deleted loan #" + id);
        return ResponseEntity.noContent().build();
    }

    private Long requireUserId(HttpServletRequest req) {
        return AuthController.extractUserId(req).orElse(null);
    }

    private String actorEmail(HttpServletRequest req) {
        Object p = req.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        if (p instanceof AuthService.SessionPrincipal sp && sp.email() != null) return sp.email();
        return "local-user";
    }

    private String clientMode(HttpServletRequest req) {
        Object p = req.getAttribute(AuthFilter.PRINCIPAL_ATTR);
        if (p instanceof AuthService.SessionPrincipal sp && sp.clientMode() != null) return sp.clientMode();
        return "WEB";
    }
}
