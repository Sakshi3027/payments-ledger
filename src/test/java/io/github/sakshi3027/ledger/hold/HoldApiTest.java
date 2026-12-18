package io.github.sakshi3027.ledger.hold;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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

import com.jayway.jsonpath.JsonPath;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.account.AccountType;
import io.github.sakshi3027.ledger.transfer.TransferService;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase.class)
class HoldApiTest {

    @Autowired
    MockMvc http;

    @Autowired
    AccountService accounts;

    @Autowired
    TransferService transfers;

    UUID alice, shop;

    @BeforeEach
    void setUp() {
        var bank = accounts.open("bank", "USD", AccountType.SYSTEM).id();
        alice = accounts.open("alice", "USD", AccountType.CUSTOMER).id();
        shop = accounts.open("shop", "USD", AccountType.CUSTOMER).id();
        transfers.transfer(bank, alice, 10_000, "USD", null);
    }

    String key() {
        return UUID.randomUUID().toString();
    }

    String placeHold(long amount) throws Exception {
        var body = http.perform(post("/holds").header("Idempotency-Key", key()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"account":"%s","beneficiary":"%s","amount":%d,"currency":"USD"}
                                """.formatted(alice, shop, amount)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    @Test
    void authorizeThenCaptureLess() throws Exception {
        var id = placeHold(6_000);
        http.perform(get("/accounts/" + alice)).andExpect(jsonPath("$.available").value(4000))
                .andExpect(jsonPath("$.held").value(6000));

        var k = key();
        http.perform(post("/holds/" + id + "/capture").header("Idempotency-Key", k)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":5400}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.capturedAmount").value(5400));
        // the capture request times out and the client retries it
        http.perform(post("/holds/" + id + "/capture").header("Idempotency-Key", k)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":5400}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"));

        http.perform(get("/accounts/" + alice)).andExpect(jsonPath("$.balance").value(4600))
                .andExpect(jsonPath("$.held").value(0));
        http.perform(get("/accounts/" + shop)).andExpect(jsonPath("$.balance").value(5400));
    }

    @Test
    void captureWithNoBodyTakesItAll() throws Exception {
        var id = placeHold(1_000);
        http.perform(post("/holds/" + id + "/capture").header("Idempotency-Key", key()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.capturedAmount").value(1000));
    }

    @Test
    void voidThenCaptureIsRefused() throws Exception {
        var id = placeHold(1_000);
        http.perform(post("/holds/" + id + "/void").header("Idempotency-Key", key()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("VOIDED"));
        http.perform(post("/holds/" + id + "/capture").header("Idempotency-Key", key()))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.reason").value("NOT_PENDING"));
    }

    @Test
    void sameKeyOnADifferentEndpointIsRefused() throws Exception {
        var id = placeHold(1_000);
        var k = key();
        http.perform(post("/holds/" + id + "/void").header("Idempotency-Key", k)).andExpect(status().isOk());
        http.perform(post("/holds/" + id + "/capture").header("Idempotency-Key", k))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("idempotency key reused"));
    }
}
