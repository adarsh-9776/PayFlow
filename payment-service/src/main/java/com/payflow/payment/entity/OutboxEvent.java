package com.payflow.payment.entity;

import com.payflow.payment.enums.FinancialEventType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    private UUID id;

    private String aggregateType;
    private UUID aggregateId;

    @Enumerated(EnumType.STRING)
    private FinancialEventType eventType;

    @Column(columnDefinition = "text")
    private String payload;

    private String status;
    private Instant createdAt;
    private Instant publishedAt;
    private int attempts;
    private Instant nextRetryAt;
    private String lastError;

    protected OutboxEvent() {
    }

    public OutboxEvent(UUID id, FinancialEventType type, UUID aggregateId, Instant createdAt, String payload) {
        this.id = id;
        this.aggregateType = type.aggregateType();
        this.aggregateId = aggregateId;
        this.eventType = type;
        this.payload = payload;
        this.createdAt = createdAt;
        status = "PENDING";
        nextRetryAt = createdAt;
    }

    public String messageKey() {
        return aggregateId.toString();
    }

    public String getPayload() {
        return payload;
    }

    public boolean isRetry() {
        return attempts > 0;
    }

    public void markPublished() {
        attempts++;
        status = "PUBLISHED";
        publishedAt = Instant.now();
        nextRetryAt = null;
        lastError = null;
    }

    public void retryLater(long initialMillis, long maximumMillis) {
        long delay = initialMillis;
        for (int i = 0; i < attempts && delay < maximumMillis; i++) {
            delay = Math.min(maximumMillis, delay * 2);
        }
        attempts++;
        nextRetryAt = Instant.now().plusMillis(delay);
        lastError = "Kafka publication not confirmed";
    }
}
