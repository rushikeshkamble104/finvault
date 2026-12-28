package com.finvault.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
public class SecurityAuditService {

    private final JdbcTemplate jdbc;

    public SecurityAuditService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void log(String eventType, String actor, String clientMode, String detail) {
        try {
            String safeEvent = truncate(eventType, 64);
            String safeActor = truncate(actor == null || actor.isBlank() ? "anonymous" : actor, 160);
            String safeMode = truncate(clientMode == null ? "" : clientMode, 24);
            String safeDetail = truncate(detail == null ? "" : detail, 500);
            jdbc.update(
                    "INSERT INTO security_audit_logs (event_type, actor, client_mode, detail) VALUES (?, ?, ?, ?)",
                    safeEvent, safeActor, safeMode, safeDetail
            );
        } catch (Exception ignored) {
            // Never block primary request if audit log table isn't ready
        }
    }

    public List<Map<String, Object>> recent(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        return jdbc.queryForList(
                """
                SELECT id, event_type, actor, client_mode, detail, created_at
                FROM security_audit_logs
                ORDER BY id DESC
                LIMIT ?
                """,
                safeLimit
        );
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }
}
