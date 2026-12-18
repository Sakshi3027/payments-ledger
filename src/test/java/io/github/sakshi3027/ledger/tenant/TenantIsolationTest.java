package io.github.sakshi3027.ledger.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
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
import io.github.sakshi3027.ledger.hold.HoldService;
import io.github.sakshi3027.ledger.transfer.Transfer;
import io.github.sakshi3027.ledger.transfer.TransferService;

@SpringBootTest
@Import(TestDatabase.class)
class TenantIsolationTest {

    @Autowired
    TenantService tenants;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    @Autowired
    HoldService holds;

    UUID acme, globex, acmeAlice, acmeBob, globexCarol;
    Transfer acmePayment;

    @BeforeEach
    void setUp() {
        acme = tenants.create("acme").tenantId();
        globex = tenants.create("globex").tenantId();
        Tenant.as(acme, () -> {
            var bank = accounts.open("acme bank", "USD", AccountType.SYSTEM).id();
            acmeAlice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
            acmeBob = accounts.open("bob", "USD", AccountType.CUSTOMER).id();
            transfers.transfer(bank, acmeAlice, 5_000, "USD", null);
            acmePayment = transfers.transfer(acmeAlice, acmeBob, 1_000, "USD", null);
            return null;
        });
        Tenant.as(globex, () -> globexCarol = accounts.open("carol", "USD", AccountType.CUSTOMER).id());
    }

    @Test
    void aTenantCantSeeAnotherTenantsAccounts() {
        Tenant.as(globex, () -> {
            assertThatThrownBy(() -> accounts.get(acmeAlice)).isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> transfers.get(acmePayment.id())).isInstanceOf(NotFoundException.class);
            return null;
        });
        Tenant.as(acme, () -> assertThat(accounts.get(acmeAlice).balance()).isEqualTo(4_000));
    }

    @Test
    void cantMoveMoneyOutOfSomeoneElsesAccount() {
        Tenant.as(globex, () -> {
            assertThatThrownBy(() -> transfers.transfer(acmeAlice, globexCarol, 100, "USD", null))
                    .isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> transfers.refund(acmePayment.id(), null, null))
                    .isInstanceOf(NotFoundException.class);
            assertThatThrownBy(() -> holds.place(acmeAlice, globexCarol, 100, "USD", Duration.ofDays(1)))
                    .isInstanceOf(NotFoundException.class);
            return null;
        });
        assertThat(accounts.get(acmeAlice).balance()).isEqualTo(4_000);
    }

    @Test
    void norPayIntoAnotherTenantFromYourOwn() {
        Tenant.as(acme, () -> {
            assertThatThrownBy(() -> transfers.transfer(acmeAlice, globexCarol, 100, "USD", null))
                    .isInstanceOf(NotFoundException.class);
            return null;
        });
        // even internal code with no tenant set can't mix tenants in one transfer
        assertThatThrownBy(() -> transfers.transfer(acmeAlice, globexCarol, 100, "USD", null))
                .isInstanceOf(NotFoundException.class);
        assertThat(accounts.get(globexCarol).balance()).isZero();
    }

    @Test
    void keysResolveToTheirTenantUntilRevoked() {
        var k = tenants.newKey(acme);
        assertThat(k.apiKey()).startsWith("lk_");
        assertThat(tenants.tenantFor(k.apiKey())).contains(acme);
        tenants.revoke(k.keyId());
        assertThat(tenants.tenantFor(k.apiKey())).isEmpty();
        assertThat(tenants.tenantFor("lk_made_up")).isEmpty();
    }
}
