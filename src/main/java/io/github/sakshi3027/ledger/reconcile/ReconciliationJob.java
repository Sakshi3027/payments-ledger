package io.github.sakshi3027.ledger.reconcile;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/** reconciles on a schedule, stores every result, and exposes the latest as metrics to alert on */
@Component
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    private final ReconciliationService service;
    private final JdbcClient db;
    private final ObjectMapper json;
    private final AtomicLong problems = new AtomicLong(0);
    private final AtomicLong lastRun = new AtomicLong(0);

    public ReconciliationJob(ReconciliationService service, JdbcClient db, ObjectMapper json, MeterRegistry metrics) {
        this.service = service;
        this.db = db;
        this.json = json;
        Gauge.builder("ledger_reconciliation_problems", problems, AtomicLong::get)
                .description("things wrong with the books at the last reconciliation, should always be 0")
                .register(metrics);
        Gauge.builder("ledger_reconciliation_last_run_seconds", lastRun, AtomicLong::get)
                .description("unix time of the last reconciliation, to alert if it stops running")
                .register(metrics);
    }

    @Scheduled(fixedDelayString = "${ledger.reconciliation.every:1h}", initialDelayString = "${ledger.reconciliation.every:1h}")
    public ReconciliationReport runAndRecord() {
        var report = service.run();
        long count = report.balanceMismatches().size() + report.heldMismatches().size()
                + report.unbalancedTransfers().size()
                + report.transfersWithWrongEntryCount().size() + report.refundTotalsWrong().size()
                + report.currencyTotals().stream().filter(t -> t.total() != 0).count();
        db.sql("insert into reconciliation_runs (checked_at, clean, report) values (?, ?, cast(? as jsonb))")
                .params(java.sql.Timestamp.from(report.checkedAt()), report.clean(), write(report))
                .update();
        problems.set(count);
        lastRun.set(report.checkedAt().getEpochSecond());
        if (report.clean()) {
            log.info("reconciliation clean: {} accounts, {} transfers, {} entries", report.accounts(),
                    report.transfers(), report.entries());
        } else {
            log.error("reconciliation found {} problems: {}", count, write(report));
        }
        return report;
    }

    public Optional<String> latest() {
        return db.sql("select report::text from reconciliation_runs order by checked_at desc limit 1")
                .query(String.class).optional();
    }

    private String write(ReconciliationReport r) {
        try {
            return json.writeValueAsString(r);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
