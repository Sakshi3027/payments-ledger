package io.github.sakshi3027.ledger;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcBuilderCustomizer;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.containers.PostgreSQLContainer;

import io.github.sakshi3027.ledger.idempotency.IdempotencyService;
import io.github.sakshi3027.ledger.tenant.Tenant;

// a real postgres for every test run. the ledger leans on postgres locking
// and constraints, an in-memory database would test something else.
@TestConfiguration(proxyBeanMethods = false)
public class TestDatabase {

    /** an api key for the default tenant, which is also who services act as when called directly in tests */
    public static final String API_KEY = "lk_test_key_for_the_default_tenant";
    public static final String ADMIN_TOKEN = "test-admin-token";

    @Bean
    @ServiceConnection
    PostgreSQLContainer<?> postgres() {
        return new PostgreSQLContainer<>("postgres:16-alpine");
    }

    @Bean
    ApplicationRunner testApiKey(JdbcClient db) {
        return args -> db.sql("""
                insert into api_keys (id, tenant_id, key_hash, prefix)
                values (gen_random_uuid(), ?, ?, 'lk_test')
                on conflict (key_hash) do nothing
                """).params(Tenant.DEFAULT, IdempotencyService.hash(API_KEY)).update();
    }

    /** mockmvc requests carry the test key unless a test sets its own */
    @Bean
    MockMvcBuilderCustomizer sendApiKey() {
        return builder -> builder.defaultRequest(get("/").header("Authorization", "Bearer " + API_KEY));
    }
}
