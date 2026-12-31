package com.finvault.loans;

import com.finvault.parser.StatementIngestionService;
import com.finvault.security.AuthController;
import com.finvault.security.AuthFilter;
import com.finvault.security.AuthService;
import com.finvault.security.SecurityAuditService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;

@RestController
@RequestMapping("/api/loans")
public class LoanController {

    private final LoanService loanService;
    private final StatementIngestionService ingestionService;
    private final LoanAiService loanAiService;
    private final SecurityAuditService audit;

    public LoanController(
            LoanService loanService,
            StatementIngestionService ingestionService,
            LoanAiService loanAiService,
            SecurityAuditService audit
    ) {
        this.loanService = loanService;
        this.ingestionService = ingestionService;
        this.loanAiService = loanAiService;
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

    @PostMapping("/{id}/calculator")
    public ResponseEntity<?> calculate(
            @PathVariable Long id,
            @RequestBody(required = false) LoanScenarioRequest reqBody,
            HttpServletRequest req
    ) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            LoanCalculator.ScenarioInput input = toScenario(reqBody);
            return ResponseEntity.ok(loanAiService.calculate(userId, id, input));
        } catch (NoSuchElementException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/{id}/ai-analysis")
    public ResponseEntity<?> analyzeWithAi(
            @PathVariable Long id,
            @RequestBody(required = false) LoanScenarioRequest reqBody,
            HttpServletRequest req
    ) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        try {
            LoanCalculator.ScenarioInput input = toScenario(reqBody);
            Map<String, Object> result = loanAiService.analyzeWithLocalAi(userId, id, input);
            audit.log("LOAN_AI_ANALYSIS", actorEmail(req), clientMode(req),
                    "Ran local AI loan audit for loan #" + id + " via " + result.get("provider"));
            return ResponseEntity.ok(result);
        } catch (NoSuchElementException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
        }
    }

    private LoanCalculator.ScenarioInput toScenario(LoanScenarioRequest b) {
        if (b == null) return new LoanCalculator.ScenarioInput(0, 0, 0, 0, false);
        return new LoanCalculator.ScenarioInput(
                b.extraMonthly() == null ? 0 : b.extraMonthly(),
                b.extraAnnual() == null ? 0 : b.extraAnnual(),
                b.lumpSum() == null ? 0 : b.lumpSum(),
                b.penaltyPct() == null ? 0 : b.penaltyPct(),
                false
        );
    }

    public record LoanScenarioRequest(
            Double extraMonthly,
            Double extraAnnual,
            Double lumpSum,
            Double penaltyPct
    ) {
    }

    @GetMapping("/{id}/documents")
    public ResponseEntity<?> listDocuments(@PathVariable Long id, HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (loanService.getLoan(userId, id).isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Loan not found"));
        }
        return ResponseEntity.ok(loanService.listLoanDocuments(userId, id));
    }

    @PostMapping(value = "/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> attachDocument(
            @PathVariable Long id,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String password,
            @RequestParam(required = false) String label,
            HttpServletRequest req
    ) throws IOException {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        var loanOpt = loanService.getLoan(userId, id);
        if (loanOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Loan not found"));
        }
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Choose a PDF file to attach."));
        }
        String origName = file.getOriginalFilename() == null ? "loan_document.pdf" : file.getOriginalFilename().trim();
        byte[] bytes = file.getBytes();
        boolean isPdfMagic = bytes.length >= 5
                && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
        if (!isPdfMagic || !origName.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            return ResponseEntity.badRequest().body(Map.of("error", "Only valid .pdf files can be attached."));
        }
        String lender = String.valueOf(loanOpt.get().getOrDefault("lender", "Loan")).replaceAll("[^a-zA-Z0-9]+", "_");
        String periodYm = java.time.YearMonth.now().toString().replace("-", "_");
        StatementIngestionService.BulkFileResult r = ingestionService.ingestPdfForBulk(
                userId, lender, "Loan_Document", periodYm, origName, bytes, password, null
        );
        if (r.documentId() != null) {
            loanService.linkDocumentToLoan(
                    userId,
                    id,
                    r.documentId(),
                    (label != null && !label.isBlank()) ? label.trim() : origName
            );
        }
        audit.log("LOAN_DOC_ATTACHED", actorEmail(req), clientMode(req), "Attached PDF to loan #" + id + " (" + r.status() + ")");
        return ResponseEntity.ok(Map.of(
                "documentId", r.documentId() == null ? 0 : r.documentId(),
                "status", r.status(),
                "message", r.message(),
                "documents", loanService.listLoanDocuments(userId, id)
        ));
    }

    @DeleteMapping("/{id}/documents/{docId}")
    public ResponseEntity<?> detachDocument(@PathVariable Long id, @PathVariable Long docId, HttpServletRequest req) {
        Long userId = requireUserId(req);
        if (userId == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        loanService.unlinkDocumentFromLoan(userId, id, docId);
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
