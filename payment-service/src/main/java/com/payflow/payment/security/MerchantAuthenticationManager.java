package com.payflow.payment.security;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Component
public class MerchantAuthenticationManager implements AuthenticationManager {

    private final JdbcTemplate jdbc;

    public MerchantAuthenticationManager(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Authentication authenticate(Authentication request) {
        if (!(request.getCredentials() instanceof String key) || !key.matches("[0-9a-f]{64}")) {
            throw new BadCredentialsException("Invalid API key.");
        }

        UUID merchantId = jdbc.queryForList(
                "select merchant_id from merchant_api_keys where key_hash = ?", UUID.class, hash(key))
                .stream().findFirst().orElseThrow(() -> new BadCredentialsException("Invalid API key."));

        return UsernamePasswordAuthenticationToken.authenticated(
                merchantId, null, List.of(new SimpleGrantedAuthority("ROLE_MERCHANT")));
    }

    // Keys are random 256-bit tokens, not user-selected passwords.
    private String hash(String key) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(key.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
