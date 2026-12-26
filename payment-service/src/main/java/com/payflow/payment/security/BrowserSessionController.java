package com.payflow.payment.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
public class BrowserSessionController {
    private final BrowserAccounts accounts;
    private final MerchantRateLimiter limiter;

    public BrowserSessionController(BrowserAccounts accounts, MerchantRateLimiter limiter) {
        this.accounts = accounts;
        this.limiter = limiter;
    }

    public record Login(String username, String password) {
        @Override public String toString() { return "Login[redacted]"; }
    }

    @GetMapping("/session")
    public Map<String, Object> session(HttpServletRequest request, CsrfToken csrf) {
        return Map.of("authenticated", request.getUserPrincipal() != null, "csrfToken", csrf.getToken());
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody Login login, HttpServletRequest request) {
        String username = BrowserAccounts.normalize(login.username());
        if (!username.matches("[a-z0-9][a-z0-9._-]{2,63}")) username = "";
        var decision = limiter.login(request.getRemoteAddr(), username);
        if (!decision.allowed()) {
            return ResponseEntity.status(429).header("Retry-After", Long.toString(decision.retrySeconds()))
                    .body(Map.of("status", 429, "message", "Too many login attempts."));
        }
        if (request.getUserPrincipal() != null) return ResponseEntity.status(409).build();
        var identity = accounts.authenticate(username, login.password());
        if (identity == null) {
            return ResponseEntity.status(401).body(Map.of("status", 401, "message", "Invalid username or password."));
        }
        // Discard the anonymous session and its CSRF token before establishing the new identity.
        request.getSession().invalidate();
        var session = request.getSession(true);
        session.setAttribute("merchant", identity.merchantId());
        session.setAttribute("version", identity.version());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        request.getSession().invalidate();
        return ResponseEntity.noContent().build();
    }
}
