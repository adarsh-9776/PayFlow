package com.payflow.payment;

import com.payflow.payment.monitoring.PayFlowMetrics;
import com.payflow.payment.monitoring.DependencyMonitor;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.WalletTransactionType;
import com.payflow.payment.event.FinancialEventConsumer;
import com.payflow.payment.event.OutboxPublisher;
import com.payflow.payment.repository.OutboxEventRepository;
import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.WalletService;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
        properties = {"payflow.events.enabled=true", "payflow.events.scheduling=false",
                "payflow.events.topic=financial-test", "spring.kafka.consumer.group-id=receipt-test",
                "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=1",
                "payflow.simulation.approved=true", "logging.level.org.apache.kafka=WARN"})
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
@MockitoSpyBean(types = KafkaTemplate.class)
class KafkaEventTests {

    @TestConfiguration(proxyBeanMethods = false)
    static class Broker {
        @Bean
        @ServiceConnection
        KafkaContainer kafkaBroker() {
            return new KafkaContainer("apache/kafka:4.4.0");
        }
    }

    private static final String TOPIC = "financial-test";
    private final KafkaContainer broker;
    private final MeterRegistry registry;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxPublisher publisher;
    private final FinancialEventConsumer consumer;
    private final OutboxEventRepository outbox;
    private final PlatformTransactionManager manager;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final WalletService wallets;
    private final TestMerchant merchant;
    private final UUID wallet;
    private final UUID payment;
    private final UUID event;
    private final String payload;

    KafkaEventTests(MeterRegistry registry, KafkaContainer broker, KafkaTemplate<String, String> kafka, OutboxPublisher publisher,
                    FinancialEventConsumer consumer, OutboxEventRepository outbox, PlatformTransactionManager manager,
                    JdbcTemplate jdbc, WalletService wallets, PaymentService payments) {
        this.broker = broker;
        this.registry = registry;
        this.kafka = kafka;
        this.publisher = publisher;
        this.consumer = consumer;
        this.outbox = outbox;
        this.manager = manager;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = jdbc;
        this.wallets = wallets;
        // This Spring context owns a separate PostgreSQL container and has no scheduled polling.
        jdbc.update("delete from outbox_events");
        merchant = new TestMerchant(jdbc);
        wallet = wallets.create(merchant.id, "INR").id();
        wallets.changeBalance(merchant.id, wallet, WalletTransactionType.CREDIT,
                new BalanceRequest(BigDecimal.TEN, "INR"), "fund");
        payment = payments.create(merchant.id, new CreatePaymentRequest(BigDecimal.ONE, "INR"), "order").payment().id();
        payments.process(merchant.id, payment);
        event = outboxValue("id", UUID.class);
        payload = outboxValue("payload", String.class);
    }

    private <T> T outboxValue(String column, Class<T> type) {
        return jdbc.queryForObject("select " + column + " from outbox_events where aggregate_id = ?", type, payment);
    }

    private int receipts() {
        return jdbc.queryForObject("""
                select count(*) from processed_events where event_id = ? and consumer_group = 'receipt-test'
                """, Integer.class, event);
    }

    @Test
    void retryDelayDoublesAndStopsAtTheConfiguredMaximum() {
        transaction.executeWithoutResult(status -> {
            var row = outbox.lockNextReady().orElseThrow();
            for (long delay : new long[]{10000, 20000, 25000, 25000}) {
                var before = java.time.Instant.now();
                row.retryLater(10000, 25000);
                outbox.saveAndFlush(row);
                var due = outboxValue("next_retry_at", java.sql.Timestamp.class).toInstant();
                assertThat(due).isBetween(before.plusMillis(delay - 1), java.time.Instant.now().plusMillis(delay + 1));
                assertThat(outbox.lockNextReady()).isEmpty();
            }
            status.setRollbackOnly();
        });
    }

