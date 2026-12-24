package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.security.MerchantRateLimiter;
import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.WalletService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestConstructor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
        properties = {"test.stub-rate-limiter=false", "payflow.rate.limit=3", "payflow.rate.window-seconds=10",
                "spring.data.redis.timeout=500ms", "spring.data.redis.connect-timeout=500ms"})
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MerchantRateLimitTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String PASSWORD = TestMerchant.randomKey();
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:8.2.3-alpine")
            .withExposedPorts(6379).withEnv("TEST_PASSWORD", PASSWORD)
            .withCommand("sh", "-c", "printf 'requirepass %s\\n' \"$TEST_PASSWORD\" | redis-server -")
            .waitingFor(Wait.forListeningPort());
    private final String base;
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final WalletService wallets;
    private final TestMerchant merchant;
    private final String counter;
    private final String payment;
    private final String wallet;

    @DynamicPropertySource
    static void redisProperties(DynamicPropertyRegistry registry) {
        REDIS.start();
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("spring.data.redis.password", () -> PASSWORD);
    }

    @AfterAll
    static void stopRedis() {
        REDIS.stop();
    }

    MerchantRateLimitTests(Environment environment, StringRedisTemplate redis, JdbcTemplate jdbc,
                           PaymentService payments, WalletService wallets) {
        this.base = "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port");
        this.redis = redis;
        this.jdbc = jdbc;
        this.payments = payments;
        this.wallets = wallets;
        merchant = new TestMerchant(jdbc);
        counter = "payflow:rate:v1:" + merchant.id;
        payment = "/api/v1/payments/" + UUID.randomUUID();
        wallet = "/api/v1/wallets/" + UUID.randomUUID();
    }

    private HttpResponse<String> send(String path, String key, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(5));
        if (key != null) {
            request.header("X-API-Key", key);
        }
        if (body != null) {
            request.header("Idempotency-Key", "rate-test").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void businessRoutesShareOneQuotaAndOtherMerchantsHaveTheirOwnWindow() throws Exception {
        var created = send("/api/v1/wallets", merchant.key, "{\"currency\":\"INR\"}");
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("X-RateLimit-Limit")).contains("3");
        assertThat(created.headers().firstValue("X-RateLimit-Remaining")).contains("2");
        assertThat(send(payment + "/refunds", merchant.key, null).headers().firstValue("X-RateLimit-Remaining")).contains("1");
        assertThat(send(wallet + "/transfers", merchant.key, null).headers().firstValue("X-RateLimit-Remaining")).contains("0");
        var rejected = send("/api/v1/payments", merchant.key, "{\"amount\":1,\"currency\":\"INR\"}");
        assertThat(rejected.statusCode()).isEqualTo(429);
        assertThat(rejected.body()).isEqualTo("{\"status\":429,\"message\":\"Too many requests.\"}");
        assertThat(rejected.headers().firstValue("X-RateLimit-Remaining")).contains("0");
        assertThat(Integer.parseInt(rejected.headers().firstValue("Retry-After").orElseThrow())).isBetween(1, 10);
        assertThat(redis.opsForValue().get(counter)).isEqualTo("3");
        assertThat(redis.keys("*" + merchant.key + "*")).isEmpty();
        assertThat(redis.getExpire(counter, TimeUnit.MILLISECONDS)).isBetween(1L, 10000L);
        assertThat(send(payment, new TestMerchant(jdbc).key, null).headers().firstValue("X-RateLimit-Remaining")).contains("2");
        assertThat(jdbc.queryForObject("select count(*) from payments where merchant_id = ?", Integer.class, merchant.id)).isZero();
    }

    @Test
    void authenticationAndPublicHealthDoNotConsumeQuota() throws Exception {
        assertThat(send(payment, null, null).statusCode()).isEqualTo(401);
        assertThat(send(wallet, TestMerchant.randomKey(), null).statusCode()).isEqualTo(401);
        for (int i = 0; i < 5; i++) {
            var health = send("/actuator/health", merchant.key, null);
            assertThat(health.statusCode()).isEqualTo(200);
            assertThat(health.headers().firstValue("X-RateLimit-Limit")).isEmpty();
        }
        assertThat(redis.hasKey(counter)).isFalse();
    }

    @Test
    void concurrentHttpRequestsAdmitExactlyThree() throws Exception {
        try (var executor = Executors.newFixedThreadPool(12)) {
            var start = new CountDownLatch(1);
            List<Future<Integer>> requests = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                requests.add(executor.submit(() -> {
                    start.await(3, TimeUnit.SECONDS);
                    return send(payment, merchant.key, null).statusCode();
                }));
            }
            start.countDown();
            var codes = new ArrayList<Integer>();
            for (var request : requests) {
                codes.add(request.get(8, TimeUnit.SECONDS));
            }
            assertThat(codes).containsOnly(404, 429);
            assertThat(codes.stream().filter(status -> status == 404).count()).isEqualTo(3);
            assertThat(redis.opsForValue().get(counter)).isEqualTo("3");
        }
    }

    @Test
    void independentLimitersShareAnExpiringCounterAndRepairMissingTtl() throws Exception {
        var first = new MerchantRateLimiter(redis, 1, 1);
        var factory = (LettuceConnectionFactory) redis.getConnectionFactory();
        var other = new LettuceConnectionFactory(factory.getStandaloneConfiguration(), factory.getClientConfiguration());
        other.afterPropertiesSet();
        try {
            var second = new MerchantRateLimiter(new StringRedisTemplate(other), 1, 1);
            try (var connection = other.getConnection()) {
                assertThat(connection.ping()).isEqualTo("PONG");
            }
            assertThat(first.check(merchant.id).allowed()).isTrue();
            assertThat(second.check(merchant.id).allowed()).isFalse();
            assertThat(redis.persist(counter)).isTrue();
            assertThat(second.check(merchant.id).allowed()).isFalse();
            assertThat(redis.getExpire(counter, TimeUnit.MILLISECONDS)).isPositive();
        } finally {
            other.destroy();
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> !redis.hasKey(counter));
        assertThat(send(payment, merchant.key, null).headers().firstValue("X-RateLimit-Remaining")).contains("2");
    }

    @Test
    void exhaustedQuotaBlocksValidFinancialWritesBeforeAnyLedgerOrOutboxChange() throws Exception {
        UUID sender = wallets.create(merchant.id, "INR").id();
        UUID receiver = wallets.create(new TestMerchant(jdbc).id, "INR").id();
        wallets.changeBalance(merchant.id, sender, WalletTransactionType.CREDIT,
                new BalanceRequest(BigDecimal.TEN, "INR"), "fund");
        var order = new CreatePaymentRequest(BigDecimal.ONE, "INR");
        UUID paid = payments.create(merchant.id, order, "paid").payment().id();
        payments.process(merchant.id, paid);
        UUID pending = payments.create(merchant.id, order, "pending").payment().id();
        var before = ledger();
        for (int i = 0; i < 3; i++) {
            assertThat(send("/api/v1/wallets/" + sender, merchant.key, null).statusCode()).isEqualTo(200);
        }
        String path = "/api/v1/wallets/" + sender;
        assertThat(send(path + "/debit", merchant.key, "{\"amount\":1,\"currency\":\"INR\"}").statusCode()).isEqualTo(429);
        assertThat(send(path + "/transfers", merchant.key,
                "{\"receiverWalletId\":\"" + receiver + "\",\"amount\":1}").statusCode()).isEqualTo(429);
        assertThat(send("/api/v1/payments/" + pending + "/process", merchant.key, "").statusCode()).isEqualTo(429);
        assertThat(send("/api/v1/payments/" + paid + "/refunds", merchant.key, "{\"amount\":1}").statusCode()).isEqualTo(429);
        assertThat(ledger()).isEqualTo(before);
    }

    private List<String> ledger() {
        // This test context owns its PostgreSQL container. Compare all financial rows including outbox state.
        return jdbc.queryForList("""
                select row_to_json(w)::text from wallets w
                union all select row_to_json(p)::text from payments p
                union all select row_to_json(r)::text from refunds r
                union all select row_to_json(t)::text from wallet_transfers t
                union all select row_to_json(h)::text from wallet_transactions h
                union all select row_to_json(e)::text from outbox_events e
                order by 1
                """, String.class);
    }

    @Test
    void blockedRequestsPreserveTheExistingDeadlineAndExposeRoundedRetrySeconds() throws Exception {
        redis.opsForValue().set(counter, "3", Duration.ofMillis(3500));
        var rejected = send(payment, merchant.key, null);
        assertThat(rejected.statusCode()).isEqualTo(429);
        int retry = Integer.parseInt(rejected.headers().firstValue("Retry-After").orElseThrow());
        assertThat(retry).isBetween(1, 4);
        assertThat(redis.getExpire(counter, TimeUnit.MILLISECONDS)).isBetween(1L, retry * 1000L);
        await().atMost(Duration.ofSeconds(6)).until(() -> !redis.hasKey(counter));
        assertThat(send(payment, merchant.key, null).headers().firstValue("X-RateLimit-Remaining")).contains("2");
    }

    @Test
    void invalidLimitsAndWindowsAreRejected() {
        for (int invalid : List.of(0, -1)) {
            assertThatIllegalArgumentException().isThrownBy(() -> new MerchantRateLimiter(redis, invalid, 60));
            assertThatIllegalArgumentException().isThrownBy(() -> new MerchantRateLimiter(redis, 100, invalid));
        }
    }

    @Test
    void corruptCountersFailClosedWithoutFinancialChanges() throws Exception {
        var before = ledger();
        for (String value : List.of("-1", "0", "1.5", "invalid", "2147483648")) {
            redis.opsForValue().set(counter, value);
            var result = send("/api/v1/wallets", merchant.key, "{\"currency\":\"INR\"}");
            assertThat(result.statusCode()).isEqualTo(503);
            assertThat(result.body()).isEqualTo("{\"status\":503,\"message\":\"Service temporarily unavailable.\"}");
            assertThat(redis.getExpire(counter, TimeUnit.MILLISECONDS)).isPositive();
        }
        assertThat(ledger()).isEqualTo(before);
    }

    @Test
    void exhaustedQuotaCoversEveryBusinessRoute() throws Exception {
        redis.opsForValue().set(counter, "3", Duration.ofSeconds(30));
        for (String path : List.of(payment, payment + "/refunds", payment + "/refunds/" + UUID.randomUUID(),
                wallet, wallet + "/transactions", wallet + "/transfers", wallet + "/transfers/" + UUID.randomUUID())) {
            assertThat(send(path, merchant.key, null).statusCode()).isEqualTo(429);
        }
        for (String path : List.of("/api/v1/payments", payment + "/process", payment + "/refunds",
                "/api/v1/wallets", wallet + "/credit", wallet + "/debit", wallet + "/transfers")) {
            assertThat(send(path, merchant.key, "{}").statusCode()).isEqualTo(429);
        }
        assertThat(redis.opsForValue().get(counter)).isEqualTo("3");
    }

    @Test
    void outageFailsClosedWithinTimeoutAndRecoversWithoutRestart() throws Exception {
        var factory = (LettuceConnectionFactory) redis.getConnectionFactory();
        assertThat(factory.getClientConfiguration().getCommandTimeout()).isEqualTo(Duration.ofMillis(500));
        assertThat(factory.getClientConfiguration().getClientOptions().orElseThrow().getSocketOptions().getConnectTimeout())
                .isEqualTo(Duration.ofMillis(500));
        redis.hasKey(counter);
        var before = ledger();
        var docker = REDIS.getDockerClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            Instant start = Instant.now();
            var result = send("/api/v1/wallets", merchant.key, "{\"currency\":\"INR\"}");
            assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofSeconds(4));
            assertThat(result.statusCode()).isEqualTo(503);
            assertThat(result.body()).isEqualTo("{\"status\":503,\"message\":\"Service temporarily unavailable.\"}");
            assertThat(result.headers().firstValue("Retry-After")).isEmpty();
            assertThat(result.headers().firstValue("X-RateLimit-Limit")).isEmpty();
            assertThat(result.headers().firstValue("X-RateLimit-Remaining")).isEmpty();
            assertThat(send(wallet, null, null).statusCode()).isEqualTo(401);
            assertThat(send("/actuator/health", null, null).statusCode()).isEqualTo(200);
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
        assertThat(jdbc.queryForObject("select count(*) from wallets where merchant_id = ?", Integer.class, merchant.id)).isZero();
        assertThat(ledger()).isEqualTo(before);
        await().atMost(Duration.ofSeconds(6)).until(() -> send(wallet, merchant.key, null).statusCode() == 404);
    }
}
