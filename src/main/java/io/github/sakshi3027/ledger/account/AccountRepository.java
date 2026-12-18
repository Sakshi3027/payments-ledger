package io.github.sakshi3027.ledger.account;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.sakshi3027.ledger.tenant.Tenant;

// plain sql on purpose. the interesting parts of a ledger are the locks and
// constraints, and an orm would hide exactly those.
@Repository
public class AccountRepository {

    private final JdbcClient db;

    public AccountRepository(JdbcClient db) {
        this.db = db;
    }

    public Account insert(UUID id, String name, String currency, boolean allowNegative) {
        return insert(id, name, currency, allowNegative, 0);
    }

    public Account insert(UUID id, String name, String currency, boolean allowNegative, int shards) {
        var a = db.sql("""
                insert into accounts (id, name, currency, allow_negative, tenant_id, shards)
                values (:id, :name, :currency, :allowNegative, :tenant, :shards)
                returning *
                """)
                .param("id", id)
                .param("name", name)
                .param("currency", currency)
                .param("allowNegative", allowNegative)
                .param("tenant", Tenant.currentOrDefault())
                .param("shards", shards)
                .query(AccountRepository::map)
                .single();
        if (shards > 0) {
            db.sql("insert into account_shards (account_id, shard) select ?, g from generate_series(0, ? - 1) g")
                    .params(id, shards).update();
        }
        return a;
    }

    public Optional<Account> find(UUID id) {
        // the view adds in shard balances
        return db.sql("select * from account_balances where id = :id")
                .param("id", id)
                .query(AccountRepository::map)
                .optional();
    }

    public static Account map(ResultSet rs, int row) throws SQLException {
        return new Account(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("currency"),
                rs.getBoolean("allow_negative"),
                rs.getLong("balance"),
                rs.getLong("held"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getObject("tenant_id", UUID.class),
                rs.getInt("shards"),
                rs.getLong("version"));
    }
}
