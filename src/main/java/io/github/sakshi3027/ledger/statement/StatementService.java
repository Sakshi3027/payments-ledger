package io.github.sakshi3027.ledger.statement;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.transfer.Entry;

/**
 * history straight from the entries. they're append-only, so the balance at
 * any past moment is just the sum of everything up to it, no snapshots or
 * audit tables needed.
 */
@Service
public class StatementService {

    public record BalanceAt(UUID account, String currency, Instant at, long balance) {
    }

    /** opening + moneyIn - moneyOut = closing, always */
    public record Statement(UUID account, String currency, YearMonth month, Instant from, Instant to,
            long openingBalance, long moneyIn, long moneyOut, long closingBalance, List<Entry> entries) {
    }

    private final JdbcClient db;
    private final AccountService accounts;

    public StatementService(JdbcClient db, AccountService accounts) {
        this.db = db;
        this.accounts = accounts;
    }

    public BalanceAt balanceAt(UUID account, Instant at) {
        var a = accounts.get(account);
        return new BalanceAt(account, a.currency(), at, sumBefore(account, at.plusNanos(1000)));
    }

    // repeatable read: opening balance, the month's entries and the closing
    // balance all come from one snapshot, so they always add up
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Statement monthly(UUID account, YearMonth month) {
        var a = accounts.get(account);
        var from = month.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        var to = month.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        long opening = sumBefore(account, from);
        var entries = db.sql("""
                select * from entries
                where account_id = ? and created_at >= ? and created_at < ?
                order by created_at, id
                """)
                .params(account, java.sql.Timestamp.from(from), java.sql.Timestamp.from(to))
                .query((rs, n) -> new Entry(rs.getLong("id"), rs.getObject("transfer_id", UUID.class),
                        rs.getObject("account_id", UUID.class), rs.getLong("amount"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
        long in = entries.stream().mapToLong(Entry::amount).filter(x -> x > 0).sum();
        long out = -entries.stream().mapToLong(Entry::amount).filter(x -> x < 0).sum();
        return new Statement(account, a.currency(), month, from, to, opening, in, out, opening + in - out, entries);
    }

    private long sumBefore(UUID account, Instant before) {
        return db.sql("select coalesce(sum(amount), 0) from entries where account_id = ? and created_at < ?")
                .params(account, java.sql.Timestamp.from(before))
                .query(Long.class)
                .single();
    }
}
