package io.github.sakshi3027.ledger.transfer;

import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.CURRENCY_MISMATCH;
import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.INSUFFICIENT_FUNDS;
import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.NOT_REFUNDABLE;
import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.REFUND_TOO_LARGE;
import static io.github.sakshi3027.ledger.transfer.TransferException.Reason.SAME_ACCOUNT;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.sakshi3027.ledger.account.Account;
import io.github.sakshi3027.ledger.api.NotFoundException;
import io.github.sakshi3027.ledger.metrics.LedgerMetrics;
import io.github.sakshi3027.ledger.outbox.OutboxRepository;
import io.github.sakshi3027.ledger.tenant.Tenant;

@Service
public class TransferService {

    public static final String TOPIC = "ledger.transfers";

    private final TransferRepository repo;
    private final OutboxRepository outbox;
    private final LedgerMetrics metrics;

    /**
     * pessimistic (the default) locks accounts up front and waits. optimistic
     * reads without locks and writes only if nothing changed, retrying on a
     * conflict. load/locking.sh benchmarks both, see the README for why
     * pessimistic is the default.
     */
    public enum Locking { PESSIMISTIC, OPTIMISTIC }

    private final Locking locking;

    public TransferService(TransferRepository repo, OutboxRepository outbox, LedgerMetrics metrics,
            @org.springframework.beans.factory.annotation.Value("${ledger.locking:pessimistic}") String locking) {
        this.repo = repo;
        this.outbox = outbox;
        this.metrics = metrics;
        this.locking = Locking.valueOf(locking.toUpperCase());
    }

    /**
     * moves amount (minor units) from one account to another. everything
     * happens in one transaction: both accounts locked, funds checked, the
     * transfer and its two entries written, both balances updated. either all
     * of it commits or none of it does.
     */
    @Transactional
    public Transfer transfer(UUID from, UUID to, long amount, String currency, String description) {
        return counted(() -> move(from, to, amount, currency, description, null));
    }

    /**
     * sends amount (null for whatever is left) of a transfer back to where it
     * came from. the original row is locked first, so concurrent refunds see
     * each other's totals and can never add up to more than was paid.
     */
    @Transactional
    public Transfer refund(UUID originalId, Long amount, String reason) {
        return counted(() -> {
            var original = repo.lock(originalId).filter(t -> Tenant.canSee(t.tenantId()))
                    .orElseThrow(() -> new NotFoundException("transfer " + originalId + " not found"));
            if (original.refundOf() != null) {
                throw new TransferException(NOT_REFUNDABLE, "transfer " + originalId + " is itself a refund");
            }
            if (original.legs() > 1) {
                // which payee gives back how much is a business decision
                // (does the platform return its fee?), so it isn't guessed here
                throw new TransferException(NOT_REFUNDABLE, "split payment " + originalId
                        + " has to be refunded leg by leg with separate transfers");
            }
            long left = original.amount() - original.refunded();
            long take = amount == null ? left : amount;
            if (take <= 0 && amount == null) {
                throw new TransferException(REFUND_TOO_LARGE, "transfer " + originalId + " is already fully refunded");
            }
            if (take > left) {
                throw new TransferException(REFUND_TOO_LARGE, "only " + left + " of transfer " + originalId
                        + " is left to refund, asked for " + take);
            }
            // the merchant needs the money to give back, same funds check as any transfer
            var t = move(original.creditAccount(), original.debitAccount(), take, original.currency(),
                    reason == null ? "refund of " + originalId : reason, originalId);
            repo.addRefunded(originalId, take);
            return t;
        });
    }

    public List<Transfer> refunds(UUID originalId) {
        get(originalId);
        return repo.refundsOf(originalId);
    }

    private Transfer counted(java.util.function.Supplier<Transfer> work) {
        try {
            var t = work.get();
            metrics.transferCommitted(t.currency(), t.amount());
            return t;
        } catch (TransferException e) {
            metrics.transferRefused(e.reason().name());
            throw e;
        }
    }

    /**
     * pays several accounts from one, in one transaction. a transfer with a
     * fee is the common case: legs = [merchant: 9700, fee account: 300].
     */
    @Transactional
    public Transfer pay(UUID from, List<Leg> legs, String currency, String description) {
        return counted(() -> post(from, legs, currency, description, null));
    }

    /** a transfer where feeAccount keeps fee out of amount, the rest goes to to */
    @Transactional
    public Transfer transferWithFee(UUID from, UUID to, long amount, UUID feeAccount, long fee, String currency,
            String description) {
        if (fee <= 0 || fee >= amount) {
            throw new IllegalArgumentException("fee must be more than 0 and less than the amount");
        }
        return pay(from, List.of(new Leg(to, amount - fee), new Leg(feeAccount, fee)), currency, description);
    }

    private Transfer move(UUID from, UUID to, long amount, String currency, String description, UUID refundOf) {
        return post(from, List.of(new Leg(to, amount)), currency, description, refundOf);
    }

