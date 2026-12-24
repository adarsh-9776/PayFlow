package com.payflow.payment.event;

import com.payflow.payment.monitoring.PayFlowMetrics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "payflow.events.enabled", havingValue = "true")
public class KafkaConfiguration {

    private final PayFlowMetrics metrics;

    private final String topic;
    private final int partitions;
    private final int replicas;

    public KafkaConfiguration(PayFlowMetrics metrics, @Value("${payflow.events.topic}") String topic,
                              @Value("${payflow.events.partitions}") int partitions,
                              @Value("${payflow.events.replicas}") int replicas) {
        this.metrics = metrics;
        this.topic = topic;
        this.partitions = partitions;
        this.replicas = replicas;
    }

    @Bean
    NewTopic financialTopic() {
        return TopicBuilder.name(topic).partitions(partitions).replicas(replicas).build();
    }

    @Bean
    NewTopic deadLetterTopic() {
        return TopicBuilder.name(topic + ".DLT").partitions(partitions).replicas(replicas).build();
    }

    @Bean
    DefaultErrorHandler financialErrorHandler(KafkaTemplate<String, String> kafka, JsonMapper json,
                                               @Value("${payflow.events.ack-ms}") int ackMillis) {
        return new DefaultErrorHandler((record, failure) -> {
            // Preserve the source coordinates without copying untrusted values, keys or exception headers.
            String notice = json.writeValueAsString(Map.of("topic", record.topic(),
                    "partition", record.partition(), "offset", record.offset(), "error", "Processing failed"));
            try {
                kafka.send(topic + ".DLT", record.partition() + ":" + record.offset(), notice)
                        .get(ackMillis, TimeUnit.MILLISECONDS);
                metrics.delivery("dlt_success");
            } catch (InterruptedException interrupted) {
                metrics.delivery("dlt_failure");
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Dead-letter publication interrupted.");
            } catch (Exception unavailable) {
                metrics.delivery("dlt_failure");
                throw new IllegalStateException("Dead-letter publication not confirmed.");
            }
        }, new FixedBackOff(500L, 2L));
    }
}
