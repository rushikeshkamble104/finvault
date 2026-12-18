package com.finvault.gmail;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/local-mail")
public class LocalMailboxController {

    private final LocalMailboxSyncService localMailboxSyncService;

    public LocalMailboxController(LocalMailboxSyncService localMailboxSyncService) {
        this.localMailboxSyncService = localMailboxSyncService;
    }

    @GetMapping("/discover")
    public Map<String, Object> discover() {
        return localMailboxSyncService.discover();
    }

    @PostMapping("/import")
    public ResponseEntity<?> importMailbox(@RequestBody LocalMailboxImportRequest req) {
        try {
            return ResponseEntity.accepted().body(
                    localMailboxSyncService.startImportAsync(req.sourcePath(), req.afterDate(), req.maxMessages(), req.focusScope())
            );
        } catch (Exception ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", ex.getMessage()));
        }
    }

    public record LocalMailboxImportRequest(String sourcePath, String afterDate, int maxMessages, String focusScope) {
    }
}
