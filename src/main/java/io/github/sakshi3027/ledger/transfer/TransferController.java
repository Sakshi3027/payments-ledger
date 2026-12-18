package io.github.sakshi3027.ledger.transfer;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.api.ErrorHandler;
import io.github.sakshi3027.ledger.idempotency.IdempotencyService;
import io.github.sakshi3027.ledger.idempotency.StoredResponse;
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
    private final IdempotencyService idempotency;
    private final ObjectMapper json;

    public TransferController(TransferService transfers, TransferRepository repo, AccountService accounts,
            IdempotencyService idempotency, ObjectMapper json) {
        this.transfers = transfers;
        this.repo = repo;
        this.accounts = accounts;
        this.idempotency = idempotency;
        this.json = json;
    }

    /** amount in minor units: {"amount": 1050, "currency": "USD"} moves $10.50 */
    public record NewTransfer(
            @NotNull UUID from,
            @NotNull UUID to,
            @Positive long amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @Size(max = 500) String description) {
    }

    /**
     * the Idempotency-Key header is required: a client that times out and
     * retries with the same key gets the first answer back instead of a
     * second transfer. keys are kept for 24 hours.
     */
    @PostMapping("/transfers")
    ResponseEntity<String> create(
            @RequestHeader("Idempotency-Key") @Size(min = 1, max = 255) String key,
            @Valid @RequestBody NewTransfer req) throws JsonProcessingException {
        var hash = IdempotencyService.hash(json.writeValueAsString(req));
        var result = idempotency.execute(key, hash, () -> {
            var t = transfers.transfer(req.from(), req.to(), req.amount(), req.currency(), req.description());
            return StoredResponse.of(201, write(t), "/transfers/" + t.id());
        }, e -> {
            var problem = ErrorHandler.finalProblem(e);
            return problem == null ? null : StoredResponse.of(problem.getStatus(), write(problem), null);
        });

        var response = ResponseEntity.status(result.status())
                .contentType(result.status() >= 400 ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON)
                .header("Idempotent-Replayed", String.valueOf(result.replayed()));
        if (result.location() != null) {
            response.location(URI.create(result.location()));
        }
        return response.body(result.body());
    }

    private String write(Object o) {
        try {
            return json.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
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
