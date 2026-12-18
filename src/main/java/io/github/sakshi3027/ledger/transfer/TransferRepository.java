package io.github.sakshi3027.ledger.transfer;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.sakshi3027.ledger.account.Account;
import io.github.sakshi3027.ledger.account.AccountRepository;

@Repository
public class TransferRepository {

    private final JdbcClient db;

    public TransferRepository(JdbcClient db) {
        this.db = db;
    }

    /**
     * locks both accounts for the rest of the transaction. always in id order:
     * if one transfer locked A then B while another locked B then A, they could
     * each hold one lock and wait forever for the other.
     */
    public List<Account> lockInOrder(UUID x, UUID y) {
        return lockAll(List.of(x, y));
    }

    /** same rule for any number of accounts: one statement, id order */
    public List<Account> lockAll(java.util.Collection<UUID> ids) {
        return db.sql("select * from accounts where id in (:ids) order by id for update")
                .param("ids", ids)
                .query(AccountRepository::map)
                .list();
    }

    /** current state without locking, for accounts we only pay into (see TransferService.post) */
    public List<Account> read(java.util.Collection<UUID> ids) {
        return db.sql("select * from account_balances where id in (:ids)").param("ids", ids)
                .query(AccountRepository::map).list();
    }

    /**
     * moves everything sitting in an account's shards into accounts.balance.
     * call with the account row already locked. locks every shard row, in
     * shard order, so a debit sees the whole balance and nothing lands in a
     * shard behind its back until commit.
     */
    public long foldShards(UUID account) {
        long total = db.sql("select balance from account_shards where account_id = ? order by shard for update")
                .param(account).query(Long.class).list().stream().mapToLong(Long::longValue).sum();
        if (total > 0) {
            db.sql("update account_shards set balance = 0 where account_id = ? and balance <> 0").param(account).update();
            addToBalance(account, total);
        }
        return total;
    }

    /** money in for a sharded account: one random shard row, not the account row */
    public void addToShard(UUID account, int shards, long amount) {
        int shard = java.util.concurrent.ThreadLocalRandom.current().nextInt(shards);
        db.sql("update account_shards set balance = balance + ? where account_id = ? and shard = ?")
                .params(amount, account, shard).update();
    }

    public Transfer insert(Transfer t) {
        return db.sql("""
                insert into transfers (id, debit_account, credit_account, amount, currency, description, refund_of, legs, tenant_id)
                values (:id, :debit, :credit, :amount, :currency, :description, :refundOf, :legs, :tenant)
                returning *
                """)
                .param("id", t.id())
                .param("debit", t.debitAccount())
                .param("credit", t.creditAccount())
                .param("amount", t.amount())
                .param("currency", t.currency())
                .param("description", t.description())
                .param("refundOf", t.refundOf())
                .param("legs", t.legs())
                .param("tenant", t.tenantId())
                .query(TransferRepository::mapTransfer)
                .single();
    }

    public void insertEntry(UUID transferId, UUID accountId, long amount) {
        db.sql("insert into entries (transfer_id, account_id, amount) values (?, ?, ?)")
                .params(transferId, accountId, amount)
                .update();
    }

    public void addToBalance(UUID accountId, long delta) {
        db.sql("update accounts set balance = balance + ?, version = version + 1 where id = ?").params(delta, accountId).update();
    }

    /** optimistic write: only if nobody changed the row since we read version. false means try again */
    public boolean addToBalanceIfUnchanged(UUID accountId, long delta, long version) {
        return db.sql("update accounts set balance = balance + ?, version = version + 1 where id = ? and version = ?")
                .params(delta, accountId, version).update() == 1;
    }

    /** locks the transfer row, so two refunds of it can't both see the same refunded total */
    public Optional<Transfer> lock(UUID id) {
        return db.sql("select * from transfers where id = ? for update").param(id).query(TransferRepository::mapTransfer).optional();
    }

    public void addRefunded(UUID id, long amount) {
        db.sql("update transfers set refunded = refunded + ? where id = ?").params(amount, id).update();
    }

    public List<Transfer> refundsOf(UUID id) {
        return db.sql("select * from transfers where refund_of = ? order by created_at").param(id)
                .query(TransferRepository::mapTransfer).list();
    }

    public List<Entry> entriesOf(UUID transferId) {
        return db.sql("select * from entries where transfer_id = ? order by id").param(transferId)
                .query((rs, n) -> new Entry(rs.getLong("id"), rs.getObject("transfer_id", UUID.class),
                        rs.getObject("account_id", UUID.class), rs.getLong("amount"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    public Optional<Transfer> find(UUID id) {
        return db.sql("select * from transfers where id = ?").param(id).query(TransferRepository::mapTransfer).optional();
    }

    /** an account's entries, newest first, after the cursor (an entry id) if given */
    public List<Entry> entries(UUID accountId, Long before, int limit) {
        return db.sql("""
                select * from entries
                where account_id = :account and (cast(:before as bigint) is null or id < :before)
                order by id desc
                limit :limit
                """)
                .param("account", accountId)
                .param("before", before)
                .param("limit", limit)
                .query((rs, n) -> new Entry(rs.getLong("id"), rs.getObject("transfer_id", UUID.class),
                        rs.getObject("account_id", UUID.class), rs.getLong("amount"),
                        rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    static Transfer mapTransfer(ResultSet rs, int row) throws SQLException {
        return new Transfer(rs.getObject("id", UUID.class), rs.getObject("debit_account", UUID.class),
                rs.getObject("credit_account", UUID.class), rs.getLong("amount"), rs.getString("currency"),
                rs.getString("description"), rs.getTimestamp("created_at").toInstant(),
                rs.getObject("refund_of", UUID.class), rs.getLong("refunded"), rs.getInt("legs"),
                rs.getObject("tenant_id", UUID.class));
    }

}
