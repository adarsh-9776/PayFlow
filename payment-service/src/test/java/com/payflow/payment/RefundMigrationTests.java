package com.payflow.payment;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestConstructor;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS, properties = "payflow.simulation.approved=true")
@Import(DatabaseConfiguration.class)
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class RefundMigrationTests {

    private final JdbcTemplate jdbc;

    RefundMigrationTests(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Test
    void versionFivePreservesPopulatedVersionFourAndAcceptsARefundOfItsDebit() {
        var migration = Flyway.configure().dataSource(jdbc.getDataSource()).schemas("refund_upgrade");
        migration.target("4").load().migrate();
        UUID merchant = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        UUID wallet = UUID.randomUUID();
        jdbc.update("insert into refund_upgrade.merchant_api_keys values (?, repeat('b', 64))", merchant);
        jdbc.update("""
                insert into refund_upgrade.payments values
                (?, ?, 5, 'INR', 'SUCCESS', 'paid', now(), now()),
                (gen_random_uuid(), ?, 3, 'INR', 'SUCCESS', 'legacy', now(), now())
                """, payment, merchant, merchant);
        jdbc.update("insert into refund_upgrade.wallets (id, merchant_id, currency, balance) values (?, ?, 'INR', 5)",
                wallet, merchant);
        jdbc.update("""
                insert into refund_upgrade.wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, idempotency_key, created_at, payment_id)
                values (gen_random_uuid(), ?, 'CREDIT', 10, 10, 'manual', now(), null),
                       (gen_random_uuid(), ?, 'DEBIT', 5, 5, null, now(), ?)
                """, wallet, wallet, payment);
        String payments = "select * from refund_upgrade.payments order by id";
        String entries = "select * from refund_upgrade.wallet_transactions order by sequence_number";
        var originalPayments = jdbc.queryForList(payments);
        var originalEntries = jdbc.queryForList(entries);
        var originalWallet = jdbc.queryForMap("select * from refund_upgrade.wallets");

        assertThat(migration.target("5").load().migrate().migrationsExecuted).isOne();
        assertThat(jdbc.queryForList(payments)).isEqualTo(originalPayments);
        assertThat(jdbc.queryForMap("select * from refund_upgrade.wallets")).isEqualTo(originalWallet);
        originalEntries.forEach(entry -> entry.put("refund_id", null));
        assertThat(jdbc.queryForList(entries)).isEqualTo(originalEntries);
        assertThat(jdbc.queryForList("select * from refund_upgrade.refunds")).isEmpty();

        UUID refund = UUID.randomUUID();
        jdbc.update("""
                insert into refund_upgrade.refunds (id, payment_id, amount, currency, idempotency_key, created_at)
                values (?, ?, 2, 'INR', 'partial', now())
                """, refund, payment);
        jdbc.update("update refund_upgrade.wallets set balance = 7 where id = ?", wallet);
        assertThat(jdbc.update("""
                insert into refund_upgrade.wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, created_at, refund_id)
                values (gen_random_uuid(), ?, 'CREDIT', 2, 7, now(), ?)
                """, wallet, refund)).isOne();
    }
}