    /** the one path every money movement goes through */
    private Transfer post(UUID from, List<Leg> legs, String currency, String description, UUID refundOf) {
        if (legs.isEmpty() || legs.size() > 10) {
            throw new IllegalArgumentException("a payment needs 1 to 10 payees");
        }
        var payees = new java.util.HashSet<UUID>();
        long total = 0;
        for (var leg : legs) {
            if (leg.amount() <= 0) {
                throw new IllegalArgumentException("amount must be positive");
            }
            if (leg.to().equals(from)) {
                throw new TransferException(SAME_ACCOUNT, "can't transfer from an account to itself");
            }
            if (!payees.add(leg.to())) {
                throw new IllegalArgumentException("account " + leg.to() + " appears twice in one payment");
            }
            total = Math.addExact(total, leg.amount());
        }

        var ids = new java.util.ArrayList<UUID>(payees);
        ids.add(from);
        // sharded accounts we only pay into aren't locked at all: their money
        // lands on a random shard row instead, which is the point of sharding.
        // everything else is locked as before, in one statement in id order.
        var current = repo.read(ids);
        // a sharded source has to be folded under lock in either mode
        boolean optimistic = locking == Locking.OPTIMISTIC && shardsOf(current, from) == 0;
        List<Account> locked;
        if (optimistic) {
            locked = new java.util.ArrayList<>(current); // nothing locked, versions checked at write time
        } else {
            var lockIds = ids.stream().filter(id -> id.equals(from) || shardsOf(current, id) == 0).toList();
            locked = new java.util.ArrayList<>(repo.lockAll(lockIds));
            current.stream().filter(a -> !lockIds.contains(a.id())).forEach(locked::add);
        }
        Account source = pick(locked, from);
        if (source.shards() > 0) {
            // paying out of a sharded account: pull its shards in first so the
            // funds check sees the whole balance
            repo.foldShards(from);
            source = pick(repo.lockAll(List.of(from)), from);
        }
        for (var id : ids) {
            var a = pick(locked, id);
            // money never crosses tenants. someone else's account looks the
            // same as one that doesn't exist
            if (!a.tenantId().equals(source.tenantId())) {
                throw new NotFoundException("account " + id + " not found");
            }
            if (!a.currency().equals(currency)) {
                throw new TransferException(CURRENCY_MISMATCH, "payment is in " + currency + " but account "
                        + id + " is " + a.currency());
            }
        }
        // pessimistic: safe because we hold the lock, nobody else can move
        // this account's money until we commit. optimistic: safe because the
        // write below only lands if the balance we checked is still current.
        // available, not balance: money promised to an open hold can't be
        // spent again
        if (!source.allowNegative() && source.available() < total) {
            throw new TransferException(INSUFFICIENT_FUNDS, "account " + from + " has " + source.available()
                    + " available, needs " + total);
        }

        Transfer t = repo.insert(new Transfer(UUID.randomUUID(), from, legs.get(0).to(), total, currency, description,
                null, refundOf, 0, legs.size(), source.tenantId()));
        repo.insertEntry(t.id(), from, -total);
        var deltas = new java.util.TreeMap<UUID, Long>(); // sorted by id: writes take row locks in the same order
        deltas.put(from, -total);
        for (var leg : legs) {
            repo.insertEntry(t.id(), leg.to(), leg.amount());
            int shards = pick(locked, leg.to()).shards();
            if (shards > 0) {
                repo.addToShard(leg.to(), shards, leg.amount());
            } else {
                deltas.put(leg.to(), leg.amount());
            }
        }
        for (var d : deltas.entrySet()) {
            if (!optimistic) {
                repo.addToBalance(d.getKey(), d.getValue());
            } else if (!repo.addToBalanceIfUnchanged(d.getKey(), d.getValue(), pick(locked, d.getKey()).version())) {
                throw new OptimisticConflictException("account " + d.getKey() + " changed underneath us");
            }
        }
        // same transaction: the event exists if and only if the transfer does
        outbox.add(TOPIC, t.id().toString(), "transfer.created", new Event(t, repo.entriesOf(t.id())));
        return t;
    }

    /** what goes on kafka: the transfer plus every entry, so a split payment's legs are visible */
    public record Event(UUID id, UUID debitAccount, UUID creditAccount, long amount, String currency,
            String description, java.time.Instant createdAt, UUID refundOf, int legs, UUID tenant,
            List<Entry> entries) {
        Event(Transfer t, List<Entry> entries) {
            this(t.id(), t.debitAccount(), t.creditAccount(), t.amount(), t.currency(), t.description(),
                    t.createdAt(), t.refundOf(), t.legs(), t.tenantId(), entries);
        }
    }

    public Transfer get(UUID id) {
        return repo.find(id).filter(t -> Tenant.canSee(t.tenantId()))
                .orElseThrow(() -> new NotFoundException("transfer " + id + " not found"));
    }

    private static int shardsOf(List<Account> accounts, UUID id) {
        return accounts.stream().filter(a -> a.id().equals(id)).mapToInt(Account::shards).findFirst().orElse(0);
    }

    private static Account pick(List<Account> accounts, UUID id) {
        return accounts.stream().filter(a -> a.id().equals(id)).filter(a -> Tenant.canSee(a.tenantId())).findFirst()
                .orElseThrow(() -> new NotFoundException("account " + id + " not found"));
    }
}
