package io.github.sakshi3027.ledger.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import io.github.sakshi3027.ledger.TestDatabase;
import io.github.sakshi3027.ledger.tenant.ApiKeyFilter;

@SpringBootTest
@Import(TestDatabase.class)
class OpenApiTest {

    @Autowired
    WebApplicationContext ctx;

    @Autowired
    ApiKeyFilter filter;

    @Test
    void theSpecIsPublicAndDescribesTheApi() throws Exception {
        MockMvc http = MockMvcBuilders.webAppContextSetup(ctx).addFilters(filter).build(); // no api key
        http.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("payments-ledger"))
                .andExpect(jsonPath("$.paths['/transfers'].post").exists())
                .andExpect(jsonPath("$.paths['/transfers/{id}/refunds'].post").exists())
                .andExpect(jsonPath("$.paths['/holds/{id}/capture'].post").exists())
                .andExpect(jsonPath("$.paths['/accounts/{id}/statements/{month}'].get").exists())
                .andExpect(jsonPath("$.paths['/transfers'].post.parameters[?(@.name == 'Idempotency-Key')].required").value(true))
                .andExpect(jsonPath("$.components.securitySchemes.apiKey.scheme").value("bearer"));
        http.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }
}
