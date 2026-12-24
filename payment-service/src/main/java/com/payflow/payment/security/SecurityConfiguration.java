package com.payflow.payment.security;

import com.payflow.payment.monitoring.PayFlowMetrics;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.access.intercept.AuthorizationFilter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Configuration
public class SecurityConfiguration {

    @Bean
    @Order(1)
    SecurityFilterChain monitoring(HttpSecurity http, @Value("${payflow.monitoring.token}") String token)
            throws Exception {
        byte[] expected = token.matches("[a-fA-F0-9]{64}")
                ? ("Bearer " + token).getBytes(StandardCharsets.US_ASCII) : null;
        return http.securityMatcher("/actuator/prometheus")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/actuator/prometheus").access((user, context) -> {
                            var headers = context.getRequest().getHeaders("Authorization");
                            boolean allowed = expected != null && context.getRequest().getHeader("X-API-Key") == null
                                    && headers.hasMoreElements()
                                    && MessageDigest.isEqual(expected, headers.nextElement().getBytes(StandardCharsets.UTF_8))
                                    && !headers.hasMoreElements();
                            return new AuthorizationDecision(allowed);
                        })
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> {
                    response.setHeader("WWW-Authenticate", "Bearer");
                    response.setStatus(401);
                }))
                .build();
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, AuthenticationManager authenticationManager,
                                            MerchantRateLimiter limiter, PayFlowMetrics metrics)
            throws Exception {
        return http
                // The API uses an explicit request header and no browser-managed credentials.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .addFilterBefore(new ApiKeyFilter(authenticationManager), AnonymousAuthenticationFilter.class)
                .addFilterAfter(new MerchantRateLimitFilter(limiter, metrics), AuthorizationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers("/api/v1/payments", "/api/v1/payments/**").hasRole("MERCHANT")
                        .requestMatchers("/api/v1/wallets", "/api/v1/wallets/**").hasRole("MERCHANT")
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> {
                            response.setStatus(401);
                            response.setHeader("WWW-Authenticate", "ApiKey realm=\"PayFlow\"");
                            response.setContentType("application/json");
                            response.getWriter().write("{\"status\":401,\"message\":\"A valid API key is required.\"}");
                        })
                        .accessDeniedHandler((request, response, exception) -> {
                            response.setStatus(403);
                            response.setContentType("application/json");
                            response.getWriter().write("{\"status\":403,\"message\":\"Access denied.\"}");
                        }))
                .build();
    }
}
