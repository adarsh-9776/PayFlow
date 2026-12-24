package com.payflow.payment.event;

import com.payflow.payment.monitoring.PayFlowMetrics;
import com.payflow.payment.enums.FinancialEventType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "payflow.events.enabled", havingValue = "true")
public class FinancialEventConsumer {

    private final PayFlowMetrics metrics;

    private final JsonMapper json;
    private final JdbcTemplate jdbc;
    private final String group;

    public FinancialEventConsumer(PayFlowMetrics metrics, JsonMapper json, JdbcTemplate jdbc,
                                  @Value("${spring.kafka.consumer.group-id}") String group) {
        this.metrics = metrics;
        this.json = json;
        this.jdbc = jdbc;
        this.group = group;
    }

    @KafkaListener(topics = "${payflow.events.topic}", groupId = "${spring.kafka.consumer.group-id}")
    @Transactional
    public void consume(String payload) {
        UUID id;
        FinancialEventType type;
        try {
            JsonNode event = json.readTree(payload);
            id = uuid(event, "eventId");
            type = FinancialEventType.valueOf(event.required("eventType").stringValue());
            var version = event.required("schemaVersion");
            if (!version.isIntegralNumber() || !version.toString().equals("1")
                    || !type.aggregateType().equals(event.required("aggregateType").stringValue())) {
                throw new IllegalArgumentException();
            }
            validateDetails(event, type);
        } catch (RuntimeException invalid) {
            // Do not attach the parser exception. Its message may contain input data.
            throw new IllegalArgumentException("Invalid or unsupported financial event.");
        }

        // The receipt itself is the side effect. The listener returns only after the transaction commits.
        int inserted = jdbc.update("""
                INSERT INTO processed_events (consumer_group, event_id, event_type, schema_version)
                VALUES (?, ?, ?, 1) ON CONFLICT (consumer_group, event_id) DO NOTHING
                """, group, id, type.name());
        metrics.receipt(inserted == 1);
    }

    private void validateDetails(JsonNode event, FinancialEventType type) {
        Instant.parse(event.required("createdAt").stringValue());
        var amount = event.required("amount");
        if (!amount.isNumber() || amount.decimalValue().signum() <= 0
                || !event.required("currency").stringValue().matches("[A-Z]{3}")) {
            throw new IllegalArgumentException();
        }
        var references = event.required("references");
        UUID aggregate = uuid(event, "aggregateId");
        UUID reference;
        if (type == FinancialEventType.WALLET_TRANSFER_COMPLETED) {
            uuid(references, "senderWalletId");
            uuid(references, "receiverWalletId");
            reference = uuid(references, "transferId");
        } else {
            uuid(references, "merchantId");
            UUID payment = uuid(references, "paymentId");
            reference = type == FinancialEventType.REFUND_COMPLETED ? uuid(references, "refundId") : payment;
        }
        if (!aggregate.equals(reference)) {
            throw new IllegalArgumentException();
        }
    }

    private UUID uuid(JsonNode node, String field) {
        String value = node.required(field).stringValue();
        UUID id = UUID.fromString(value);
        if (!id.toString().equalsIgnoreCase(value)) {
            throw new IllegalArgumentException();
        }
        return id;
    }
}
