package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.RefundDtos;
import com.payflow.payment.dto.TransferDtos.CreateRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.exception.WalletConflictException;
import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.RefundService;
import com.payflow.payment.service.WalletService;
import com.payflow.payment.service.WalletTransferService;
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
import java.util.concurrent.CompletableFuture;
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
class WalletTransferTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final WalletTransferService transfers;
    private final WalletService wallets;
    private final PaymentService payments;
    private final RefundService refunds;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final String base;
    private final TestMerchant alice;
    private final TestMerchant bob;
    private final TestMerchant carol;
    private final UUID a;
    private final UUID b;
    private final UUID c;

    WalletTransferTests(WalletTransferService transfers, WalletService wallets, PaymentService payments,
                        RefundService refunds, JdbcTemplate jdbc, PlatformTransactionManager manager,
                        Environment environment) {
        this.transfers = transfers;
        this.wallets = wallets;
        this.payments = payments;
        this.refunds = refunds;
        this.jdbc = jdbc;
        transaction = new TransactionTemplate(manager);
        base = "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + "/api/v1/wallets/";
        alice = new TestMerchant(jdbc);
        bob = new TestMerchant(jdbc);
        carol = new TestMerchant(jdbc);
        a = wallets.create(alice.id, "INR").id();
        b = wallets.create(bob.id, "INR").id();
        c = wallets.create(carol.id, "INR").id();
        wallets.changeBalance(alice.id, a, CREDIT, balance("10"), "fund");
    }

    private BalanceRequest balance(String amount) {
        return new BalanceRequest(new BigDecimal(amount), "INR");
    }

    private WalletTransferService.CreationResult transfer(UUID destination, String amount, String key) {
        return transfers.create(alice.id, a, new CreateRequest(destination, new BigDecimal(amount)), key);
    }

    private String body(UUID destination, String amount) {
        return """
                {"receiverWalletId":"%s","amount":%s}
                """.formatted(destination, amount);
    }

    private HttpResponse<String> send(String path, String credential, String body, String... keys) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(20));
        if (credential != null) {
            request.header("X-API-Key", credential);
        }
        for (String key : keys) {
            request.header("Idempotency-Key", key);
        }
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(UUID destination, String amount, String... keys) throws Exception {
        return send(a + "/transfers", alice.key, body(destination, amount), keys);
    }

    private void assertBalances(String sender, String receiver) {
        var left = wallets.get(alice.id, a).balance();
        var right = wallets.get(bob.id, b).balance();
        assertThat(left).isEqualByComparingTo(sender);
        assertThat(right).isEqualByComparingTo(receiver);
        assertThat(left.add(right)).isEqualByComparingTo("10");
    }

    private void assertNoTransfer() {
        assertBalances("10", "0");
        assertThat(transfers.history(alice.id, a, 0, 10).totalElements()).isZero();
        assertThat(wallets.history(alice.id, a, 0, 10).totalElements()).isOne();
        assertThat(wallets.history(bob.id, b, 0, 10).totalElements()).isZero();
    }

    @Test
    void exactTransferIsVisibleToBothParticipantsWithoutPrivateBalances() throws Exception {
        var response = post(b, "9.9999", "fund");
        assertThat(response.statusCode()).isEqualTo(201);
        var result = JSON.readTree(response.body());
        String id = result.get("id").stringValue();
        assertThat(response.headers().firstValue("Location")).contains("/api/v1/wallets/" + a + "/transfers/" + id);
        assertThat(result.size()).isEqualTo(6);
        assertThat(result.get("senderWalletId").stringValue()).isEqualTo(a.toString());
        assertThat(result.get("receiverWalletId").stringValue()).isEqualTo(b.toString());
        assertThat(result.get("amount").decimalValue()).isEqualByComparingTo("9.9999");
        assertThat(result.get("currency").stringValue()).isEqualTo("INR");
        assertThat(result.has("createdAt")).isTrue();
        assertThat(send(a + "/transfers/" + id, alice.key, null).body()).isEqualTo(response.body());
        assertThat(send(b + "/transfers/" + id, bob.key, null).body()).isEqualTo(response.body());
        assertThat(send(b + "/transfers", bob.key, null).body()).contains(id).doesNotContain("balance", "idempotencyKey");
        assertBalances("0.0001", "9.9999");
        assertThat(jdbc.queryForObject("select count(*) from wallet_transactions where transfer_id = ?",
                Integer.class, UUID.fromString(id))).isEqualTo(2);
        assertEntry(a, alice, id, "DEBIT", "0.0001");
        assertEntry(b, bob, id, "CREDIT", "9.9999");
    }

    private void assertEntry(UUID wallet, TestMerchant owner, String id, String type, String resulting) throws Exception {
        var entry = JSON.readTree(send(wallet + "/transactions", owner.key, null).body()).get("items").get(0);
        assertThat(entry.get("transferId").stringValue()).isEqualTo(id);
        assertThat(entry.get("type").stringValue()).isEqualTo(type);
        assertThat(entry.get("amount").decimalValue()).isEqualByComparingTo("9.9999");
        assertThat(entry.get("resultingBalance").decimalValue()).isEqualByComparingTo(resulting);
        assertThat(entry.has("refundId")).isFalse();
        assertThat(entry.has("paymentId")).isFalse();
    }

    @Test
    void retriesReturnOriginalResultAndConflictsNeverMoveFunds() throws Exception {
        var first = post(b, "10", "order");
        assertThat(first.statusCode()).isEqualTo(201);
        var retry = post(b, "10.00000", "order");
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(post(c, "10", "order").statusCode()).isEqualTo(409);
        assertThat(post(b, "9", "order").statusCode()).isEqualTo(409);
        assertBalances("0", "10");
        assertThat(wallets.get(carol.id, c).balance()).isEqualByComparingTo("0");
        assertThat(transfers.history(alice.id, a, 0, 10).totalElements()).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.00001", "1000000000000000", "null", "\"invalid\"", "1..2"})
    void invalidAmountsCannotMoveMoney(String amount) throws Exception {
        assertThat(post(b, amount, "bad").statusCode()).isEqualTo(400);
        assertNoTransfer();
    }

    @Test
    void invalidWalletRequestsAndInsufficientFundsAreRejected() throws Exception {
        UUID usd = wallets.create(bob.id, "USD").id();
        assertThat(post(a, "1", "self").statusCode()).isEqualTo(409);
        assertThat(post(usd, "1", "currency").statusCode()).isEqualTo(409);
        assertThat(post(b, "10.0001", "excess").statusCode()).isEqualTo(409);
        assertThat(post(UUID.randomUUID(), "1", "missing").statusCode()).isEqualTo(404);
        assertThat(send(UUID.randomUUID() + "/transfers", alice.key, body(b, "1"), "missing").statusCode()).isEqualTo(404);
        assertThat(send(a + "/transfers", alice.key, "{\"amount\":1}", "missing").statusCode()).isEqualTo(400);
        assertNoTransfer();
    }

    @Test
    void receiverOverflowRollsBackTheSenderDebit() throws Exception {
        String limit = "999999999999999.9999";
        wallets.changeBalance(bob.id, b, CREDIT, balance(limit), "top-up");
        var response = post(b, "1", "overflow");
        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("The credit would exceed the wallet balance limit.");
        assertThat(wallets.get(alice.id, a).balance()).isEqualByComparingTo("10");
        assertThat(wallets.get(bob.id, b).balance()).isEqualByComparingTo(limit);
        assertThat(transfers.history(alice.id, a, 0, 10).totalElements()).isZero();
    }

    @Test
    void allRoutesAuthenticateAndEnforceOwnedWalletAndTransferParticipation() throws Exception {
        UUID id = transfer(b, "1", "first").transfer().id();
        String path = a + "/transfers";
        for (String key : new String[]{null, TestMerchant.randomKey(), carol.key, bob.key}) {
            int status = carol.key.equals(key) || bob.key.equals(key) ? 404 : 401;
            assertThat(send(path, key, body(c, "1"), "attempt").statusCode()).isEqualTo(status);
            assertThat(send(path, key, null).statusCode()).isEqualTo(status);
            assertThat(send(path + "/" + id, key, null).statusCode()).isEqualTo(status);
        }
        var unrelated = send(c + "/transfers/" + id, carol.key, null);
        assertThat(unrelated.statusCode()).isEqualTo(404);
        assertThat(unrelated.body()).contains("Transfer not found.");
        assertThat(send(c + "/transfers/" + UUID.randomUUID(), carol.key, null).body()).isEqualTo(unrelated.body());
        assertThat(send(c + "/transfers", carol.key, null).body()).doesNotContain(id.toString());
        assertBalances("9", "1");
    }

    @Test
    void suppliedSenderIdentityCannotAuthorizeAnotherMerchantsWallet() throws Exception {
        String spoofed = """
                {"merchantId":"%s","senderWalletId":"%s","receiverWalletId":"%s","amount":1}
                """.formatted(alice.id, a, c);
        var response = send(a + "/transfers", carol.key, spoofed, "attempt");
        assertThat(response.statusCode()).isEqualTo(404);
        assertNoTransfer();
        assertThat(wallets.get(carol.id, c).balance()).isEqualByComparingTo("0");
    }

    @Test
    void rejectsAmbiguousOrSensitiveKeys() throws Exception {
        assertThat(post(b, "1").statusCode()).isEqualTo(400);
        assertThat(post(b, "1", "a", "b").statusCode()).isEqualTo(400);
        assertThat(post(b, "1", "a,b").statusCode()).isEqualTo(400);
        assertThat(post(b, "1", " ").statusCode()).isEqualTo(400);
        assertThat(post(b, "1", "x".repeat(256)).statusCode()).isEqualTo(400);
        for (String key : new String[]{alice.key, bob.key}) {
            var response = post(b, "1", "order-" + key);
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).doesNotContain(key);
        }
        assertNoTransfer();
    }

    @Test
    void incomingAndOutgoingHistoryUsesUuidToBreakTimestampTies() throws Exception {
        var first = transfer(b, "5", "shared").transfer();
        var second = transfers.create(bob.id, b, new CreateRequest(a, BigDecimal.ONE), "shared").transfer();
        jdbc.update("update wallet_transfers set created_at = ? where id = ?",
                java.sql.Timestamp.from(first.createdAt()), second.id());
        var ids = jdbc.queryForList("select id from wallet_transfers where sender_wallet_id in (?, ?) order by id desc",
                UUID.class, a, b);
        for (int page = 0; page < 2; page++) {
            var response = send(a + "/transfers?page=" + page + "&size=1", alice.key, null);
            var json = JSON.readTree(response.body());
            assertThat(json.get("totalElements").intValue()).isEqualTo(2);
            assertThat(json.get("items").get(0).get("id").stringValue()).isEqualTo(ids.get(page).toString());
        }
        assertThat(send(a + "/transfers?size=101", alice.key, null).statusCode()).isEqualTo(400);
        assertThat(send(a + "/transfers?page=-1", alice.key, null).statusCode()).isEqualTo(400);
    }

    @Test
    void retriesAfterLaterSpendingPreserveTheOriginalResultAndCurrentBalances() throws Exception {
        var original = post(b, "8", "order");
        assertThat(original.statusCode()).isEqualTo(201);
        String reference = JSON.readTree(original.body()).get("id").stringValue();
        wallets.changeBalance(alice.id, a, DEBIT, balance("1"), reference);
        wallets.changeBalance(bob.id, b, DEBIT, balance("5"), reference);
        var retry = post(b, "8.00000", "order");
        assertThat(retry.statusCode()).isEqualTo(200);
        assertThat(retry.body()).isEqualTo(original.body());
        assertThat(wallets.get(alice.id, a).balance()).isEqualByComparingTo("1");
        assertThat(wallets.get(bob.id, b).balance()).isEqualByComparingTo("3");
        assertThat(wallets.history(alice.id, a, 0, 10).totalElements()).isEqualTo(3);
        assertThat(wallets.history(bob.id, b, 0, 10).totalElements()).isEqualTo(2);
    }

    @Test
    void validatesInputBeforeCheckingTheKeyAndConflictsBeforeLookingUpANewReceiver() throws Exception {
        transfer(b, "1", "used");
        UUID missing = UUID.randomUUID();
        assertThat(post(missing, "1", "fresh").statusCode()).isEqualTo(404);
        var conflict = post(missing, "1", "used");
        assertThat(conflict.statusCode()).isEqualTo(409);
        assertThat(conflict.body()).contains("This key was used for a different transfer.");
        assertThat(post(missing, "-1", "used").statusCode()).isEqualTo(400);
        assertThat(send(a + "/transfers", alice.key,
                """
                {"receiverWalletId":"invalid","amount":1}
                """, "used").statusCode()).isEqualTo(400);
        assertBalances("9", "1");
    }

    @Test
    void rejectsAnotherWalletOfTheSameMerchant() throws Exception {
        UUID ownUsd = wallets.create(alice.id, "USD").id();
        var response = post(ownUsd, "1", "own");
        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("Choose a wallet owned by another merchant.");
        assertNoTransfer();
    }

    @Test
    void transfersTheMaximumExactBalanceWithoutRounding() throws Exception {
        String maximum = "999999999999999.9999";
        wallets.changeBalance(alice.id, a, CREDIT, balance("999999999999989.9999"), "top-up");
        assertThat(post(b, maximum, "max").statusCode()).isEqualTo(201);
        assertThat(wallets.get(alice.id, a).balance()).isEqualByComparingTo("0");
        assertThat(wallets.get(bob.id, b).balance()).isEqualByComparingTo(maximum);
    }

    @Test
    void joinedTransactionUsesLockedBalancesEvenWhenBothWalletsWereAlreadyLoaded() {
        transaction.executeWithoutResult(status -> {
            assertBalances("10", "0");
            CompletableFuture.runAsync(() -> transfer(b, "6", "other")).orTimeout(10, TimeUnit.SECONDS).join();
            transfer(b, "3", "joined");
        });
        assertBalances("1", "9");
        assertThat(wallets.history(alice.id, a, 0, 1).items().getFirst().resultingBalance()).isEqualByComparingTo("1");
        assertThat(wallets.history(bob.id, b, 0, 1).items().getFirst().resultingBalance()).isEqualByComparingTo("9");
    }

    @Test
    void duplicateWaitsAndReturnsTheOriginalTransfer() throws Exception {
        var retry = compete(() -> transfer(b, "7.0000", "first"));
        assertThat(retry.created()).isFalse();
        assertThat(retry.transfer()).isEqualTo(transfers.history(alice.id, a, 0, 10).items().getFirst());
        assertBalances("3", "7");
    }

    @Test
    void concurrentConflictingReceiverIsRejected() {
        assertThatThrownBy(() -> compete(() -> transfer(c, "7", "first")))
                .hasCauseInstanceOf(WalletConflictException.class)
                .hasRootCauseMessage("This key was used for a different transfer.");
        assertBalances("3", "7");
        assertThat(wallets.get(carol.id, c).balance()).isEqualByComparingTo("0");
    }

    @Test
    void competingTransfersCannotOverdrawTheSender() {
        assertThatThrownBy(() -> compete(() -> transfer(c, "4", "other")))
                .hasCauseInstanceOf(WalletConflictException.class).hasRootCauseMessage("Insufficient wallet balance.");
        assertBalances("3", "7");
        assertThat(wallets.get(carol.id, c).balance()).isEqualByComparingTo("0");
    }

    @Test
    void overlappingTransferSpendsOnlyCommittedIncomingFunds() throws Exception {
        compete(() -> transfers.create(bob.id, b, new CreateRequest(c, new BigDecimal("5")), "next"));
        assertThat(wallets.get(alice.id, a).balance()).isEqualByComparingTo("3");
        assertThat(wallets.get(bob.id, b).balance()).isEqualByComparingTo("2");
        assertThat(wallets.get(carol.id, c).balance()).isEqualByComparingTo("5");
    }

    @Test
    void manualDebitWaitsAndRechecksAvailableFunds() {
        assertThatThrownBy(() -> compete(() -> wallets.changeBalance(alice.id, a, DEBIT, balance("4"), "manual")))
                .hasCauseInstanceOf(WalletConflictException.class).hasRootCauseMessage("Insufficient wallet balance.");
        assertBalances("3", "7");
    }

    @Test
    void paymentWaitsForIncomingTransferWithoutReversingLocks() throws Exception {
        UUID payment = payments.create(bob.id, new CreatePaymentRequest(BigDecimal.ONE, "INR"), "order").payment().id();
        assertThat(compete(() -> payments.process(bob.id, payment)).status().name()).isEqualTo("SUCCESS");
        assertThat(wallets.get(bob.id, b).balance()).isEqualByComparingTo("6");
        assertThat(wallets.get(alice.id, a).balance()).isEqualByComparingTo("3");
    }

    @Test
    void refundWaitsForTransferAndCreditsTheUpdatedSenderBalance() throws Exception {
        UUID payment = payments.create(alice.id, new CreatePaymentRequest(BigDecimal.ONE, "INR"), "order").payment().id();
        payments.process(alice.id, payment);
        compete(() -> refunds.create(alice.id, payment, new RefundDtos.CreateRequest(BigDecimal.ONE, null), "refund"));
        assertBalances("3", "7");
        assertThat(payments.findById(alice.id, payment).refundedAmount()).isEqualByComparingTo("1");
    }

    private <T> T compete(Callable<T> competitor) throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = transaction.execute(status -> {
                transfer(b, "7", "first");
                int blocker = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                var future = executor.submit(competitor);
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select exists (select 1 from pg_stat_activity
                        where ? = any(pg_blocking_pids(pid)) and query like '%wallets%' and wait_event_type = 'Lock')
                        """, Boolean.class, blocker));
                return future;
            });
            return waiting.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void bothDirectionsWaitForTheLowerUuidBeforeLockingTheHigherUuid() throws Exception {
        wallets.changeBalance(bob.id, b, CREDIT, balance("5"), "fund");
        var ordered = jdbc.queryForList("select id from wallets where id in (?, ?) order by id", UUID.class, a, b);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var waiting = transaction.execute(status -> {
                int blocker = jdbc.queryForObject("select pg_backend_pid() from wallets where id = ? for update",
                        Integer.class, ordered.getFirst());
                var forward = executor.submit(() -> transfer(b, "3", "forward"));
                var reverse = executor.submit(() -> transfers.create(bob.id, b, new CreateRequest(a, BigDecimal.ONE), "reverse"));
                // The second waiter may queue behind the first waiter on the same tuple.
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select count(*) = 2 from pg_stat_activity w
                        where w.query like '%wallets%' and w.wait_event_type = 'Lock'
                          and (? = any(pg_blocking_pids(w.pid)) or exists (
                              select 1 from pg_stat_activity other where other.pid = any(pg_blocking_pids(w.pid))
                              and ? = any(pg_blocking_pids(other.pid))))
                        """, Boolean.class, blocker, blocker));
                assertThat(jdbc.queryForObject("select id from wallets where id = ? for update nowait",
                        UUID.class, ordered.getLast())).isEqualTo(ordered.getLast());
                return java.util.List.of(forward, reverse);
            });
            for (var future : waiting) {
                assertThat(future.get(10, TimeUnit.SECONDS).created()).isTrue();
            }
        }
        assertThat(wallets.get(alice.id, a).balance()).isEqualByComparingTo("8");
        assertThat(wallets.get(bob.id, b).balance()).isEqualByComparingTo("7");
    }

    @Test
    void rejectedTransferInsertRollsBackBothFlushedBalances() {
        jdbc.execute("alter table wallet_transfers add constraint reject_test_transfer check (false) not valid");
        try {
            assertThatThrownBy(() -> transfer(b, "3", "test"))
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("reject_test_transfer");
        } finally {
            jdbc.execute("alter table wallet_transfers drop constraint reject_test_transfer");
        }
        assertNoTransfer();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEBIT", "CREDIT"})
    void failureAtEitherHistoryInsertRollsBackTheTransferAndBothBalances(String direction) throws Exception {
        jdbc.execute("""
                alter table wallet_transactions add constraint reject_test_entry
                check (transfer_id is null or transaction_type <> '%s') not valid
                """.formatted(direction));
        try {
            assertThatThrownBy(() -> transfer(b, "3", "test"))
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("reject_test_entry");
            var error = post(b, "3", "http");
            assertThat(error.statusCode()).isEqualTo(500);
            assertThat(error.body()).doesNotContain("reject_test_entry", "SQL", "wallet_transactions");
            assertThat(JSON.readTree(error.body()).get("message").stringValue()).isEqualTo("The request could not be completed.");
        } finally {
            jdbc.execute("alter table wallet_transactions drop constraint reject_test_entry");
        }
        assertNoTransfer();
    }

    @Test
    void failureAfterBothHistoryInsertsRollsBackAllWrites() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            var id = transfer(b, "3", "test").transfer().id();
            assertThat(jdbc.queryForObject("""
                    select count(*) from wallet_transactions h join wallet_transfers t on t.id = h.transfer_id
                    join wallets w on w.id = h.wallet_id where t.id = ? and h.resulting_balance = w.balance
                    """, Integer.class, id)).isEqualTo(2);
            throw new IllegalStateException("Test failure after both history rows");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Test failure after both history rows");
        assertNoTransfer();
    }

    @ParameterizedTest
    @ValueSource(strings = {"DEBIT", "CREDIT"})
    void databaseRejectsDuplicateDirectionsAndIncorrectEntryDetails(String type) {
        UUID id = transfer(b, "3", "test").transfer().id();
        assertThatThrownBy(() -> jdbc.update("""
                insert into wallet_transactions (id, wallet_id, transfer_id, transaction_type, amount, resulting_balance, created_at)
                select gen_random_uuid(), wallet_id, transfer_id, transaction_type, amount, resulting_balance, created_at
                from wallet_transactions where transfer_id = ? and transaction_type = ?
                """, id, type)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("transfer_direction_unique");
        UUID wrong = type.equals("DEBIT") ? b : a;
        assertThatThrownBy(() -> jdbc.update("""
                update wallet_transactions set wallet_id = ? where transfer_id = ? and transaction_type = ?
                """, wrong, id, type)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("Transfer entry does not match");
        assertThatThrownBy(() -> jdbc.update("""
                update wallet_transactions set amount = 2 where transfer_id = ? and transaction_type = ?
                """, id, type)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("Transfer entry does not match");
        assertThatThrownBy(() -> jdbc.update("""
                update wallet_transactions set idempotency_key = 'manual' where transfer_id = ? and transaction_type = ?
                """, id, type)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("wallet_transactions_source");
        assertBalances("7", "3");
    }

    @Test
    void databaseRejectsMismatchedTransferCurrency() {
        assertThatThrownBy(() -> jdbc.update("""
                insert into wallet_transfers (id, sender_wallet_id, receiver_wallet_id, amount, currency, idempotency_key, created_at)
                values (gen_random_uuid(), ?, ?, 1, 'USD', 'wrong', now())
                """, a, b)).isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("Transfer wallets must have different owners and match the transfer currency.");
        assertNoTransfer();
    }
}
