package io.github.sakshi3027.ledger;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.sakshi3027.ledger.account.AccountRepository;

// the database enforces the ledger rules by itself, these go around the
// service on purpose to check that
@SpringBootTest
@Import(TestDatabase.class)
class SchemaTest {

    @Autowired
    JdbcClient db;

    @Autowired
    AccountRepository accounts;

    @Autowired
    TransactionTemplate tx;

    UUID a, b, transfer;

    @BeforeEach
    void setUp() {
        a = accounts.insert(UUID.randomUUID(), "a", "USD", true).id();
        b = accounts.insert(UUID.randomUUID(), "b", "USD", true).id();
        transfer = UUID.randomUUID();
    }

    void insertTransfer() {
        db.sql("insert into transfers (id, debit_account, credit_account, amount, currency) values (?, ?, ?, 100, 'USD')")
                .params(transfer, a, b).update();
    }

    void entry(UUID account, long amount) {
        db.sql("insert into entries (transfer_id, account_id, amount) values (?, ?, ?)").params(transfer, account, amount).update();
    }

    @Test
    void unbalancedTransferIsRolledBackAtCommit() {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            insertTransfer();
            entry(a, -100);
            entry(b, 90); // ten cents vanish
        })).rootCause().hasMessageContaining("sum to -10");
    }

    @Test
    void balancedTransferCommits() {
        tx.executeWithoutResult(s -> {
            insertTransfer();
            entry(a, -100);
            entry(b, 100);
        });
    }

    @Test
    void entriesCantBeEditedOrDeleted() {
        tx.executeWithoutResult(s -> {
            insertTransfer();
            entry(a, -100);
            entry(b, 100);
        });
        assertThatThrownBy(() -> db.sql("update entries set amount = 1000 where transfer_id = ?").param(transfer).update())
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> db.sql("delete from entries where transfer_id = ?").param(transfer).update())
                .hasMessageContaining("append-only");
    }
}
