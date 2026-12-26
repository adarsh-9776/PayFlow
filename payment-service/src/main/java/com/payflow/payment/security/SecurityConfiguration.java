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
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.CookieSerializer;
import java.util.Arrays;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Configuration
public class SecurityConfiguration {

    private final String origin;
    private final boolean local;

    public SecurityConfiguration(@Value("${payflow.browser.origin:}") String origin) {
        this.origin = origin;
        this.local = origin.matches("http://127[.]0[.]0[.]1:[0-9]{1,5}");
        if (!origin.isEmpty() && !local && !origin.matches("https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?")) {
            throw new IllegalArgumentException("Expected an HTTPS browser origin or explicit loopback development origin.");
        }
    }

    @Bean
    CookieSerializer cookieSerializer() {
        var cookie = new DefaultCookieSerializer();
        cookie.setCookieName(local ? "PAYFLOW_LOCAL" : "__Host-PAYFLOW");
        cookie.setCookiePath("/");
        cookie.setUseSecureCookie(!local);
        cookie.setUseHttpOnlyCookie(true);
        cookie.setSameSite("Strict");
        return cookie;
    }

    @Bean
    @Order(2)
    SecurityFilterChain browser(HttpSecurity http, BrowserAccounts accounts, MerchantRateLimiter limiter,
                                PayFlowMetrics metrics) throws Exception {
        return http.securityMatcher(request -> {
                    String path = request.getServletPath();
                    if (path.startsWith("/api/v1/auth/")) return true;
                    return path.startsWith("/api/v1/") && request.getCookies() != null &&
                            Arrays.stream(request.getCookies()).anyMatch(cookie ->
                                    cookie.getName().equals(local ? "PAYFLOW_LOCAL" : "__Host-PAYFLOW"));
                })
                .securityContext(context -> context.securityContextRepository(
                        new org.springframework.security.web.context.NullSecurityContextRepository()))
                .requestCache(cache -> cache.disable())
                .logout(logout -> logout.disable())
                // Bind dashboard reads to the same tab's session as well as protecting writes.
                .csrf(csrf -> csrf.requireCsrfProtectionMatcher(request ->
                        !("GET".equals(request.getMethod()) && "/api/v1/auth/session".equals(request.getServletPath()))))
                .addFilterBefore(new BrowserSessionFilter(accounts, origin), CsrfFilter.class)
                .addFilterAfter(new MerchantRateLimitFilter(limiter, metrics), AuthorizationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/v1/auth/session").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers("/api/v1/auth/logout", "/api/v1/payments", "/api/v1/payments/**",
                                "/api/v1/wallets", "/api/v1/wallets/**").hasRole("MERCHANT")
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) -> BrowserSessionFilter.reject(response, 401))
                        .accessDeniedHandler((request, response, ex) -> BrowserSessionFilter.reject(response, 403)))
                .build();
    }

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
                // Only stateless requests reach this chain.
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
