package io.github.sakshi3027.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.github.sakshi3027.ledger.api.NotFoundException;

@SpringBootTest
@Import(TestDatabase.class)
class TransferServiceTest {

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferRepository repo;

    UUID bank, alice, bob;

    @BeforeEach
    void setUp() {
        bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        bob = accounts.open("bob", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 10_000, "USD", "deposit");
    }

    long balance(UUID id) {
        return accounts.get(id).balance();
    }

    @Test
    void moneyMovesAndTheBooksStillBalance() {
        var t = transfers.transfer(alice, bob, 2_500, "USD", "rent share");
        assertThat(balance(alice)).isEqualTo(7_500);
        assertThat(balance(bob)).isEqualTo(2_500);
        assertThat(balance(bank)).isEqualTo(-10_000);
        assertThat(balance(bank) + balance(alice) + balance(bob)).isZero();

        var aliceLines = repo.entries(alice, null, 10);
        assertThat(aliceLines).extracting(Entry::amount).containsExactly(-2_500L, 10_000L);
        assertThat(transfers.get(t.id()).amount()).isEqualTo(2_500);
    }

    @Test
    void cantSpendMoreThanYouHave() {
        assertThatThrownBy(() -> transfers.transfer(alice, bob, 10_001, "USD", null))
                .isInstanceOf(TransferException.class)
                .extracting("reason").isEqualTo(TransferException.Reason.INSUFFICIENT_FUNDS);
        assertThat(balance(alice)).isEqualTo(10_000);
        assertThat(repo.entries(bob, null, 10)).isEmpty();
    }

    @Test
    void exactlyEverythingIsFine() {
        transfers.transfer(alice, bob, 10_000, "USD", null);
        assertThat(balance(alice)).isZero();
    }

    @Test
    void currenciesMustMatch() {
        var euro = accounts.open("eur wallet", "EUR", AccountType.CUSTOMER).id();
        assertThatThrownBy(() -> transfers.transfer(alice, euro, 100, "USD", null))
                .extracting("reason").isEqualTo(TransferException.Reason.CURRENCY_MISMATCH);
        assertThatThrownBy(() -> transfers.transfer(alice, bob, 100, "EUR", null))
                .extracting("reason").isEqualTo(TransferException.Reason.CURRENCY_MISMATCH);
    }

    @Test
    void badInput() {
        assertThatThrownBy(() -> transfers.transfer(alice, alice, 100, "USD", null))
                .extracting("reason").isEqualTo(TransferException.Reason.SAME_ACCOUNT);
        assertThatThrownBy(() -> transfers.transfer(alice, bob, 0, "USD", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transfers.transfer(alice, UUID.randomUUID(), 100, "USD", null))
                .isInstanceOf(NotFoundException.class);
    }
}
