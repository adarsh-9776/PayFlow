package com.payflow.payment.monitoring;

import com.payflow.payment.enums.FinancialEventType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
public class PayFlowMetrics {

    private final EnumMap<FinancialEventType, Counter> operations = new EnumMap<>(FinancialEventType.class);
    private final Map<String, Counter> deliveries = new HashMap<>();
    private final Counter redisFailures;
    private final Counter rejections;

    public PayFlowMetrics(MeterRegistry registry) {
        for (var type : FinancialEventType.values()) {
            operations.put(type, registry.counter("payflow.operations", "outcome", type.name()));
        }
        for (String result : List.of("published", "failed", "retry", "processed", "duplicate",
                "dlt_success", "dlt_failure")) {
            deliveries.put(result, registry.counter("payflow.delivery", "result", result));
        }
        redisFailures = registry.counter("payflow.admission", "result", "redis_failure");
        rejections = registry.counter("payflow.admission", "result", "rejected");
    }

    public void admissionFailed(boolean redisFailure) {
        increment(redisFailure ? redisFailures : rejections);
    }

    public void financialOutcome(FinancialEventType type) {
        afterCommit(operations.get(type));
    }

    public void receipt(boolean inserted) {
        afterCommit(deliveries.get(inserted ? "processed" : "duplicate"));
    }

    public void delivery(String result) {
        increment(deliveries.get(result));
    }

    private void increment(Counter counter) {
        try {
            counter.increment();
        } catch (RuntimeException unavailable) {
            // Telemetry is best effort. A failed meter must not change a business or delivery result.
        }
    }

    private void afterCommit(Counter counter) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                increment(counter);
            }
        });
    }
}
