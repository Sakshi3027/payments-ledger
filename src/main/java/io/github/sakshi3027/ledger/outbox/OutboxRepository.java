package io.github.sakshi3027.ledger.outbox;

import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

@Repository
public class OutboxRepository {

    public record Event(long id, UUID eventId, String topic, String key, String type, String payload) {
    }

    private final JdbcClient db;
    private final ObjectMapper json;

    public OutboxRepository(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    /** call inside the transaction that makes the change */
    public void add(String topic, String key, String type, Object payload) {
        String body;
        try {
            body = json.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
        db.sql("""
                insert into outbox (event_id, topic, event_key, event_type, payload)
                values (:eventId, :topic, :key, :type, cast(:payload as jsonb))
                """)
                .param("eventId", UUID.randomUUID())
                .param("topic", topic)
                .param("key", key)
                .param("type", type)
                .param("payload", body)
                .update();
    }

    /**
     * the oldest unpublished events, locked. skip locked lets several relay
     * instances run side by side, each takes a different batch instead of
     * waiting on the same rows.
     */
    public List<Event> claimBatch(int limit) {
        return db.sql("""
                select id, event_id, topic, event_key, event_type, payload::text
                from outbox where published_at is null
                order by id limit :limit
                for update skip locked
                """)
                .param("limit", limit)
                .query((rs, n) -> new Event(rs.getLong(1), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)))
                .list();
    }

    public void markPublished(List<Long> ids) {
        db.sql("update outbox set published_at = now() where id in (:ids)").param("ids", ids).update();
    }

    public long unpublished() {
        return db.sql("select count(*) from outbox where published_at is null").query(Long.class).single();
    }
}
