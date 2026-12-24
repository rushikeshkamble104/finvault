package com.finvault.gmail;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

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
    public List<Map<String, Object>> listSyncJobs() {
        return jdbc.queryForList(
                """
                SELECT j.id, COALESCE(a.email, 'MailCraft / Local Mailbox') AS email,
                       j.sync_mode, j.status, j.current_stage, j.last_item,
                       j.messages_scanned, j.pdfs_saved, j.emails_parsed, j.txns_inserted,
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
        return Map.of("configured", oauthService.isConfigured());
    }

    @GetMapping("/oauth/url")
    public ResponseEntity<Map<String, Object>> oauthUrl(@RequestParam(required = false) String emailHint) {
        try {
            return ResponseEntity.ok(Map.of("url", oauthService.buildAuthorizationUrl(emailHint)));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/oauth/callback")
    public ResponseEntity<String> oauthCallback(@RequestParam String code, @RequestParam String state) {
        try {
            String email = oauthService.handleCallback(code, state);
            return ResponseEntity.ok(
                    "<html><body style='font-family:sans-serif;padding:24px'>"
                            + "<h2>Gmail Connected: " + email + "</h2>"
                            + "<p>Refresh token encrypted with your local AES-256-GCM vault. You may close this tab and return to FinVault.</p>"
                            + "</body></html>"
            );
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body("OAuth Error: " + ex.getMessage());
        }
    }

    @PostMapping("/jobs/{id}/stop")
    public ResponseEntity<Map<String, Object>> stopJob(@PathVariable Long id) {
        return ResponseEntity.ok(localMailboxSyncService.stopJob(id));
    }

    @PostMapping("/sync")
    public ResponseEntity<?> triggerSync(@RequestBody SyncRequest req) {
        try {
            return ResponseEntity.accepted().body(
                    syncService.startSyncAsync(req.accountId(), req.yearsBack(), req.includeEmailBodies(), req.focusScope())
            );
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
        }
    }

    public record SyncRequest(Long accountId, int yearsBack, boolean includeEmailBodies, String focusScope) {
    }
}
