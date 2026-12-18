package io.github.sakshi3027.ledger.outbox;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * publishes outbox events to kafka, oldest first, then marks them sent.
 *
 * delivery is at least once: if we crash after kafka took an event but before
 * we mark it, it goes out again on the next run. consumers dedupe on the
 * event_id header. what can't happen is an event getting lost, or one going
 * out for a transfer that rolled back.
 */
@Component
@ConditionalOnProperty(name = "ledger.outbox.relay.enabled", havingValue = "true")
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final int batch;

    public OutboxRelay(OutboxRepository outbox, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
            @Value("${ledger.outbox.relay.batch:100}") int batch) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.tx = tx;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString = "${ledger.outbox.relay.every:200ms}")
    public void tick() {
        try {
            while (relayBatch() == batch) {
                // a full batch means there's probably more, keep going
            }
        } catch (RuntimeException e) {
            log.warn("outbox relay: kafka unavailable, will retry: {}", e.getMessage());
        }
    }

    /** sends one batch, returns how many went out */
    public int relayBatch() {
        Integer sent = tx.execute(s -> {
            var events = outbox.claimBatch(batch);
            if (events.isEmpty()) {
                return 0;
            }
            // send the whole batch, then wait for all of it. one slow ack at a
            // time would cap us at one event per round trip.
            var acks = new ArrayList<CompletableFuture<SendResult<String, String>>>();
            for (var e : events) {
                var record = new ProducerRecord<>(e.topic(), e.key(), e.payload());
                record.headers().add("event_id", e.eventId().toString().getBytes());
                record.headers().add("event_type", e.type().getBytes());
                acks.add(kafka.send(record));
            }
            try {
                CompletableFuture.allOf(acks.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
            } catch (Exception ex) {
                // nothing is marked, the rows unlock on rollback and the next
                // tick sends them again
                throw new IllegalStateException("publish failed: " + ex.getMessage(), ex);
            }
            outbox.markPublished(events.stream().map(OutboxRepository.Event::id).toList());
            return events.size();
        });
        return sent == null ? 0 : sent;
    }
}
