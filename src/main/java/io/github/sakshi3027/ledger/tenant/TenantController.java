package io.github.sakshi3027.ledger.tenant;

import java.net.URI;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** behind the admin token, see ApiKeyFilter */
@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Admin", description = "Tenants and api keys, needs the admin token")
@RequestMapping("/admin")
public class TenantController {

    private final TenantService tenants;

    public TenantController(TenantService tenants) {
        this.tenants = tenants;
    }

    public record NewTenant(@NotBlank @Size(max = 200) String name) {
    }

    /** returns the first api key. it's never shown again, only its hash is kept */
    @PostMapping("/tenants")
    ResponseEntity<TenantService.NewKey> create(@Valid @RequestBody NewTenant req) {
        var k = tenants.create(req.name());
        return ResponseEntity.created(URI.create("/admin/tenants/" + k.tenantId())).body(k);
    }

    /** a second key, so a client can rotate without downtime */
    @PostMapping("/tenants/{id}/keys")
    ResponseEntity<TenantService.NewKey> newKey(@PathVariable UUID id) {
        return ResponseEntity.status(201).body(tenants.newKey(id));
    }

    @DeleteMapping("/keys/{keyId}")
    ResponseEntity<Void> revoke(@PathVariable UUID keyId) {
        tenants.revoke(keyId);
        return ResponseEntity.noContent().build();
    }
}
