package com.payflow.payment.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

final class ApiKeyFilter extends OncePerRequestFilter {

    private final AuthenticationManager authenticationManager;

    ApiKeyFilter(AuthenticationManager authenticationManager) {
        this.authenticationManager = authenticationManager;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var keys = request.getHeaders("X-API-Key");
        if (keys.hasMoreElements()) {
            String key = keys.nextElement();
            if (!keys.hasMoreElements()) {
                authenticate(key);
                // Idempotency keys are persisted in plain text.
                if (SecurityContextHolder.getContext().getAuthentication() != null
                        && containsCredential(request, key)) {
                    response.setStatus(400);
                    response.setContentType("application/json");
                    response.getWriter().write("{\"status\":400,\"message\":\"Use a separate idempotency key.\"}");
                    return;
                }
            }
        }
        chain.doFilter(request, response);
    }

    private boolean containsCredential(HttpServletRequest request, String key) {
        var values = request.getHeaders("Idempotency-Key");
        while (values.hasMoreElements()) {
            if (values.nextElement().contains(key)) {
                return true;
            }
        }
        return false;
    }

    private void authenticate(String key) {
        var token = UsernamePasswordAuthenticationToken.unauthenticated("merchant", key);
        try {
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authenticationManager.authenticate(token));
            SecurityContextHolder.setContext(context);
        } catch (AuthenticationException exception) {
            // The security entry point handles missing and invalid credentials identically.
            SecurityContextHolder.clearContext();
        } finally {
            token.eraseCredentials();
        }
    }
}
