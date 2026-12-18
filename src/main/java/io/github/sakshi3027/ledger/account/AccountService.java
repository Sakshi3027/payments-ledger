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
        return open(name, currency, type, 0);
    }

    /** shards > 0 for an account that receives a lot of concurrent payments, see V12__balance_shards.sql */
    public Account open(String name, String currency, AccountType type, int shards) {
        if (shards < 0 || shards > 64) {
            throw new IllegalArgumentException("shards must be 0 to 64");
        }
        return accounts.insert(UUID.randomUUID(), name, currency, type == AccountType.SYSTEM, shards);
    }

    /** another tenant's account is "not found", not "forbidden": we don't confirm it exists */
    public Account get(UUID id) {
        return accounts.find(id).filter(a -> Tenant.canSee(a.tenantId()))
                .orElseThrow(() -> new NotFoundException("account " + id + " not found"));
    }
}
