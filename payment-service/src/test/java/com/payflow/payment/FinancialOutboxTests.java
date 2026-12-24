package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.RefundDtos;
import com.payflow.payment.dto.TransferDtos;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.event.FinancialEvents;
import com.payflow.payment.exception.WalletConflictException;
import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.RefundService;
import com.payflow.payment.service.WalletService;
import com.payflow.payment.service.WalletTransferService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS, properties = "payflow.simulation.approved=true")
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class FinancialOutboxTests {

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final RefundService refunds;
    private final WalletTransferService transfers;
    private final WalletService wallets;
    private final TransactionTemplate transaction;
    private final TestMerchant merchant;
    private final UUID wallet;
    private final UUID receiver;
    private final UUID payment;

    FinancialOutboxTests(JdbcTemplate jdbc, PaymentService payments, RefundService refunds,
                         WalletTransferService transfers, WalletService wallets, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.refunds = refunds;
        this.transfers = transfers;
        this.wallets = wallets;
        transaction = new TransactionTemplate(manager);
        merchant = new TestMerchant(jdbc);
        wallet = wallets.create(merchant.id, "INR").id();
        receiver = wallets.create(new TestMerchant(jdbc).id, "INR").id();
        wallets.changeBalance(merchant.id, wallet, WalletTransactionType.CREDIT,
                new BalanceRequest(BigDecimal.TEN, "INR"), "private-funding-key");
        payment = payments.create(merchant.id, new CreatePaymentRequest(new BigDecimal("2.3456"), "INR"),
                "private-payment-key").payment().id();
    }

    @Test
    void completedOperationsWriteOneSafeEnvelopePerAggregateAcrossRetries() {
        payments.process(merchant.id, payment);
        var request = new RefundDtos.CreateRequest(BigDecimal.ONE, "private reason");
        var refund = refunds.create(merchant.id, payment, request, "private-refund-key").refund();
        assertThat(refunds.create(merchant.id, payment, request, "private-refund-key").created()).isFalse();
        var send = new TransferDtos.CreateRequest(receiver, BigDecimal.ONE);
        var transfer = transfers.create(merchant.id, wallet, send, "private-transfer-key").transfer();
        assertThat(transfers.create(merchant.id, wallet, send, "private-transfer-key").created()).isFalse();
        assertEnvelope(payment, "PAYMENT_SUCCEEDED", "2.3456", "paymentId", merchant.id);
        assertEnvelope(refund.id(), "REFUND_COMPLETED", "1", "refundId", payment);
        assertEnvelope(transfer.id(), "WALLET_TRANSFER_COMPLETED", "1", "transferId", receiver);
    }

    private void assertEnvelope(UUID aggregate, String type, String expectedAmount, String field, UUID participant) {
        var row = jdbc.queryForMap("select * from outbox_events where aggregate_id = ?", aggregate);
        String payload = (String) row.get("payload");
        assertThat(payload).contains(participant.toString()).doesNotContain(merchant.key, "private", "reason", "balance", "idempotency");
        var event = JsonMapper.builder().build().readTree(payload);
        assertThat(event.get("eventId").stringValue()).isEqualTo(row.get("id").toString());
        assertThat(event.get("eventType").stringValue()).isEqualTo(type);
        assertThat(event.get("aggregateId").stringValue()).isEqualTo(aggregate.toString());
        assertThat(event.get("references").get(field).stringValue()).isEqualTo(aggregate.toString());
        assertThat(event.get("schemaVersion").intValue()).isOne();
        assertThat(event.get("currency").stringValue()).isEqualTo("INR");
        assertThat(event.get("amount").decimalValue()).isEqualByComparingTo(expectedAmount);
        assertThat(Instant.parse(event.get("createdAt").stringValue())).isNotNull();
        assertThat(row.get("status")).isEqualTo("PENDING");
    }

    @Test
    void rejectedOperationsAndPendingPaymentsProduceNoEvents() {
        var excessive = new TransferDtos.CreateRequest(receiver, new BigDecimal("11"));
        assertThatThrownBy(() -> transfers.create(merchant.id, wallet, excessive, "excess"))
                .isInstanceOf(WalletConflictException.class).hasMessage("Insufficient wallet balance.");
        assertThat(jdbc.queryForObject("""
                select count(*) from outbox_events where aggregate_id = ? or
                payload::jsonb -> 'references' ->> 'senderWalletId' = ?
                """, Integer.class, payment, wallet.toString())).isZero();
    }

    @Test
    void recordingRequiresAnExistingTransaction(
            @org.springframework.beans.factory.annotation.Autowired FinancialEvents events) {
        assertThatThrownBy(() -> events.paymentProcessed(null))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void databaseRejectsDuplicateLogicalOutcomesAndInvalidPublicationStates() {
        payments.process(merchant.id, payment);
        assertThatThrownBy(() -> jdbc.update("""
                insert into outbox_events (id, aggregate_type, aggregate_id, event_type, payload, status, created_at, next_retry_at)
                select gen_random_uuid(), aggregate_type, aggregate_id, event_type, payload, status, created_at, next_retry_at
                from outbox_events where aggregate_id = ?
                """, payment)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update("update outbox_events set attempts = 1 where aggregate_id = ?", payment))
                .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("check constraint");
        assertThatThrownBy(() -> jdbc.update("update outbox_events set status = 'PUBLISHED' where aggregate_id = ?", payment))
                .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("check constraint");
    }

    @Test
    void failedEventInsertReversesRefundAndTransferWrites() {
        payments.process(merchant.id, payment);
        jdbc.execute("alter table outbox_events add constraint reject_completion check (false) not valid");
        try {
            assertThatThrownBy(() -> refunds.create(merchant.id, payment,
                    new RefundDtos.CreateRequest(BigDecimal.ONE, null), "refund"))
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("reject_completion");
            assertThatThrownBy(() -> transfers.create(merchant.id, wallet,
                    new TransferDtos.CreateRequest(receiver, BigDecimal.ONE), "transfer"))
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("reject_completion");
        } finally {
            jdbc.execute("alter table outbox_events drop constraint reject_completion");
        }
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo("7.6544");
        assertThat(refunds.history(merchant.id, payment, 0, 10).totalElements()).isZero();
        assertThat(transfers.history(merchant.id, wallet, 0, 10).totalElements()).isZero();
        assertThat(wallets.history(merchant.id, wallet, 0, 10).totalElements()).isEqualTo(2);
        assertThat(jdbc.queryForObject("select balance from wallets where id = ?", BigDecimal.class, receiver))
                .isEqualByComparingTo("0");
    }

    @Test
    void financialRollbackRemovesTheFlushedEvent() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            payments.process(merchant.id, payment);
            assertEnvelope(payment, "PAYMENT_SUCCEEDED", "2.3456", "paymentId", merchant.id);
            throw new IllegalStateException("Test failure after outbox insert");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Test failure after outbox insert");
        assertUnchanged();
    }

    @Test
    void outboxConstraintFailureRollsBackPaymentDebitAndHistory() {
        jdbc.execute("alter table outbox_events add constraint reject_test_event check (false) not valid");
        try {
            assertThatThrownBy(() -> payments.process(merchant.id, payment))
                    .isInstanceOf(DataIntegrityViolationException.class).hasStackTraceContaining("reject_test_event");
        } finally {
            jdbc.execute("alter table outbox_events drop constraint reject_test_event");
        }
        assertUnchanged();
    }

    private void assertUnchanged() {
        assertThat(jdbc.queryForObject("select count(*) from outbox_events where aggregate_id = ?",
                Integer.class, payment)).isZero();
        assertThat(payments.findById(merchant.id, payment).status()).isEqualTo(PaymentStatus.PENDING);
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo("10");
        assertThat(wallets.history(merchant.id, wallet, 0, 10).totalElements()).isOne();
    }
}
