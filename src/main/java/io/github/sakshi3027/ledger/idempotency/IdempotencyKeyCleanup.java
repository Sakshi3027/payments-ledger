package io.github.sakshi3027.ledger.idempotency;

import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// keys only need to outlive a client's retries. 24h is what stripe does and
// keeps the table small. deletes in batches so one run never holds a big lock.
@Component
public class IdempotencyKeyCleanup {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyCleanup.class);

    private final JdbcClient db;
    private final Duration keep;

    public IdempotencyKeyCleanup(JdbcClient db, @Value("${ledger.idempotency.keep:24h}") Duration keep) {
        this.db = db;
        this.keep = keep;
    }

    @Scheduled(fixedDelayString = "${ledger.idempotency.cleanup-every:10m}")
    public int run() {
        int total = 0;
        int deleted;
        do {
            deleted = db.sql("""
                    delete from idempotency_keys where (tenant_id, key) in (
                        select tenant_id, key from idempotency_keys
                        where created_at < now() - make_interval(secs => :secs)
                        limit 1000
                    )
                    """)
                    .param("secs", keep.toSeconds())
                    .update();
            total += deleted;
        } while (deleted == 1000);
        if (total > 0) {
            log.info("deleted {} idempotency keys older than {}", total, keep);
        }
        return total;
    }
}
