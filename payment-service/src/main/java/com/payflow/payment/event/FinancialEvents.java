package com.payflow.payment.event;

import com.payflow.payment.monitoring.PayFlowMetrics;
import com.payflow.payment.entity.OutboxEvent;
import com.payflow.payment.entity.Payment;
import com.payflow.payment.entity.Refund;
import com.payflow.payment.entity.WalletTransfer;
import com.payflow.payment.enums.FinancialEventType;
import com.payflow.payment.enums.PaymentStatus;
import com.payflow.payment.repository.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class FinancialEvents {

    private final PayFlowMetrics metrics;

    private final OutboxEventRepository outbox;
    private final JsonMapper json;

    public FinancialEvents(PayFlowMetrics metrics, OutboxEventRepository outbox, JsonMapper json) {
        this.metrics = metrics;
        this.outbox = outbox;
        this.json = json;
    }

    public void paymentProcessed(Payment payment) {
        var type = payment.getStatus() == PaymentStatus.SUCCESS
                ? FinancialEventType.PAYMENT_SUCCEEDED : FinancialEventType.PAYMENT_FAILED;
        record(type, payment.getId(), payment.getAmount(), payment.getCurrency(),
                Map.of("merchantId", payment.getMerchantId(), "paymentId", payment.getId()));
    }

    public void refundCompleted(UUID merchantId, Refund refund) {
        record(FinancialEventType.REFUND_COMPLETED, refund.getId(), refund.getAmount(), refund.getCurrency(),
                Map.of("merchantId", merchantId, "paymentId", refund.getPaymentId(), "refundId", refund.getId()));
    }

    public void transferCompleted(WalletTransfer transfer) {
        record(FinancialEventType.WALLET_TRANSFER_COMPLETED, transfer.getId(), transfer.getAmount(),
                transfer.getCurrency(), Map.of("transferId", transfer.getId(),
                        "senderWalletId", transfer.getSenderWalletId(), "receiverWalletId", transfer.getReceiverWalletId()));
    }

    private void record(FinancialEventType type, UUID aggregateId, BigDecimal amount, String currency,
                        Map<String, UUID> references) {
        UUID eventId = UUID.randomUUID();
        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        // Serialize only explicitly selected fields, never an entity or request.
        var envelope = Map.of("eventId", eventId, "eventType", type.name(), "schemaVersion", 1,
                "aggregateType", type.aggregateType(), "aggregateId", aggregateId,
                "amount", amount, "currency", currency, "createdAt", createdAt.toString(), "references", references);
        outbox.saveAndFlush(new OutboxEvent(eventId, type, aggregateId, createdAt, json.writeValueAsString(envelope)));
        metrics.financialOutcome(type);
    }
}
