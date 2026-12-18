package io.github.sakshi3027.ledger.transfer;

import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.sakshi3027.ledger.account.AccountService;
import io.github.sakshi3027.ledger.idempotency.Idempotent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Transfers", description = "Move money, split payments, refunds and statements")
public class TransferController {

    private final TransferService transfers;
    private final TransferRepository repo;
    private final AccountService accounts;
    private final Idempotent idempotent;

    public TransferController(TransferService transfers, TransferRepository repo, AccountService accounts,
            Idempotent idempotent) {
        this.transfers = transfers;
        this.repo = repo;
        this.accounts = accounts;
        this.idempotent = idempotent;
    }

    /**
     * amount in minor units: {"amount": 1050, "currency": "USD"} moves $10.50.
     * with a fee, fee.amount of it goes to fee.account and the rest to "to"
     */
    public record NewTransfer(
            @NotNull UUID from,
            @NotNull UUID to,
            @Positive long amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @Size(max = 500) String description,
            @Valid Fee fee) {
    }

    public record Fee(@NotNull UUID account, @Positive long amount) {
    }

    /** one payer, up to 10 payees, all in one transaction */
    public record NewPayment(
            @NotNull UUID from,
            @NotNull @Size(min = 1, max = 10) java.util.List<@Valid PayLeg> legs,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @Size(max = 500) String description) {
    }

    public record PayLeg(@NotNull UUID to, @Positive long amount) {
    }

    /**
     * the Idempotency-Key header is required: a client that times out and
     * retries with the same key gets the first answer back instead of a
     * second transfer. keys are kept for 24 hours.
     */
    @PostMapping("/transfers")
    ResponseEntity<String> create(
            @RequestHeader("Idempotency-Key") @Size(min = 1, max = 255) String key,
            @Valid @RequestBody NewTransfer req) {
        return idempotent.run(key, "POST /transfers", req, () -> {
            var t = req.fee() == null
                    ? transfers.transfer(req.from(), req.to(), req.amount(), req.currency(), req.description())
                    : transfers.transferWithFee(req.from(), req.to(), req.amount(), req.fee().account(),
                            req.fee().amount(), req.currency(), req.description());
            return new Idempotent.Result(201, t, "/transfers/" + t.id());
        });
    }

    @PostMapping("/payments")
    ResponseEntity<String> pay(@RequestHeader("Idempotency-Key") @Size(min = 1, max = 255) String key,
            @Valid @RequestBody NewPayment req) {
        return idempotent.run(key, "POST /payments", req, () -> {
            var legs = req.legs().stream().map(l -> new Leg(l.to(), l.amount())).toList();
            var t = transfers.pay(req.from(), legs, req.currency(), req.description());
            return new Idempotent.Result(201, t, "/transfers/" + t.id());
        });
    }

    @GetMapping("/transfers/{id}/entries")
    List<Entry> entries(@PathVariable UUID id) {
        transfers.get(id);
        return repo.entriesOf(id);
    }

    @GetMapping("/transfers/{id}")
    Transfer get(@PathVariable UUID id) {
        return transfers.get(id);
    }

    /** amount null or missing refunds whatever hasn't been refunded yet */
    public record NewRefund(@Positive Long amount, @Size(max = 500) String reason) {
    }

    @PostMapping("/transfers/{id}/refunds")
    ResponseEntity<String> refund(@RequestHeader("Idempotency-Key") @Size(min = 1, max = 255) String key,
            @PathVariable UUID id, @Valid @RequestBody(required = false) NewRefund req) {
        var body = req == null ? new NewRefund(null, null) : req;
        return idempotent.run(key, "POST /transfers/" + id + "/refunds", body, () -> {
            var r = transfers.refund(id, body.amount(), body.reason());
            return new Idempotent.Result(201, r, "/transfers/" + r.id());
        });
    }

    @GetMapping("/transfers/{id}/refunds")
    List<Transfer> refunds(@PathVariable UUID id) {
        return transfers.refunds(id);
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
