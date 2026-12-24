package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.RefundDtos.CreateRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.exception.RefundConflictException;
import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.RefundService;
import com.payflow.payment.service.WalletService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.payflow.payment.enums.WalletTransactionType.CREDIT;
import static com.payflow.payment.enums.WalletTransactionType.DEBIT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS, properties = "payflow.simulation.approved=true")
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class RefundIntegrationTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PaymentService payments;
    private final WalletService wallets;
    private final RefundService refunds;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TestMerchant merchant;
    private final UUID wallet;
    private final UUID payment;
    private final String endpoint;

    RefundIntegrationTests(PaymentService payments, WalletService wallets, RefundService refunds,
                           JdbcTemplate jdbc, PlatformTransactionManager manager, Environment environment) {
        this.payments = payments;
        this.wallets = wallets;
        this.refunds = refunds;
        this.jdbc = jdbc;
        transaction = new TransactionTemplate(manager);
        merchant = new TestMerchant(jdbc);
        wallet = wallets.create(merchant.id, "INR").id();
        wallets.changeBalance(merchant.id, wallet, CREDIT, balance("10"), "fund");
        payment = newPayment();
        payments.process(merchant.id, payment);
        endpoint = "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port")
                + "/api/v1/payments/" + payment;
    }

    private UUID newPayment() {
        return payments.create(merchant.id, new CreatePaymentRequest(BigDecimal.TEN, "INR"),
                UUID.randomUUID().toString()).payment().id();
    }

    private BalanceRequest balance(String amount) {
        return new BalanceRequest(new BigDecimal(amount), "INR");
    }

    private HttpResponse<String> send(String url, String key, String body, String... keys) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20));
        if (key != null) {
            request.header("X-API-Key", key);
        }
        for (String value : keys) {
            request.header("Idempotency-Key", value);
        }
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String amount, String reason, String... keys) throws Exception {
        return send(endpoint + "/refunds", merchant.key,
                """
                {"amount":%s,"reason":"%s"}
                """.formatted(amount, reason), keys);
    }

    private RefundService.CreationResult refund(String amount, String key) {
        return refunds.create(merchant.id, payment, new CreateRequest(new BigDecimal(amount), null), key);
    }

    private void assertLedger(String expected, int count) {
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo(expected);
        var summary = payments.findById(merchant.id, payment);
        assertThat(summary.status()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(summary.refundedAmount()).isEqualByComparingTo(expected);
        assertThat(summary.remainingRefundableAmount()).isEqualByComparingTo(BigDecimal.TEN.subtract(new BigDecimal(expected)));
        assertThat(refunds.history(merchant.id, payment, 0, 10).totalElements()).isEqualTo(count);
        assertThat(jdbc.queryForObject("""
                select count(*) from wallet_transactions where wallet_id = ? and refund_id is not null
                """, Integer.class, wallet)).isEqualTo(count);
    }

    @Test
    void fullRefundPreservesDebitAndReturnsOriginalResultForEquivalentRetries() throws Exception {
        String debit = "select * from wallet_transactions where payment_id = ?";
        var before = jdbc.queryForMap(debit, payment);
        var first = post("10", "  Returned  ", "fund");
        assertThat(first.statusCode()).isEqualTo(201);
        var body = JSON.readTree(first.body());
        String id = body.get("id").stringValue();
        assertThat(body.get("reason").stringValue()).isEqualTo("Returned");
        assertThat(body.has("idempotencyKey")).isFalse();
        assertThat(first.headers().firstValue("Location")).contains("/api/v1/payments/" + payment + "/refunds/" + id);
        var retry = post("10.00000", "Returned", "fund");
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(send(endpoint + "/refunds/" + id, merchant.key, null).body()).isEqualTo(first.body());
        assertThat(post("10", "returned", "fund").statusCode()).isEqualTo(409);
        assertThat(post("9", "Returned", "fund").statusCode()).isEqualTo(409);
        assertThat(post("1", "", "more").statusCode()).isEqualTo(409);
        assertThat(jdbc.queryForMap(debit, payment)).isEqualTo(before);
        assertThat(wallets.history(merchant.id, wallet, 0, 1).items().getFirst().refundId().toString()).isEqualTo(id);
        assertLedger("10", 1);
        assertThat(payments.findById(merchant.id, payment).refundStatus().name()).isEqualTo("FULLY_REFUNDED");
    }

    @Test
    void partialRefundsExposeExactTotalsAndPaginatedHistory() throws Exception {
        assertThat(payments.findById(merchant.id, payment).refundStatus().name()).isEqualTo("NOT_REFUNDED");
        var first = refund("1.2345", payment.toString()).refund();
        assertThat(post("8.7656", "", "second").statusCode()).isEqualTo(409);
        var summary = JSON.readTree(send(endpoint, merchant.key, null).body());
        assertThat(summary.get("remainingRefundableAmount").decimalValue()).isEqualByComparingTo("8.7655");
        assertThat(summary.get("refundStatus").stringValue()).isEqualTo("PARTIALLY_REFUNDED");
        assertThat(post("8.7655", "", "second").statusCode()).isEqualTo(201);
        assertThat(post("1.23450", " ", payment.toString()).statusCode()).isEqualTo(200);
        assertLedger("10", 2);
        var page = JSON.readTree(send(endpoint + "/refunds?page=1&size=1", merchant.key, null).body());
        assertThat(page.get("totalElements").intValue()).isEqualTo(2);
        assertThat(page.get("items").get(0).get("id").stringValue()).isEqualTo(first.id().toString());
        assertThat(send(endpoint + "/refunds?size=101", merchant.key, null).statusCode()).isEqualTo(400);
        UUID next = newPayment();
        payments.process(merchant.id, next);
        assertThat(refunds.create(merchant.id, next, new CreateRequest(BigDecimal.ONE, null), "second").created()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.00001", "1000000000000000", "null"})
    void invalidAmountsNeverChangeTheLedger(String amount) throws Exception {
        assertThat(post(amount, "", "invalid").statusCode()).isEqualTo(400);
        assertLedger("0", 0);
    }

    @Test
    void rejectsInvalidHeadersLongReasonsAndCredentialReuse() throws Exception {
        assertThat(post("1", "").statusCode()).isEqualTo(400);
        assertThat(post("1", "", "a", "b").statusCode()).isEqualTo(400);
        assertThat(post("1", "", "a,b").statusCode()).isEqualTo(400);
        assertThat(post("1", "", "a".repeat(256)).statusCode()).isEqualTo(400);
        assertThat(post("1", "x".repeat(256), "key").statusCode()).isEqualTo(400);
        assertThat(post("1", "", merchant.key).statusCode()).isEqualTo(400);
        var error = post("1", "reference " + merchant.key, "key");
        assertThat(error.statusCode()).isEqualTo(400);
        assertThat(error.body()).doesNotContain(merchant.key);
        assertLedger("0", 0);
    }

    @Test
    void allRoutesRequireAuthenticationAndHideForeignRecords() throws Exception {
        var other = new TestMerchant(jdbc);
        UUID id = refund("2", "first").refund().id();
        String url = endpoint + "/refunds";
        for (String key : new String[]{null, TestMerchant.randomKey(), other.key}) {
            int status = other.key.equals(key) ? 404 : 401;
            assertThat(send(url, key, "{\"amount\":1}", "try").statusCode()).isEqualTo(status);
            assertThat(send(url, key, null).statusCode()).isEqualTo(status);
            assertThat(send(url + "/" + id, key, null).statusCode()).isEqualTo(status);
        }
        assertThat(send(url + "/" + UUID.randomUUID(), merchant.key, null).statusCode()).isEqualTo(404);
        assertLedger("2", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PENDING", "PROCESSING", "FAILED", "SUCCESS"})
    void rejectsUnsuccessfulAndHistoricalStandalonePayments(String status) throws Exception {
        UUID standalone = newPayment();
        jdbc.update("update payments set status = ? where id = ?", status, standalone);
        String url = endpoint.replace(payment.toString(), standalone.toString()) + "/refunds";
        assertThat(send(url, merchant.key, "{\"amount\":1}", "try").statusCode()).isEqualTo(409);
        assertThat(payments.findById(merchant.id, standalone).remainingRefundableAmount()).isEqualByComparingTo("0");
        assertLedger("0", 0);
    }

    @Test
    void overflowAfterRefundInsertionRollsBackTheRefund() throws Exception {
        String maximum = "999999999999999.9999";
        wallets.changeBalance(merchant.id, wallet, CREDIT, balance(maximum), "top-up");
        var error = post("1", "", "overflow");
        assertThat(error.statusCode()).isEqualTo(409);
        assertThat(error.body()).contains("The credit would exceed the wallet balance limit.");
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo(maximum);
        assertThat(refunds.history(merchant.id, payment, 0, 10).totalElements()).isZero();
        assertThat(wallets.history(merchant.id, wallet, 0, 10).totalElements()).isEqualTo(3);
    }

    @Test
    void rejectedHistoryInsertRollsBackRefundAndFlushedCredit() throws Exception {
        jdbc.execute("alter table wallet_transactions add constraint reject_test_credit check (refund_id is null) not valid");
        try {
            assertThatThrownBy(() -> refund("3", "first"))
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("reject_test_credit");
            var response = post("3", "", "second");
            assertThat(response.statusCode()).isEqualTo(500);
            var error = JSON.readTree(response.body());
            assertThat(error.size()).isEqualTo(2);
            assertThat(error.get("status").intValue()).isEqualTo(500);
            assertThat(error.get("message").stringValue()).isEqualTo("The request could not be completed.");
        } finally {
            jdbc.execute("alter table wallet_transactions drop constraint reject_test_credit");
        }
        assertLedger("0", 0);
    }

    @Test
    void failureAfterAllThreeWritesRollsBackTheEntireRefund() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var id = refund("3", "first").refund().id();
            assertThat(jdbc.queryForObject("""
                    select count(*) from refunds r join wallet_transactions t on t.refund_id = r.id
                    join wallets w on w.id = t.wallet_id
                    where r.id = ? and t.amount = 3 and w.balance = 3
                    """, Integer.class, id)).isOne();
            throw new IllegalStateException("Test failure after refund history insertion");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Test failure after refund history insertion");
        assertLedger("0", 0);
    }

    @Test
    void concurrentDuplicateReturnsTheFirstRefund() throws Exception {
        var retry = compete(() -> refund("7", "first"), "payments");
        assertThat(retry.created()).isFalse();
        assertThat(retry.refund()).isEqualTo(refunds.history(merchant.id, payment, 0, 1).items().getFirst());
        assertLedger("7", 1);
    }

    @Test
    void concurrentKeyConflictCannotApplyAnotherCredit() {
        assertThatThrownBy(() -> compete(() -> refund("2", "first"), "payments"))
                .hasCauseInstanceOf(RefundConflictException.class)
                .hasRootCauseMessage("This key was used for a different refund.");
        assertLedger("7", 1);
    }

    @Test
    void competingPartialRefundChecksTheCommittedTotal() {
        assertThatThrownBy(() -> compete(() -> refund("4", "other"), "payments"))
                .hasCauseInstanceOf(RefundConflictException.class)
                .hasRootCauseMessage("The refund exceeds the remaining refundable amount.");
        assertLedger("7", 1);
    }

    @Test
    void paymentReadsShowOnlyCommittedRefundsAndConsistentRemainingAmounts() throws Exception {
        refund("2", "first");
        try (var executor = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                refund("8", "second");
                var read = executor.submit(() -> payments.findById(merchant.id, payment));
                try {
                    var summary = read.get(10, TimeUnit.SECONDS);
                    assertThat(summary.refundedAmount()).isEqualByComparingTo("2");
                    assertThat(summary.remainingRefundableAmount()).isEqualByComparingTo("8");
                    assertThat(summary.refundStatus().name()).isEqualTo("PARTIALLY_REFUNDED");
                } catch (Exception exception) {
                    throw new AssertionError("Concurrent payment read failed", exception);
                }
            });
        }
        assertLedger("10", 2);
        assertThat(payments.findById(merchant.id, payment).refundStatus().name()).isEqualTo("FULLY_REFUNDED");
    }

    @Test
    void databaseRejectsRefundInsertsWithATransactionWideSnapshot() {
        transaction.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> jdbc.update("""
                insert into refunds (id, payment_id, amount, currency, idempotency_key, created_at)
                values (gen_random_uuid(), ?, 1, 'INR', 'direct', now())
                """, payment))).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("Refund inserts require READ COMMITTED isolation.");
        assertLedger("0", 0);
    }

    @Test
    void databaseChecksTheCommittedTotalEvenWhenAnInsertBypassesTheService() {
        assertThatThrownBy(() -> compete(() -> jdbc.update("""
                insert into refunds (id, payment_id, amount, currency, idempotency_key, created_at)
                values (gen_random_uuid(), ?, 4, 'INR', 'direct', now())
                """, payment), "refunds"))
                .hasCauseInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("Refund total exceeds payment amount.");
        assertLedger("7", 1);
    }

    @Test
    void refundReferenceIsSeparateFromManualKeysAndVisibleOnlyOnItsCredit() throws Exception {
        UUID id = refund("4", "fund").refund().id();
        wallets.changeBalance(merchant.id, wallet, DEBIT, balance("1"), id.toString());
        assertThat(refund("4", "fund").created()).isFalse();
        String history = endpoint.replace("/payments/" + payment, "/wallets/" + wallet + "/transactions");
        var response = send(history, merchant.key, null);
        assertThat(response.statusCode()).isEqualTo(200);
        var items = JSON.readTree(response.body()).get("items");
        assertThat(items.get(0).has("refundId")).isFalse();
        assertThat(items.get(1).get("refundId").stringValue()).isEqualTo(id.toString());
        assertThat(items.get(1).has("paymentId")).isFalse();
        assertThat(items.get(2).get("paymentId").stringValue()).isEqualTo(payment.toString());
        assertThat(items.get(2).has("refundId")).isFalse();
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo("3");
    }

    @Test
    void manualDebitWaitsForRefundAndUsesItsCommittedCredit() throws Exception {
        var debit = compete(() -> wallets.changeBalance(merchant.id, wallet, DEBIT, balance("5"), "manual"), "wallets");
        assertThat(debit.resultingBalance()).isEqualByComparingTo("2");
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo("2");
        assertThat(payments.findById(merchant.id, payment).refundedAmount()).isEqualByComparingTo("7");
    }

    private <T> T compete(Callable<T> competitor, String table) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = transaction.execute(status -> {
                refund("7", "first");
                int blocker = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                var future = executor.submit(competitor);
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select exists (select 1 from pg_stat_activity
                        where ? = any(pg_blocking_pids(pid)) and query like ? and wait_event_type = 'Lock')
                        """, Boolean.class, blocker, "%" + table + "%"));
                return future;
            });
            return waiting.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void databaseRejectsDuplicateReferencesAndExcessiveRefundTotals() {
        var id = refund("7", "first").refund().id();
        assertThatThrownBy(() -> jdbc.update("""
                insert into wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, created_at, refund_id)
                values (gen_random_uuid(), ?, 'CREDIT', 7, 7, now(), ?)
                """, wallet, id)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("wallet_transactions_refund_id_key");
        assertThatThrownBy(() -> jdbc.update("""
                insert into refunds (id, payment_id, amount, currency, idempotency_key, created_at)
                values (gen_random_uuid(), ?, 3.0001, 'INR', 'excess', now())
                """, payment)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("Refund total exceeds payment amount.");
        assertLedger("7", 1);
    }

    @Test
    void databaseRejectsWrongWalletCurrencyAmountTypeAndMixedSources() {
        var id = refund("7", "first").refund().id();
        UUID foreign = wallets.create(new TestMerchant(jdbc).id, "INR").id();
        UUID usd = wallets.create(merchant.id, "USD").id();
        String mismatch = "Refund credit must match the refund and original wallet.";
        rejectChange(id, foreign, "CREDIT", 7, null, mismatch);
        rejectChange(id, usd, "CREDIT", 7, null, mismatch);
        rejectChange(id, wallet, "CREDIT", 6, null, mismatch);
        rejectChange(id, wallet, "DEBIT", 7, null, "wallet_transactions_source");
        rejectChange(id, wallet, "CREDIT", 7, "manual", "wallet_transactions_source");
        assertLedger("7", 1);
    }

    private void rejectChange(UUID id, UUID target, String type, int amount, String key, String message) {
        assertThatThrownBy(() -> jdbc.update("""
                update wallet_transactions set wallet_id = ?, transaction_type = ?, amount = ?, idempotency_key = ?
                where refund_id = ?
                """, target, type, amount, key, id))
                .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining(message);
    }
}
