package io.github.sakshi3027.ledger.reconcile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import io.github.sakshi3027.ledger.transfer.TransferService;

/**
 * random traffic through the real api, from several threads at once: normal
 * transfers, overspends, wrong currencies, retries with the same key, a key
 * reused for a different request. whatever happens, afterwards the books must
 * reconcile and no key may have moved money twice. a failure prints its seed.
 */
@SpringBootTest(properties = "ledger.test.database=random-workload")
@AutoConfigureMockMvc
@Import(TestDatabase.class)
class RandomWorkloadTest {

    @Autowired
    MockMvc http;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    ReconciliationService reconcile;

    @Autowired
    JdbcClient db;

    record Sent(String key, String body) {
    }

    @ParameterizedTest(name = "seed {0}")
    @ValueSource(longs = { 1, 2, 3, 42 })
    void booksAlwaysBalance(long seed) throws Exception {
        var rnd = new Random(seed);
        var usd = new ArrayList<UUID>();
        var eur = new ArrayList<UUID>();
        var usdBank = accounts.open("usd bank " + seed, "USD", AccountType.SYSTEM).id();
        var eurBank = accounts.open("eur bank " + seed, "EUR", AccountType.SYSTEM).id();
        var usdFees = accounts.open("usd fees " + seed, "USD", AccountType.SYSTEM).id();
        for (int i = 0; i < 6; i++) {
            var a = accounts.open("u" + i, "USD", AccountType.CUSTOMER).id();
            transfers.transfer(usdBank, a, 5_000 + rnd.nextInt(5_000), "USD", null);
            usd.add(a);
        }
        for (int i = 0; i < 3; i++) {
            var a = accounts.open("e" + i, "EUR", AccountType.CUSTOMER).id();
            transfers.transfer(eurBank, a, 5_000, "EUR", null);
            eur.add(a);
        }

        // plan every request up front from the seed, then fire them from 8 threads
        var sent = new ArrayList<Sent>();
        var plan = new ArrayList<Sent>();
        for (int i = 0; i < 600; i++) {
            int kind = rnd.nextInt(10);
            if (kind < 2 && !sent.isEmpty()) {
                plan.add(sent.get(rnd.nextInt(sent.size()))); // retry, same key and body
                continue;
            }
            var pool = rnd.nextInt(4) == 0 ? eur : usd;
            var from = pool.get(rnd.nextInt(pool.size()));
            var to = (kind == 2 ? eur : pool).get(rnd.nextInt((kind == 2 ? eur : pool).size())); // sometimes wrong currency
            String currency = pool == eur ? "EUR" : "USD";
            long amount = 1 + rnd.nextInt(kind == 3 ? 50_000 : 3_000); // sometimes way too much
            String key = kind == 4 && !sent.isEmpty() ? sent.get(rnd.nextInt(sent.size())).key() // reused key, new body
                    : "k-" + seed + "-" + i;
            // some usd transfers carry a platform fee, so splits get hammered too
            String fee = kind == 5 && pool == usd && amount > 10
                    ? ",\"fee\":{\"account\":\"%s\",\"amount\":%d}".formatted(usdFees, amount / 10) : "";
            var s = new Sent(key, """
                    {"from":"%s","to":"%s","amount":%d,"currency":"%s"%s}""".formatted(from, to, amount, currency, fee));
            plan.add(s);
            sent.add(s);
        }

        Map<String, List<Integer>> statusByKey = new ConcurrentHashMap<>();
        var threads = Executors.newFixedThreadPool(8);
        var futures = new ArrayList<Future<?>>();
        for (var s : plan) {
            futures.add(threads.submit(() -> {
                int status = http.perform(post("/transfers").header("Idempotency-Key", s.key())
                        .contentType(MediaType.APPLICATION_JSON).content(s.body()))
                        .andReturn().getResponse().getStatus();
                statusByKey.computeIfAbsent(s.key() + "|" + s.body(), k -> new ArrayList<>());
                synchronized (statusByKey) {
                    statusByKey.get(s.key() + "|" + s.body()).add(status);
                }
                return null;
            }));
        }
        for (var f : futures) {
            f.get();
        }
        threads.shutdown();
        threads.awaitTermination(1, TimeUnit.MINUTES);

        var report = reconcile.run();
        assertThat(report.clean()).as("seed %d: %s", seed, report).isTrue();

        // a key moved money at most once, however many times it was sent
        var created = db.sql("select key from idempotency_keys where key like ? and status = 201")
                .param("k-" + seed + "-%").query(String.class).list();
        // the funding transfers come from the banks, so everything debiting a
        // customer account came from the workload
        var customers = new ArrayList<UUID>(usd);
        customers.addAll(eur);
        long transfersMade = db.sql("select count(*) from transfers where debit_account in (:ids)")
                .param("ids", customers).query(Long.class).single();
        // every request with the same key and body got the same answer
        statusByKey.forEach((k, statuses) -> assertThat(statuses).as("seed %d, %s", seed, k)
                .containsOnly(statuses.get(0)).isNotEmpty());
        // and exactly one transfer per key that succeeded, no matter how many retries
        assertThat(transfersMade).as("seed %d", seed).isEqualTo(created.size());
    }
}
