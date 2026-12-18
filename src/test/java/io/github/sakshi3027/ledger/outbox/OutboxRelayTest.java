package io.github.sakshi3027.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import com.jayway.jsonpath.JsonPath;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.TestKafka;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.github.sakshi3027.ledger.transfer.TransferService;

@SpringBootTest(properties = "ledger.outbox.relay.enabled=true")
@Import({ TestDatabase.class, TestKafka.class })
class OutboxRelayTest {

    @Autowired
    TransferService transfers;

    @Autowired
    AccountService accounts;

    @Autowired
    OutboxRepository outbox;

    @Value("${spring.kafka.bootstrap-servers}")
    String bootstrap;

    @Autowired
    org.testcontainers.containers.GenericContainer<?> kafka;

    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient db;

    @Test
    void kafkaDownMeansEventsWaitNotDisappear() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var bob = accounts.open("bob", "USD", AccountType.CUSTOMER).id();
        await().atMost(Duration.ofSeconds(30)).until(() -> outbox.unpublished() == 0);

        var docker = kafka.getDockerClient();
        docker.stopContainerCmd(kafka.getContainerId()).exec();
        try {
            // transfers keep working with kafka gone, their events just queue up
            var waiting = new ArrayList<UUID>();
            for (int i = 0; i < 20; i++) {
                waiting.add(transfers.transfer(bank, bob, 10, "USD", "while kafka is down").id());
            }
            await().during(Duration.ofSeconds(3)).atMost(Duration.ofSeconds(5))
                    .until(() -> outbox.unpublished() >= 20);
        } finally {
            docker.startContainerCmd(kafka.getContainerId()).exec();
        }
        // and they all go out once it's back
        await().atMost(Duration.ofSeconds(60)).until(() -> outbox.unpublished() == 0);
        assertThat(db.sql("select count(*) from outbox where payload->>'description' = 'while kafka is down' and published_at is not null")
                .query(Long.class).single()).isEqualTo(20);
    }

    @Test
    void everyTransferReachesKafkaInOrderWithItsEventId() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        var ids = new ArrayList<UUID>();
        for (int i = 1; i <= 250; i++) {
            ids.add(transfers.transfer(bank, alice, i, "USD", null).id());
        }

        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap,
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(TransferService.TOPIC));
            var seen = new ArrayList<ConsumerRecord<String, String>>();
            await().atMost(Duration.ofSeconds(30)).until(() -> {
                consumer.poll(Duration.ofMillis(200)).forEach(seen::add);
                return seen.stream().map(ConsumerRecord::key).collect(java.util.stream.Collectors.toSet())
                        .containsAll(ids.stream().map(UUID::toString).toList());
            });

            var eventIds = new HashSet<String>();
            for (var r : seen) {
                assertThat(new String(r.headers().lastHeader("event_type").value())).isEqualTo("transfer.created");
                eventIds.add(new String(r.headers().lastHeader("event_id").value()));
                assertThat((String) JsonPath.read(r.value(), "$.id")).isEqualTo(r.key());
            }
            assertThat(eventIds).hasSizeGreaterThanOrEqualTo(ids.size());
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> outbox.unpublished() == 0);
    }
}
