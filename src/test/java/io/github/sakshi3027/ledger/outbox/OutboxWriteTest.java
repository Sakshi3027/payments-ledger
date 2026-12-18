package io.github.sakshi3027.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.github.sakshi3027.ledger.transfer.TransferException;
import io.github.sakshi3027.ledger.transfer.TransferService;

@SpringBootTest
@Import(TestDatabase.class)
class OutboxWriteTest {

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient db;

    long eventsFor(UUID transferId) {
        return db.sql("select count(*) from outbox where event_key = ?").param(transferId.toString())
                .query(Long.class).single();
    }

    @Test
    void aTransferWritesItsEvent() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        var t = transfers.transfer(bank, alice, 700, "USD", "deposit");

        assertThat(eventsFor(t.id())).isEqualTo(1);
        var payload = db.sql("select payload->>'amount' from outbox where event_key = ?").param(t.id().toString())
                .query(String.class).single();
        assertThat(payload).isEqualTo("700");
    }

    @Test
    void aRefusedTransferLeavesNoEvent() {
        var alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        var bob = accounts.open("bob", "USD", AccountType.CUSTOMER).id();
        long before = db.sql("select count(*) from outbox").query(Long.class).single();
        assertThatThrownBy(() -> transfers.transfer(alice, bob, 1, "USD", null)).isInstanceOf(TransferException.class);
        assertThat(db.sql("select count(*) from outbox").query(Long.class).single()).isEqualTo(before);
    }
}
