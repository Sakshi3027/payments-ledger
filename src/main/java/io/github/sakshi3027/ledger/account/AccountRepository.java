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
        return db.sql("""
                insert into accounts (id, name, currency, allow_negative, tenant_id)
                values (:id, :name, :currency, :allowNegative, :tenant)
                returning *
                """)
                .param("id", id)
                .param("name", name)
                .param("currency", currency)
                .param("allowNegative", allowNegative)
                .param("tenant", Tenant.currentOrDefault())
                .query(AccountRepository::map)
                .single();
    }

    public Optional<Account> find(UUID id) {
        return db.sql("select * from accounts where id = :id")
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
                rs.getObject("tenant_id", UUID.class));
    }
}
