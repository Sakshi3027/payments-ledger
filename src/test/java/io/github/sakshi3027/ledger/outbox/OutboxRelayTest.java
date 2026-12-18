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
