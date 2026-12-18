package io.github.sakshi3027.activity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * an account's activity feed, built only from events. an internal service:
 * it sits behind the ledger's network, so no api keys here.
 */
@RestController
public class ActivityController {

    public record Line(UUID transferId, long amount, String description, Instant at) {
    }

    public record Activity(UUID account, String currency, long balance, long entries, List<Line> recent) {
    }

    private final JdbcClient db;

    public ActivityController(JdbcClient db) {
        this.db = db;
    }

    @GetMapping("/accounts/{id}/activity")
    Activity activity(@PathVariable UUID id, @RequestParam(defaultValue = "20") int limit) {
        var totals = db.sql("select currency, balance, entries from account_totals where account_id = ?").param(id)
                .query((rs, n) -> new Object[] { rs.getString(1).trim(), rs.getLong(2), rs.getLong(3) })
                .optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no activity for " + id));
        var recent = db.sql("""
                select transfer_id, amount, description, at from activity
                where account_id = ? order by at desc limit ?
                """)
                .params(id, Math.min(Math.max(limit, 1), 200))
                .query((rs, n) -> new Line(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant()))
                .list();
        return new Activity(id, (String) totals[0], (long) totals[1], (long) totals[2], recent);
    }
}
