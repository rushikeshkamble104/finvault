package com.finvault.gmail;

import com.finvault.security.AuthController;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/gmail")
public class GmailController {

    private final JdbcTemplate jdbc;
    private final GmailOAuthService oauthService;
    private final GmailSyncService syncService;
    private final LocalMailboxSyncService localMailboxSyncService;

    public GmailController(
            JdbcTemplate jdbc,
            GmailOAuthService oauthService,
            GmailSyncService syncService,
            LocalMailboxSyncService localMailboxSyncService
    ) {
        this.jdbc = jdbc;
        this.oauthService = oauthService;
        this.syncService = syncService;
        this.localMailboxSyncService = localMailboxSyncService;
    }

    @GetMapping("/accounts")
    public List<Map<String, Object>> listAccounts() {
        return jdbc.queryForList(
                "SELECT id, email, last_synced_at, last_message_id, sync_status, created_at FROM gmail_accounts ORDER BY email"
        );
    }

    @GetMapping("/jobs")
    public List<Map<String, Object>> listSyncJobs(HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        if (userId != null) {
            return jdbc.queryForList(
                    """
                    SELECT j.id, COALESCE(a.email, 'MailCraft / Local Mailbox') AS email,
                           j.sync_mode, j.status, j.current_stage, j.last_item,
                           j.messages_scanned, j.total_messages, j.progress_pct,
                           j.pdfs_saved, j.emails_parsed, j.txns_inserted,
                           j.error_message, j.started_at, j.finished_at
                    FROM sync_jobs j
                    LEFT JOIN gmail_accounts a ON a.id = j.account_id
                    WHERE j.user_id = ?
                    ORDER BY j.started_at DESC
                    LIMIT 25
                    """,
                    userId
            );
        }
        return jdbc.queryForList(
                """
                SELECT j.id, COALESCE(a.email, 'MailCraft / Local Mailbox') AS email,
                       j.sync_mode, j.status, j.current_stage, j.last_item,
                       j.messages_scanned, j.total_messages, j.progress_pct,
                       j.pdfs_saved, j.emails_parsed, j.txns_inserted,
                       j.error_message, j.started_at, j.finished_at
                FROM sync_jobs j
                LEFT JOIN gmail_accounts a ON a.id = j.account_id
                ORDER BY j.started_at DESC
                LIMIT 25
                """
        );
    }

    @GetMapping("/oauth/status")
    public Map<String, Object> oauthConfigStatus() {
        return oauthService.getStatus();
    }

    @PostMapping("/oauth/configure")
    public ResponseEntity<Map<String, Object>> configureOAuth(@RequestBody OAuthConfigureRequest req) {
        try {
            oauthService.configureOAuth(req.clientId(), req.clientSecret(), req.redirectUri());
            return ResponseEntity.ok(oauthService.getStatus());
        } catch (IllegalArgumentException | IllegalStateException ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/oauth/url")
    public ResponseEntity<Map<String, Object>> oauthUrl(@RequestParam(required = false) String emailHint) {
        try {
            return ResponseEntity.ok(Map.of("url", oauthService.buildAuthorizationUrl(emailHint)));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping(value = "/oauth/callback", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> oauthCallback(@RequestParam String code, @RequestParam String state) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "html", java.nio.charset.StandardCharsets.UTF_8));
        headers.set("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'");
        headers.set("X-Content-Type-Options", "nosniff");
        try {
            String email = oauthService.handleCallback(code, state);
            String safeEmail = HtmlUtils.htmlEscape(email);
            String html = "<!doctype html><html><body style='font-family:system-ui,-apple-system,sans-serif;padding:32px;background:#0b1120;color:#e2e8f0'>"
                    + "<div style='max-width:480px;margin:0 auto;padding:24px;border-radius:16px;border:1px solid #1e293b;background:#0f172a'>"
                    + "<h2 style='margin:0 0 12px;color:#34d399'>Google Account Connected</h2>"
                    + "<p style='margin:0 0 10px'>Signed in as <strong>" + safeEmail + "</strong>.</p>"
                    + "<p style='margin:0;color:#94a3b8;font-size:14px'>Your encrypted Gmail read-only refresh token is stored securely in FinVault. Close this tab and return to FinVault.</p>"
                    + "</div></body></html>";
            return ResponseEntity.ok().headers(headers).body(html);
        } catch (Exception ex) {
            String safeErr = HtmlUtils.htmlEscape(ex.getMessage() == null ? "Unknown error" : ex.getMessage());
            return ResponseEntity.badRequest().headers(headers).body(
                    "<!doctype html><html><body style='font-family:system-ui,sans-serif;padding:32px;background:#0b1120;color:#fca5a5'>"
                            + "<h3>Google Sign-In Failed</h3><p>" + safeErr + "</p></body></html>"
            );
        }
    }

    @PostMapping("/jobs/{id}/stop")
    public ResponseEntity<Map<String, Object>> stopJob(@PathVariable Long id, HttpServletRequest httpReq) {
        Long userId = AuthController.extractUserId(httpReq).orElse(null);
        return ResponseEntity.ok(localMailboxSyncService.stopJob(userId, id));
    }

    @PostMapping("/sync")
    public ResponseEntity<?> triggerSync(@RequestBody SyncRequest req, HttpServletRequest httpReq) {
        try {
            Long userId = AuthController.extractUserId(httpReq).orElse(null);
            return ResponseEntity.accepted().body(
                    syncService.startSyncAsync(userId, req.accountId(), req.yearsBack(), req.includeEmailBodies(), req.focusScope())
            );
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
        }
    }

    public record SyncRequest(Long accountId, int yearsBack, boolean includeEmailBodies, String focusScope) {
    }

    public record OAuthConfigureRequest(String clientId, String clientSecret, String redirectUri) {
    }
}
