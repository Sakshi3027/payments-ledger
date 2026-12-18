package io.github.sakshi3027.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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
class RefundTest {

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    UUID alice, shop;
    Transfer purchase;

    @BeforeEach
    void setUp() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        shop = accounts.open("shop", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 10_000, "USD", null);
        purchase = transfers.transfer(alice, shop, 1_000, "USD", "shoes");
    }

    long balance(UUID id) {
        return accounts.get(id).balance();
    }

    @Test
    void fullRefund() {
        var r = transfers.refund(purchase.id(), null, null);
        assertThat(r.refundOf()).isEqualTo(purchase.id());
        assertThat(r.debitAccount()).isEqualTo(shop);
        assertThat(balance(alice)).isEqualTo(10_000);
        assertThat(balance(shop)).isZero();
        assertThat(transfers.get(purchase.id()).refunded()).isEqualTo(1_000);
        assertThat(r.description()).isEqualTo("refund of " + purchase.id());
        assertThat(transfers.refund(transfers.transfer(alice, shop, 10, "USD", null).id(), null, "wrong size").description())
                .isEqualTo("wrong size");
    }

    @Test
    void partialRefundsAddUpButNotPastTheOriginal() {
        transfers.refund(purchase.id(), 300L, "one shoe was scuffed");
        transfers.refund(purchase.id(), 500L, null);
        assertThatThrownBy(() -> transfers.refund(purchase.id(), 201L, null))
                .extracting("reason").isEqualTo(TransferException.Reason.REFUND_TOO_LARGE);
        var last = transfers.refund(purchase.id(), null, null); // whatever is left
        assertThat(last.amount()).isEqualTo(200);
        assertThat(transfers.refunds(purchase.id())).hasSize(3);
        assertThatThrownBy(() -> transfers.refund(purchase.id(), null, null))
                .extracting("reason").isEqualTo(TransferException.Reason.REFUND_TOO_LARGE);
    }

    @Test
    void aRefundCantBeRefunded() {
        var r = transfers.refund(purchase.id(), 100L, null);
        assertThatThrownBy(() -> transfers.refund(r.id(), null, null))
                .extracting("reason").isEqualTo(TransferException.Reason.NOT_REFUNDABLE);
    }

    @Test
    void merchantNeedsTheMoneyToGiveBack() {
        transfers.transfer(shop, alice, 900, "USD", "merchant spent most of it");
        assertThatThrownBy(() -> transfers.refund(purchase.id(), null, null))
                .extracting("reason").isEqualTo(TransferException.Reason.INSUFFICIENT_FUNDS);
        assertThat(transfers.get(purchase.id()).refunded()).isZero();
    }

    @Test
    void fiftyConcurrentDollarRefundsOfATenDollarPurchase() throws Exception {
        var pool = Executors.newFixedThreadPool(50);
        var go = new CountDownLatch(1);
        var results = new ArrayList<Future<Boolean>>();
        for (int i = 0; i < 50; i++) {
            results.add(pool.submit(() -> {
                go.await();
                try {
                    transfers.refund(purchase.id(), 100L, null);
                    return true;
                } catch (TransferException e) {
                    return false;
                }
            }));
        }
        go.countDown();
        int ok = 0;
        for (var f : results) {
            ok += f.get() ? 1 : 0;
        }
        pool.shutdown();
        assertThat(ok).isEqualTo(10);
        assertThat(transfers.get(purchase.id()).refunded()).isEqualTo(1_000);
        assertThat(balance(shop)).isZero();
    }
}
