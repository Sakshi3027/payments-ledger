package io.github.sakshi3027.ledger.metrics;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * the numbers that say whether the ledger is healthy, beyond http latency:
 * transfers by outcome, money moved, how far behind the outbox is.
 */
@Component
public class LedgerMetrics {

    private final MeterRegistry registry;

    public LedgerMetrics(MeterRegistry registry, JdbcClient db) {
        this.registry = registry;

        // read at scrape time. both queries hit partial indexes, so they stay
        // cheap however big the tables get
        Gauge.builder("ledger_outbox_unpublished",
                        () -> db.sql("select count(*) from outbox where published_at is null").query(Long.class).single())
                .description("events written but not yet on kafka")
                .register(registry);
        Gauge.builder("ledger_outbox_oldest_unpublished_seconds",
                        () -> db.sql("""
                                select coalesce(extract(epoch from now() - min(created_at)), 0)
                                from outbox where published_at is null
                                """).query(Double.class).single())
                .description("age of the oldest event still waiting, the real measure of relay lag")
                .register(registry);
        Gauge.builder("ledger_holds_pending",
                        () -> db.sql("select count(*) from holds where status = 'PENDING'").query(Long.class).single())
                .description("holds placed and not yet captured, voided or expired")
                .register(registry);
    }

    /** counted only once the transaction commits, a rolled back transfer never happened */
    public void transferCommitted(String currency, long amount) {
        afterCommit(() -> {
            transfers("ok").increment();
            Counter.builder("ledger_money_moved_minor_units_total")
                    .description("sum of committed transfer amounts, in minor units")
                    .tag("currency", currency)
                    .register(registry)
                    .increment(amount);
        });
    }

    public void transferRefused(String reason) {
        transfers(reason.toLowerCase()).increment();
    }

    public void idempotentReplay() {
        Counter.builder("ledger_idempotent_replays_total")
                .description("requests answered from a stored response instead of running again")
                .register(registry)
                .increment();
    }

    public void optimisticRetry() {
        Counter.builder("ledger_optimistic_retries_total")
                .description("transfers rerun after losing an optimistic locking race")
                .register(registry)
                .increment();
    }

    private Counter transfers(String outcome) {
        return Counter.builder("ledger_transfers_total")
                .description("transfer attempts by outcome")
                .tag("outcome", outcome)
                .register(registry);
    }

    private static void afterCommit(Runnable r) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            r.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                r.run();
            }
        });
    }
}
