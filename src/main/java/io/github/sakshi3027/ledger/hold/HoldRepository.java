package io.github.sakshi3027.ledger.hold;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class HoldRepository {

    private final JdbcClient db;

    public HoldRepository(JdbcClient db) {
        this.db = db;
    }

    public Hold insert(UUID id, UUID account, UUID beneficiary, long amount, String currency, Instant expiresAt,
            UUID tenant) {
        return db.sql("""
                insert into holds (id, account_id, beneficiary_id, amount, currency, expires_at, tenant_id)
                values (?, ?, ?, ?, ?, ?, ?) returning *
                """)
                .params(id, account, beneficiary, amount, currency, Timestamp.from(expiresAt), tenant)
                .query(HoldRepository::map)
                .single();
    }

    /** locks the hold row for the rest of the transaction */
    public Optional<Hold> lock(UUID id) {
        return db.sql("select * from holds where id = ? for update").param(id).query(HoldRepository::map).optional();
    }

    public Optional<Hold> find(UUID id) {
        return db.sql("select * from holds where id = ?").param(id).query(HoldRepository::map).optional();
    }

    public Hold close(UUID id, Hold.Status status, Long capturedAmount, UUID transferId) {
        return db.sql("""
                update holds set status = ?, captured_amount = ?, transfer_id = ?, closed_at = now()
                where id = ? returning *
                """)
                .params(status.name(), capturedAmount, transferId, id)
                .query(HoldRepository::map)
                .single();
    }

    public void addToHeld(UUID account, long delta) {
        db.sql("update accounts set held = held + ? where id = ?").params(delta, account).update();
    }

    /** pending holds past their expiry, locked, skipping any another worker has */
    public List<UUID> lockExpired(int limit) {
        return db.sql("""
                select id from holds where status = 'PENDING' and expires_at < now()
                order by expires_at limit ? for update skip locked
                """)
                .param(limit)
                .query(UUID.class)
                .list();
    }

    static Hold map(ResultSet rs, int row) throws SQLException {
        var closed = rs.getTimestamp("closed_at");
        return new Hold(rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class),
                rs.getObject("beneficiary_id", UUID.class), rs.getLong("amount"), rs.getString("currency"),
                Hold.Status.valueOf(rs.getString("status")), (Long) rs.getObject("captured_amount"),
                rs.getObject("transfer_id", UUID.class), rs.getTimestamp("expires_at").toInstant(),
                rs.getTimestamp("created_at").toInstant(), closed == null ? null : closed.toInstant(),
                rs.getObject("tenant_id", UUID.class));
    }
}
