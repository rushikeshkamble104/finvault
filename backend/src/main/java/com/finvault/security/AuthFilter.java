package com.finvault.security;

import com.finvault.config.AppProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.Set;

/**
 * Security filter applying HTTP hardening headers, resolving HttpOnly cookie or Bearer
 * user sessions into PRINCIPAL_ATTR, and blocking unauthenticated API access.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AuthFilter extends OncePerRequestFilter {

    public static final String PRINCIPAL_ATTR = "fvPrincipal";
    public static final String SESSION_COOKIE = "fv_session";

    private static final Set<String> PUBLIC_PATHS = Set.of(
            "/api/health",
            "/actuator/health",
            "/api/auth/status",
            "/api/auth/register",
            "/api/auth/signup",
            "/api/auth/login",
            "/api/auth/pin-login",
            "/api/auth/refresh",
            "/api/auth/logout",
            "/api/gmail/oauth/callback"
    );

    private final AuthService authService;
    private final AppProperties properties;

    public AuthFilter(AuthService authService) {
        this(authService, null);
    }

    @Autowired
    public AuthFilter(AuthService authService, AppProperties properties) {
        this.authService = authService;
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        String uri = request.getRequestURI();
        if (uri.startsWith("/api/")) {
            response.setHeader("Cache-Control", "no-store");
        }

        boolean isPreflight = "OPTIONS".equalsIgnoreCase(request.getMethod());
        if (uri.startsWith("/api/") && !isPreflight) {
            if (authService != null) {
                extractRawToken(request).flatMap(token -> {
                    try {
                        return authService.resolveAccessToken(token);
                    } catch (Exception ignored) {
                        return Optional.empty();
                    }
                }).ifPresent(principal -> request.setAttribute(PRINCIPAL_ATTR, principal));
            }

            boolean desktopTokenValid = false;
            String apiToken = properties != null && properties.apiToken() != null ? properties.apiToken().trim() : "";
            boolean authRequired = properties == null || properties.isAuthRequired();
            if (!authRequired && !apiToken.isEmpty()) {
                String supplied = request.getHeader("X-FinVault-Token");
                if (supplied != null && MessageDigest.isEqual(
                        supplied.trim().getBytes(StandardCharsets.UTF_8),
                        apiToken.getBytes(StandardCharsets.UTF_8)
                )) {
                    desktopTokenValid = true;
                }
            }

            if (!PUBLIC_PATHS.contains(uri) && request.getAttribute(PRINCIPAL_ATTR) == null && !desktopTokenValid) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType("application/json");
                response.getWriter().write("{\"error\":\"Authentication required. Please sign in.\"}");
                return;
            }
        }

        filterChain.doFilter(request, response);
    }

    public static Optional<String> extractRawToken(HttpServletRequest req) {
        String auth = req.getHeader("Authorization");
        if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String t = auth.substring(7).trim();
            if (!t.isEmpty()) return Optional.of(t);
        }
        String custom = req.getHeader("X-Session-Token");
        if (custom != null && !custom.isBlank()) {
            return Optional.of(custom.trim());
        }
        Cookie[] cookies = req.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (SESSION_COOKIE.equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
                    return Optional.of(c.getValue().trim());
                }
            }
        }
        return Optional.empty();
    }
}
