package io.github.sakshi3027.ledger.reconcile;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.github.sakshi3027.ledger.transfer.TransferService;

// its own spring context, so its own postgres: other tests write raw rows on
// purpose, and this one breaks the books on purpose. the extra property is
// what keeps spring from reusing a cached context.
@SpringBootTest(properties = "ledger.test.database=reconciliation")
@Import(TestDatabase.class)
class ReconciliationServiceTest {

    @Autowired
    ReconciliationService reconcile;

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient db;

    @Autowired
    ReconciliationJob job;

    @Autowired
    io.github.sakshi3027.ledger.hold.HoldService holds;

    @Autowired
    io.micrometer.core.instrument.MeterRegistry metrics;

    @Test
    void cleanBooksThenADriftedBalanceGetsCaught() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        var bob = accounts.open("bob", "USD", AccountType.CUSTOMER).id();
        var euroBank = accounts.open("eu bank", "EUR", AccountType.SYSTEM).id();
        var carla = accounts.open("carla", "EUR", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 10_000, "USD", null);
        transfers.transfer(alice, bob, 3_000, "USD", null);
        transfers.transfer(euroBank, carla, 500, "EUR", null);

        var report = reconcile.run();
        assertThat(report.clean()).isTrue();
        assertThat(report.currencyTotals()).extracting("currency").containsExactly("EUR", "USD");

        // someone "fixes" a balance by hand without a transfer
        db.sql("update accounts set balance = balance + 100 where id = ?").param(bob).update();

        report = reconcile.run();
        assertThat(report.clean()).isFalse();
        assertThat(report.balanceMismatches()).singleElement().satisfies(m -> {
            assertThat(m.account()).isEqualTo(bob);
            assertThat(m.cached()).isEqualTo(3_100);
            assertThat(m.fromEntries()).isEqualTo(3_000);
        });
        assertThat(report.currencyTotals()).contains(new ReconciliationReport.CurrencyTotal("USD", 100));

        // the scheduled job records it and the metric shows it: bob's balance
        // plus the USD total, two problems
        job.runAndRecord();
        assertThat(metrics.get("ledger_reconciliation_problems").gauge().value()).isEqualTo(2);
        assertThat(job.latest()).hasValueSatisfying(r -> assertThat(r).contains(bob.toString()));
    }

    @Test
    void refundedTotalMustMatchTheRefunds() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var eve = accounts.open("eve", "USD", AccountType.CUSTOMER).id();
        var shop = accounts.open("shop", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, eve, 1_000, "USD", null);
        var paid = transfers.transfer(eve, shop, 600, "USD", null);
        transfers.refund(paid.id(), 200L, null);
        assertThat(reconcile.run().refundTotalsWrong()).isEmpty();

        db.sql("update transfers set refunded = 0 where id = ?").param(paid.id()).update();
        assertThat(reconcile.run().refundTotalsWrong()).containsExactly(paid.id());
        db.sql("update transfers set refunded = 200 where id = ?").param(paid.id()).update();
    }

    @Test
    void heldMustMatchOpenHolds() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var dan = accounts.open("dan", "USD", AccountType.CUSTOMER).id();
        var shop = accounts.open("shop", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, dan, 1_000, "USD", null);
        var h = holds.place(dan, shop, 400, "USD", java.time.Duration.ofDays(1));
        assertThat(reconcile.run().heldMismatches()).isEmpty();

        // a hold closed without releasing its money
        db.sql("update holds set status = 'VOIDED' where id = ?").param(h.id()).update();
        assertThat(reconcile.run().heldMismatches()).singleElement().satisfies(m -> {
            assertThat(m.account()).isEqualTo(dan);
            assertThat(m.cached()).isEqualTo(400);
            assertThat(m.fromEntries()).isZero();
        });
        // put it back, the other test in here expects clean books to start with
        db.sql("update holds set status = 'PENDING' where id = ?").param(h.id()).update();
        assertThat(reconcile.run().heldMismatches()).isEmpty();
    }
}
