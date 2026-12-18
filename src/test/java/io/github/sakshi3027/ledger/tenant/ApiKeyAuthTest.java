package io.github.sakshi3027.ledger.tenant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import com.jayway.jsonpath.JsonPath;

import io.github.sakshi3027.ledger.TestDatabase;

@SpringBootTest
@Import(TestDatabase.class)
class ApiKeyAuthTest {

    @Autowired
    WebApplicationContext ctx;

    @Autowired
    ApiKeyFilter filter;

    MockMvc http; // no default key, every request says who it is

    @BeforeEach
    void setUp() {
        http = MockMvcBuilders.webAppContextSetup(ctx).addFilters(filter).build();
    }

    ResultActions as(String key, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req) throws Exception {
        return http.perform(key == null ? req : req.header("Authorization", "Bearer " + key));
    }

    String newTenant(String name) throws Exception {
        var body = as(TestDatabase.ADMIN_TOKEN, post("/admin/tenants").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.apiKey");
    }

    String openAccount(String key, String type) throws Exception {
        var body = as(key, post("/accounts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\",\"currency\":\"USD\",\"type\":\"" + type + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    @Test
    void noKeyOrAWrongKeyIs401() throws Exception {
        as(null, get("/accounts/00000000-0000-0000-0000-000000000001"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"));
        as("lk_nope", get("/accounts/00000000-0000-0000-0000-000000000001")).andExpect(status().isUnauthorized());
    }

    @Test
    void adminNeedsTheAdminTokenNotATenantKey() throws Exception {
        as(TestDatabase.API_KEY, post("/admin/reconciliation")).andExpect(status().isUnauthorized());
        as(null, post("/admin/tenants").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        as(TestDatabase.ADMIN_TOKEN, post("/admin/reconciliation")).andExpect(status().isOk());
    }

    @Test
    void eachTenantOnlySeesItsOwnAccounts() throws Exception {
        var acme = newTenant("acme");
        var globex = newTenant("globex");
        var acmeAccount = openAccount(acme, "CUSTOMER");
        as(acme, get("/accounts/" + acmeAccount)).andExpect(status().isOk());
        as(globex, get("/accounts/" + acmeAccount)).andExpect(status().isNotFound());
        as(globex, get("/accounts/" + acmeAccount + "/entries")).andExpect(status().isNotFound());
    }

    @Test
    void twoTenantsCanUseTheSameIdempotencyKey() throws Exception {
        for (var key : new String[] { newTenant("a"), newTenant("b") }) {
            var bank = openAccount(key, "SYSTEM");
            var to = openAccount(key, "CUSTOMER");
            as(key, post("/transfers").header("Idempotency-Key", "order-1").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"from\":\"%s\",\"to\":\"%s\",\"amount\":100,\"currency\":\"USD\"}".formatted(bank, to)))
                    .andExpect(status().isCreated())
                    .andExpect(header().string("Idempotent-Replayed", "false"));
        }
    }

    @Test
    void aRevokedKeyStopsWorking() throws Exception {
        var created = as(TestDatabase.ADMIN_TOKEN, post("/admin/tenants").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"rotating\"}")).andReturn().getResponse().getContentAsString();
        String tenant = JsonPath.read(created, "$.tenantId");
        String oldKey = JsonPath.read(created, "$.apiKey");
        String oldKeyId = JsonPath.read(created, "$.keyId");

        var second = as(TestDatabase.ADMIN_TOKEN, post("/admin/tenants/" + tenant + "/keys"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String newKey = JsonPath.read(second, "$.apiKey");
        var account = openAccount(oldKey, "CUSTOMER");

        as(TestDatabase.ADMIN_TOKEN, delete("/admin/keys/" + oldKeyId)).andExpect(status().isNoContent());
        as(oldKey, get("/accounts/" + account)).andExpect(status().isUnauthorized());
        as(newKey, get("/accounts/" + account)).andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(0));
    }

    @Test
    void healthAndMetricsStayOpen() throws Exception {
        as(null, get("/actuator/health")).andExpect(status().isOk());
    }
}
