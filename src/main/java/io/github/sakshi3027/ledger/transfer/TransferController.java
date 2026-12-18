package io.github.sakshi3027.ledger.transfer;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.sakshi3027.ledger.account.AccountService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@RestController
public class TransferController {

    private final TransferService transfers;
    private final TransferRepository repo;
    private final AccountService accounts;

    public TransferController(TransferService transfers, TransferRepository repo, AccountService accounts) {
        this.transfers = transfers;
        this.repo = repo;
        this.accounts = accounts;
    }

    /** amount in minor units: {"amount": 1050, "currency": "USD"} moves $10.50 */
    public record NewTransfer(
            @NotNull UUID from,
            @NotNull UUID to,
            @Positive long amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @Size(max = 500) String description) {
    }

    @PostMapping("/transfers")
    ResponseEntity<Transfer> create(@Valid @RequestBody NewTransfer req) {
        var t = transfers.transfer(req.from(), req.to(), req.amount(), req.currency(), req.description());
        return ResponseEntity.created(URI.create("/transfers/" + t.id())).body(t);
    }

    @GetMapping("/transfers/{id}")
    Transfer get(@PathVariable UUID id) {
        return transfers.get(id);
    }

    /** next = pass as ?before= to get the page after this one, null on the last page */
    public record Statement(UUID account, long balance, String currency, List<Entry> entries, Long next) {
    }

    @GetMapping("/accounts/{id}/entries")
    Statement statement(@PathVariable UUID id,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
        var account = accounts.get(id);
        var page = repo.entries(id, before, limit);
        Long next = page.size() == limit ? page.get(page.size() - 1).id() : null;
        return new Statement(id, account.balance(), account.currency(), page, next);
    }
}
