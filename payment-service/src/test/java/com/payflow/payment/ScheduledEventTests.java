package com.payflow.payment;

import com.payflow.payment.dto.CreatePaymentRequest;
import com.payflow.payment.dto.WalletDtos.BalanceRequest;
import com.payflow.payment.enums.WalletTransactionType;

import com.payflow.payment.service.PaymentService;
import com.payflow.payment.service.WalletService;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.test.context.TestConstructor;

import org.testcontainers.kafka.KafkaContainer;

import java.math.BigDecimal;
import java.time.Duration;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS,
        properties = {"payflow.events.enabled=true", "payflow.events.scheduling=true", "payflow.events.poll-ms=250",
                "payflow.events.topic=scheduled-test", "spring.kafka.consumer.group-id=scheduled-group",
                "payflow.simulation.approved=true", "logging.level.org.apache.kafka=WARN"})
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class ScheduledEventTests {

    @TestConfiguration(proxyBeanMethods = false)
    static class Broker {
        @Bean
        @ServiceConnection
        KafkaContainer kafkaBroker() {
            return new KafkaContainer("apache/kafka:4.4.0");
        }
    }


    @Test
    void scheduledPollPublishesCommittedPaymentAndListenerCommitsReceipt(
            @org.springframework.beans.factory.annotation.Autowired WalletService wallets, @org.springframework.beans.factory.annotation.Autowired PaymentService payments,
            @org.springframework.beans.factory.annotation.Autowired JdbcTemplate jdbc) {
        var merchant = new TestMerchant(jdbc);
        UUID wallet = wallets.create(merchant.id, "INR").id();
        wallets.changeBalance(merchant.id, wallet, WalletTransactionType.CREDIT,
                new BalanceRequest(BigDecimal.TEN, "INR"), "fund");
        UUID payment = payments.create(merchant.id, new CreatePaymentRequest(BigDecimal.ONE, "INR"), "order").payment().id();
        payments.process(merchant.id, payment);
        await().atMost(Duration.ofSeconds(40)).untilAsserted(() -> assertThat(jdbc.queryForObject("""
                select count(*) from outbox_events o join processed_events p on p.event_id = o.id
                where o.aggregate_id = ? and o.status = 'PUBLISHED' and p.consumer_group = 'scheduled-group'
                """, Integer.class, payment)).isOne());
        assertThat(wallets.get(merchant.id, wallet).balance()).isEqualByComparingTo("9");
    }
}
