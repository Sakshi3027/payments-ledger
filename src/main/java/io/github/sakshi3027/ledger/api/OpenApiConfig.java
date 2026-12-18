package io.github.sakshi3027.ledger.api;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

/** /v3/api-docs for the spec, /swagger-ui.html to click around */
@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI ledgerApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("payments-ledger")
                        .version("0.1.0")
                        .description("""
                                A double-entry ledger. Amounts are integers in minor units (1050 USD is $10.50).
                                Every request needs `Authorization: Bearer <api key>`, every write needs an
                                `Idempotency-Key` header, and a retry with the same key gets the first response back.
                                422 means the request was valid but can't happen (not enough money, wrong currency),
                                and retrying won't change that. /admin endpoints take the admin token instead.""")
                        .license(new License().name("MIT")))
                .components(new Components().addSecuritySchemes("apiKey",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")
                                .description("a tenant api key (lk_...), or the admin token for /admin")))
                .addSecurityItem(new SecurityRequirement().addList("apiKey"));
    }
}
