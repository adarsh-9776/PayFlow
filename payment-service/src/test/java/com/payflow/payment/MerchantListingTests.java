package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.RefundDtos.CreateRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.RefundService;
import com.payflow.payment.service.WalletService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS, properties = "payflow.simulation.approved=true")
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class MerchantListingTests {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final String base;
    private final WalletService wallets;
    private final PaymentService payments;
    private final RefundService refunds;
    private final JdbcTemplate jdbc;
    private final TestMerchant owner;
    private final TestMerchant other;

    MerchantListingTests(Environment environment, WalletService wallets, PaymentService payments,
                         RefundService refunds, JdbcTemplate jdbc) {
        base = "http://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + "/api/v1/";
        this.wallets = wallets;
        this.payments = payments;
        this.refunds = refunds;
        this.jdbc = jdbc;
        owner = new TestMerchant(jdbc);
        other = new TestMerchant(jdbc);
    }

    private String get(String path, String key, int expected) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        if (key != null) {
            request.header("X-API-Key", key);
        }
        var response = CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path).isEqualTo(expected);
        return response.body();
    }

    private JsonNode page(String path) throws Exception {
        return JSON.readTree(get(path, owner.key, 200));
    }

    private UUID payment(TestMerchant merchant, BigDecimal amount) {
        return payments.create(merchant.id, new CreatePaymentRequest(amount, "INR"),
                UUID.randomUUID().toString()).payment().id();
    }

    @Test
    void emptyPagesIgnoreClientSuppliedMerchantIdentity() throws Exception {
        wallets.create(other.id, "INR");
        payment(other, BigDecimal.TEN);
        for (String path : List.of("payments", "wallets")) {
            var result = page(path + "?merchantId=" + other.id);
            assertThat(result.get("items").size()).isZero();
            assertThat(result.get("totalElements").intValue()).isZero();
            assertThat(result.get("page").intValue()).isZero();
            assertThat(result.get("size").intValue()).isEqualTo(20);
        }
    }

    @Test
    void walletsArePagedByCurrencyWithinTheMerchant() throws Exception {
        var usd = wallets.create(owner.id, "USD");
        wallets.create(other.id, "EUR");
        wallets.create(owner.id, "INR");
        assertThat(page("wallets?size=1").at("/items/0/currency").stringValue()).isEqualTo("INR");
        var second = page("wallets?page=1&size=1");
        assertThat(second.get("totalElements").intValue()).isEqualTo(2);
        assertThat(second.get("page").intValue()).isOne();
        assertThat(second.at("/items/0/id").stringValue()).isEqualTo(usd.id().toString());
        assertThat(second.at("/items/0/merchantId").stringValue()).isEqualTo(owner.id.toString());
        assertThat(page("wallets?page=2&size=1").get("items").size()).isZero();
    }

    @Test
    void paymentsUseNewestFirstThenDescendingPostgresUuidAndFilteredCounts() throws Exception {
        payment(other, BigDecimal.TEN);
        payment(owner, BigDecimal.ONE);
        payment(owner, BigDecimal.TEN);
        jdbc.update("update payments set created_at = '2025-01-01' where merchant_id = ?", owner.id);
        var newest = payment(owner, BigDecimal.ONE);
        var ids = jdbc.queryForList("select id from payments where merchant_id = ? order by created_at desc, id desc",
                UUID.class, owner.id);
        assertThat(ids.getFirst()).isEqualTo(newest);
        for (int i = 0; i < 3; i++) {
            var result = page("payments?status=PENDING&size=1&page=" + i);
            assertThat(result.get("totalElements").intValue()).isEqualTo(3);
            assertThat(result.at("/items/0/id").stringValue()).isEqualTo(ids.get(i).toString());
        }
        assertThat(page("payments?status=FAILED").get("items").size()).isZero();
    }

    @Test
    void successfulPaymentsIncludePartialAndFullRefundSummaries(@Autowired EntityManagerFactory factory) throws Exception {
        var wallet = wallets.create(owner.id, "INR");
        wallets.changeBalance(owner.id, wallet.id(), WalletTransactionType.CREDIT,
                new BalanceRequest(BigDecimal.TEN, "INR"), "fund");
        var id = payment(owner, BigDecimal.TEN);
        payments.process(owner.id, id);
        payment(owner, BigDecimal.ONE);
        refunds.create(owner.id, id, new CreateRequest(new BigDecimal("2.1234"), null), "partial");
        var result = page("payments?status=SUCCESS");
        assertThat(result.get("totalElements").intValue()).isOne();
        var item = result.at("/items/0");
        assertThat(item).isEqualTo(page("payments/" + id));
        assertThat(item.get("refundedAmount").decimalValue()).isEqualByComparingTo("2.1234");
        assertThat(item.get("remainingRefundableAmount").decimalValue()).isEqualByComparingTo("7.8766");
        assertThat(item.get("refundStatus").stringValue()).isEqualTo("PARTIALLY_REFUNDED");
        refunds.create(owner.id, id, new CreateRequest(new BigDecimal("7.8766"), null), "rest");
        var full = page("payments?status=SUCCESS").at("/items/0");
        assertThat(full.get("refundStatus").stringValue()).isEqualTo("FULLY_REFUNDED");
        assertThat(full.get("remainingRefundableAmount").decimalValue()).isZero();

        // A full page needs one projection and one count, with no per-payment queries.
        var statistics = factory.unwrap(SessionFactory.class).getStatistics();
        boolean enabled = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        try {
            long before = statistics.getPrepareStatementCount();
            var mixed = payments.list(owner.id, 0, 2, null);
            assertThat(mixed.items()).hasSize(2);
            assertThat(mixed.totalElements()).isEqualTo(2);
            assertThat(statistics.getPrepareStatementCount() - before).isEqualTo(2);
        } finally {
            statistics.setStatisticsEnabled(enabled);
        }
    }

    @Test
    void monetaryValuesRemainExactJsonNumbersAtMaximumPrecision() throws Exception {
        var maximum = new BigDecimal("999999999999999.9999");
        var wallet = wallets.create(owner.id, "INR");
        wallets.changeBalance(owner.id, wallet.id(), WalletTransactionType.CREDIT,
                new BalanceRequest(maximum, "INR"), "fund");
        payment(owner, maximum);
        assertThat(get("wallets", owner.key, 200)).contains("\"balance\":999999999999999.9999");
        assertThat(get("payments", owner.key, 200)).contains("\"amount\":999999999999999.9999");
    }

    @Test
    void bothListsRequireAuthenticationAndValidateParameters() throws Exception {
        for (String path : List.of("wallets", "payments")) {
            get(path, null, 401);
            get(path, TestMerchant.randomKey(), 401);
            for (String query : List.of("page=-1", "size=0", "size=101", "page=abc", "page=2147483647&size=2")) {
                get(path + "?" + query, owner.key, 400);
            }
            get(path + "?size=100", owner.key, 200);
        }
        for (String status : List.of("", "success", "UNKNOWN", "FAILED&status=PENDING")) {
            get("payments?status=" + status, owner.key, 400);
        }
    }
}
