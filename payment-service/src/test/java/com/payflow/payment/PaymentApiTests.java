package com.payflow.payment;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class PaymentApiTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final URI endpoint;
    private final JdbcTemplate jdbc;
    private final TestMerchant merchant;

    PaymentApiTests(Environment environment, JdbcTemplate jdbc) {
        String port = environment.getRequiredProperty("local.server.port");
        this.endpoint = URI.create("http://127.0.0.1:" + port + "/api/v1/payments");
        this.jdbc = jdbc;
        this.merchant = new TestMerchant(jdbc);
    }

    @Test
    void preventsAccidentalCredentialStorageInIdempotencyKeys() throws Exception {
        var response = post(body("10", "INR"), "order-" + merchant.key);
        assertError(response, 400);
        assertThat(response.body().contains(merchant.key)).isFalse();
        assertThat(paymentCount()).isZero();
    }

    @Test
    void rejectsMissingMalformedAndUnknownKeysWithoutWritingPayments() throws Exception {
        String json = body("10", "INR");
        assertError(post(json, "order-1", null), 401);
        assertError(post(json, "order-1", "invalid"), 401);
        String unknown = TestMerchant.randomKey();
        var rejected = post(json, "order-1", unknown);
        assertError(rejected, 401);
        assertThat(rejected.body().contains(unknown)).isFalse();
        assertThat(rejected.headers().firstValue("WWW-Authenticate")).contains("ApiKey realm=\"PayFlow\"");
        assertThat(paymentCount()).isZero();
    }

    @Test
    void usesOnlyTheAuthenticatedIdentityAndRejectsTheStoredHashAsACredential() throws Exception {
        var other = new TestMerchant(jdbc);
        String json = """
                {"merchantId":"%s","amount":10,"currency":"USD"}
                """.formatted(other.id);
        var created = post(json, "order-1");
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().allValues("Set-Cookie")).isEmpty();
        assertThat(JSON.readTree(created.body()).get("merchantId").stringValue()).isEqualTo(merchant.id.toString());
        String hash = jdbc.queryForObject("select key_hash from merchant_api_keys where merchant_id = ?",
                String.class, merchant.id);
        assertThat(merchant.key.equals(hash)).isFalse();
        assertThat(created.body().contains(merchant.key) || created.body().contains(hash)).isFalse();
        assertError(post(json, "order-2", hash), 401);
        assertThat(paymentCount()).isOne();
    }

    @Test
    void blocksForeignReadsAndProcessingWithoutChangingThePayment() throws Exception {
        var created = post(body("10", "USD"), "order-1");
        String id = JSON.readTree(created.body()).get("id").stringValue();
        var other = new TestMerchant(jdbc);
        for (String suffix : List.of("", "/process")) {
            var request = HttpRequest.newBuilder(URI.create(endpoint + "/" + id + suffix))
                    .timeout(Duration.ofSeconds(15));
            if (!suffix.isEmpty()) {
                request.POST(HttpRequest.BodyPublishers.noBody());
            }
            assertError(CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString()), 401);
            request.header("X-API-Key", other.key);
            var denied = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertError(denied, 404);
            assertThat(denied.body()).isEqualTo(get(UUID.randomUUID().toString()).body());
        }
        assertThat(get(id).body()).isEqualTo(created.body());
    }

    @Test
    void rejectsDuplicateHeadersAndRevokedKeys() throws Exception {
        var created = post(body("10", "USD"), "order-1");
        String id = JSON.readTree(created.body()).get("id").stringValue();
        var duplicate = HttpRequest.newBuilder(URI.create(endpoint + "/" + id))
                .header("X-API-Key", merchant.key).header("X-API-Key", merchant.key).build();
        assertError(CLIENT.send(duplicate, HttpResponse.BodyHandlers.ofString()), 401);
        jdbc.update("delete from merchant_api_keys where merchant_id = ?", merchant.id);
        assertError(get(id), 401);
    }

    @Test
    void keepsHealthPublicAndProtectsOtherActuatorPaths() throws Exception {
        var health = HttpRequest.newBuilder(endpoint.resolve("/actuator/health")).build();
        var response = CLIENT.send(health, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).get("status").stringValue()).isEqualTo("UP");
        for (String path : List.of("/actuator", "/actuator/env", "/actuator/health/db", "/error")) {
            var anonymous = HttpRequest.newBuilder(endpoint.resolve(path)).build();
            assertError(CLIENT.send(anonymous, HttpResponse.BodyHandlers.ofString()), 401);
        }
        var env = HttpRequest.newBuilder(endpoint.resolve("/actuator/env"))
                .header("X-API-Key", merchant.key).build();
        assertError(CLIENT.send(env, HttpResponse.BodyHandlers.ofString()), 403);
    }

    @Test
    void createsAndRetrievesAPersistedPayment() throws Exception {
        var response = post(body("123456789012345.6789", "INR"), "order-1");
        assertThat(response.statusCode()).isEqualTo(201);
        var payment = JSON.readTree(response.body());
        UUID id = UUID.fromString(payment.get("id").stringValue());
        assertThat(payment.get("merchantId").stringValue()).isEqualTo(merchant.id.toString());
        assertThat(payment.get("status").stringValue()).isEqualTo("PENDING");
        assertThat(payment.get("currency").stringValue()).isEqualTo("INR");
        assertThat(payment.has("idempotencyKey")).isFalse();
        assertThat(Instant.parse(payment.get("createdAt").stringValue()))
                .isEqualTo(Instant.parse(payment.get("updatedAt").stringValue()));
        assertThat(response.headers().firstValue("Location")).contains("/api/v1/payments/" + id);
        assertThat(response.body()).contains("123456789012345.6789");
        assertThat(jdbc.queryForObject("select amount from payments where id = ?", BigDecimal.class, id))
                .isEqualByComparingTo("123456789012345.6789");

        var retrieved = get(id.toString());
        assertThat(retrieved.statusCode()).isEqualTo(200);
        assertThat(retrieved.body()).isEqualTo(response.body());
    }

    @Test
    void returnsTheSamePaymentForEquivalentAmounts() throws Exception {
        var created = post(body("10", "USD"), "order-1");
        var replay = post(body("10.00000", "USD"), "order-1");
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(created.body());
        assertThat(paymentCount()).isOne();
    }

    @Test
    void rejectsChangesToAmountOrCurrencyWithoutChangingThePayment() throws Exception {
        String original = body("10", "USD");
        var created = post(original, "order-1");
        assertThat(created.statusCode()).isEqualTo(201);
        assertError(post(body("11", "USD"), "order-1"), 409);
        assertError(post(body("10", "EUR"), "order-1"), 409);
        assertThat(post(original, "order-1").body()).isEqualTo(created.body());
        assertThat(paymentCount()).isOne();
    }

    @Test
    void allowsDifferentMerchantsToUseTheSameKey() throws Exception {
        var first = post(body("10", "USD"), "order-1");
        var other = post(body("10", "USD"), "order-1", new TestMerchant(jdbc).key);
        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(other.statusCode()).isEqualTo(201);
        assertThat(JSON.readTree(first.body()).get("id")).isNotEqualTo(JSON.readTree(other.body()).get("id"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.00001", "1000000000000000", "null"})
    void rejectsInvalidAmounts(String amount) throws Exception {
        assertError(post(body(amount, "USD"), "order-1"), 400);
        assertThat(paymentCount()).isZero();
    }

    @Test
    void rejectsInvalidBodiesAndKeys() throws Exception {
        String valid = body("10", "USD");
        assertError(post(valid, null), 400);
        assertError(post(valid, " "), 400);
        assertError(post(valid, "x".repeat(256)), 400);
        assertError(post("{", "order-1"), 400);
        assertError(post("{\"currency\":\"USD\"}", "order-1"), 400);
        assertError(post("{\"amount\":10}", "order-1"), 400);
        assertError(post(body("10", "usd"), "order-1"), 400);
        assertThat(paymentCount()).isZero();
    }

    @Test
    void rejectsUnsupportedContentTypesBeforeCreatingAPayment() throws Exception {
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15))
                .header("X-API-Key", merchant.key)
                .header("Content-Type", "text/plain")
                .header("Idempotency-Key", "order-1")
                .POST(HttpRequest.BodyPublishers.ofString(body("10", "USD"))).build();
        assertError(CLIENT.send(request, HttpResponse.BodyHandlers.ofString()), 415);
        assertThat(paymentCount()).isZero();
    }

    @Test
    void distinguishesMalformedIdsFromMissingPayments() throws Exception {
        assertError(get("invalid"), 400);
        assertError(get(UUID.randomUUID().toString()), 404);
    }

    @Test
    void concurrentDuplicatesCreateExactlyOnePayment() throws Exception {
        String request = body("15.25", "EUR");
        var responses = postConcurrently(request, request);
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 200);
        assertThat(responses.getFirst().body()).isEqualTo(responses.getLast().body());
        assertThat(paymentCount()).isOne();
    }

    @Test
    void concurrentConflictingAmountsPreserveTheWinningPayment() throws Exception {
        var responses = postConcurrently(body("15.25", "EUR"), body("20", "EUR"));
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
        var winner = responses.getFirst().statusCode() == 201 ? responses.getFirst() : responses.getLast();
        String id = JSON.readTree(winner.body()).get("id").stringValue();
        assertThat(get(id).body()).isEqualTo(winner.body());
        assertThat(paymentCount()).isOne();
    }

    private List<HttpResponse<String>> postConcurrently(String firstBody, String secondBody) throws Exception {
        var start = new CyclicBarrier(2);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return post(firstBody, "order-1");
            });
            start.await(10, TimeUnit.SECONDS);
            var second = post(secondBody, "order-1");
            return List.of(first.get(20, TimeUnit.SECONDS), second);
        }
    }

    private String body(String amount, String currency) {
        return """
                {"amount":%s,"currency":"%s"}
                """.formatted(amount, currency);
    }

    private HttpResponse<String> post(String json, String key) throws Exception {
        return post(json, key, merchant.key);
    }

    private HttpResponse<String> post(String json, String key, String apiKey) throws Exception {
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (apiKey != null) {
            request.header("X-API-Key", apiKey);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String id) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(endpoint + "/" + id))
                .header("X-API-Key", merchant.key)
                .timeout(Duration.ofSeconds(15)).GET().build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void assertError(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).isEqualTo(status);
        var error = JSON.readTree(response.body());
        assertThat(error.size()).isEqualTo(2);
        assertThat(error.get("status").intValue()).isEqualTo(status);
        assertThat(error.get("message").stringValue()).isNotBlank();
        assertThat(response.body()).doesNotContain("Exception", "jdbc:", "org.springframework");
    }

    private int paymentCount() {
        return jdbc.queryForObject("select count(*) from payments where merchant_id = ?", Integer.class, merchant.id);
    }
}
