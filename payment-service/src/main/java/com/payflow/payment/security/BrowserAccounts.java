package com.payflow.payment.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.UUID;

@Service
public class BrowserAccounts {
    private final JdbcTemplate jdbc;
    private final Pbkdf2PasswordEncoder encoder = new Pbkdf2PasswordEncoder("", 16, 600_000,
            Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);

    public BrowserAccounts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Identity(UUID merchantId, UUID version) {}

    static String normalize(String username) {
        return username == null || username.length() > 128 ? "" : username.strip().toLowerCase(Locale.ROOT);
    }

    Identity authenticate(String username, String password) {
        if (password == null || password.isEmpty() || password.length() > 256) return null;
        var rows = jdbc.queryForList("""
                SELECT merchant_id, password_hash, session_version
                FROM merchant_accounts WHERE username = ? AND enabled
                """, username);
        // Unknown and disabled users incur the same password derivation cost.
        String hash = rows.isEmpty() ? "0".repeat(96) : (String) rows.getFirst().get("password_hash");
        if (!encoder.matches(password, hash) || rows.isEmpty()) return null;
        var row = rows.getFirst();
        return new Identity((UUID) row.get("merchant_id"), (UUID) row.get("session_version"));
    }

    boolean current(UUID merchant, UUID version) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM merchant_accounts
                WHERE merchant_id = ? AND enabled AND session_version = ?)
                """, Boolean.class, merchant, version));
    }
}
