package io.github.sakshi3027.ledger.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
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
import org.springframework.jdbc.core.simple.JdbcClient;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.github.sakshi3027.ledger.transfer.TransferException;
import io.github.sakshi3027.ledger.transfer.TransferService;

@SpringBootTest
@Import(TestDatabase.class)
class HoldServiceTest {

    @Autowired
    HoldService holds;

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    JdbcClient db;

    UUID alice, cafe;

    @BeforeEach
    void setUp() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        cafe = accounts.open("cafe", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 10_000, "USD", null);
    }

    Hold hold(long amount) {
        return holds.place(alice, cafe, amount, "USD", Duration.ofDays(7));
    }

    @Test
    void heldMoneyCantBeSpentTwice() {
        hold(8_000);
        var a = accounts.get(alice);
        assertThat(a.balance()).isEqualTo(10_000);
        assertThat(a.available()).isEqualTo(2_000);
        assertThatThrownBy(() -> transfers.transfer(alice, cafe, 2_001, "USD", null))
                .isInstanceOf(TransferException.class);
        assertThatThrownBy(() -> hold(2_001)).isInstanceOf(TransferException.class);
    }

    @Test
    void captureLessThanHeldReleasesTheRest() {
        var h = hold(4_000); // pre-authorized for 40, the bill came to 32.50
        var captured = holds.capture(h.id(), 3_250L);
        assertThat(captured.status()).isEqualTo(Hold.Status.CAPTURED);
        assertThat(captured.transferId()).isNotNull();
        var a = accounts.get(alice);
        assertThat(a.balance()).isEqualTo(6_750);
        assertThat(a.held()).isZero();
        assertThat(accounts.get(cafe).balance()).isEqualTo(3_250);
    }

    @Test
    void voidGivesItAllBack() {
        var h = hold(4_000);
        holds.voidHold(h.id());
        assertThat(accounts.get(alice).available()).isEqualTo(10_000);
        assertThat(accounts.get(cafe).balance()).isZero();
    }

    @Test
    void aClosedHoldStaysClosed() {
        var h = hold(1_000);
        holds.capture(h.id(), null);
        assertThatThrownBy(() -> holds.capture(h.id(), null)).extracting("reason").isEqualTo(HoldException.Reason.NOT_PENDING);
        assertThatThrownBy(() -> holds.voidHold(h.id())).extracting("reason").isEqualTo(HoldException.Reason.NOT_PENDING);
        assertThat(accounts.get(cafe).balance()).isEqualTo(1_000);
    }

    @Test
    void cantCaptureMoreThanWasHeld() {
        var h = hold(1_000);
        assertThatThrownBy(() -> holds.capture(h.id(), 1_001L))
                .extracting("reason").isEqualTo(HoldException.Reason.CAPTURE_TOO_LARGE);
    }

    @Test
    void overdueHoldsExpire() {
        var h = hold(3_000);
        db.sql("update holds set expires_at = now() - interval '1 minute' where id = ?").param(h.id()).update();
        assertThatThrownBy(() -> holds.capture(h.id(), null)).extracting("reason").isEqualTo(HoldException.Reason.EXPIRED);
        assertThat(holds.expireOverdue(100)).isGreaterThanOrEqualTo(1);
        assertThat(holds.get(h.id()).status()).isEqualTo(Hold.Status.EXPIRED);
        assertThat(accounts.get(alice).available()).isEqualTo(10_000);
    }

    @Test
    void captureAndVoidRacingOnlyOneWins() throws Exception {
        for (int round = 0; round < 20; round++) {
            var h = hold(100);
            var go = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(2);
            var results = new ArrayList<Future<String>>();
            results.add(pool.submit(() -> {
                go.await();
                try {
                    holds.capture(h.id(), null);
                    return "captured";
                } catch (HoldException e) {
                    return "refused";
                }
            }));
            results.add(pool.submit(() -> {
                go.await();
                try {
                    holds.voidHold(h.id());
                    return "voided";
                } catch (HoldException e) {
                    return "refused";
                }
            }));
            go.countDown();
            var outcomes = new ArrayList<String>();
            for (var f : results) {
                outcomes.add(f.get());
            }
            pool.shutdown();
            assertThat(outcomes).containsOnlyOnce("refused");
        }
        assertThat(accounts.get(alice).held()).isZero();
        var a = accounts.get(alice);
        assertThat(a.balance() + accounts.get(cafe).balance()).isEqualTo(10_000);
    }
}
