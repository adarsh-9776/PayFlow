package com.payflow.payment.monitoring;

import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.admin.Admin;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Component
@EnableScheduling
public class DependencyMonitor {

    private final JdbcTemplate database;
    private final RedisConnectionFactory redis;
    private final boolean eventsEnabled;
    private final boolean pollEnabled;
    private final KafkaAdmin kafka;
    private Admin admin;
    private volatile double postgresUp = Double.NaN;
    private volatile double redisUp = Double.NaN;
    private volatile double kafkaUp = Double.NaN;
    private volatile Backlog backlog;
    private final Clock clock;
    private volatile long sampledAt = Long.MIN_VALUE;

    private record Backlog(long pending, long published, double ageSeconds) {}

    public DependencyMonitor(MeterRegistry registry, DataSource source, RedisConnectionFactory redis,
                             @Value("${payflow.monitoring.poll:true}") boolean pollEnabled,
                             @Value("${payflow.events.enabled}") boolean eventsEnabled,
                             KafkaAdmin kafka) {
        database = new JdbcTemplate(source);
        clock = registry.config().clock();
        database.setQueryTimeout(2);
        this.redis = redis;
        this.pollEnabled = pollEnabled;
        this.eventsEnabled = eventsEnabled;
        this.kafka = kafka;
        registry.gauge("payflow.outbox.pending", this, m -> m.pending());
        registry.gauge("payflow.outbox.published", this, m -> m.published());
        registry.gauge("payflow.outbox.oldest.seconds", this, m -> m.oldest());
        for (String dependency : List.of("postgres", "redis", "kafka")) {
            registry.gauge("payflow.dependency.up", Tags.of("dependency", dependency),
                    this, m -> m.availability(dependency));
        }
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 5000)
    public void scheduledPoll() {
        if (pollEnabled) {
            refresh();
        }
    }

    public synchronized void refresh() {
        long started = clock.monotonicTime();
        try {
            backlog = database.queryForObject("""
                    select count(*) filter (where status = 'PENDING'),
                           count(*) filter (where status = 'PUBLISHED'),
                           coalesce(extract(epoch from now() - min(created_at)
                               filter (where status = 'PENDING')), 0)
                    from outbox_events
                    """, (row, index) -> new Backlog(row.getLong(1), row.getLong(2),
                    Math.max(0, row.getDouble(3))));
            postgresUp = 1;
        } catch (RuntimeException unavailable) {
            backlog = null;
            postgresUp = 0;
        }
        try (var connection = redis.getConnection()) {
            redisUp = "PONG".equals(connection.ping()) ? 1 : 0;
        } catch (RuntimeException unavailable) {
            redisUp = 0;
        }
        if (eventsEnabled) {
            kafkaUp = brokerAvailable() ? 1 : 0;
        }
        sampledAt = started;
    }

    private boolean brokerAvailable() {
        try {
            if (admin == null) {
                var properties = new HashMap<>(kafka.getConfigurationProperties());
                properties.put("request.timeout.ms", 1500);
                properties.put("default.api.timeout.ms", 2000);
                admin = Admin.create(properties);
            }
            return !admin.describeCluster().nodes().get(2, TimeUnit.SECONDS).isEmpty();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception unavailable) {
            return false;
        }
    }

    @PreDestroy
    synchronized void close() {
        if (admin != null) {
            admin.close(Duration.ZERO);
        }
    }

    private boolean stale() {
        return sampledAt == Long.MIN_VALUE || clock.monotonicTime() - sampledAt > TimeUnit.SECONDS.toNanos(60);
    }

    private double availability(String name) {
        if (stale()) {
            return Double.NaN;
        }
        return switch (name) {
            case "postgres" -> postgresUp;
            case "redis" -> redisUp;
            default -> kafkaUp;
        };
    }

    private double pending() {
        var sample = backlog;
        return stale() || sample == null ? Double.NaN : sample.pending();
    }

    private double published() {
        var sample = backlog;
        return stale() || sample == null ? Double.NaN : sample.published();
    }

    private double oldest() {
        var sample = backlog;
        return stale() || sample == null ? Double.NaN : sample.ageSeconds();
    }
}
