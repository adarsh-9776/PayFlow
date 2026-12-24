package com.payflow.payment;

import com.payflow.payment.security.MerchantRateLimiter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@TestConfiguration(proxyBeanMethods = false)
class DatabaseConfiguration {

    @Bean
    @Primary
    @ConditionalOnProperty(name = "test.stub-rate-limiter", havingValue = "true")
    MerchantRateLimiter stubRateLimiter() {
        var limiter = mock(MerchantRateLimiter.class);
        when(limiter.check(any())).thenReturn(new MerchantRateLimiter.Decision(true, 100, 99, 0));
        return limiter;
    }

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:17.12").withDatabaseName("payment_test");
    }
}
