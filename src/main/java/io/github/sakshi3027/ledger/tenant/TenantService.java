package io.github.sakshi3027.ledger.tenant;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.sakshi3027.ledger.api.NotFoundException;
import io.github.sakshi3027.ledger.idempotency.IdempotencyService;

@Service
public class TenantService {

    /** the key is only ever returned here, when it's made. we keep a hash */
    public record NewKey(UUID tenantId, UUID keyId, String apiKey) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient db;

    public TenantService(JdbcClient db) {
        this.db = db;
    }

    @Transactional
    public NewKey create(String name) {
        var id = UUID.randomUUID();
        db.sql("insert into tenants (id, name) values (?, ?)").params(id, name).update();
        return newKey(id);
    }

    @Transactional
    public NewKey newKey(UUID tenant) {
        if (db.sql("select count(*) from tenants where id = ?").param(tenant).query(Long.class).single() == 0) {
            throw new NotFoundException("tenant " + tenant + " not found");
        }
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        var key = "lk_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var keyId = UUID.randomUUID();
        db.sql("insert into api_keys (id, tenant_id, key_hash, prefix) values (?, ?, ?, ?)")
                .params(keyId, tenant, IdempotencyService.hash(key), key.substring(0, 10))
                .update();
        return new NewKey(tenant, keyId, key);
    }

    public void revoke(UUID keyId) {
        int n = db.sql("update api_keys set revoked_at = now() where id = ? and revoked_at is null").param(keyId).update();
        if (n == 0) {
            throw new NotFoundException("active key " + keyId + " not found");
        }
    }

    /** the tenant a presented key belongs to, if the key is real and not revoked */
    public Optional<UUID> tenantFor(String apiKey) {
        return db.sql("select tenant_id from api_keys where key_hash = ? and revoked_at is null")
                .param(IdempotencyService.hash(apiKey))
                .query(UUID.class)
                .optional();
    }
}
