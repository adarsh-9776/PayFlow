package com.payflow.payment.event;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = {"payflow.events.enabled", "payflow.events.scheduling"}, havingValue = "true")
public class OutboxSchedule {

    private final OutboxPublisher publisher;

    public OutboxSchedule(OutboxPublisher publisher) {
        this.publisher = publisher;
    }

    @Scheduled(fixedDelayString = "${payflow.events.poll-ms}")
    public void poll() {
        publisher.publishBatch();
    }
}
