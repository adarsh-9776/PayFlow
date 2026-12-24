package com.payflow.payment;

import io.micrometer.core.instrument.MeterRegistry;

import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.entity.Payment;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.processor.SimulatedPaymentProcessor;
import com.payflow.payment.repository.PaymentRepository;
import com.payflow.payment.service.WalletService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
        properties = {"payflow.simulation.approved=true", "payflow.monitoring.token="})
@Import(DatabaseConfiguration.class)
@MockitoSpyBean(types = SimulatedPaymentProcessor.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class PaymentProcessingTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final String endpoint;
    private final MeterRegistry registry;
    private final PaymentRepository payments;
    private final JdbcTemplate jdbc;
    private final SimulatedPaymentProcessor processor;
    private final TestMerchant merchant;
    private final UUID walletId;

    PaymentProcessingTests(Environment environment, PaymentRepository payments, JdbcTemplate jdbc,
                           SimulatedPaymentProcessor processor, WalletService wallets, MeterRegistry registry) {
        this.registry = registry;
        endpoint = "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + "/api/v1/payments/";
        this.payments = payments;
        this.jdbc = jdbc;
        this.processor = processor;
        this.merchant = new TestMerchant(jdbc);
        walletId = wallets.create(merchant.id, "INR").id();
        wallets.changeBalance(merchant.id, walletId, WalletTransactionType.CREDIT,
                new BalanceRequest(new BigDecimal("200"), "INR"), "fund");
    }

    @Test
    void missingMonitoringConfigurationKeepsScrapingClosed() throws Exception {
        var url = URI.create(endpoint).resolve("/actuator/prometheus");
        var request = HttpRequest.newBuilder(url).timeout(java.time.Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + TestMerchant.randomKey()).build();
        assertThat(CLIENT.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
        var anonymous = HttpRequest.newBuilder(url).timeout(java.time.Duration.ofSeconds(5)).build();
        assertThat(CLIENT.send(anonymous, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void persistsTheOutcomeAndRejectsReprocessing(boolean approved) throws Exception {
        var outcomes = registry.get("payflow.operations")
                .tag("outcome", approved ? "PAYMENT_SUCCEEDED" : "PAYMENT_FAILED").counter();
        double before = outcomes.count();
        Payment original = createPayment();
        if (!approved) {
            var decline = new SimulatedPaymentProcessor(false);
            doAnswer(call -> decline.process(call.getArgument(0))).when(processor).process(any());
        }
        var response = process(original.getId());
        assertThat(response.statusCode()).isEqualTo(200);
        var json = JSON.readTree(response.body());
        PaymentStatus expected = approved ? PaymentStatus.SUCCESS : PaymentStatus.FAILED;
        assertThat(json.get("status").stringValue()).isEqualTo(expected.name());
        assertThat(json.has("idempotencyKey")).isFalse();

        Payment saved = payments.findById(original.getId()).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(expected);
        assertThat(saved.getId()).isEqualTo(original.getId());
        assertThat(saved.getMerchantId()).isEqualTo(original.getMerchantId());
        assertThat(saved.getAmount()).isEqualTo(original.getAmount());
        assertThat(saved.getCurrency()).isEqualTo(original.getCurrency());
        assertThat(saved.getIdempotencyKey()).isEqualTo(original.getIdempotencyKey());
        assertThat(saved.getCreatedAt()).isEqualTo(original.getCreatedAt());
        assertThat(saved.getUpdatedAt()).isAfter(original.getUpdatedAt());
        assertThat(Instant.parse(json.get("updatedAt").stringValue())).isEqualTo(saved.getUpdatedAt());

        assertError(process(original.getId()), 409);
        assertThat(payments.findById(original.getId()).orElseThrow())
                .usingRecursiveComparison().isEqualTo(saved);
        verify(processor).process(any());
        assertWalletOutcome(original.getId(), approved);
        assertThat(outcomes.count()).isEqualTo(before + 1);
        assertThat(jdbc.queryForList("select event_type from outbox_events where aggregate_id = ?",
                String.class, original.getId())).containsExactly(approved ? "PAYMENT_SUCCEEDED" : "PAYMENT_FAILED");
    }

    @Test
    void rejectsInvalidRequestsBeforeCallingTheProcessor() throws Exception {
        Payment payment = createPayment();
        assertError(send("invalid", ""), 400);
        assertError(process(UUID.randomUUID()), 404);
        assertError(send(payment.getId().toString(), "{\"approved\":false}"), 400);
        assertThat(payments.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.PENDING);
        verifyNoInteractions(processor);
    }

    @Test
    void rollsBackAnUnexpectedFailureWithoutExposingInternalDetails() throws Exception {
        Payment original = createPayment();
        var flushedStatus = new AtomicReference<String>();
        doAnswer(call -> {
            payments.flush();
            flushedStatus.set(jdbc.queryForObject("select status from payments where id = ?", String.class, original.getId()));
            throw new IllegalStateException("Internal simulation failure");
        }).when(processor).process(any());

        var response = process(original.getId());
        assertThat(flushedStatus.get()).isEqualTo("PROCESSING");
        assertError(response, 500);
        assertThat(response.body()).doesNotContain("Internal simulation failure");
        assertThat(payments.findById(original.getId()).orElseThrow())
                .usingRecursiveComparison().isEqualTo(original);
        assertWalletOutcome(original.getId(), false);
    }

    @Test
    void concurrentRequestsWaitForTheSameRowAndInvokeTheProcessorOnce() throws Exception {
        UUID id = createPayment().getId();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var blocker = new AtomicReference<Integer>();
        doAnswer(call -> {
            blocker.set(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
            entered.countDown();
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
            return call.callRealMethod();
        }).when(processor).process(any());

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> process(id));
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            var second = executor.submit(() -> process(id));
            try {
                // Confirm real lock contention before allowing the first transaction to commit.
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select exists (select 1 from pg_stat_activity
                            where datname = current_database() and wait_event_type = 'Lock'
                              and ? = any(pg_blocking_pids(pid)) and query like '%payments%')
                        """, Boolean.class, blocker.get()));
            } finally {
                release.countDown();
            }
            assertThat(first.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            assertError(second.get(10, TimeUnit.SECONDS), 409);
        }
        verify(processor).process(any());
        assertThat(payments.findById(id).orElseThrow().getStatus()).isEqualTo(PaymentStatus.SUCCESS);
        assertWalletOutcome(id, true);
    }

    private void assertWalletOutcome(UUID paymentId, boolean approved) {
        assertThat(jdbc.queryForObject("select balance from wallets where id = ?", BigDecimal.class, walletId))
                .isEqualByComparingTo(approved ? "76.5433" : "200");
        assertThat(jdbc.queryForObject("""
                select count(*) from wallet_transactions where wallet_id = ? and payment_id = ?
                """, Integer.class, walletId, paymentId)).isEqualTo(approved ? 1 : 0);
    }

    private Payment createPayment() {
        return payments.saveAndFlush(new Payment(merchant.id, new BigDecimal("123.4567"), "INR", "order-1"));
    }

    private HttpResponse<String> process(UUID id) throws Exception {
        return send(id.toString(), "");
    }

    private HttpResponse<String> send(String id, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(endpoint + id + "/process"))
                .header("X-API-Key", merchant.key)
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertError(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).isEqualTo(status);
        var error = JSON.readTree(response.body());
        assertThat(error.size()).isEqualTo(2);
        assertThat(error.get("status").intValue()).isEqualTo(status);
        assertThat(error.get("message").stringValue()).isNotBlank();
    }
}
