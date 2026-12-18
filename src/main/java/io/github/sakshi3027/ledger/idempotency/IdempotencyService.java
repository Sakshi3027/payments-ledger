package io.github.sakshi3027.ledger.idempotency;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.sakshi3027.ledger.tenant.Tenant;

@Service
public class IdempotencyService {

    private final JdbcClient db;
    private final TransactionTemplate savepoint;

    public IdempotencyService(JdbcClient db, PlatformTransactionManager txm) {
        this.db = db;
        this.savepoint = new TransactionTemplate(txm);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /**
     * runs work once per key. the key is claimed in the same transaction as
     * the work, so they commit or roll back together:
     *
     * - a second request with the same key while the first is still running
     *   blocks on the primary key until the first commits, then replays its
     *   answer. no "in progress" state to get stuck in.
     * - if the first one crashes or rolls back, the key goes with it and the
     *   retry runs for real.
     * - a final error (not enough money, unknown account) is stored too, via
     *   a savepoint, so the retry gets the same error and not a surprise
     *   success an hour later.
     *
     * errors that aren't final (database down) roll everything back, so the
     * client can retry.
     */
    @Transactional
    public StoredResponse execute(String key, String requestHash, Supplier<StoredResponse> work,
            Function<RuntimeException, StoredResponse> finalError) {
        int claimed = db.sql("""
                insert into idempotency_keys (tenant_id, key, request_hash, status, body)
                values (:tenant, :key, :hash, 0, '')
                on conflict (tenant_id, key) do nothing
                """)
                .param("tenant", Tenant.currentOrDefault())
                .param("key", key)
                .param("hash", requestHash)
                .update();

        if (claimed == 0) {
            return replay(key, requestHash);
        }

        StoredResponse result;
        try {
            result = savepoint.execute(s -> work.get());
        } catch (RuntimeException e) {
            result = finalError.apply(e);
            if (result == null) {
                throw e; // not final, let the whole thing roll back
            }
        }
        db.sql("""
                update idempotency_keys set status = :status, body = :body, location = :location
                where tenant_id = :tenant and key = :key
                """)
                .param("tenant", Tenant.currentOrDefault())
                .param("status", result.status())
                .param("body", result.body())
                .param("location", result.location())
                .param("key", key)
                .update();
        return result;
    }

    private StoredResponse replay(String key, String requestHash) {
        var row = db.sql("select request_hash, status, body, location from idempotency_keys where tenant_id = ? and key = ?")
                .params(Tenant.currentOrDefault(), key)
                .query((rs, n) -> new Object[] { rs.getString(1), rs.getInt(2), rs.getString(3), rs.getString(4) })
                .single();
        if (!row[0].equals(requestHash)) {
            throw new IdempotencyConflictException(key);
        }
        return new StoredResponse((int) row[1], (String) row[2], (String) row[3], true);
    }

    public static String hash(String canonicalRequest) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(canonicalRequest.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
