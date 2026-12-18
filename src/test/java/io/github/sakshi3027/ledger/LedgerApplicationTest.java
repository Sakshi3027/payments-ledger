package io.github.sakshi3027.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(TestDatabase.class)
class LedgerApplicationTest {

    @Autowired
    JdbcClient db;

    @Test
    void startsAgainstARealPostgres() {
        String version = db.sql("select version()").query(String.class).single();
        assertThat(version).startsWith("PostgreSQL 16");
    }
}
