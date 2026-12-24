package com.payflow.payment.repository;

import com.payflow.payment.entity.OutboxEvent;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

import java.util.Optional;
import java.util.UUID;

public interface OutboxEventRepository extends Repository<OutboxEvent, UUID> {

    OutboxEvent saveAndFlush(OutboxEvent event);

    @Query(value = """
            SELECT * FROM outbox_events
            WHERE status = 'PENDING' AND next_retry_at <= CURRENT_TIMESTAMP
            ORDER BY next_retry_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<OutboxEvent> lockNextReady();
}
