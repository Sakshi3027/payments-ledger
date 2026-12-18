package io.github.sakshi3027.ledger.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;

@SpringBootTest
@Import(TestDatabase.class)
class AccountRepositoryTest {

    @Autowired
    AccountRepository accounts;

    @Autowired
    JdbcClient db;

    @Test
    void newAccountStartsAtZero() {
        var a = accounts.insert(UUID.randomUUID(), "alice", "USD", false);
        assertThat(a.balance()).isZero();
        assertThat(accounts.find(a.id())).contains(a);
    }

    @Test
    void postgresRefusesAnOverdraftEvenIfTheServiceDoesnt() {
        var a = accounts.insert(UUID.randomUUID(), "bob", "USD", false);
        assertThatThrownBy(() -> db.sql("update accounts set balance = -1 where id = :id").param("id", a.id()).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("no_overdraft");
    }

    @Test
    void systemAccountsMayGoNegative() {
        var bank = accounts.insert(UUID.randomUUID(), "bank settlement", "USD", true);
        db.sql("update accounts set balance = -500 where id = :id").param("id", bank.id()).update();
        assertThat(accounts.find(bank.id()).orElseThrow().balance()).isEqualTo(-500);
    }

    @Test
    void currencyMustBeAThreeLetterCode() {
        assertThatThrownBy(() -> accounts.insert(UUID.randomUUID(), "x", "usd", false))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
