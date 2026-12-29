package com.finvault.security;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthAndSecurityTest {

    @Test
    void passwordPinHasherCreatesUniqueSaltsAndConstantTimeMatches() {
        var h1 = PasswordPinHasher.hash("MyStrongPass#2026");
        var h2 = PasswordPinHasher.hash("MyStrongPass#2026");
        assertThat(h1.saltB64()).isNotEqualTo(h2.saltB64());
        assertThat(h1.iterations()).isEqualTo(600_000);
        assertThat(PasswordPinHasher.verify("MyStrongPass#2026", h1.hashB64(), h1.saltB64(), h1.iterations())).isTrue();
        assertThat(PasswordPinHasher.verify("WrongPass", h1.hashB64(), h1.saltB64(), h1.iterations())).isFalse();
        assertThat(PasswordPinHasher.verify("MyStrongPass#2026", h1.hashB64(), h1.saltB64(), 10_000)).isFalse();
    }

    @Test
    void authFilterBlocksProtectedApiWithoutSessionWhileAllowingAuthRoutes() throws Exception {
        AuthFilter filter = new AuthFilter(null);

        for (String protectedPath : new String[]{"/api/portfolio/summary", "/api/security/delete-account"}) {
            MockHttpServletRequest protectedReq = new MockHttpServletRequest("POST", protectedPath);
            MockHttpServletResponse protectedResp = new MockHttpServletResponse();
            filter.doFilter(protectedReq, protectedResp, new MockFilterChain());
            assertThat(protectedResp.getStatus()).isEqualTo(401);
            assertThat(protectedResp.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(protectedResp.getHeader("X-Frame-Options")).isEqualTo("DENY");
            assertThat(protectedResp.getHeader("Cache-Control")).isEqualTo("no-store");
        }

        for (String publicPath : new String[]{"/api/health", "/api/auth/status", "/api/auth/login", "/api/auth/pin-login", "/api/auth/register"}) {
            MockHttpServletRequest pubReq = new MockHttpServletRequest("GET", publicPath);
            MockHttpServletResponse pubResp = new MockHttpServletResponse();
            filter.doFilter(pubReq, pubResp, new MockFilterChain());
            assertThat(pubResp.getStatus()).isEqualTo(200);
        }
    }

    @Test
    void deleteAccountRejectsBadConfirmationAndWrongPassword() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SecurityAuditService audit = mock(SecurityAuditService.class);
        AuthService service = new AuthService(jdbc, audit);

        var pw = PasswordPinHasher.hash("CorrectHorse#99");
        Map<String, Object> pwRow = new HashMap<>();
        pwRow.put("email", "test@example.com");
        pwRow.put("password_hash", pw.hashB64());
        pwRow.put("password_salt_b64", pw.saltB64());
        pwRow.put("password_iterations", pw.iterations());
        when(jdbc.queryForMap(contains("password_hash"), eq(42L))).thenReturn(pwRow);

        assertThatThrownBy(() -> service.deleteAccount(42L, "CorrectHorse#99", "remove"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DELETE");

        assertThatThrownBy(() -> service.deleteAccount(42L, "WrongPassword!", "DELETE"))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("incorrect");

        verify(jdbc, never()).update(contains("DELETE FROM"), any(Object[].class));
        verify(audit, never()).log(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void deleteAccountErasesAllUserDataAndWipesSharedVaultForLastUser() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SecurityAuditService audit = mock(SecurityAuditService.class);
        AuthService service = new AuthService(jdbc, audit);

        var pw = PasswordPinHasher.hash("CorrectHorse#99");
        when(jdbc.queryForMap(contains("password_hash"), eq(7L))).thenReturn(Map.of(
                "email", "owner@example.com",
                "password_hash", pw.hashB64(),
                "password_salt_b64", pw.saltB64(),
                "password_iterations", pw.iterations()
        ));
        when(jdbc.queryForMap(contains("SELECT username, email"), eq(7L))).thenReturn(Map.of(
                "username", "owner",
                "email", "owner@example.com"
        ));
        Map<String, Object> docRow = new HashMap<>();
        docRow.put("file_path_locked", "/tmp/fv/_locked/a.pdf");
        docRow.put("file_path_unlocked", "/tmp/fv/HDFC/a.pdf");
        when(jdbc.queryForList(contains("FROM documents WHERE user_id"), eq(7L))).thenReturn(List.of(docRow));
        when(jdbc.queryForObject("SELECT COUNT(*) FROM app_users", Integer.class)).thenReturn(0);

        AuthService.DeleteAccountResult res = service.deleteAccount(7L, "CorrectHorse#99", " delete ");

        assertThat(res.deleted()).isTrue();
        assertThat(res.isLastUser()).isTrue();
        assertThat(res.filePathsToDelete()).containsExactlyInAnyOrder("/tmp/fv/_locked/a.pdf", "/tmp/fv/HDFC/a.pdf");
        verify(jdbc).update("DELETE FROM budget_line_items WHERE plan_id IN (SELECT id FROM budget_plans WHERE user_id = ?)", 7L);
        verify(jdbc).update("DELETE FROM transactions WHERE user_id = ?", 7L);
        verify(jdbc).update("DELETE FROM app_users WHERE id = ?", 7L);
        verify(jdbc).update("DELETE FROM vault_secrets");
        verify(jdbc).update("DELETE FROM vault_config");
        verify(jdbc).update("DELETE FROM app_settings");
        verify(jdbc).update("DELETE FROM security_audit_logs");
        verify(audit, never()).log(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void deleteAccountKeepsSharedVaultWhenAnotherUserRemains() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SecurityAuditService audit = mock(SecurityAuditService.class);
        AuthService service = new AuthService(jdbc, audit);

        var pw = PasswordPinHasher.hash("SecondUser#99");
        when(jdbc.queryForMap(contains("password_hash"), eq(8L))).thenReturn(Map.of(
                "email", "second@example.com",
                "password_hash", pw.hashB64(),
                "password_salt_b64", pw.saltB64(),
                "password_iterations", pw.iterations()
        ));
        when(jdbc.queryForMap(contains("SELECT username, email"), eq(8L))).thenReturn(Map.of(
                "username", "second_u",
                "email", "second@example.com"
        ));
        when(jdbc.queryForList(contains("FROM documents WHERE user_id"), eq(8L))).thenReturn(List.of());
        when(jdbc.queryForObject("SELECT COUNT(*) FROM app_users", Integer.class)).thenReturn(1);

        AuthService.DeleteAccountResult res = service.deleteAccount(8L, "SecondUser#99", "DELETE");

        assertThat(res.deleted()).isTrue();
        assertThat(res.isLastUser()).isFalse();
        verify(jdbc, never()).update("DELETE FROM vault_secrets");
        verify(jdbc, never()).update("DELETE FROM vault_config");
        verify(jdbc, never()).update("DELETE FROM app_settings");
        verify(jdbc).update(
                "DELETE FROM security_audit_logs WHERE LOWER(actor) = LOWER(?) OR LOWER(actor) = LOWER(?)",
                "second@example.com",
                "second_u"
        );
    }
}
