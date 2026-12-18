package io.github.sakshi3027.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;

// the bugs a ledger actually has show up under concurrency, not in a single
// request. these start every thread at once to make the races as likely as
// possible.
@SpringBootTest
@Import(TestDatabase.class)
class ConcurrencyTest {

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient db;

    UUID open(String name, AccountType type) {
        return accounts.open(name, "USD", type).id();
    }

    /** runs every task at the same moment, returns their futures */
    <T> List<Future<T>> allAtOnce(int threads, List<Callable<T>> tasks) throws Exception {
        var pool = Executors.newFixedThreadPool(threads);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<Future<T>>();
        for (var task : tasks) {
            futures.add(pool.submit(() -> {
                go.await();
                return task.call();
            }));
        }
        go.countDown();
        pool.shutdown();
        return futures;
    }

    @Test
    void fiftyRequestsCantOverspendTenDollars() throws Exception {
        var bank = open("bank", AccountType.SYSTEM);
        var alice = open("alice", AccountType.CUSTOMER);
        var bob = open("bob", AccountType.CUSTOMER);
        transfers.transfer(bank, alice, 1_000, "USD", "deposit");

        var ok = new AtomicInteger();
        var refused = new AtomicInteger();
        var tasks = new ArrayList<Callable<Void>>();
        for (int i = 0; i < 50; i++) {
            tasks.add(() -> {
                try {
                    transfers.transfer(alice, bob, 100, "USD", null);
                    ok.incrementAndGet();
                } catch (TransferException e) {
                    refused.incrementAndGet();
                }
                return null;
            });
        }
        for (var f : allAtOnce(50, tasks)) {
            f.get();
        }

        // ten dollars is ten transfers of a dollar, not one more
        assertThat(ok.get()).isEqualTo(10);
        assertThat(refused.get()).isEqualTo(40);
        assertThat(accounts.get(alice).balance()).isZero();
        assertThat(accounts.get(bob).balance()).isEqualTo(1_000);
    }

    @Test
    void transfersBothWaysDontDeadlock() throws Exception {
        var bank = open("bank", AccountType.SYSTEM);
        var a = open("a", AccountType.CUSTOMER);
        var b = open("b", AccountType.CUSTOMER);
        transfers.transfer(bank, a, 100_000, "USD", null);
        transfers.transfer(bank, b, 100_000, "USD", null);

        // a->b and b->a at the same time is the classic deadlock: each side
        // locks its source first and waits for the other. locking in id order
        // means both sides go for the same account first.
        var tasks = new ArrayList<Callable<Void>>();
        for (int i = 0; i < 400; i++) {
            boolean ab = i % 2 == 0;
            tasks.add(() -> {
                transfers.transfer(ab ? a : b, ab ? b : a, 7, "USD", null);
                return null;
            });
        }
        for (var f : allAtOnce(16, tasks)) {
            f.get(); // a deadlock would surface here as an exception from postgres
        }

        assertThat(accounts.get(a).balance()).isEqualTo(100_000);
        assertThat(accounts.get(b).balance()).isEqualTo(100_000);
    }

    @Test
    void cachedBalancesMatchTheEntriesAfterARush() throws Exception {
        var bank = open("bank", AccountType.SYSTEM);
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < 5; i++) {
            var id = open("acct" + i, AccountType.CUSTOMER);
            transfers.transfer(bank, id, 10_000, "USD", null);
            ids.add(id);
        }
        var tasks = new ArrayList<Callable<Void>>();
        var rnd = new java.util.Random(42);
        for (int i = 0; i < 500; i++) {
            var from = ids.get(rnd.nextInt(ids.size()));
            var to = ids.get(rnd.nextInt(ids.size()));
            long amount = 1 + rnd.nextInt(3_000);
            tasks.add(() -> {
                try {
                    transfers.transfer(from, to, amount, "USD", null);
                } catch (TransferException e) {
                    // same account or not enough money, both fine
                }
                return null;
            });
        }
        for (var f : allAtOnce(16, tasks)) {
            f.get();
        }

        long total = 0;
        for (var id : ids) {
            long cached = accounts.get(id).balance();
            long fromEntries = db.sql("select coalesce(sum(amount), 0) from entries where account_id = ?")
                    .param(id).query(Long.class).single();
            assertThat(cached).as("account %s", id).isEqualTo(fromEntries).isNotNegative();
            total += cached;
        }
        assertThat(total).isEqualTo(50_000); // nothing created, nothing lost
    }
}
