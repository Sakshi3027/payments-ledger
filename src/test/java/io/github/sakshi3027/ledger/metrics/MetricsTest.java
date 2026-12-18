package io.github.sakshi3027.ledger.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;

@SpringBootTest(properties = "ledger.test.database=metrics")
@AutoConfigureMockMvc
@AutoConfigureObservability
@Import(TestDatabase.class)
class MetricsTest {

    @Autowired
    MockMvc http;

    @Autowired
    AccountService accounts;

    @Test
    void prometheusSeesTheLedger() throws Exception {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        var alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        var key = UUID.randomUUID().toString();
        var body = """
                {"from":"%s","to":"%s","amount":1234,"currency":"USD"}""".formatted(bank, alice);
        for (int i = 0; i < 2; i++) { // second one is a replay
            http.perform(post("/transfers").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body));
        }
        http.perform(post("/transfers").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"from":"%s","to":"%s","amount":99999,"currency":"USD"}""".formatted(alice, bank)));

        var text = http.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();
        assertThat(text)
                .contains("ledger_transfers_total{outcome=\"ok\"} 1.0")
                .contains("ledger_transfers_total{outcome=\"insufficient_funds\"} 1.0")
                .contains("ledger_money_moved_minor_units_total{currency=\"USD\"} 1234.0")
                .contains("ledger_idempotent_replays_total 1.0")
                .contains("ledger_outbox_unpublished")
                .contains("ledger_outbox_oldest_unpublished_seconds")
                .contains("ledger_holds_pending 0.0")
                .contains("http_server_requests_seconds_bucket");
    }
}
