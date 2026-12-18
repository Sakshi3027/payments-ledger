package io.github.sakshi3027.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;

@SpringBootTest
@Import(TestDatabase.class)
class PaymentTest {

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferRepository repo;

    UUID buyer, seller, otherSeller, fees;

    @BeforeEach
    void setUp() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        buyer = accounts.open("buyer", "USD", AccountType.CUSTOMER).id();
        seller = accounts.open("seller", "USD", AccountType.CUSTOMER).id();
        otherSeller = accounts.open("other seller", "USD", AccountType.CUSTOMER).id();
        fees = accounts.open("platform fees", "USD", AccountType.SYSTEM).id();
        transfers.transfer(bank, buyer, 50_000, "USD", null);
    }

    long balance(UUID id) {
        return accounts.get(id).balance();
    }

    @Test
    void merchantGetsTheAmountLessTheFee() {
        var t = transfers.transferWithFee(buyer, seller, 10_000, fees, 290, "USD", "order 1");
        assertThat(t.legs()).isEqualTo(2);
        assertThat(t.amount()).isEqualTo(10_000);
        assertThat(balance(buyer)).isEqualTo(40_000);
        assertThat(balance(seller)).isEqualTo(9_710);
        assertThat(balance(fees)).isEqualTo(290);
        assertThat(repo.entriesOf(t.id())).extracting(Entry::amount).containsExactly(-10_000L, 9_710L, 290L);
    }

    @Test
    void marketplaceOrderSplitThreeWays() {
        var t = transfers.pay(buyer, List.of(new Leg(seller, 6_000), new Leg(otherSeller, 3_500), new Leg(fees, 500)),
                "USD", "cart with two sellers");
        assertThat(t.amount()).isEqualTo(10_000);
        assertThat(balance(seller) + balance(otherSeller) + balance(fees)).isEqualTo(10_000);
        assertThat(repo.entriesOf(t.id())).hasSize(4).extracting(Entry::amount).containsOnlyOnce(-10_000L);
    }

    @Test
    void theWholeTotalHasToBeAvailable() {
        assertThatThrownBy(() -> transfers.pay(buyer, List.of(new Leg(seller, 30_000), new Leg(otherSeller, 20_001)),
                "USD", null)).extracting("reason").isEqualTo(TransferException.Reason.INSUFFICIENT_FUNDS);
        assertThat(balance(seller)).isZero();
    }

    @Test
    void badPayments() {
        var euros = accounts.open("eu", "EUR", AccountType.CUSTOMER).id();
        assertThatThrownBy(() -> transfers.pay(buyer, List.of(new Leg(seller, 100), new Leg(euros, 100)), "USD", null))
                .extracting("reason").isEqualTo(TransferException.Reason.CURRENCY_MISMATCH);
        assertThatThrownBy(() -> transfers.pay(buyer, List.of(new Leg(seller, 100), new Leg(seller, 100)), "USD", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transfers.pay(buyer, List.of(new Leg(buyer, 100)), "USD", null))
                .extracting("reason").isEqualTo(TransferException.Reason.SAME_ACCOUNT);
        assertThatThrownBy(() -> transfers.transferWithFee(buyer, seller, 100, fees, 100, "USD", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void feeBoundaries() {
        assertThat(transfers.transferWithFee(buyer, seller, 100, fees, 1, "USD", null).legs()).isEqualTo(2);
        assertThat(transfers.transferWithFee(buyer, seller, 100, fees, 99, "USD", null).legs()).isEqualTo(2);
        assertThatThrownBy(() -> transfers.transferWithFee(buyer, seller, 100, fees, 0, "USD", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> transfers.transferWithFee(buyer, seller, 100, fees, 100, "USD", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void splitPaymentsArentRefundedAsAWhole() {
        var t = transfers.transferWithFee(buyer, seller, 1_000, fees, 30, "USD", null);
        assertThatThrownBy(() -> transfers.refund(t.id(), null, null))
                .extracting("reason").isEqualTo(TransferException.Reason.NOT_REFUNDABLE);
    }
}
