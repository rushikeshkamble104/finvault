package com.finvault.gmail;

import com.finvault.security.AuthController;
import com.finvault.worker.PythonWorkerClient;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/local-mail")
public class LocalMailboxController {

    private final LocalMailboxSyncService localMailboxSyncService;
    private final PythonWorkerClient workerClient;

    public LocalMailboxController(LocalMailboxSyncService localMailboxSyncService, PythonWorkerClient workerClient) {
        this.localMailboxSyncService = localMailboxSyncService;
        this.workerClient = workerClient;
    }

    @GetMapping("/discover")
    public Map<String, Object> discover() {
        return localMailboxSyncService.discover();
    }

    @PostMapping("/import")
    public ResponseEntity<?> importMailbox(@RequestBody LocalMailboxImportRequest req, HttpServletRequest httpReq) {
        try {
            Long userId = AuthController.extractUserId(httpReq).orElse(null);
            return ResponseEntity.accepted().body(
                    localMailboxSyncService.startImportAsync(userId, req.sourcePath(), req.afterDate(), req.maxMessages(), req.focusScope())
            );
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/imap/test")
    public ResponseEntity<?> testImap(@RequestBody ImapSyncRequest req) {
        try {
            return ResponseEntity.ok(workerClient.testImap(toWorkerPayload(req)));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
        }
    }

    @PostMapping("/imap/sync")
    public ResponseEntity<?> startImap(@RequestBody ImapSyncRequest req) {
        try {
            return ResponseEntity.accepted().body(workerClient.startImapSync(toWorkerPayload(req)));
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
        }
    }

    @GetMapping("/imap/progress")
    public Map<String, Object> imapProgress() {
        return workerClient.getImapProgress();
    }

    @PostMapping("/imap/stop")
    public Map<String, Object> stopImap() {
        return workerClient.stopImapSync();
    }

    private Map<String, Object> toWorkerPayload(ImapSyncRequest req) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("email", req.email() == null ? "" : req.email().trim());
        m.put("app_password", req.appPassword() == null ? "" : req.appPassword());
        m.put("host", req.host() == null || req.host().isBlank() ? "imap.gmail.com" : req.host().trim());
        m.put("port", req.port() <= 0 ? 993 : req.port());
        m.put("folder", req.folder() == null || req.folder().isBlank() ? "INBOX" : req.folder().trim());
        if (req.sinceDate() != null && !req.sinceDate().isBlank()) m.put("since_date", req.sinceDate().trim());
        m.put("max_messages", req.maxMessages() <= 0 ? 20000 : req.maxMessages());
        return m;
    }

    public record LocalMailboxImportRequest(String sourcePath, String afterDate, int maxMessages, String focusScope) {
    }

    public record ImapSyncRequest(
            String email,
            String appPassword,
            String host,
            int port,
            String folder,
            String sinceDate,
            int maxMessages
    ) {
    }
}
