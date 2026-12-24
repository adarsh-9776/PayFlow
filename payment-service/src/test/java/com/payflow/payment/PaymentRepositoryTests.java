package com.payflow.payment;

import com.payflow.payment.entity.Payment;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.repository.PaymentRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@Transactional
class PaymentRepositoryTests {

    private final PaymentRepository payments;
    private final EntityManager entityManager;
    private final JdbcTemplate jdbc;

    PaymentRepositoryTests(PaymentRepository payments, EntityManager entityManager, JdbcTemplate jdbc) {
        this.payments = payments;
        this.entityManager = entityManager;
        this.jdbc = jdbc;
    }

    @Test
    void flywayCreatesThePaymentsTable() {
        assertThat(jdbc.queryForObject("select current_database()", String.class)).isEqualTo("payment_test");
        assertThat(jdbc.queryForObject("""
                select success from flyway_schema_history where script = 'V1__create_payments.sql'
                """, Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("select to_regclass('public.payments')::text", String.class))
                .isEqualTo("payments");
    }

    @ParameterizedTest
    @EnumSource(PaymentStatus.class)
    void savesAndReloadsPaymentDetails(PaymentStatus status) {
        UUID merchantId = UUID.randomUUID();
        BigDecimal amount = new BigDecimal("123456789012345.6789");
        Payment payment = new Payment(merchantId, amount, "INR", "order-1");
        if (status != PaymentStatus.PENDING) {
            payment.startProcessing();
        }
        if (status == PaymentStatus.SUCCESS || status == PaymentStatus.FAILED) {
            payment.finishProcessing(status == PaymentStatus.SUCCESS);
        }
        payments.saveAndFlush(payment);
        UUID id = payment.getId();
        assertThat(id).isNotNull();
        entityManager.clear();

        Payment loaded = payments.findById(id).orElseThrow();
        assertThat(loaded.getId()).isEqualTo(id);
        assertThat(loaded.getMerchantId()).isEqualTo(merchantId);
        assertThat(loaded.getAmount()).isEqualTo(amount);
        assertThat(loaded.getCurrency()).isEqualTo("INR");
        assertThat(loaded.getStatus()).isEqualTo(status);
        assertThat(loaded.getIdempotencyKey()).isEqualTo("order-1");
        assertThat(loaded.getCreatedAt()).isNotNull().isEqualTo(payment.getCreatedAt());
        assertThat(loaded.getUpdatedAt()).isEqualTo(loaded.getCreatedAt());
        assertThat(jdbc.queryForObject("select status from payments where id = ?", String.class, id))
                .isEqualTo(status.name());
    }

    @Test
    void updatesOnlyTheModificationTimestampOnChange() {
        Payment payment = payments.saveAndFlush(newPayment(UUID.randomUUID(), "order-1"));
        var createdAt = payment.getCreatedAt();
        payment.startProcessing();
        payments.flush();
        entityManager.clear();

        Payment loaded = payments.findById(payment.getId()).orElseThrow();
        assertThat(loaded.getCreatedAt()).isEqualTo(createdAt);
        assertThat(loaded.getUpdatedAt()).isAfter(createdAt);
        assertThat(loaded.getStatus()).isEqualTo(PaymentStatus.PROCESSING);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-0.0001"})
    void rejectsNonPositiveAmounts(String amount) {
        Payment payment = new Payment(UUID.randomUUID(), new BigDecimal(amount), "USD", "order-1");
        assertThatThrownBy(() -> payments.saveAndFlush(payment))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("payments_positive_amount");
    }

    @Test
    void rejectsAmountsThatWouldRequireRounding() {
        assertThatThrownBy(() -> new Payment(UUID.randomUUID(), new BigDecimal("1.23456"),
                "USD", "order-1")).isInstanceOf(ArithmeticException.class);
    }

    @Test
    void rejectsDuplicateKeysForTheSameMerchant() {
        UUID merchant = UUID.randomUUID();
        payments.saveAndFlush(newPayment(merchant, "order-1"));
        assertThatThrownBy(() -> payments.saveAndFlush(newPayment(merchant, "order-1")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("payments_merchant_key_unique");
    }

    @Test
    void scopesBothLookupsToTheMerchantAndAllowsKeyReuseAcrossMerchants() {
        UUID merchant = UUID.randomUUID();
        UUID otherMerchant = UUID.randomUUID();
        Payment first = payments.saveAndFlush(newPayment(merchant, "order-1"));
        Payment second = payments.saveAndFlush(newPayment(merchant, "order-2"));
        Payment other = payments.saveAndFlush(newPayment(otherMerchant, "order-1"));
        entityManager.clear();

        assertThat(payments.findByMerchantId(merchant)).extracting(Payment::getId)
                .containsExactlyInAnyOrder(first.getId(), second.getId());
        assertThat(payments.findByMerchantIdAndIdempotencyKey(merchant, "order-1"))
                .get().extracting(Payment::getId).isEqualTo(first.getId());
        assertThat(payments.findByMerchantIdAndIdempotencyKey(otherMerchant, "order-1"))
                .get().extracting(Payment::getId).isEqualTo(other.getId());
        assertThat(payments.findByMerchantIdAndIdempotencyKey(otherMerchant, "order-2")).isEmpty();
    }

    @Test
    void rejectsInvalidCurrencyCodes() {
        Payment payment = new Payment(UUID.randomUUID(), BigDecimal.TEN, "U1", "order-1");
        assertThatThrownBy(() -> payments.saveAndFlush(payment))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("payments_currency_format");
    }

    @Test
    void rejectsUnknownStatusValuesInPostgreSQL() {
        Payment payment = payments.saveAndFlush(newPayment(UUID.randomUUID(), "order-1"));
        assertThatThrownBy(() -> jdbc.update("update payments set status = 'UNKNOWN' where id = ?", payment.getId()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining("payments_valid_status");
    }

    private Payment newPayment(UUID merchantId, String key) {
        return new Payment(merchantId, BigDecimal.TEN, "USD", key);
    }
}
