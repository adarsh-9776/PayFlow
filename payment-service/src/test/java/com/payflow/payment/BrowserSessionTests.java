package com.payflow.payment;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "test.stub-rate-limiter=false", "payflow.browser.origin=http://127.0.0.1:5173",
        "spring.data.redis.timeout=500ms", "spring.data.redis.connect-timeout=500ms"})
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class BrowserSessionTests {
    private static final String ORIGIN = "http://127.0.0.1:5173";
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.2.3-alpine").withExposedPorts(6379);
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String PASSWORD = TestMerchant.randomKey();
    private static final Pbkdf2PasswordEncoder ENCODER = new Pbkdf2PasswordEncoder("", 16, 600_000,
            Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    private final String base;
    private final JdbcTemplate jdbc;
    private final TestMerchant merchant;
    private final String username = UUID.randomUUID().toString();
    private final SessionRepository<? extends Session> sessions;
    private final StringRedisTemplate redis;
    private String cookie;
    private String csrf;

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        REDIS.start();
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("spring.data.redis.password", () -> "");
    }

    @AfterAll
    static void stopRedis() {
        REDIS.stop();
    }

    BrowserSessionTests(Environment env, JdbcTemplate jdbc, SessionRepository<? extends Session> sessions,
                        StringRedisTemplate redis) {
        this.base = "http://127.0.0.1:" + env.getRequiredProperty("local.server.port") + "/api/v1/";
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.redis = redis;
        merchant = new TestMerchant(jdbc);
        jdbc.update("insert into merchant_accounts(merchant_id,username,password_hash) values (?,?,?)",
                merchant.id, username, ENCODER.encode(PASSWORD));
    }

    private HttpResponse<String> send(String path, String body, String origin, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(6));
        if (cookie != null) request.header("Cookie", cookie);
        if (csrf != null) request.header("X-CSRF-TOKEN", csrf);
        if (origin != null) request.header("Origin", origin);
        if (key != null) request.header("X-API-Key", key);
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> call(String path, String body) throws Exception {
        return send(path, body, ORIGIN, null);
    }

    private String credentials(String password) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
    }

    private void bootstrap(boolean expected) throws Exception {
        var response = call("auth/session", null);
        assertThat(response.statusCode()).isEqualTo(200);
        if (cookie == null) {
            String header = response.headers().firstValue("Set-Cookie").orElseThrow();
            assertThat(header.contains("HttpOnly") && header.contains("SameSite=Strict")).isTrue();
            cookie = header.split(";")[0];
        }
        var data = new ObjectMapper().readTree(response.body());
        assertThat(data.get("authenticated").asBoolean()).isEqualTo(expected);
        csrf = data.get("csrfToken").asString();
    }

    private void login() throws Exception {
        bootstrap(false);
        String previous = csrf;
        var result = call("auth/login", credentials(PASSWORD));
        assertThat(result.statusCode()).isEqualTo(204);
        String replacement = result.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
        assertThat(replacement.equals(cookie)).isFalse();
        cookie = replacement;
        bootstrap(true);
        assertThat(previous.equals(csrf)).isFalse();
    }

    @Test
    void loginRotatesSessionAndLogoutInvalidatesIt() throws Exception {
        login();
        assertThat(call("wallets", null).statusCode()).isEqualTo(200);
        var logout = call("auth/logout", "{}");
        assertThat(logout.statusCode()).isEqualTo(204);
        assertThat(logout.headers().allValues("Set-Cookie").stream()
                .anyMatch(value -> value.startsWith("PAYFLOW_LOCAL=;") && value.contains("Max-Age=0"))).isTrue();
        assertThat(call("wallets", null).statusCode()).isEqualTo(401);
    }

    @Test
    void duplicateSessionCookiesAndPreLoginTokensCannotAuthorizeRequests() throws Exception {
        bootstrap(false);
        String anonymousToken = csrf;
        login();
        String activeToken = csrf;
        csrf = anonymousToken;
        assertThat(call("wallets", null).statusCode()).isEqualTo(403);
        csrf = activeToken;
        cookie += "; " + cookie;
        assertThat(call("wallets", null).statusCode()).isEqualTo(403);
    }

    @Test
    void ownershipIsFixedAndVersionRotationRevokesTheSession() throws Exception {
        login();
        assertThatThrownBy(() -> jdbc.update("update merchant_accounts set merchant_id=? where username=?",
                UUID.randomUUID(), username)).hasMessageContaining("Merchant ownership cannot be reassigned");
        jdbc.update("update merchant_accounts set session_version=default where username=?", username);
        assertThat(call("wallets", null).statusCode()).isEqualTo(401);
    }

    @Test
    void directPeerQuotaAppliesAcrossUsernames() throws Exception {
        bootstrap(false);
        String key = "payflow:login:peer:127.0.0.1";
        redis.opsForValue().set(key, "59", Duration.ofMinutes(1));
        try {
            assertThat(call("auth/login", credentials("wrong")).statusCode()).isEqualTo(401);
            assertThat(call("auth/login", credentials(PASSWORD).replace(username, "another")).statusCode()).isEqualTo(429);
            assertThat(redis.getExpire(key)).isBetween(1L, 60L);
        } finally {
            redis.delete(key);
        }
    }

    @Test
    void invalidPasswordsAreGenericAndLoginAttemptsAreBounded() throws Exception {
        bootstrap(false);
        assertThat(ENCODER.matches(PASSWORD, jdbc.queryForObject(
                "select password_hash from merchant_accounts where username=?", String.class, username))).isTrue();
        for (int i = 0; i < 10; i++) {
            var result = call("auth/login", credentials("wrong"));
            assertThat(result.statusCode()).isEqualTo(401);
            assertThat(result.body()).contains("Invalid username or password").doesNotContain(username);
        }
        var limited = call("auth/login", credentials(PASSWORD).replace(username, " " + username.toUpperCase() + " "));
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValueAsLong("Retry-After").orElseThrow()).isPositive();
    }

    @Test
    void csrfAndOriginProtectLoginWalletWritesAndLogout() throws Exception {
        assertThat(call("auth/login", credentials(PASSWORD)).statusCode()).isEqualTo(403);
        login();
        String token = csrf;
        String wallet = "{\"currency\":\"INR\"}";
        csrf = null;
        assertThat(call("wallets", wallet).statusCode()).isEqualTo(403);
        assertThat(call("auth/logout", "{}").statusCode()).isEqualTo(403);
        csrf = "invalid";
        assertThat(call("wallets", wallet).statusCode()).isEqualTo(403);
        csrf = token;
        assertThat(send("wallets", wallet, "https://foreign.invalid", null).statusCode()).isEqualTo(403);
        assertThat(send("wallets", wallet, null, null).statusCode()).isEqualTo(403);
        assertThat(call("wallets", wallet).statusCode()).isEqualTo(201);
    }

    @Test
    void sessionAndApiKeyCannotOverrideEachOther() throws Exception {
        login();
        var other = new TestMerchant(jdbc);
        assertThat(send("wallets", null, null, other.key).statusCode()).isEqualTo(403);
        assertThat(call("wallets", "{\"currency\":\"USD\"}").statusCode()).isEqualTo(201);
        cookie = null;
        csrf = null;
        assertThat(send("wallets", null, null, other.key).body()).doesNotContain("USD");
        var own = send("wallets", null, null, merchant.key);
        assertThat(own.statusCode()).isEqualTo(200);
        assertThat(own.body()).contains("USD");
    }

    @Test
    void disablingTheAccountRevokesAnActiveSession() throws Exception {
        login();
        jdbc.update("update merchant_accounts set enabled=false where username=?", username);
        assertThat(call("payments", null).statusCode()).isEqualTo(401);
    }

    @Test
    void redisSessionHasAnIdleTimeoutAndCannotBeReusedAfterExpiry() throws Exception {
        login();
        var id = new String(Base64.getDecoder().decode(cookie.split("=", 2)[1]), StandardCharsets.UTF_8);
        assertThat(sessions.findById(id).getMaxInactiveInterval()).isEqualTo(Duration.ofMinutes(15));
        String key = redis.keys("*:sessions:" + id).iterator().next();
        redis.expire(key, Duration.ofMillis(100));
        await().atMost(Duration.ofSeconds(3)).until(() -> !redis.hasKey(key));
        assertThat(call("wallets", null).statusCode()).isEqualTo(401);
    }

    @Test
    void oldSessionsExpireEvenWithRecentActivity() throws Exception {
        login();
        var id = new String(Base64.getDecoder().decode(cookie.split("=", 2)[1]), StandardCharsets.UTF_8);
        String key = redis.keys("*:sessions:" + id).iterator().next();
        long old = System.currentTimeMillis() - Duration.ofHours(9).toMillis();
        var serialized = org.springframework.data.redis.serializer.RedisSerializer.java().serialize(old);
        redis.execute((org.springframework.data.redis.core.RedisCallback<Boolean>) connection ->
                connection.hashCommands().hSet(key.getBytes(StandardCharsets.UTF_8),
                        "creationTime".getBytes(StandardCharsets.UTF_8), serialized));
        assertThat(sessions.findById(id).getCreationTime().toEpochMilli()).isEqualTo(old);
        assertThat(call("wallets", null).statusCode()).isEqualTo(401);
    }

    @Test
    void sessionStorageFailureBlocksWrites() throws Exception {
        login();
        var docker = REDIS.getDockerClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            var result = call("wallets", "{\"currency\":\"USD\"}");
            assertThat(result.statusCode()).isEqualTo(503);
            assertThat(result.body()).doesNotContain("Redis", "Exception");
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
        await().atMost(Duration.ofSeconds(8)).until(() -> call("wallets", null).statusCode() == 200);
        assertThat(call("wallets", null).body()).doesNotContain("USD");
    }
}
