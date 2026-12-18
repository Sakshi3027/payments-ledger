package io.github.sakshi3027.ledger.transfer;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.sakshi3027.ledger.account.Account;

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
        return db.sql("select * from accounts where id in (:x, :y) order by id for update")
                .param("x", x)
                .param("y", y)
                .query(TransferRepository::mapAccount)
                .list();
    }

    public Transfer insert(Transfer t) {
        return db.sql("""
                insert into transfers (id, debit_account, credit_account, amount, currency, description)
                values (:id, :debit, :credit, :amount, :currency, :description)
                returning *
                """)
                .param("id", t.id())
                .param("debit", t.debitAccount())
                .param("credit", t.creditAccount())
                .param("amount", t.amount())
                .param("currency", t.currency())
                .param("description", t.description())
                .query(TransferRepository::mapTransfer)
                .single();
    }

    public void insertEntry(UUID transferId, UUID accountId, long amount) {
        db.sql("insert into entries (transfer_id, account_id, amount) values (?, ?, ?)")
                .params(transferId, accountId, amount)
                .update();
    }

    public void addToBalance(UUID accountId, long delta) {
        db.sql("update accounts set balance = balance + ? where id = ?").params(delta, accountId).update();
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
                rs.getString("description"), rs.getTimestamp("created_at").toInstant());
    }

    static Account mapAccount(ResultSet rs, int row) throws SQLException {
        return new Account(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("currency"),
                rs.getBoolean("allow_negative"), rs.getLong("balance"), rs.getTimestamp("created_at").toInstant());
    }
}
