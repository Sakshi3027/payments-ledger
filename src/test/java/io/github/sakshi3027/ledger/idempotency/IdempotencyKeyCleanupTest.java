package io.github.sakshi3027.ledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;

@SpringBootTest
@Import(TestDatabase.class)
class IdempotencyKeyCleanupTest {

    @Autowired
    IdempotencyKeyCleanup cleanup;

    @Autowired
    JdbcClient db;

    @Test
    void dropsOnlyOldKeys() {
        db.sql("insert into idempotency_keys (key, request_hash, status, body, created_at) "
                + "select 'old-' || g, 'h', 201, '', now() - interval '25 hours' from generate_series(1, 2500) g").update();
        db.sql("insert into idempotency_keys (key, request_hash, status, body) values ('fresh', 'h', 201, '')").update();

        assertThat(cleanup.run()).isEqualTo(2500);
        assertThat(db.sql("select count(*) from idempotency_keys where key = 'fresh'").query(Long.class).single()).isEqualTo(1);
        assertThat(db.sql("select count(*) from idempotency_keys where key like 'old-%'").query(Long.class).single()).isZero();
    }
}
