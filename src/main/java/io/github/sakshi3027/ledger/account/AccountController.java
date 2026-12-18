package io.github.sakshi3027.ledger.account;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Accounts", description = "Open accounts and read balances")
@RequestMapping("/accounts")
public class AccountController {

    private final AccountService service;

    public AccountController(AccountService service) {
        this.service = service;
    }

    public record OpenAccount(
            @NotBlank @Size(max = 200) String name,
            @NotNull @Pattern(regexp = "[A-Z]{3}", message = "must be an ISO 4217 code like USD") String currency,
            AccountType type,
            // for accounts that take a lot of concurrent payments, see V12__balance_shards.sql
            @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(64) Integer shards) {
    }

    /** balance in minor units: {"balance": 1050, "currency": "USD"} is $10.50 */
    public record AccountView(UUID id, String name, String currency, AccountType type, long balance, long held,
            long available, int shards, Instant createdAt) {
        static AccountView of(Account a) {
            return new AccountView(a.id(), a.name(), a.currency(),
                    a.allowNegative() ? AccountType.SYSTEM : AccountType.CUSTOMER, a.balance(), a.held(),
                    a.available(), a.shards(), a.createdAt());
        }
    }

    @PostMapping
    ResponseEntity<AccountView> open(@Valid @RequestBody OpenAccount req) {
        var a = service.open(req.name(), req.currency(), req.type() == null ? AccountType.CUSTOMER : req.type(),
                req.shards() == null ? 0 : req.shards());
        return ResponseEntity.created(URI.create("/accounts/" + a.id())).body(AccountView.of(a));
    }

    @GetMapping("/{id}")
    AccountView get(@PathVariable UUID id) {
        return AccountView.of(service.get(id));
    }
}