    private void awaitReceipt() {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(receipts()).isOne());
    }

    private double deliveries(String result) {
        return registry.get("payflow.delivery").tag("result", result).counter().count();
    }

    @Test
    void publisherWaitsForAcknowledgementAndRedeliveryDoesNotRepeatThePayment(
            @org.springframework.beans.factory.annotation.Autowired DependencyMonitor monitor,
            @org.springframework.beans.factory.annotation.Autowired PrometheusMeterRegistry prometheus) throws Exception {
        double published = deliveries("published");
        double processed = deliveries("processed");
        double duplicates = deliveries("duplicate");
        publisher.publishBatch();
        assertThat(deliveries("published")).isEqualTo(published + 1);
        assertThat(outboxValue("status", String.class)).isEqualTo("PUBLISHED");
        assertThat(outboxValue("published_at", java.sql.Timestamp.class)).isNotNull();
        awaitReceipt();
        kafka.send(TOPIC, payment.toString(), payload).get(15, TimeUnit.SECONDS);
        // A marker on the same partition proves the duplicate was consumed before checking the count.
        UUID marker = UUID.randomUUID();
        kafka.send(TOPIC, payment.toString(), payload.replace(event.toString(), marker.toString())).get(15, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(20)).until(() -> jdbc.queryForObject(
                "select count(*) from processed_events where event_id = ?", Integer.class, marker) == 1);
        assertThat(receipts()).isOne();
        await().atMost(Duration.ofSeconds(5)).until(() -> deliveries("processed") >= processed + 2
                && deliveries("duplicate") >= duplicates + 1);
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo("9");
        assertThat(wallets.history(merchant.id, wallet, 0, 10).totalElements()).isEqualTo(2);
        monitor.refresh();
        assertThat(registry.get("payflow.dependency.up").tag("dependency", "kafka").gauge().value()).isOne();
        var clientMetrics = registry.getMeters().stream().map(meter -> meter.getId().getName())
                .filter(name -> name.startsWith("kafka.") && name.endsWith(".rate")).distinct().toList();
        assertThat(clientMetrics).contains("kafka.producer.record.send.rate",
                "kafka.consumer.fetch.manager.records.consumed.rate");
        var names = prometheus.scrape().lines().filter(line -> line.startsWith("kafka_"))
                .map(line -> line.split("[{ ]", 2)[0]).distinct().toList();
        assertThat(names).contains("kafka_producer_record_send_rate",
                "kafka_consumer_fetch_manager_records_consumed_rate");
    }

    @Test
    void unavailableBrokerRetainsTheSameEnvelopeUntilAnAcknowledgedRetry() {
        double failed = deliveries("failed");
        double retries = deliveries("retry");
        var factory = new DefaultKafkaProducerFactory<String, String>(Map.of(
                "bootstrap.servers", "127.0.0.1:1", "max.block.ms", 500,
                "key.serializer", StringSerializer.class, "value.serializer", StringSerializer.class));
        try {
            var offline = new OutboxPublisher(new PayFlowMetrics(registry), outbox,
                    new KafkaTemplate<>(factory), manager, TOPIC, 1, 500, 1000, 2000);
            offline.publishBatch();
            assertThat(deliveries("failed")).isEqualTo(failed + 1);
        } finally {
            factory.destroy();
        }
        assertThat(outboxValue("status", String.class)).isEqualTo("PENDING");
        assertThat(outboxValue("attempts", Integer.class)).isOne();
        assertThat(outboxValue("last_error", String.class)).isEqualTo("Kafka publication not confirmed");
        assertThat(outboxValue("published_at", java.sql.Timestamp.class)).isNull();
        assertThat(outboxValue("payload", String.class)).isEqualTo(payload);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            publisher.publishBatch();
            assertThat(outboxValue("status", String.class)).isEqualTo("PUBLISHED");
        });
        assertThat(outboxValue("attempts", Integer.class)).isEqualTo(2);
        assertThat(deliveries("retry")).isEqualTo(retries + 1);
        assertThat(outboxValue("id", UUID.class)).isEqualTo(event);
        awaitReceipt();
    }

    @Test
    void competingPublisherSkipsLockedRowAndRollbackReleasesIt() {
        try (var executor = Executors.newSingleThreadExecutor()) {
            transaction.executeWithoutResult(status -> {
                assertThat(outbox.lockNextReady()).isPresent();
                try {
                    executor.submit(publisher::publishBatch).get(5, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError("Publisher failed to skip the locked row", failure);
                }
                assertThat(outboxValue("attempts", Integer.class)).isZero();
                status.setRollbackOnly();
            });
        }
        publisher.publishBatch();
        assertThat(outboxValue("attempts", Integer.class)).isOne();
        awaitReceipt();
    }

    @Test
    void concurrentConsumersCommitOnlyOneReceipt() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            var waiting = transaction.execute(status -> {
                consumer.consume(payload);
                int blocker = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                var future = executor.submit(() -> consumer.consume(payload));
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                        select exists (select 1 from pg_stat_activity
                        where ? = any(pg_blocking_pids(pid)) and query like '%processed_events%')
                        """, Boolean.class, blocker));
                return future;
            });
            waiting.get(10, TimeUnit.SECONDS);
        }
        assertThat(receipts()).isOne();
    }

    @Test
    void failedConsumerTransactionLeavesNoReceiptAndAllowsKafkaRedelivery() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            consumer.consume(payload);
            assertThat(receipts()).isOne();
            throw new IllegalStateException("Test failure after receipt insertion");
        })).isInstanceOf(IllegalStateException.class).hasMessage("Test failure after receipt insertion");
        assertThat(receipts()).isZero();
        publisher.publishBatch();
        awaitReceipt();
    }

    @Test
    void publisherCannotJoinAnExistingTransaction() {
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> publisher.publishBatch()))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
        assertThat(outboxValue("attempts", Integer.class)).isZero();
    }

    @Test
    void pausedTestBrokerLeavesEventPendingUntilRecovery() throws Exception {
        kafka.partitionsFor(TOPIC);
        var docker = broker.getDockerClient();
        docker.pauseContainerCmd(broker.getContainerId()).exec();
        try {
            publisher.publishBatch();
            assertThat(outboxValue("status", String.class)).isEqualTo("PENDING");
            assertThat(outboxValue("published_at", java.sql.Timestamp.class)).isNull();
            assertThat(outboxValue("payload", String.class)).isEqualTo(payload);
        } finally {
            docker.unpauseContainerCmd(broker.getContainerId()).exec();
        }
        await().pollInSameThread().atMost(Duration.ofSeconds(40)).untilAsserted(() -> {
            publisher.publishBatch();
            assertThat(outboxValue("status", String.class)).isEqualTo("PUBLISHED");
        });
        awaitReceipt();
    }

    @Test
    void invalidRecordsReachTheDeadLetterTopicWithoutLeakingInputAndConsumptionResumes() throws Exception {
        double sentNotices = deliveries("dlt_success");
        double failedNotices = deliveries("dlt_failure");
        String dlt = TOPIC + ".DLT";
        // Fail the first recovery send. The same source offset must be retried before advancing.
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("Test recovery failure")))
                .doCallRealMethod().when(kafka).send(eq(dlt), anyString(), anyString());
        try (var reader = new KafkaConsumer<String, String>(Map.of("bootstrap.servers", broker.getBootstrapServers(),
                "enable.auto.commit", false), new StringDeserializer(), new StringDeserializer())) {
            var partitions = reader.partitionsFor(dlt, Duration.ofSeconds(15)).stream()
                    .map(p -> new TopicPartition(dlt, p.partition())).toList();
            reader.assign(partitions);
            reader.seekToBeginning(partitions);
            var invalid = java.util.List.of("bad-input", payload.replace(event.toString(), "invalid"),
                    payload.replace("\"references\"", "\"unknown\""),
                    payload.replace("\"aggregateType\":\"PAYMENT\"", "\"aggregateType\":\"REFUND\""),
                    payload.replace("PAYMENT_SUCCEEDED", "UNSUPPORTED"), payload.replace("\"schemaVersion\":1", "\"schemaVersion\":9"));
            var offsets = new ArrayList<Long>();
            for (String value : invalid) {
                var sent = kafka.send(TOPIC, 0, "sensitive-key", value).get(15, TimeUnit.SECONDS);
                offsets.add(sent.getRecordMetadata().offset());
            }
            String firstKey = "0:" + offsets.getFirst();
            var json = JsonMapper.builder().build();
            await().pollInSameThread().atMost(Duration.ofSeconds(35)).until(() -> {
                for (var record : reader.poll(Duration.ofMillis(500))) {
                    assertThat(record.value()).doesNotContain("bad-input", "sensitive-key", "amount", "Exception");
                    var notice = json.readTree(record.value());
                    assertThat(notice.size()).isEqualTo(4);
                    assertThat(notice.get("topic").stringValue()).isEqualTo(TOPIC);
                    assertThat(notice.get("error").stringValue()).isEqualTo("Processing failed");
                    assertThat(notice.get("partition").intValue()).isZero();
                    offsets.remove(Long.valueOf(notice.get("offset").longValue()));
                }
                return offsets.isEmpty();
            });
            assertThat(receipts()).isZero();
            verify(kafka, times(2)).send(eq(dlt), eq(firstKey), anyString());
            await().atMost(Duration.ofSeconds(5)).until(() -> deliveries("dlt_success") >= sentNotices + invalid.size());
            assertThat(deliveries("dlt_failure")).isGreaterThan(failedNotices);
            var valid = kafka.send(TOPIC, 0, payment.toString(), payload).get(15, TimeUnit.SECONDS);
            awaitReceipt();
            try (var admin = Admin.create(Map.of("bootstrap.servers", broker.getBootstrapServers()))) {
                await().atMost(Duration.ofSeconds(15)).until(() -> {
                    var committed = admin.listConsumerGroupOffsets("receipt-test")
                            .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS).get(new TopicPartition(TOPIC, 0));
                    return committed != null && committed.offset() == valid.getRecordMetadata().offset() + 1;
                });
            }
        }
    }
}
