package com.payflow.payment.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
public class MerchantRateLimiter {

    private final StringRedisTemplate redis;
    private final DefaultRedisScript<List> script;
    private final int limit;
    private final long windowMillis;

    public MerchantRateLimiter(StringRedisTemplate redis, @Value("${payflow.rate.limit}") int limit,
                               @Value("${payflow.rate.window-seconds}") int windowSeconds) {
        if (limit < 1 || windowSeconds < 1) {
            throw new IllegalArgumentException("The rate limit and window duration must be positive.");
        }
        this.redis = redis;
        this.limit = limit;
        this.windowMillis = windowSeconds * 1000L;
        this.script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("merchant-rate-limit.lua"));
        script.setResultType(List.class);
    }

    public record Decision(boolean allowed, int limit, long remaining, long retrySeconds) {
    }

    public Decision check(UUID merchantId) {
        return check("payflow:rate:v1:" + merchantId, limit, windowMillis);
    }

    Decision login(String peer, String username) {
        var source = check("payflow:login:peer:" + peer, 60, 60_000);
        return source.allowed() ? check("payflow:login:user:" + username, 10, 60_000) : source;
    }

    private Decision check(String key, int limit, long windowMillis) {
        List<?> result = redis.execute(script, List.of(key), Integer.toString(limit), Long.toString(windowMillis));
        if (result == null || result.size() != 3) {
            throw new IllegalStateException("Invalid rate limit result.");
        }
        long ttl = (Long) result.get(2);
        return new Decision(Long.valueOf(1).equals(result.get(0)), limit, (Long) result.get(1),
                Math.max(1, (ttl + 999) / 1000));
    }
}
