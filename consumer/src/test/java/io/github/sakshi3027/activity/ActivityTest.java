package io.github.sakshi3027.activity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.UUID;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;

import io.micrometer.core.instrument.MeterRegistry;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestInfra.class)
class ActivityTest {

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    JdbcClient db;

    @Autowired
    MockMvc http;

    @Autowired
    MeterRegistry metrics;

    /** what the ledger's outbox relay publishes for one transfer */
    void publish(UUID eventId, UUID transfer, UUID from, UUID to, long amount) throws Exception {
        var body = """
                {"id":"%s","debitAccount":"%s","creditAccount":"%s","amount":%d,"currency":"USD","description":"lunch",
                 "createdAt":"2026-12-18T12:00:00Z","legs":1,
                 "entries":[{"id":1,"transferId":"%s","accountId":"%s","amount":%d},{"id":2,"transferId":"%s","accountId":"%s","amount":%d}]}
                """.formatted(transfer, from, to, amount, transfer, from, -amount, transfer, to, amount);
        var record = new ProducerRecord<>("ledger.transfers", transfer.toString(), body);
        record.headers().add("event_id", eventId.toString().getBytes());
        kafka.send(record).get();
    }

    long balance(UUID account) {
        return db.sql("select coalesce((select balance from account_totals where account_id = ?), 0)").param(account)
                .query(Long.class).single();
    }

    double count(String result) {
        return metrics.get("activity_events_total").tag("result", result).counter().count();
    }

    @Test
    void buildsBalancesFromEvents() throws Exception {
        var alice = UUID.randomUUID();
        var bob = UUID.randomUUID();
        publish(UUID.randomUUID(), UUID.randomUUID(), alice, bob, 700);
        publish(UUID.randomUUID(), UUID.randomUUID(), bob, alice, 200);
        await().atMost(Duration.ofSeconds(30)).until(() -> balance(bob) == 500);
        assertThat(balance(alice)).isEqualTo(-500);

        http.perform(get("/accounts/" + bob + "/activity"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(500))
                .andExpect(jsonPath("$.entries").value(2))
                .andExpect(jsonPath("$.recent.length()").value(2));
        http.perform(get("/accounts/" + UUID.randomUUID() + "/activity")).andExpect(status().isNotFound());
    }

    @Test
    void aRedeliveredEventCountsOnce() throws Exception {
        var alice = UUID.randomUUID();
        var bob = UUID.randomUUID();
        var event = UUID.randomUUID();
        var transfer = UUID.randomUUID();
        double dupesBefore = count("duplicate");
        // the outbox relay crashed after kafka acked and before it marked the
        // row, so the same event goes out three times
        for (int i = 0; i < 3; i++) {
            publish(event, transfer, alice, bob, 1_000);
        }
        var marker = UUID.randomUUID();
        publish(UUID.randomUUID(), UUID.randomUUID(), alice, marker, 1);
        await().atMost(Duration.ofSeconds(30)).until(() -> balance(marker) == 1); // everything before it is processed

        assertThat(balance(bob)).isEqualTo(1_000);
        assertThat(count("duplicate") - dupesBefore).isEqualTo(2);
        assertThat(db.sql("select count(*) from activity where transfer_id = ?").param(transfer)
                .query(Long.class).single()).isEqualTo(2);
    }
}
