package io.github.sakshi3027.ledger.hold;

import static io.github.sakshi3027.ledger.hold.HoldException.Reason.CAPTURE_TOO_LARGE;
import static io.github.sakshi3027.ledger.hold.HoldException.Reason.EXPIRED;
import static io.github.sakshi3027.ledger.hold.HoldException.Reason.NOT_PENDING;
import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.CURRENCY_MISMATCH;
import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.INSUFFICIENT_FUNDS;
import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.SAME_ACCOUNT;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.sakshi3027.ledger.account.Account;
import io.github.sakshi3027.ledger.api.NotFoundException;
import io.github.sakshi3027.ledger.outbox.OutboxRepository;
import io.github.sakshi3027.ledger.tenant.Tenant;
import io.github.sakshi3027.ledger.transfer.TransferException;
import io.github.sakshi3027.ledger.transfer.TransferRepository;
import io.github.sakshi3027.ledger.transfer.TransferService;

/**
 * lock order everywhere in here: the hold row first, then the accounts in id
 * order (same as a plain transfer). one order for everyone means no deadlocks.
 */
@Service
public class HoldService {

    public static final String TOPIC = "ledger.holds";

    private final HoldRepository holds;
    private final TransferRepository accounts;
    private final TransferService transfers;
    private final OutboxRepository outbox;

    public HoldService(HoldRepository holds, TransferRepository accounts, TransferService transfers,
            OutboxRepository outbox) {
        this.holds = holds;
        this.accounts = accounts;
        this.transfers = transfers;
        this.outbox = outbox;
    }

    /** reserves amount on account for beneficiary, until expiresIn from now */
    @Transactional
    public Hold place(UUID account, UUID beneficiary, long amount, String currency, Duration expiresIn) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (account.equals(beneficiary)) {
            throw new TransferException(SAME_ACCOUNT, "a hold can't pay the account it's on");
        }
        var locked = accounts.lockInOrder(account, beneficiary);
        if (pick(locked, account).shards() > 0) {
            accounts.foldShards(account); // the hold has to see the whole balance
            locked = accounts.lockInOrder(account, beneficiary);
        }
        Account source = pick(locked, account);
        Account target = pick(locked, beneficiary);
        if (!target.tenantId().equals(source.tenantId())) {
            throw new NotFoundException("account " + beneficiary + " not found");
        }
        if (!source.currency().equals(currency) || !target.currency().equals(currency)) {
            throw new TransferException(CURRENCY_MISMATCH, "hold is in " + currency + " but the accounts are "
                    + source.currency() + " and " + target.currency());
        }
        if (!source.allowNegative() && source.available() < amount) {
            throw new TransferException(INSUFFICIENT_FUNDS, "account " + account + " has " + source.available()
                    + " available, needs " + amount);
        }
        var hold = holds.insert(UUID.randomUUID(), account, beneficiary, amount, currency,
                Instant.now().plus(expiresIn), source.tenantId());
        holds.addToHeld(account, amount);
        outbox.add(TOPIC, hold.id().toString(), "hold.placed", hold);
        return hold;
    }

    /**
     * settles the hold: amount (null for all of it) moves to the beneficiary as
     * a normal transfer, whatever wasn't captured goes back to available.
     */
    @Transactional
    public Hold capture(UUID id, Long amount) {
        var hold = lockPending(id);
        long take = amount == null ? hold.amount() : amount;
        if (take <= 0) {
            throw new IllegalArgumentException("capture amount must be positive");
        }
        if (take > hold.amount()) {
            throw new HoldException(CAPTURE_TOO_LARGE, "hold is for " + hold.amount() + ", can't capture " + take);
        }
        accounts.lockInOrder(hold.accountId(), hold.beneficiaryId());
        holds.addToHeld(hold.accountId(), -hold.amount());
        // a normal transfer, so it gets the same entries, checks and event as any other
        var t = transfers.transfer(hold.accountId(), hold.beneficiaryId(), take, hold.currency(),
                "capture of hold " + id);
        var closed = holds.close(id, Hold.Status.CAPTURED, take, t.id());
        outbox.add(TOPIC, id.toString(), "hold.captured", closed);
        return closed;
    }

    /** gives the reserved money back, nothing moves */
    @Transactional
    public Hold voidHold(UUID id) {
        var hold = lockPending(id);
        return release(hold, Hold.Status.VOIDED);
    }

    /** expires up to limit overdue holds, returns how many */
    @Transactional
    public int expireOverdue(int limit) {
        var ids = holds.lockExpired(limit);
        for (var id : ids) {
            var hold = holds.find(id).orElseThrow();
            release(hold, Hold.Status.EXPIRED);
        }
        return ids.size();
    }

    public Hold get(UUID id) {
        return holds.find(id).filter(h -> Tenant.canSee(h.tenantId()))
                .orElseThrow(() -> new NotFoundException("hold " + id + " not found"));
    }

    private Hold release(Hold hold, Hold.Status status) {
        accounts.lockInOrder(hold.accountId(), hold.beneficiaryId());
        holds.addToHeld(hold.accountId(), -hold.amount());
        var closed = holds.close(hold.id(), status, null, null);
        outbox.add(TOPIC, hold.id().toString(), "hold." + status.name().toLowerCase(), closed);
        return closed;
    }

    private Hold lockPending(UUID id) {
        var hold = holds.lock(id).filter(h -> Tenant.canSee(h.tenantId()))
                .orElseThrow(() -> new NotFoundException("hold " + id + " not found"));
        if (hold.status() != Hold.Status.PENDING) {
            throw new HoldException(NOT_PENDING, "hold " + id + " is already " + hold.status().name().toLowerCase());
        }
        if (hold.expiresAt().isBefore(Instant.now())) {
            throw new HoldException(EXPIRED, "hold " + id + " expired at " + hold.expiresAt());
        }
        return hold;
    }

    private static Account pick(java.util.List<Account> accounts, UUID id) {
        return accounts.stream().filter(a -> a.id().equals(id)).filter(a -> Tenant.canSee(a.tenantId())).findFirst()
                .orElseThrow(() -> new NotFoundException("account " + id + " not found"));
    }
}
