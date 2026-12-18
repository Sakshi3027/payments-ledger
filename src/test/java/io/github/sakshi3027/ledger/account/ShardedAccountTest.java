package io.github.sakshi3027.ledger.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.hold.HoldService;
import io.github.sakshi3027.ledger.transfer.TransferException;
import io.github.sakshi3027.ledger.transfer.TransferService;

@SpringBootTest
@Import(TestDatabase.class)
class ShardedAccountTest {

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    HoldService holds;

    @Autowired
    JdbcClient db;

    UUID bank, merchant, supplier;
    List<UUID> customers = new ArrayList<>();

    @BeforeEach
    void setUp() {
        bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        merchant = accounts.open("busy merchant", "USD", AccountType.CUSTOMER, 8).id();
        supplier = accounts.open("supplier", "USD", AccountType.CUSTOMER).id();
        customers.clear();
        for (int i = 0; i < 20; i++) {
            var c = accounts.open("customer " + i, "USD", AccountType.CUSTOMER).id();
            transfers.transfer(bank, c, 100_000, "USD", null);
            customers.add(c);
        }
    }

    long fromEntries(UUID id) {
        return db.sql("select coalesce(sum(amount), 0) from entries where account_id = ?").param(id).query(Long.class).single();
    }

    @Test
    void manyConcurrentPaymentsInAllLand() throws Exception {
        var pool = Executors.newFixedThreadPool(20);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<Future<?>>();
        for (int i = 0; i < 400; i++) {
            var c = customers.get(i % customers.size());
            futures.add(pool.submit(() -> {
                go.await();
                return transfers.transfer(c, merchant, 25, "USD", null);
            }));
        }
        go.countDown();
        for (var f : futures) {
            f.get();
        }
        pool.shutdown();

        assertThat(accounts.get(merchant).balance()).isEqualTo(10_000).isEqualTo(fromEntries(merchant));
        // spread over the shards, not piled onto the account row
        long rowsUsed = db.sql("select count(*) from account_shards where account_id = ? and balance > 0")
                .param(merchant).query(Long.class).single();
        assertThat(rowsUsed).isGreaterThan(1);
        long onAccountRow = db.sql("select balance from accounts where id = ?").param(merchant).query(Long.class).single();
        assertThat(onAccountRow).isZero();
    }

    @Test
    void payingOutSeesEveryShard() {
        for (int i = 0; i < 16; i++) {
            transfers.transfer(customers.get(i), merchant, 1_000, "USD", null);
        }
        // more than any single shard holds, so this only works if they're folded together first
        transfers.transfer(merchant, supplier, 15_000, "USD", "pay the supplier");
        assertThat(accounts.get(merchant).balance()).isEqualTo(1_000).isEqualTo(fromEntries(merchant));
        assertThatThrownBy(() -> transfers.transfer(merchant, supplier, 1_001, "USD", null))
                .extracting("reason").isEqualTo(TransferException.Reason.INSUFFICIENT_FUNDS);
    }

    @Test
    void refundsAndHoldsWorkOnAShardedAccount() {
        var paid = transfers.transfer(customers.get(0), merchant, 5_000, "USD", null);
        transfers.refund(paid.id(), 2_000L, null);
        assertThat(accounts.get(merchant).balance()).isEqualTo(3_000);

        var h = holds.place(merchant, supplier, 2_500, "USD", Duration.ofDays(1));
        assertThat(accounts.get(merchant).available()).isEqualTo(500);
        holds.capture(h.id(), null);
        assertThat(accounts.get(merchant).balance()).isEqualTo(500).isEqualTo(fromEntries(merchant));
    }

    @Test
    void paymentsInAndPayoutsOutAtTheSameTime() throws Exception {
        transfers.transfer(customers.get(0), merchant, 5_000, "USD", null);
        var pool = Executors.newFixedThreadPool(16);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<Future<Boolean>>();
        for (int i = 0; i < 300; i++) {
            boolean in = i % 3 != 0;
            var c = customers.get(i % customers.size());
            futures.add(pool.submit(() -> {
                go.await();
                try {
                    if (in) {
                        transfers.transfer(c, merchant, 40, "USD", null);
                    } else {
                        transfers.transfer(merchant, supplier, 90, "USD", null);
                    }
                    return true;
                } catch (TransferException e) {
                    return false;
                }
            }));
        }
        go.countDown();
        for (var f : futures) {
            f.get(); // no deadlocks between folding and shard writes
        }
        pool.shutdown();
        long balance = accounts.get(merchant).balance();
        assertThat(balance).isNotNegative().isEqualTo(fromEntries(merchant));
        assertThat(accounts.get(supplier).balance()).isEqualTo(fromEntries(supplier));
    }

    @Test
    void shardCountIsBounded() {
        assertThatThrownBy(() -> accounts.open("x", "USD", AccountType.CUSTOMER, 65))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
