package com.payflow.payment;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class PaymentServiceApplicationTests {

    private final JdbcTemplate jdbc;

    PaymentServiceApplicationTests(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Test
    void contextLoads() {
    }

    @Test
    void flywayInitializesTheIsolatedDatabase() {
        assertEquals("payment_test", jdbc.queryForObject("select current_database()", String.class));
        assertEquals("flyway_schema_history", jdbc.queryForObject(
                "select to_regclass('public.flyway_schema_history')::text", String.class));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DatabaseConfiguration {

        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:17.12").withDatabaseName("payment_test");
        }
    }
}
