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

@Service
public class TransferService {

    public static final String TOPIC = "ledger.transfers";

    private final TransferRepository repo;
    private final OutboxRepository outbox;
    private final LedgerMetrics metrics;

    public TransferService(TransferRepository repo, OutboxRepository outbox, LedgerMetrics metrics) {
        this.repo = repo;
        this.outbox = outbox;
        this.metrics = metrics;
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
            var original = repo.lock(originalId)
                    .orElseThrow(() -> new NotFoundException("transfer " + originalId + " not found"));
            if (original.refundOf() != null) {
                throw new TransferException(NOT_REFUNDABLE, "transfer " + originalId + " is itself a refund");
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

    private Transfer move(UUID from, UUID to, long amount, String currency, String description, UUID refundOf) {
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (from.equals(to)) {
            throw new TransferException(SAME_ACCOUNT, "can't transfer from an account to itself");
        }

        List<Account> locked = repo.lockInOrder(from, to);
        Account source = pick(locked, from);
        Account target = pick(locked, to);

        if (!source.currency().equals(currency) || !target.currency().equals(currency)) {
            throw new TransferException(CURRENCY_MISMATCH, "transfer is in " + currency + " but the accounts are "
                    + source.currency() + " and " + target.currency());
        }
        // safe to check here: we hold the lock, nobody else can move this
        // account's money until we commit. available, not balance: money
        // promised to an open hold can't be spent again
        if (!source.allowNegative() && source.available() < amount) {
            throw new TransferException(INSUFFICIENT_FUNDS, "account " + from + " has " + source.available()
                    + " available, needs " + amount);
        }

        Transfer t = repo.insert(new Transfer(UUID.randomUUID(), from, to, amount, currency, description, null,
                refundOf, 0));
        repo.insertEntry(t.id(), from, -amount);
        repo.insertEntry(t.id(), to, amount);
        repo.addToBalance(from, -amount);
        repo.addToBalance(to, amount);
        // same transaction: the event exists if and only if the transfer does
        outbox.add(TOPIC, t.id().toString(), "transfer.created", t);
        return t;
    }

    public Transfer get(UUID id) {
        return repo.find(id).orElseThrow(() -> new NotFoundException("transfer " + id + " not found"));
    }

    private static Account pick(List<Account> accounts, UUID id) {
        return accounts.stream().filter(a -> a.id().equals(id)).findFirst()
                .orElseThrow(() -> new NotFoundException("account " + id + " not found"));
    }
}
