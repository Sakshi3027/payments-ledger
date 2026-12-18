package io.github.sakshi3027.ledger.account;

import java.util.UUID;

import org.springframework.stereotype.Service;

import io.github.sakshi3027.ledger.api.NotFoundException;
import io.github.sakshi3027.ledger.tenant.Tenant;

@Service
public class AccountService {

    private final AccountRepository accounts;

    public AccountService(AccountRepository accounts) {
        this.accounts = accounts;
    }

    public Account open(String name, String currency, AccountType type) {
        return accounts.insert(UUID.randomUUID(), name, currency, type == AccountType.SYSTEM);
    }

    /** another tenant's account is "not found", not "forbidden": we don't confirm it exists */
    public Account get(UUID id) {
        return accounts.find(id).filter(a -> Tenant.canSee(a.tenantId()))
                .orElseThrow(() -> new NotFoundException("account " + id + " not found"));
    }
}
