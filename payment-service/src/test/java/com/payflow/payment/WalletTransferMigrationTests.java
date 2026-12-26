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
class WalletTransferMigrationTests {

    private final JdbcTemplate jdbc;

    WalletTransferMigrationTests(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Test
    void upgradePreservesManualPaymentAndRefundHistoryAndAcceptsNewTransfers() {
        var migration = Flyway.configure().dataSource(jdbc.getDataSource()).schemas("transfer_upgrade");
        migration.target("5").load().migrate();
        UUID owner = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        UUID receiver = UUID.randomUUID();
        UUID payment = UUID.randomUUID();
        UUID refund = UUID.randomUUID();
        jdbc.update("""
                insert into transfer_upgrade.wallets (id, merchant_id, currency, balance)
                values (?, ?, 'INR', 7), (?, gen_random_uuid(), 'INR', 0)
                """, sender, owner, receiver);
        jdbc.update("""
                insert into transfer_upgrade.payments values (?, ?, 5, 'INR', 'SUCCESS', 'order', now(), now())
                """, payment, owner);
        jdbc.update("""
                insert into transfer_upgrade.wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, idempotency_key, payment_id, created_at)
                values (gen_random_uuid(), ?, 'CREDIT', 10, 10, 'manual', null, now()),
                       (gen_random_uuid(), ?, 'DEBIT', 5, 5, null, ?, now())
                """, sender, sender, payment);
        jdbc.update("""
                insert into transfer_upgrade.refunds (id, payment_id, amount, currency, idempotency_key, created_at)
                values (?, ?, 2, 'INR', 'partial', now())
                """, refund, payment);
        jdbc.update("""
                insert into transfer_upgrade.wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, refund_id, created_at)
                values (gen_random_uuid(), ?, 'CREDIT', 2, 7, ?, now())
                """, sender, refund);

        String wallets = "select * from transfer_upgrade.wallets order by id";
        String entries = "select * from transfer_upgrade.wallet_transactions order by sequence_number";
        var before = jdbc.queryForList(wallets);
        var history = jdbc.queryForList(entries);
        var paid = jdbc.queryForMap("select * from transfer_upgrade.payments");
        var returned = jdbc.queryForMap("select * from transfer_upgrade.refunds");

        assertThat(migration.target("6").load().migrate().migrationsExecuted).isOne();
        assertThat(jdbc.queryForList(wallets)).isEqualTo(before);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.payments")).isEqualTo(paid);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.refunds")).isEqualTo(returned);
        history.forEach(entry -> entry.put("transfer_id", null));
        assertThat(jdbc.queryForList(entries)).isEqualTo(history);
        assertThat(jdbc.queryForList("select * from transfer_upgrade.wallet_transfers")).isEmpty();

        UUID transfer = UUID.randomUUID();
        jdbc.update("""
                insert into transfer_upgrade.wallet_transfers values (?, ?, ?, 3, 'INR', 'transfer', now())
                """, transfer, sender, receiver);
        jdbc.update("update transfer_upgrade.wallets set balance = 4 where id = ?", sender);
        jdbc.update("update transfer_upgrade.wallets set balance = 3 where id = ?", receiver);
        assertThat(jdbc.update("""
                insert into transfer_upgrade.wallet_transactions
                    (id, wallet_id, transaction_type, amount, resulting_balance, transfer_id, created_at)
                values (gen_random_uuid(), ?, 'DEBIT', 3, 4, ?, now()),
                       (gen_random_uuid(), ?, 'CREDIT', 3, 3, ?, now())
                """, sender, transfer, receiver, transfer)).isEqualTo(2);

        // Upgrade a complete V6 ledger without sending events for historical operations.
        var balances = jdbc.queryForList(wallets);
        var ledger = jdbc.queryForList(entries);
        var originalTransfer = jdbc.queryForMap("select * from transfer_upgrade.wallet_transfers");
        assertThat(migration.target("7").load().migrate().migrationsExecuted).isOne();
        assertThat(jdbc.queryForList(wallets)).isEqualTo(balances);
        assertThat(jdbc.queryForList(entries)).isEqualTo(ledger);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.payments")).isEqualTo(paid);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.refunds")).isEqualTo(returned);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.wallet_transfers")).isEqualTo(originalTransfer);
        assertThat(jdbc.queryForList("select * from transfer_upgrade.outbox_events")).isEmpty();
        assertThat(jdbc.queryForList("select * from transfer_upgrade.processed_events")).isEmpty();

        // V8 adds only the listing index to the populated V7 schema.
        assertThat(migration.target("8").load().migrate().migrationsExecuted).isOne();
        assertThat(jdbc.queryForObject("""
                select indexdef from pg_indexes where schemaname = 'transfer_upgrade'
                and tablename = 'payments' and indexname = 'payments_merchant_history'
                """, String.class)).contains("(merchant_id, created_at DESC, id DESC)");
        assertThat(migration.target("9").load().migrate().migrationsExecuted).isOne();
        assertThat(jdbc.queryForList("select * from transfer_upgrade.merchant_accounts")).isEmpty();
        assertThat(jdbc.queryForList(wallets)).isEqualTo(balances);
        assertThat(jdbc.queryForList(entries)).isEqualTo(ledger);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.payments")).isEqualTo(paid);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.refunds")).isEqualTo(returned);
        assertThat(jdbc.queryForMap("select * from transfer_upgrade.wallet_transfers")).isEqualTo(originalTransfer);
    }
}
