package io.github.sakshi3027.ledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.UUID;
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

@SpringBootTest
@Import(TestDatabase.class)
class IdempotencyServiceTest {

    @Autowired
    IdempotencyService idem;

    @Autowired
    JdbcClient db;

    static final java.util.function.Function<RuntimeException, StoredResponse> NOTHING_FINAL = e -> null;

    @Test
    void secondCallReplaysTheFirstAnswer() {
        var key = UUID.randomUUID().toString();
        var runs = new AtomicInteger();
        var first = idem.execute(key, "h", () -> StoredResponse.of(201, "{\"n\":" + runs.incrementAndGet() + "}", "/x"), NOTHING_FINAL);
        var again = idem.execute(key, "h", () -> StoredResponse.of(201, "{\"n\":" + runs.incrementAndGet() + "}", "/x"), NOTHING_FINAL);
        assertThat(runs).hasValue(1);
        assertThat(again.body()).isEqualTo(first.body());
        assertThat(again.replayed()).isTrue();
        assertThat(first.replayed()).isFalse();
    }

    @Test
    void sameKeyDifferentRequestIsRefused() {
        var key = UUID.randomUUID().toString();
        idem.execute(key, "h1", () -> StoredResponse.of(201, "{}", null), NOTHING_FINAL);
        assertThatThrownBy(() -> idem.execute(key, "h2", () -> StoredResponse.of(201, "{}", null), NOTHING_FINAL))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void aFinalErrorIsRememberedAndItsWritesUndone() {
        var key = UUID.randomUUID().toString();
        var runs = new AtomicInteger();
        db.sql("create table if not exists scratch (v int)").update();
        java.util.function.Supplier<StoredResponse> work = () -> {
            runs.incrementAndGet();
            db.sql("insert into scratch values (1)").update(); // half done...
            throw new IllegalStateException("not enough money"); // ...then refused
        };
        java.util.function.Function<RuntimeException, StoredResponse> asFinal = e -> StoredResponse.of(422, e.getMessage(), null);

        long before = db.sql("select count(*) from scratch").query(Long.class).single();
        var first = idem.execute(key, "h", work, asFinal);
        var again = idem.execute(key, "h", work, asFinal);

        assertThat(first.status()).isEqualTo(422);
        assertThat(again.status()).isEqualTo(422);
        assertThat(again.replayed()).isTrue();
        assertThat(runs).hasValue(1);
        // the savepoint rolled back the half-done write, only the key stayed
        assertThat(db.sql("select count(*) from scratch").query(Long.class).single()).isEqualTo(before);
    }

    @Test
    void aNonFinalErrorLeavesNoKeySoTheRetryRuns() {
        var key = UUID.randomUUID().toString();
        assertThatThrownBy(() -> idem.execute(key, "h", () -> {
            throw new RuntimeException("database hiccup");
        }, NOTHING_FINAL)).hasMessage("database hiccup");

        var retry = idem.execute(key, "h", () -> StoredResponse.of(201, "ok", null), NOTHING_FINAL);
        assertThat(retry.replayed()).isFalse();
        assertThat(retry.body()).isEqualTo("ok");
    }

    @Test
    void twentyConcurrentRetriesRunTheWorkOnce() throws Exception {
        var key = UUID.randomUUID().toString();
        var runs = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(20);
        var go = new CountDownLatch(1);
        var futures = new ArrayList<Future<StoredResponse>>();
        for (int i = 0; i < 20; i++) {
            futures.add(pool.submit(() -> {
                go.await();
                return idem.execute(key, "h", () -> {
                    runs.incrementAndGet();
                    try {
                        Thread.sleep(200); // slow work, the others pile up behind it
                    } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                    }
                    return StoredResponse.of(201, "done", null);
                }, NOTHING_FINAL);
            }));
        }
        go.countDown();
        int replays = 0;
        for (var f : futures) {
            var r = f.get();
            assertThat(r.body()).isEqualTo("done");
            if (r.replayed()) {
                replays++;
            }
        }
        pool.shutdown();
        assertThat(runs).hasValue(1);
        assertThat(replays).isEqualTo(19);
    }
}
