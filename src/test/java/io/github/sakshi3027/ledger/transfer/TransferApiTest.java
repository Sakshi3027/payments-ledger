package io.github.sakshi3027.ledger.transfer;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
        return http.perform(post("/transfers").contentType(MediaType.APPLICATION_JSON).content("""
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
    void negativeAmountIs400() throws Exception {
        send(alice, bob, -5).andExpect(status().isBadRequest());
    }
}
