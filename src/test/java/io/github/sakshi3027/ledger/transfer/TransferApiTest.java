package io.github.sakshi3027.ledger.transfer;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase.class)
class TransferApiTest {

    @Autowired
    MockMvc http;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    UUID alice, bob;

    @BeforeEach
    void setUp() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        bob = accounts.open("bob", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 5_000, "USD", "deposit");
    }

    ResultActions send(UUID from, UUID to, long amount) throws Exception {
        return send(UUID.randomUUID().toString(), from, to, amount);
    }

    ResultActions send(String key, UUID from, UUID to, long amount) throws Exception {
        return http.perform(post("/transfers").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("""
                {"from":"%s","to":"%s","amount":%d,"currency":"USD","description":"lunch"}
                """.formatted(from, to, amount)));
    }

    @Test
    void transferThenStatement() throws Exception {
        send(alice, bob, 1_250).andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(1250));

        http.perform(get("/accounts/" + alice + "/entries"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(3750))
                .andExpect(jsonPath("$.entries[0].amount").value(-1250))
                .andExpect(jsonPath("$.entries[1].amount").value(5000))
                .andExpect(jsonPath("$.next").doesNotExist());
    }

    @Test
    void statementPages() throws Exception {
        for (int i = 0; i < 3; i++) {
            send(alice, bob, 100).andExpect(status().isCreated());
        }
        var first = http.perform(get("/accounts/" + alice + "/entries?limit=2"))
                .andExpect(jsonPath("$.entries.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        Number next = com.jayway.jsonpath.JsonPath.read(first, "$.next");
        http.perform(get("/accounts/" + alice + "/entries?limit=2&before=" + next))
                .andExpect(jsonPath("$.entries.length()").value(2))
                .andExpect(jsonPath("$.entries[1].amount").value(5000));
    }

    @Test
    void notEnoughMoneyIs422() throws Exception {
        send(alice, bob, 5_001).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_FUNDS"));
    }

    @Test
    void retryWithTheSameKeyDoesntMoveMoneyTwice() throws Exception {
        var key = UUID.randomUUID().toString();
        var first = send(key, alice, bob, 1_000).andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false"))
                .andReturn().getResponse();
        send(key, alice, bob, 1_000).andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(header().string("Location", first.getHeader("Location")))
                .andExpect(content().string(first.getContentAsString()));
        http.perform(get("/accounts/" + alice + "/entries")).andExpect(jsonPath("$.balance").value(4000));
    }

    @Test
    void aRefusalIsReplayedToo() throws Exception {
        var key = UUID.randomUUID().toString();
        send(key, alice, bob, 9_999).andExpect(status().isUnprocessableEntity());
        // money arrives in between, but the retry is still the same request
        transfers.transfer(accounts.open("bank2", "USD", AccountType.SYSTEM).id(), alice, 10_000, "USD", null);
        send(key, alice, bob, 9_999).andExpect(status().isUnprocessableEntity())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(header().string("Content-Type", "application/problem+json"));
    }

    @Test
    void sameKeyDifferentAmountIsRefused() throws Exception {
        var key = UUID.randomUUID().toString();
        send(key, alice, bob, 100).andExpect(status().isCreated());
        send(key, alice, bob, 200).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("idempotency key reused"));
    }

    @Test
    void refundOverTheApi() throws Exception {
        var paid = send(alice, bob, 2_000).andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(paid, "$.id");
        var key = UUID.randomUUID().toString();
        for (int i = 0; i < 2; i++) { // second one is a retry
            http.perform(post("/transfers/" + id + "/refunds").header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":750,\"reason\":\"late delivery\"}"))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.refundOf").value(id));
        }
        http.perform(get("/transfers/" + id)).andExpect(jsonPath("$.refunded").value(750));
        http.perform(get("/transfers/" + id + "/refunds")).andExpect(jsonPath("$.length()").value(1));
        http.perform(post("/transfers/" + id + "/refunds").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":5000}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.reason").value("REFUND_TOO_LARGE"));
    }

    @Test
    void transferWithAFeeAndASplitPayment() throws Exception {
        var fees = accounts.open("fees", "USD", AccountType.SYSTEM).id();
        var carol = accounts.open("carol", "USD", AccountType.CUSTOMER).id();
        http.perform(post("/transfers").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"from":"%s","to":"%s","amount":1000,"currency":"USD","fee":{"account":"%s","amount":30}}
                                """.formatted(alice, bob, fees)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.legs").value(2));
        http.perform(get("/accounts/" + bob)).andExpect(jsonPath("$.balance").value(970));

        var paid = http.perform(post("/payments").header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"from":"%s","currency":"USD","legs":[{"to":"%s","amount":600},{"to":"%s","amount":300},{"to":"%s","amount":100}]}
                                """.formatted(alice, bob, carol, fees)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(1000))
                .andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(paid, "$.id");
        http.perform(get("/transfers/" + id + "/entries")).andExpect(jsonPath("$.length()").value(4));
        http.perform(get("/accounts/" + alice)).andExpect(jsonPath("$.balance").value(3000));
    }

    @Test
    void keyIsRequired() throws Exception {
        http.perform(post("/transfers").contentType(MediaType.APPLICATION_JSON).content("""
                {"from":"%s","to":"%s","amount":1,"currency":"USD"}
                """.formatted(alice, bob))).andExpect(status().isBadRequest());
    }

    @Test
    void negativeAmountIs400() throws Exception {
        send(alice, bob, -5).andExpect(status().isBadRequest());
    }
}
