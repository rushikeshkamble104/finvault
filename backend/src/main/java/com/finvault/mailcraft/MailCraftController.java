package com.finvault.mailcraft;

import com.finvault.gmail.LocalMailboxSyncService;
import com.finvault.security.AuthController;
import com.finvault.worker.PythonWorkerClient;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * OS-aware MailCraft backend bridge: detects macOS/Windows/Linux, installs the official
 * verified UCSLabs/mailcraft release on explicit request, launches MailCraft for native
 * passwordless Google/Microsoft sign-in, and syncs mailbox.mailcraft into PostgreSQL.
 */
@RestController
@RequestMapping("/api/mailcraft")
public class MailCraftController {

    private final PythonWorkerClient workerClient;
    private final LocalMailboxSyncService localMailboxSyncService;

    public MailCraftController(
            PythonWorkerClient workerClient,
            LocalMailboxSyncService localMailboxSyncService
    ) {
        this.workerClient = workerClient;
        this.localMailboxSyncService = localMailboxSyncService;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return workerClient.getMailCraftStatus();
    }

    @PostMapping("/install")
    public ResponseEntity<?> install(@RequestBody(required = false) InstallRequest req) {
        try {
            String target = req == null ? "app" : req.target();
            return ResponseEntity.accepted().body(workerClient.startMailCraftInstall(target));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/install/status")
    public Map<String, Object> installStatus() {
        return workerClient.getMailCraftInstallStatus();
    }

    @PostMapping("/open")
    public ResponseEntity<?> open() {
        try {
            return ResponseEntity.ok(workerClient.openMailCraft());
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/sync")
    public ResponseEntity<?> sync(@RequestBody(required = false) SyncRequest req, HttpServletRequest httpReq) {
        try {
            Long userId = AuthController.extractUserId(httpReq).orElse(null);
            Map<String, Object> status = workerClient.getMailCraftStatus();
            String mailboxPath = status != null && status.get("mailboxPath") != null
                    ? String.valueOf(status.get("mailboxPath"))
                    : "";
            if (mailboxPath.isBlank()) {
                return ResponseEntity.status(HttpStatus.PRECONDITION_REQUIRED).body(Map.of(
                        "error", "No MailCraft mailbox found yet. Click Sign in with MailCraft first to connect your email account."
                ));
            }
            String afterDate = req == null ? null : req.afterDate();
            int maxMessages = req == null || req.maxMessages() <= 0 ? 0 : req.maxMessages();
            String focusScope = req == null || req.focusScope() == null || req.focusScope().isBlank()
                    ? "ALL" : req.focusScope();
            return ResponseEntity.accepted().body(
                    localMailboxSyncService.startImportAsync(userId, mailboxPath, afterDate, maxMessages, focusScope)
            );
        } catch (Exception ex) {
            return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
        }
    }

    public record InstallRequest(String target) {
    }

    public record SyncRequest(String afterDate, int maxMessages, String focusScope) {
    }
}
