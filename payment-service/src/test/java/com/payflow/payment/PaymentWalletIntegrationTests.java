package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.exception.WalletConflictException;
import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.WalletService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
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
class PaymentWalletIntegrationTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final PaymentService payments;
    private final WalletService wallets;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TestMerchant merchant;
    private final String base;

    PaymentWalletIntegrationTests(PaymentService payments, WalletService wallets, JdbcTemplate jdbc,
                                  PlatformTransactionManager manager, Environment environment) {
        this.payments = payments;
        this.wallets = wallets;
        this.jdbc = jdbc;
        transaction = new TransactionTemplate(manager);
        merchant = new TestMerchant(jdbc);
        base = "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + "/api/v1";
    }

    @Test
    void creationLeavesFundsAvailableAndApprovalDebitsOnlyTheMatchingWallet() throws Exception {
        UUID usd = fundedWallet(merchant, "USD", "20");
        UUID inr = fundedWallet(merchant, "INR", "10");
        UUID payment = createPayment("9.9999");
        assertPending(payment);
        assertBalance(inr, "10");

        assertThat(process(merchant, payment).statusCode()).isEqualTo(200);
        assertBalance(usd, "20");
        assertBalance(inr, "0.0001");
        var request = HttpRequest.newBuilder(URI.create(base + "/wallets/" + inr + "/transactions"))
                .header("X-API-Key", merchant.key).GET().build();
        var response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var items = JSON.readTree(response.body()).get("items");
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).get("paymentId").stringValue()).isEqualTo(payment.toString());
        assertThat(items.get(0).get("type").stringValue()).isEqualTo("DEBIT");
        assertThat(items.get(0).get("amount").decimalValue()).isEqualByComparingTo("9.9999");
        assertThat(items.get(0).get("resultingBalance").decimalValue()).isEqualByComparingTo("0.0001");
        assertThat(items.get(1).has("paymentId")).isFalse();
    }

    @Test
    void rejectsForeignPaymentsAndNeverUsesAnotherMerchantsWalletOrAnotherCurrency() throws Exception {
        var other = new TestMerchant(jdbc);
        UUID foreign = fundedWallet(other, "INR", "10");
        UUID usd = fundedWallet(merchant, "USD", "10");
        UUID payment = createPayment("5");
        assertThat(process(other, payment).statusCode()).isEqualTo(404);
        var missing = process(merchant, payment);
        assertThat(missing.statusCode()).isEqualTo(409);
        assertThat(missing.body()).contains("No wallet exists for the payment currency.");
        assertPending(payment);
        assertBalance(usd, "10");
        assertThat(wallets.get(other.id, foreign).balance()).isEqualByComparingTo("10");

        UUID inr = fundedWallet(merchant, "INR", "5");
        assertThat(process(merchant, payment).statusCode()).isEqualTo(200);
        assertBalance(inr, "0");
    }

    @Test
    void insufficientFundsAllowRetryAfterFundingEvenWhenTheClientKeyMatchesThePaymentId() throws Exception {
        UUID wallet = fundedWallet(merchant, "INR", "4");
        UUID payment = createPayment("5");
        var insufficient = process(merchant, payment);
        assertThat(insufficient.statusCode()).isEqualTo(409);
        assertThat(insufficient.body()).contains("Insufficient wallet balance.");
        assertPending(payment);
        assertBalance(wallet, "4");

        var credit = new BalanceRequest(BigDecimal.ONE, "INR");
        var original = wallets.changeBalance(merchant.id, wallet, CREDIT, credit, payment.toString());
        assertThat(process(merchant, payment).statusCode()).isEqualTo(200);
        assertThat(process(merchant, payment).statusCode()).isEqualTo(409);
        assertThat(wallets.changeBalance(merchant.id, wallet, CREDIT, credit, payment.toString())).isEqualTo(original);
        assertBalance(wallet, "0");
        assertThat(linkedDebits(payment)).isOne();
    }

    @Test
    void upgradingPopulatedVersionThreePreservesStandalonePaymentsAndManualHistory() {
        var migration = Flyway.configure().dataSource(jdbc.getDataSource()).schemas("upgrade_test");
        migration.target("3").load().migrate();
        jdbc.update("insert into upgrade_test.merchant_api_keys values (?, repeat('a', 64))", merchant.id);
        jdbc.update("""
                insert into upgrade_test.payments
                values (gen_random_uuid(), ?, 5, 'INR', 'SUCCESS', 'legacy', now(), now())
                """, merchant.id);
        jdbc.update("insert into upgrade_test.wallets (merchant_id, currency, balance) values (?, 'INR', 8)",
                merchant.id);
        jdbc.update("""
                insert into upgrade_test.wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, idempotency_key, created_at)
                select gen_random_uuid(), id, 'CREDIT', 10, 10, 'fund', now() from upgrade_test.wallets
                union all
                select gen_random_uuid(), id, 'DEBIT', 2, 8, 'spend', now() from upgrade_test.wallets
                """);
        var payment = jdbc.queryForMap("select * from upgrade_test.payments");
        var wallet = jdbc.queryForMap("select * from upgrade_test.wallets");
        String history = "select * from upgrade_test.wallet_transactions order by sequence_number";
        var entries = jdbc.queryForList(history);

        assertThat(migration.target("4").load().migrate().migrationsExecuted).isOne();
        assertThat(jdbc.queryForMap("select * from upgrade_test.payments")).isEqualTo(payment);
        assertThat(jdbc.queryForMap("select * from upgrade_test.wallets")).isEqualTo(wallet);
        entries.forEach(entry -> entry.put("payment_id", null));
        assertThat(jdbc.queryForList(history)).isEqualTo(entries);
    }

    @Test
    void databaseRejectsInvalidTransactionSourcesAndMissingPaymentReferences() {
        UUID wallet = fundedWallet(merchant, "INR", "10");
        UUID payment = createPayment("5");
        String source = "wallet_transactions_source";
        assertRejectedEntry(wallet, null, "DEBIT", "5", null, source);
        assertRejectedEntry(wallet, payment, "DEBIT", "5", "manual", source);
        assertRejectedEntry(wallet, payment, "CREDIT", "5", null, source);
        assertRejectedEntry(wallet, UUID.randomUUID(), "DEBIT", "5", null, "wallet_transactions_payment_id_fkey");
    }

    @Test
    void databaseRejectsDebitsForPendingPaymentsAndMismatchedOwnersCurrenciesOrAmounts() {
        UUID wallet = fundedWallet(merchant, "INR", "10");
        UUID usd = fundedWallet(merchant, "USD", "10");
        UUID foreign = fundedWallet(new TestMerchant(jdbc), "INR", "10");
        UUID payment = createPayment("5");
        String reason = "Payment debit must match the successful payment and wallet.";
        assertRejectedEntry(wallet, payment, "DEBIT", "5", null, reason);
        // Simulate an existing standalone success without a linked debit.
        jdbc.update("update payments set status = 'SUCCESS' where id = ?", payment);
        assertRejectedEntry(wallet, payment, "DEBIT", "5.0001", null, reason);
        assertRejectedEntry(usd, payment, "DEBIT", "5", null, reason);
        assertRejectedEntry(foreign, payment, "DEBIT", "5", null, reason);
        assertThat(linkedDebits(payment)).isZero();
    }

    private void assertRejectedEntry(UUID wallet, UUID payment, String type, String amount, String key, String reason) {
        assertThatThrownBy(() -> jdbc.update("""
                insert into wallet_transactions
                    (id, wallet_id, payment_id, transaction_type, amount, resulting_balance, idempotency_key, created_at)
                values (gen_random_uuid(), ?, ?, ?, ?, 5, ?, now())
                """, wallet, payment, type, new BigDecimal(amount), key))
                .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining(reason);
    }

    @Test
    void databaseRejectsASecondDebitForTheSamePayment() {
        fundedWallet(merchant, "INR", "10");
        UUID payment = createPayment("5");
        payments.process(merchant.id, payment);
        assertThatThrownBy(() -> jdbc.update("""
                insert into wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, created_at, payment_id)
                select gen_random_uuid(), wallet_id, transaction_type, amount, resulting_balance, created_at, payment_id
                from wallet_transactions where payment_id = ?
                """, payment)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("wallet_transactions_payment_unique");
        assertThat(linkedDebits(payment)).isOne();
    }

    @Test
    void twoPaymentsCannotSpendTheSameFunds() throws Exception {
        UUID wallet = fundedWallet(merchant, "INR", "10");
        UUID first = createPayment("8");
        UUID second = createPayment("8");
        assertCompetingDebitFails(first, () -> payments.process(merchant.id, second));
        assertPending(second);
        assertBalance(wallet, "2");
    }

    @Test
    void manualDebitWaitsForThePaymentAndChecksTheCommittedBalance() throws Exception {
        UUID wallet = fundedWallet(merchant, "INR", "10");
        UUID payment = createPayment("8");
        assertCompetingDebitFails(payment, () -> wallets.changeBalance(merchant.id, wallet, DEBIT,
                new BalanceRequest(new BigDecimal("8"), "INR"), "manual"));
        assertBalance(wallet, "2");
        assertThat(wallets.history(merchant.id, wallet, 0, 10).totalElements()).isEqualTo(2);
    }

    private void assertCompetingDebitFails(UUID payment, Runnable competitor) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = transaction.execute(status -> {
                payments.process(merchant.id, payment);
                var future = executor.submit(competitor);
                // Keep the winning transaction open until PostgreSQL confirms the other writer is blocked.
                int blocker = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select exists (select 1 from pg_stat_activity
                            where ? = any(pg_blocking_pids(pid)) and query like '%wallets%')
                        """, Boolean.class, blocker));
                return future;
            });
            assertThatThrownBy(() -> waiting.get(10, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(WalletConflictException.class)
                    .hasRootCauseMessage("Insufficient wallet balance.");
        }
        assertThat(payments.findById(merchant.id, payment).status()).isEqualTo(PaymentStatus.SUCCESS);
        assertThat(linkedDebits(payment)).isOne();
    }

    @Test
    void rejectedHistoryInsertRollsBackTheFlushedBalanceAndPaymentStatus() {
        UUID wallet = fundedWallet(merchant, "INR", "10");
        UUID payment = createPayment("8");
        jdbc.execute("alter table wallet_transactions add constraint reject_test_debit check (payment_id is null) not valid");
        try {
            assertThatThrownBy(() -> payments.process(merchant.id, payment))
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("reject_test_debit");
        } finally {
            jdbc.execute("alter table wallet_transactions drop constraint reject_test_debit");
        }
        assertPending(payment);
        assertBalance(wallet, "10");
    }

    @Test
    void failureAfterHistoryInsertionRollsBackAllThreeChanges() {
        UUID wallet = fundedWallet(merchant, "INR", "10");
        UUID payment = createPayment("8");
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            payments.process(merchant.id, payment);
            assertThat(linkedDebits(payment)).isOne();
            assertThat(jdbc.queryForObject("select balance from wallets where id = ?", BigDecimal.class, wallet))
                    .isEqualByComparingTo("2");
            assertThat(jdbc.queryForObject("select status from payments where id = ?", String.class, payment))
                    .isEqualTo("SUCCESS");
            throw new IllegalStateException("Test failure after history insertion");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Test failure after history insertion");
        assertPending(payment);
        assertBalance(wallet, "10");
    }

    private UUID fundedWallet(TestMerchant owner, String currency, String amount) {
        UUID wallet = wallets.create(owner.id, currency).id();
        wallets.changeBalance(owner.id, wallet, CREDIT, new BalanceRequest(new BigDecimal(amount), currency), "fund");
        return wallet;
    }

    private UUID createPayment(String amount) {
        return payments.create(merchant.id, new CreatePaymentRequest(new BigDecimal(amount), "INR"),
                UUID.randomUUID().toString()).payment().id();
    }

    private HttpResponse<String> process(TestMerchant caller, UUID payment) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + "/payments/" + payment + "/process"))
                .header("X-API-Key", caller.key).timeout(Duration.ofSeconds(30))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertPending(UUID payment) {
        assertThat(payments.findById(merchant.id, payment).status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(linkedDebits(payment)).isZero();
    }

    private int linkedDebits(UUID payment) {
        return jdbc.queryForObject("select count(*) from wallet_transactions where payment_id = ?", Integer.class, payment);
    }

    private void assertBalance(UUID wallet, String expected) {
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo(expected);
    }
}
