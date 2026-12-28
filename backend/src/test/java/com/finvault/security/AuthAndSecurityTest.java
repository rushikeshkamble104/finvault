package com.finvault.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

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

        MockHttpServletRequest protectedReq = new MockHttpServletRequest("GET", "/api/portfolio/summary");
        MockHttpServletResponse protectedResp = new MockHttpServletResponse();
        filter.doFilter(protectedReq, protectedResp, new MockFilterChain());
        assertThat(protectedResp.getStatus()).isEqualTo(401);
        assertThat(protectedResp.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(protectedResp.getHeader("X-Frame-Options")).isEqualTo("DENY");
        assertThat(protectedResp.getHeader("Cache-Control")).isEqualTo("no-store");

        for (String publicPath : new String[]{"/api/health", "/api/auth/status", "/api/auth/login", "/api/auth/pin-login", "/api/auth/register"}) {
            MockHttpServletRequest pubReq = new MockHttpServletRequest("GET", publicPath);
            MockHttpServletResponse pubResp = new MockHttpServletResponse();
            filter.doFilter(pubReq, pubResp, new MockFilterChain());
            assertThat(pubResp.getStatus()).isEqualTo(200);
        }
    }
}
