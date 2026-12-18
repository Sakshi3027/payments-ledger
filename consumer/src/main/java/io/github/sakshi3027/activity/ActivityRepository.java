package io.github.sakshi3027.activity;

import java.sql.Timestamp;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ActivityRepository {

    private final JdbcClient db;

    public ActivityRepository(JdbcClient db) {
        this.db = db;
    }

    /**
     * applies one event, exactly once: the event id is claimed first, and
     * if it's already there (a redelivery) nothing else happens. all in one
     * transaction, so a crash halfway leaves no claim and no half-applied
     * event, and the redelivery applies it properly.
     */
    @Transactional
    public boolean apply(UUID eventId, TransferEvent e) {
        int claimed = db.sql("insert into processed_events (event_id, transfer_id) values (?, ?) on conflict do nothing")
                .params(eventId, e.id()).update();
        if (claimed == 0) {
            return false;
        }
        for (var line : e.entries()) {
            db.sql("""
                    insert into activity (transfer_id, account_id, amount, currency, description, at)
                    values (?, ?, ?, ?, ?, ?)
                    """)
                    .params(e.id(), line.accountId(), line.amount(), e.currency(), e.description(),
                            Timestamp.from(e.createdAt()))
                    .update();
            db.sql("""
                    insert into account_totals (account_id, currency, balance, entries) values (?, ?, ?, 1)
                    on conflict (account_id) do update
                    set balance = account_totals.balance + excluded.balance, entries = account_totals.entries + 1
                    """)
                    .params(line.accountId(), e.currency(), line.amount())
                    .update();
        }
        return true;
    }
}
