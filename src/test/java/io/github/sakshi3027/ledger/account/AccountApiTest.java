package io.github.sakshi3027.ledger.account;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.jayway.jsonpath.JsonPath;

import io.github.sakshi3027.ledger.TestDatabase;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestDatabase.class)
class AccountApiTest {

    @Autowired
    MockMvc http;

    @Test
    void openThenRead() throws Exception {
        var body = http.perform(post("/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"alice\",\"currency\":\"USD\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", startsWith("/accounts/")))
                .andExpect(jsonPath("$.balance").value(0))
                .andExpect(jsonPath("$.type").value("CUSTOMER"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.id");

        http.perform(get("/accounts/" + id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("alice"))
                .andExpect(jsonPath("$.currency").value("USD"));
    }

    @Test
    void systemAccount() throws Exception {
        http.perform(post("/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"bank settlement\",\"currency\":\"USD\",\"type\":\"SYSTEM\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("SYSTEM"));
    }

    @Test
    void shardedAccount() throws Exception {
        http.perform(post("/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"busy shop\",\"currency\":\"USD\",\"shards\":16}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.shards").value(16));
        http.perform(post("/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"too many\",\"currency\":\"USD\",\"shards\":100}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void badRequestsGetProblemJson() throws Exception {
        http.perform(post("/accounts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"currency\":\"dollars\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Content-Type", "application/problem+json"));
    }

    @Test
    void unknownAccountIs404() throws Exception {
        http.perform(get("/accounts/" + UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail", startsWith("account ")));
    }
}
