package com.payflow.payment;

import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.WalletTransactionType;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class WalletApiTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    private static final String INR = "{\"currency\":\"INR\"}";
    private final String endpoint;
    private final JdbcTemplate jdbc;
    private final TestMerchant merchant;
    private final WalletService wallets;

    WalletApiTests(Environment environment, JdbcTemplate jdbc, WalletService wallets) {
        this.wallets = wallets;
        endpoint = "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + "/api/v1/wallets";
        this.jdbc = jdbc;
        merchant = new TestMerchant(jdbc);
    }

    @Test
    void createsOneZeroBalanceWalletPerMerchantAndCurrency() throws Exception {
        String path = create();
        var wallet = get(path);
        assertThat(wallet.get("merchantId").stringValue()).isEqualTo(merchant.id.toString());
        assertThat(wallet.get("currency").stringValue()).isEqualTo("INR");
        assertThat(wallet.get("createdAt")).isEqualTo(wallet.get("updatedAt"));
        checkState(path, "0", 0);
        assertStatus(send("", INR, null, merchant.key), 409);
        assertStatus(send("", "{\"currency\":\"USD\"}", null, merchant.key), 201);
        assertStatus(send("", INR, null, new TestMerchant(jdbc).key), 201);
        assertStatus(send("", "{\"currency\":\"inr\"}", null, merchant.key), 400);
    }

    @Test
    void concurrentCreationProducesOnlyOneWallet() throws Exception {
        var responses = concurrently(() -> send("", INR, null, merchant.key),
                () -> send("", INR, null, merchant.key));
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
        assertThat(jdbc.queryForObject("select count(*) from wallets where merchant_id = ? and currency = 'INR'",
                Integer.class, merchant.id)).isOne();
    }

    @Test
    void databaseRejectsNegativeBalances() throws Exception {
        String path = create();
        assertThatThrownBy(() -> jdbc.update("update wallets set balance = -0.0001 where id = ?",
                UUID.fromString(path.substring(1))))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("wallets_balance_check");
        checkState(path, "0", 0);
    }

    @Test
    void returnsOriginalResultsAfterLaterChangesAndPaginatesNewestFirst() throws Exception {
        String path = create();
        var credit = change(path + "/credit", "20.1234", "first");
        var debit = change(path + "/debit", "5", "second");
        assertStatus(credit, 200);
        assertStatus(debit, 200);
        assertThat(change(path + "/credit", "20.1234", "first").body()).isEqualTo(credit.body());
        assertThat(change(path + "/debit", "5.00000", "second").body()).isEqualTo(debit.body());
        checkState(path, "15.1234", 2);

        var latest = get(path + "/transactions?size=1&page=0");
        var earlier = get(path + "/transactions?size=1&page=1");
        assertThat(latest.get("totalElements").intValue()).isEqualTo(2);
        assertThat(latest.get("items").get(0)).isEqualTo(JSON.readTree(debit.body()));
        assertThat(earlier.get("items").get(0)).isEqualTo(JSON.readTree(credit.body()));
        assertThat(debit.body()).contains("DEBIT", "15.1234").doesNotContain("idempotencyKey");
        assertThat(credit.body()).contains("CREDIT", "20.1234");
        assertStatus(send(path + "/transactions?page=-1", null, null, merchant.key), 400);
        assertStatus(send(path + "/transactions?size=101", null, null, merchant.key), 400);
    }

    @Test
    void rejectsConflictsCurrencyMismatchAndInsufficientBalance() throws Exception {
        String path = create();
        assertStatus(change(path + "/debit", "1", "empty"), 409);
        assertStatus(change(path + "/credit", "10", "one"), 200);
        assertStatus(change(path + "/credit", "11", "one"), 409);
        assertStatus(change(path + "/debit", "10", "one"), 409);
        String usd = "{\"currency\":\"USD\",\"amount\":10}";
        assertStatus(send(path + "/credit", usd, "one", merchant.key), 409);
        assertStatus(send(path + "/debit", usd, "two", merchant.key), 400);
        assertStatus(change(path + "/debit", "11", "overdraft"), 409);
        checkState(path, "10", 1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.00001", "1000000000000000", "null", "\"invalid\""})
    void rejectsInvalidAmountsWithoutWritingHistory(String amount) throws Exception {
        String path = create();
        for (String action : List.of("/credit", "/debit")) {
            assertStatus(change(path + action, amount, "invalid"), 400);
        }
        checkState(path, "0", 0);
    }

    @Test
    void preservesExactPrecisionAndPreventsBalanceOverflow() throws Exception {
        String path = create();
        String maximum = "999999999999999.9999";
        assertStatus(change(path + "/credit", maximum, "max"), 200);
        assertStatus(change(path + "/credit", "0.0001", "more"), 409);
        checkState(path, maximum, 1);
        assertStatus(change(path + "/debit", maximum, "all"), 200);
        checkState(path, "0", 2);
    }

    @Test
    void requiresAuthenticationAndProtectsEveryWalletRoute() throws Exception {
        String path = create();
        var foreign = new TestMerchant(jdbc);
        assertStatus(send("", INR, null, null), 401);
        assertStatus(send("", INR, null, TestMerchant.randomKey()), 401);
        for (String suffix : List.of("", "/transactions", "/credit", "/debit")) {
            String body = suffix.equals("/credit") || suffix.equals("/debit") ? amountBody("1") : null;
            assertStatus(send(path + suffix, body, "key", null), 401);
            assertStatus(send(path + suffix, body, "key", TestMerchant.randomKey()), 401);
            assertStatus(send(path + suffix, body, "key", foreign.key), 404);
        }
        for (String action : List.of("/credit", "/debit")) {
            assertStatus(change(path + action, "1", null), 400);
            var rejected = change(path + action, "1", "order-" + merchant.key);
            assertStatus(rejected, 400);
            assertThat(rejected.body().contains(merchant.key)).isFalse();
        }
        checkState(path, "0", 0);
    }

    @Test
    void rejectsAmbiguousIdempotencyHeaders() throws Exception {
        String path = create();
        var request = HttpRequest.newBuilder(URI.create(endpoint + path + "/credit"))
                .header("X-API-Key", merchant.key)
                .header("Idempotency-Key", "first")
                .header("Idempotency-Key", "second")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(amountBody("10"))).build();
        assertStatus(CLIENT.send(request, HttpResponse.BodyHandlers.ofString()), 400);
        checkState(path, "0", 0);
    }

    @Test
    void concurrentDuplicateCreditsApplyExactlyOnce() throws Exception {
        String path = create();
        var responses = concurrently(() -> change(path + "/credit", "8", "same"),
                () -> change(path + "/credit", "8.00000", "same"));
        assertThat(responses).extracting(HttpResponse::statusCode).containsOnly(200);
        assertThat(responses.getFirst().body()).isEqualTo(responses.getLast().body());
        checkState(path, "8", 1);
    }

    @Test
    void concurrentConflictingCreditsPreserveOnlyTheWinningResult() throws Exception {
        String path = create();
        var responses = concurrently(() -> change(path + "/credit", "8", "same"),
                () -> change(path + "/credit", "9", "same"));
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
        boolean firstWon = responses.getFirst().statusCode() == 200;
        String amount = firstWon ? "8" : "9";
        var winner = firstWon ? responses.getFirst() : responses.getLast();
        assertThat(change(path + "/credit", amount, "same").body()).isEqualTo(winner.body());
        checkState(path, amount, 1);
    }

    @Test
    void concurrentDebitsCannotSpendTheSameFundsTwice() throws Exception {
        String path = create();
        assertStatus(change(path + "/credit", "10", "fund"), 200);
        var responses = concurrently(() -> change(path + "/debit", "8", "first"),
                () -> change(path + "/debit", "8", "second"));
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
        checkState(path, "2", 2);
    }

    @Test
    void rollsBackBalanceWhenPostgresRejectsTheHistoryInsert() throws Exception {
        String path = create();
        var before = get(path);
        // This temporary constraint exists only in the isolated test database.
        jdbc.execute("alter table wallet_transactions add constraint reject_test_insert "
                + "check (idempotency_key <> 'reject-history')");
        try {
            // Verify the exact database failure before checking the sanitized HTTP response.
            UUID id = UUID.fromString(path.substring(1));
            var request = new BalanceRequest(BigDecimal.TEN, "INR");
            assertThatThrownBy(() -> wallets.changeBalance(merchant.id, id, WalletTransactionType.CREDIT,
                    request, "reject-history"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasStackTraceContaining("reject_test_insert");
            assertThat(get(path)).isEqualTo(before);
            checkState(path, "0", 0);
            var failed = change(path + "/credit", "10", "reject-history");
            assertStatus(failed, 500);
            assertThat(failed.body()).doesNotContain("reject_test_insert", "SQLException");
            assertThat(get(path)).isEqualTo(before);
            checkState(path, "0", 0);
        } finally {
            jdbc.execute("alter table wallet_transactions drop constraint reject_test_insert");
        }
        assertStatus(change(path + "/credit", "10", "reject-history"), 200);
        checkState(path, "10", 1);
    }

    private List<HttpResponse<String>> concurrently(Callable<HttpResponse<String>> firstRequest,
                                                     Callable<HttpResponse<String>> secondRequest) throws Exception {
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return firstRequest.call();
            });
            start.await(10, TimeUnit.SECONDS);
            var second = secondRequest.call();
            return List.of(first.get(20, TimeUnit.SECONDS), second);
        }
    }

    private void checkState(String path, String balance, int rows) throws Exception {
        UUID id = UUID.fromString(path.substring(1));
        assertThat(jdbc.queryForObject("select balance from wallets where id = ?", BigDecimal.class, id))
                .isEqualByComparingTo(balance);
        assertThat(jdbc.queryForObject("select count(*) from wallet_transactions where wallet_id = ?", Integer.class, id))
                .isEqualTo(rows);
        assertThat(get(path).get("balance").decimalValue()).isEqualByComparingTo(balance);
    }

    private String create() throws Exception {
        var response = send("", INR, null, merchant.key);
        assertStatus(response, 201);
        return "/" + JSON.readTree(response.body()).get("id").stringValue();
    }

    private JsonNode get(String path) throws Exception {
        var response = send(path, null, null, merchant.key);
        assertStatus(response, 200);
        return JSON.readTree(response.body());
    }

    private String amountBody(String amount) {
        return "{\"currency\":\"INR\",\"amount\":" + amount + "}";
    }

    private HttpResponse<String> change(String path, String amount, String key) throws Exception {
        return send(path, amountBody(amount), key, merchant.key);
    }

    private HttpResponse<String> send(String path, String body, String key, String apiKey) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(Duration.ofSeconds(15));
        if (apiKey != null) {
            request.header("X-API-Key", apiKey);
        }
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void assertStatus(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).isEqualTo(status);
    }
}
