package io.github.sakshi3027.ledger.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.github.sakshi3027.ledger.api.NotFoundException;
import io.github.sakshi3027.ledger.tenant.Tenant;
import io.github.sakshi3027.ledger.tenant.TenantService;
import io.github.sakshi3027.ledger.transfer.TransferException;
import io.github.sakshi3027.ledger.transfer.TransferService;

/** the edges pitest found untested: exact boundaries, events, tenants, currencies */
@SpringBootTest
@Import(TestDatabase.class)
class HoldEdgeTest {

    @Autowired
    HoldService holds;

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    TenantService tenants;

    @Autowired
    JdbcClient db;

    UUID bank, alice, shop;

    @BeforeEach
    void setUp() {
        bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        shop = accounts.open("shop", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 1_000, "USD", null);
    }

    Hold hold(long amount) {
        return holds.place(alice, shop, amount, "USD", Duration.ofDays(1));
    }

    @Test
    void exactlyWhatsAvailableIsFineOneMoreIsNot() {
        assertThatThrownBy(() -> hold(1_001)).extracting("reason").isEqualTo(TransferException.Reason.INSUFFICIENT_FUNDS);
        hold(1_000);
        assertThat(accounts.get(alice).available()).isZero();
        assertThatThrownBy(() -> hold(1)).extracting("reason").isEqualTo(TransferException.Reason.INSUFFICIENT_FUNDS);
    }

    @Test
    void zeroIsNotAnAmount() {
        assertThatThrownBy(() -> hold(0)).isInstanceOf(IllegalArgumentException.class);
        var h = hold(500);
        assertThatThrownBy(() -> holds.capture(h.id(), 0L)).isInstanceOf(IllegalArgumentException.class);
        assertThat(holds.capture(h.id(), 500L).capturedAmount()).isEqualTo(500); // exactly all of it is fine
    }

    @Test
    void wrongCurrencyOrSameAccount() {
        var euros = accounts.open("eur", "EUR", AccountType.CUSTOMER).id();
        assertThatThrownBy(() -> holds.place(alice, euros, 100, "USD", Duration.ofDays(1)))
                .extracting("reason").isEqualTo(TransferException.Reason.CURRENCY_MISMATCH);
        assertThatThrownBy(() -> holds.place(alice, shop, 100, "EUR", Duration.ofDays(1)))
                .extracting("reason").isEqualTo(TransferException.Reason.CURRENCY_MISMATCH);
        assertThatThrownBy(() -> holds.place(alice, alice, 100, "USD", Duration.ofDays(1)))
                .extracting("reason").isEqualTo(TransferException.Reason.SAME_ACCOUNT);
    }

    @Test
    void everyStepPublishesAnEvent() {
        var captured = hold(300);
        holds.capture(captured.id(), 200L);
        var voided = hold(100);
        holds.voidHold(voided.id());
        assertThat(events(captured.id())).containsExactly("hold.placed", "hold.captured");
        assertThat(events(voided.id())).containsExactly("hold.placed", "hold.voided");
    }

    java.util.List<String> events(UUID hold) {
        return db.sql("select event_type from outbox where event_key = ? order by id").param(hold.toString())
                .query(String.class).list();
    }

    @Test
    void anotherTenantCantSeeOrTouchTheHold() {
        var h = hold(100);
        var other = tenants.create("other").tenantId();
        Tenant.as(other, () -> {
            assertThatThrownBy(() -> holds.get(h.id())).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> holds.capture(h.id(), null)).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> holds.voidHold(h.id())).isInstanceOf(NotFoundException.class);
            return null;
        });
        assertThat(holds.get(h.id()).status()).isEqualTo(Hold.Status.PENDING);
        var theirs = Tenant.as(other, () -> accounts.open("theirs", "USD", AccountType.CUSTOMER).id());
        assertThatThrownBy(() -> holds.place(alice, theirs, 10, "USD", Duration.ofDays(1)))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void aHoldSeesMoneySittingInShards() {
        var shardy = accounts.open("shardy", "USD", AccountType.CUSTOMER, 4).id();
        transfers.transfer(alice, shardy, 900, "USD", null); // lands in a shard, not on the account row
        var h = holds.place(shardy, shop, 900, "USD", Duration.ofDays(1));
        assertThat(accounts.get(shardy).available()).isZero();
        assertThat(h.amount()).isEqualTo(900);
    }
}
