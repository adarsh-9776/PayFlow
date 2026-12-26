package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.security.MerchantRateLimiter;
import com.payflow.payment.monitoring.DependencyMonitor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.kafka.core.KafkaAdmin;
import javax.sql.DataSource;
import java.sql.SQLException;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
        properties = {"test.stub-rate-limiter=false", "payflow.rate.limit=3", "payflow.rate.window-seconds=10",
                "spring.data.redis.timeout=500ms", "spring.data.redis.connect-timeout=500ms"})
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MerchantRateLimitTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String PASSWORD = TestMerchant.randomKey();
    private static final String TOKEN = TestMerchant.randomKey();
    private final DependencyMonitor monitor;
    private final MeterRegistry registry;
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
        registry.add("payflow.monitoring.token", () -> TOKEN);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("spring.data.redis.password", () -> PASSWORD);
    }

    @AfterAll
    static void stopRedis() {
        REDIS.stop();
    }

    MerchantRateLimitTests(Environment environment, StringRedisTemplate redis, JdbcTemplate jdbc,
                           PaymentService payments, WalletService wallets, DependencyMonitor monitor, MeterRegistry registry) {
        this.monitor = monitor;
        this.registry = registry;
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
    void defaultBrowserCookieIsSecureAndHostOnly() throws Exception {
        var response = send("/api/v1/auth/session", null, null);
        assertThat(response.statusCode()).isEqualTo(200);
        var cookie = response.headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(cookie.startsWith("__Host-PAYFLOW=") && cookie.contains("Secure")
                && cookie.contains("HttpOnly") && cookie.contains("Path=/")
                && cookie.contains("SameSite=Strict") && !cookie.contains("Domain=")).isTrue();
    }

    @Test
    void bothMerchantListsConsumeTheSharedRedisQuota() throws Exception {
        assertThat(send("/api/v1/wallets", merchant.key, null).statusCode()).isEqualTo(200);
        assertThat(send("/api/v1/payments", merchant.key, null).statusCode()).isEqualTo(200);
        assertThat(send(wallet, merchant.key, null).statusCode()).isEqualTo(404);
        assertThat(redis.opsForValue().get(counter)).isEqualTo("3");
        assertThat(send("/api/v1/wallets", merchant.key, null).statusCode()).isEqualTo(429);
        assertThat(send("/api/v1/payments", merchant.key, null).statusCode()).isEqualTo(429);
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

    private HttpResponse<String> scrape(String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + "/actuator/prometheus"))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + token).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void rejectsMalformedDuplicateAndMixedCredentialsAndKeepsTokensSeparate() throws Exception {
        String bearer = "Bearer " + TOKEN;
        for (var headers : List.of(
                new String[]{"Authorization", "Basic " + TOKEN},
                new String[]{"Authorization", "Bearer  " + TOKEN},
                new String[]{"Authorization", bearer + ", " + bearer},
                new String[]{"Authorization", bearer, "Authorization", bearer},
                new String[]{"Authorization", bearer, "X-API-Key", merchant.key})) {
            var request = HttpRequest.newBuilder(URI.create(base + "/actuator/prometheus"))
                    .timeout(Duration.ofSeconds(5)).headers(headers).build();
            var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body().contains(TOKEN)).isFalse();
        }
        var business = HttpRequest.newBuilder(URI.create(base + payment)).timeout(Duration.ofSeconds(5))
                .header("Authorization", bearer).build();
        assertThat(CLIENT.send(business, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        assertThat(redis.hasKey(counter)).isFalse();
    }

    @Test
    void arbitraryPathsDoNotCreateMetricLabels() throws Exception {
        String unique = UUID.randomUUID().toString();
        for (int i = 0; i < 6; i++) {
            send("/api/v1/wallets/" + unique + "/" + i, null, null);
        }
        String body = scrape(TOKEN).body();
        assertThat(body.contains(unique)).isFalse();
        assertThat(body.lines().anyMatch(line -> line.startsWith("http_server_requests_seconds_count{")
                && line.contains("traffic=\"api\"") && line.contains("status=\"401\""))).isTrue();
    }

    @Test
    void scrapingRequiresSeparateCredentialsAndDoesNotConsumeQuota() throws Exception {
        assertThat(send("/actuator/prometheus", null, null).statusCode()).isEqualTo(401);
        assertThat(send("/actuator/prometheus", merchant.key, null).statusCode()).isEqualTo(401);
        assertThat(scrape(merchant.key).statusCode()).isEqualTo(401);
        for (String endpoint : List.of("env", "heapdump", "configprops", "loggers", "metrics")) {
            assertThat(send("/actuator/" + endpoint, merchant.key, null).statusCode()).isEqualTo(403);
        }
        assertThat(scrape(TOKEN).statusCode()).isEqualTo(200);
        assertThat(redis.hasKey(counter)).isFalse();
        assertThat(send(payment, null, null).statusCode()).isEqualTo(401);
        for (int i = 0; i < 4; i++) {
            send(payment, merchant.key, null);
        }
        String body = scrape(TOKEN).body();
        assertThat(body).contains("http_server_requests_seconds_bucket", "status=\"401\"", "status=\"429\"",
                "jvm_memory_used_bytes", "hikaricp_connections_active", "process_uptime_seconds",
                "payflow_admission_total", "process_cpu_usage", "jvm_threads_live_threads");
        assertThat(body.contains(merchant.key) || body.contains(TOKEN) || body.contains(merchant.id.toString())
                || body.contains(payment.substring(payment.lastIndexOf('/') + 1))).isFalse();
    }

    @Test
    void staleOrUnavailableSamplesCannotReportHealthyBacklogs() throws Exception {
        var clock = new MockClock();
        var source = mock(DataSource.class);
        when(source.getConnection()).thenAnswer(call -> jdbc.getDataSource().getConnection())
                .thenThrow(new SQLException("Simulated connection failure"));
        var meters = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
        try {
            var probe = new DependencyMonitor(meters, source, redis.getConnectionFactory(), false, false,
                    mock(KafkaAdmin.class));
            var pending = meters.get("payflow.outbox.pending").gauge();
            var database = meters.get("payflow.dependency.up").tag("dependency", "postgres").gauge();
            assertThat(pending.value()).isNaN();
            probe.refresh();
            assertThat(database.value()).isOne();
            assertThat(pending.value()).isNotNegative();
            clock.add(Duration.ofSeconds(61));
            assertThat(database.value()).isNaN();
            assertThat(pending.value()).isNaN();
            assertThat(meters.get("payflow.dependency.up").tag("dependency", "redis").gauge().value()).isNaN();
            probe.refresh();
            assertThat(database.value()).isZero();
            assertThat(pending.value()).isNaN();
            assertThat(meters.get("payflow.outbox.published").gauge().value()).isNaN();
            assertThat(meters.get("payflow.outbox.oldest.seconds").gauge().value()).isNaN();
        } finally {
            meters.close();
        }
    }

    @Test
    void backlogReportsPendingCountAndAgeFromPostgres() {
        var id = wallets.create(merchant.id, "INR").id();
        wallets.changeBalance(merchant.id, id, WalletTransactionType.CREDIT, new BalanceRequest(BigDecimal.TEN, "INR"), "fund");
        var order = payments.create(merchant.id, new CreatePaymentRequest(BigDecimal.ONE, "INR"), "pay");
        payments.process(merchant.id, order.payment().id());
        monitor.refresh();
        assertThat(registry.get("payflow.outbox.pending").gauge().value()).isEqualTo(
                jdbc.queryForObject("select count(*) from outbox_events where status = 'PENDING'", Double.class));
        assertThat(registry.get("payflow.outbox.oldest.seconds").gauge().value()).isPositive();
        assertThat(availability("postgres")).isOne();
        assertThat(registry.get("payflow.outbox.published").gauge().value()).isEqualTo(
                jdbc.queryForObject("select count(*) from outbox_events where status = 'PUBLISHED'", Double.class));
    }

    private double availability(String dependency) {
        return registry.get("payflow.dependency.up").tag("dependency", dependency).gauge().value();
    }

    @Test
    void outageFailsClosedWithinTimeoutAndRecoversWithoutRestart() throws Exception {
        var factory = (LettuceConnectionFactory) redis.getConnectionFactory();
        assertThat(factory.getClientConfiguration().getCommandTimeout()).isEqualTo(Duration.ofMillis(500));
        assertThat(factory.getClientConfiguration().getClientOptions().orElseThrow().getSocketOptions().getConnectTimeout())
                .isEqualTo(Duration.ofMillis(500));
        redis.hasKey(counter);
        // Commands that time out during a pause can still consume quota after Redis resumes.
        var listingMerchant = new TestMerchant(jdbc);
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
            assertThat(send("/api/v1/payments", listingMerchant.key, null).statusCode()).isEqualTo(503);
            assertThat(send("/api/v1/wallets", listingMerchant.key, null).statusCode()).isEqualTo(503);
            monitor.refresh();
            assertThat(availability("redis")).isZero();
            assertThat(scrape(TOKEN).body()).contains("status=\"503\"", "redis_failure");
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
        monitor.refresh();
        assertThat(availability("redis")).isOne();
    }
}
