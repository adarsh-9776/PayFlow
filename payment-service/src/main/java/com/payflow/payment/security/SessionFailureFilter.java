package com.payflow.payment.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

// Wrap Spring Session itself, including failures before controller dispatch.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class SessionFailureFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (DataAccessException | ServletException exception) {
            Throwable cause = exception;
            while (!(cause instanceof DataAccessException) && cause.getCause() != null) cause = cause.getCause();
            if (!(cause instanceof DataAccessException)) throw exception;
            if (!response.isCommitted()) {
                response.resetBuffer();
                response.setHeader("Cache-Control", "no-store");
                BrowserSessionFilter.reject(response, 503);
            }
        }
    }
}
