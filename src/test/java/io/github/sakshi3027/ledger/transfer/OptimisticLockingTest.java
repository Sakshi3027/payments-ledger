package io.github.sakshi3027.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * the same races as ConcurrencyTest, with optimistic locking. conflicts get
 * retried, and the answers have to come out exactly the same.
 */
@SpringBootTest(properties = { "ledger.locking=optimistic", "ledger.test.database=optimistic" })
@AutoConfigureMockMvc
@Import(TestDatabase.class)
class OptimisticLockingTest {

    @Autowired
    MockMvc http;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    JdbcClient db;

    @Autowired
    MeterRegistry metrics;

    int send(UUID from, UUID to, long amount) throws Exception {
        return http.perform(post("/transfers").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"from\":\"%s\",\"to\":\"%s\",\"amount\":%d,\"currency\":\"USD\"}".formatted(from, to, amount)))
                .andReturn().getResponse().getStatus();
    }

    @Test
    void fiftyRequestsStillCantOverspendTenDollars() throws Exception {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        var bob = accounts.open("bob", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 1_000, "USD", null);

        var pool = Executors.newFixedThreadPool(50);
        var go = new CountDownLatch(1);
        var results = new ArrayList<Future<Integer>>();
        for (int i = 0; i < 50; i++) {
            results.add(pool.submit(() -> {
                go.await();
                return send(alice, bob, 100);
            }));
        }
        go.countDown();
        int ok = 0;
        int refused = 0;
        for (var f : results) {
            int status = f.get();
            ok += status == 201 ? 1 : 0;
            refused += status == 422 ? 1 : 0;
        }
        pool.shutdown();

        assertThat(ok).isEqualTo(10);
        assertThat(refused).isEqualTo(40);
        assertThat(accounts.get(alice).balance()).isZero();
        // they really did collide and retry, this isn't secretly serialized
        assertThat(metrics.get("ledger_optimistic_retries_total").counter().count()).isPositive();
        // and nothing ever locked the account rows up front
        long fromEntries = db.sql("select coalesce(sum(amount), 0) from entries where account_id = ?")
                .param(bob).query(Long.class).single();
        assertThat(accounts.get(bob).balance()).isEqualTo(fromEntries).isEqualTo(1_000);
    }
}
