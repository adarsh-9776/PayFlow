package com.payflow.payment.event;

import com.payflow.payment.monitoring.PayFlowMetrics;
import com.payflow.payment.repository.OutboxEventRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
@ConditionalOnProperty(name = "payflow.events.enabled", havingValue = "true")
public class OutboxPublisher {

    private final PayFlowMetrics metrics;

    private final OutboxEventRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate transaction;
    private final String topic;
    private final int batch;
    private final int ackMillis;
    private final int retryMillis;
    private final int maxRetryMillis;

    public OutboxPublisher(PayFlowMetrics metrics, OutboxEventRepository outbox, KafkaTemplate<String, String> kafka,
                           PlatformTransactionManager manager, @Value("${payflow.events.topic}") String topic,
                           @Value("${payflow.events.batch}") int batch, @Value("${payflow.events.ack-ms}") int ackMillis,
                           @Value("${payflow.events.retry-ms}") int retryMillis,
                           @Value("${payflow.events.max-retry-ms}") int maxRetryMillis) {
        if (batch < 1 || batch > 100 || ackMillis < 1 || retryMillis < 1 || maxRetryMillis < retryMillis) {
            throw new IllegalArgumentException("Invalid outbox batch size, timeout or retry interval.");
        }
        this.metrics = metrics;
        this.outbox = outbox;
        this.kafka = kafka;
        this.transaction = new TransactionTemplate(manager);
        this.topic = topic;
        this.batch = batch;
        this.ackMillis = ackMillis;
        this.retryMillis = retryMillis;
        this.maxRetryMillis = maxRetryMillis;
    }

    // Never join a caller's financial transaction. Each attempt locks just one outbox row.
    @Transactional(propagation = Propagation.NEVER)
    public void publishBatch() {
        for (int i = 0; i < batch; i++) {
            Boolean published = transaction.execute(status -> publishNext());
            if (!Boolean.TRUE.equals(published)) {
                break;
            }
        }
    }

    private boolean publishNext() {
        var next = outbox.lockNextReady();
        if (next.isEmpty()) {
            return false;
        }
        var event = next.get();
        if (event.isRetry()) {
            metrics.delivery("retry");
        }
        try {
            kafka.send(topic, event.messageKey(), event.getPayload()).get(ackMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            metrics.delivery("failed");
            Thread.currentThread().interrupt();
            event.retryLater(retryMillis, maxRetryMillis);
            return false;
        } catch (RuntimeException | ExecutionException | TimeoutException failure) {
            metrics.delivery("failed");
            event.retryLater(retryMillis, maxRetryMillis);
            return false;
        }
        event.markPublished();
        metrics.delivery("published");
        return true;
    }
}
