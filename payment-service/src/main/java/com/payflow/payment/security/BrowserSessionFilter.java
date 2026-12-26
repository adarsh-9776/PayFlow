package com.payflow.payment.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

final class BrowserSessionFilter extends OncePerRequestFilter {
    private final BrowserAccounts accounts;
    private final String origin;

    BrowserSessionFilter(BrowserAccounts accounts, String origin) {
        this.accounts = accounts;
        this.origin = origin;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        boolean write = !"GET".equals(request.getMethod());
        var origins = Collections.list(request.getHeaders("Origin"));
        boolean ambiguous = request.getCookies() != null && Arrays.stream(request.getCookies())
                .filter(cookie -> cookie.getName().equals("PAYFLOW_LOCAL") || cookie.getName().equals("__Host-PAYFLOW"))
                .count() > 1;
        if (ambiguous || request.getHeader("X-API-Key") != null || request.getHeader("Authorization") != null ||
                "cross-site".equals(request.getHeader("Sec-Fetch-Site")) ||
                ((write || !origins.isEmpty()) && (origin.isBlank() || !origins.equals(List.of(origin))))) {
            reject(response, 403);
            return;
        }

        var session = request.getSession(false);
        if (session != null && session.getAttribute("merchant") instanceof UUID merchant) {
            long age = System.currentTimeMillis() - session.getCreationTime();
            if (age < 0 || age >= Duration.ofHours(8).toMillis() ||
                    !(session.getAttribute("version") instanceof UUID version) || !accounts.current(merchant, version)) {
                session.invalidate();
                reject(response, 401);
                return;
            }
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    merchant, null, List.of(new SimpleGrantedAuthority("ROLE_MERCHANT"))));
            SecurityContextHolder.setContext(context);
        } else if (!request.getServletPath().startsWith("/api/v1/auth/")) {
            reject(response, 401);
            return;
        }
        if ((write || !"/api/v1/auth/session".equals(request.getServletPath())) &&
                Collections.list(request.getHeaders("X-CSRF-TOKEN")).size() != 1) {
            reject(response, 403);
            return;
        }
        chain.doFilter(request, response);
    }

    static void reject(HttpServletResponse response, int status) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":" + status + ",\"message\":\"Session request rejected.\"}");
    }
}
