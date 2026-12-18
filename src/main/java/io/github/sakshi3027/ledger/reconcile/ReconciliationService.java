package io.github.sakshi3027.ledger.reconcile;

import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import io.github.sakshi3027.ledger.reconcile.ReconciliationReport.BalanceMismatch;
import io.github.sakshi3027.ledger.reconcile.ReconciliationReport.CurrencyTotal;

/**
 * recomputes the books from the entries and compares. the entries are the
 * source of truth, everything else (cached balances) is derived and could in
 * principle drift: a bug, a bad manual fix, a restore gone wrong. this is how
 * we'd find out.
 */
@Service
public class ReconciliationService {

    private final JdbcClient db;

    public ReconciliationService(JdbcClient db) {
        this.db = db;
    }

    // repeatable read: every query below sees the same snapshot, so a
    // transfer committing halfway through can't look like a mismatch
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReconciliationReport run() {
        var mismatches = db.sql("""
                select a.id, a.balance, coalesce(sum(e.amount), 0) as from_entries
                from account_balances a left join entries e on e.account_id = a.id
                group by a.id, a.balance
                having a.balance <> coalesce(sum(e.amount), 0)
                """)
                .query((rs, n) -> new BalanceMismatch(rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3)))
                .list();

        // held has to be exactly what the pending holds reserve
        var heldMismatches = db.sql("""
                select a.id, a.held, coalesce(sum(h.amount) filter (where h.status = 'PENDING'), 0)
                from accounts a left join holds h on h.account_id = a.id
                group by a.id, a.held
                having a.held <> coalesce(sum(h.amount) filter (where h.status = 'PENDING'), 0)
                """)
                .query((rs, n) -> new BalanceMismatch(rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3)))
                .list();

        var unbalanced = db.sql("select transfer_id from entries group by transfer_id having sum(amount) <> 0")
                .query(UUID.class).list();

        var wrongShape = db.sql("""
                select t.id from transfers t left join entries e on e.transfer_id = t.id
                group by t.id, t.legs having count(e.id) <> t.legs + 1
                """)
                .query(UUID.class).list();

        // what a transfer says was refunded vs the refunds that actually exist
        var refundTotals = db.sql("""
                select t.id from transfers t left join transfers r on r.refund_of = t.id
                where t.refund_of is null
                group by t.id, t.refunded
                having t.refunded <> coalesce(sum(r.amount), 0)
                """).query(UUID.class).list();

        var totals = db.sql("select currency, sum(balance) from account_balances group by currency order by currency")
                .query((rs, n) -> new CurrencyTotal(rs.getString(1).trim(), rs.getLong(2)))
                .list();

        long accounts = db.sql("select count(*) from accounts").query(Long.class).single();
        long transfers = db.sql("select count(*) from transfers").query(Long.class).single();
        long entries = db.sql("select count(*) from entries").query(Long.class).single();

        return new ReconciliationReport(Instant.now(), accounts, transfers, entries, mismatches, heldMismatches,
                unbalanced,
                wrongShape, refundTotals, totals);
    }
}
