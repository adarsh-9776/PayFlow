package com.payflow.payment.security;

import com.payflow.payment.monitoring.PayFlowMetrics;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

final class MerchantRateLimitFilter extends OncePerRequestFilter {

    private final MerchantRateLimiter limiter;

    private final PayFlowMetrics metrics;

    MerchantRateLimitFilter(MerchantRateLimiter limiter, PayFlowMetrics metrics) {
        this.metrics = metrics;
        this.limiter = limiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if ("/actuator/health".equals(request.getServletPath()) ||
                request.getServletPath().startsWith("/api/v1/auth/")) {
            chain.doFilter(request, response);
            return;
        }
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID merchantId)) {
            error(response, 403, "Access denied.");
            return;
        }

        MerchantRateLimiter.Decision decision;
        try {
            decision = limiter.check(merchantId);
        } catch (RuntimeException unavailable) {
            metrics.admissionFailed(true);
            error(response, 503, "Service temporarily unavailable.");
            return;
        }

        response.setHeader("X-RateLimit-Limit", Integer.toString(decision.limit()));
        response.setHeader("X-RateLimit-Remaining", Long.toString(decision.remaining()));
        if (!decision.allowed()) {
            metrics.admissionFailed(false);
            response.setHeader("Retry-After", Long.toString(decision.retrySeconds()));
            error(response, 429, "Too many requests.");
            return;
        }
        chain.doFilter(request, response);
    }

    private void error(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":" + status + ",\"message\":\"" + message + "\"}");
    }
}
