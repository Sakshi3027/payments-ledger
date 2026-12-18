package io.github.sakshi3027.activity;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * reads the ledger's transfer events. offsets are committed after this
 * returns, which is after the database commit, so a crash means the event
 * comes again (at least once). the event id makes applying it again a no-op.
 */
@Component
public class TransferListener {

    private static final Logger log = LoggerFactory.getLogger(TransferListener.class);

    private final ActivityRepository repo;
    private final ObjectMapper json;
    private final Counter applied;
    private final Counter duplicates;

    public TransferListener(ActivityRepository repo, ObjectMapper json, MeterRegistry metrics) {
        this.repo = repo;
        this.json = json;
        this.applied = Counter.builder("activity_events_total").tag("result", "applied").register(metrics);
        this.duplicates = Counter.builder("activity_events_total").tag("result", "duplicate").register(metrics);
    }

    @KafkaListener(topics = "ledger.transfers")
    public void on(ConsumerRecord<String, String> record) throws JsonProcessingException {
        var header = record.headers().lastHeader("event_id");
        if (header == null) {
            log.warn("skipping a record with no event_id at offset {}", record.offset());
            return;
        }
        var eventId = UUID.fromString(new String(header.value(), StandardCharsets.UTF_8));
        var event = json.readValue(record.value(), TransferEvent.class);
        if (repo.apply(eventId, event)) {
            applied.increment();
        } else {
            duplicates.increment();
        }
    }
}
