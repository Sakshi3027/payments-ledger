package io.github.sakshi3027.ledger.statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.YearMonth;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase.class)
class StatementTest {

    @Autowired
    StatementService statements;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient db;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    MockMvc http;

    UUID bank, alice;

    /** a transfer back in time: transfers only ever happen "now", so tests write history directly */
    void pastTransfer(UUID from, UUID to, long amount, String when) {
        var at = Timestamp.from(Instant.parse(when));
        var id = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            db.sql("insert into transfers (id, debit_account, credit_account, amount, currency, created_at) values (?, ?, ?, ?, 'USD', ?)")
                    .params(id, from, to, amount, at).update();
            db.sql("insert into entries (transfer_id, account_id, amount, created_at) values (?, ?, ?, ?)")
                    .params(id, from, -amount, at).update();
            db.sql("insert into entries (transfer_id, account_id, amount, created_at) values (?, ?, ?, ?)")
                    .params(id, to, amount, at).update();
            db.sql("update accounts set balance = balance - ? where id = ?").params(amount, from).update();
            db.sql("update accounts set balance = balance + ? where id = ?").params(amount, to).update();
        });
    }

    @BeforeEach
    void setUp() {
        bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        pastTransfer(bank, alice, 50_000, "2026-02-14T10:00:00Z"); // salary
        pastTransfer(alice, bank, 12_000, "2026-02-28T23:59:59Z"); // rent, last second of february
        pastTransfer(bank, alice, 50_000, "2026-03-14T10:00:00Z"); // salary
        pastTransfer(alice, bank, 3_250, "2026-03-20T18:30:00Z"); // groceries
    }

    @Test
    void balanceAtAnyMoment() {
        assertThat(statements.balanceAt(alice, Instant.parse("2026-02-01T00:00:00Z")).balance()).isZero();
        assertThat(statements.balanceAt(alice, Instant.parse("2026-02-14T10:00:00Z")).balance()).isEqualTo(50_000);
        assertThat(statements.balanceAt(alice, Instant.parse("2026-03-01T00:00:00Z")).balance()).isEqualTo(38_000);
        assertThat(statements.balanceAt(alice, Instant.now()).balance()).isEqualTo(accounts.get(alice).balance());
    }

    @Test
    void marchStatementAddsUp() {
        var s = statements.monthly(alice, YearMonth.of(2026, 3));
        assertThat(s.openingBalance()).isEqualTo(38_000); // february's rent counted in february
        assertThat(s.moneyIn()).isEqualTo(50_000);
        assertThat(s.moneyOut()).isEqualTo(3_250);
        assertThat(s.closingBalance()).isEqualTo(84_750);
        assertThat(s.entries()).hasSize(2);
        // next month opens where this one closed
        assertThat(statements.monthly(alice, YearMonth.of(2026, 4)).openingBalance()).isEqualTo(s.closingBalance());
    }

    @Test
    void overTheApi() throws Exception {
        http.perform(get("/accounts/" + alice + "/balance?at=2026-03-01T00:00:00Z"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(38000));
        http.perform(get("/accounts/" + alice + "/statements/2026-02"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openingBalance").value(0))
                .andExpect(jsonPath("$.closingBalance").value(38000))
                .andExpect(jsonPath("$.entries.length()").value(2));
    }
}
