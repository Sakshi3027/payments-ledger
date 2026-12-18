package io.github.sakshi3027.ledger.hold;

import java.time.Duration;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.sakshi3027.ledger.idempotency.Idempotent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** every write takes an Idempotency-Key, same as transfers */
@RestController
@io.swagger.v3.oas.annotations.tags.Tag(name = "Holds", description = "Authorize now, capture or void later")
@RequestMapping("/holds")
public class HoldController {

    private final HoldService holds;
    private final Idempotent idempotent;

    public HoldController(HoldService holds, Idempotent idempotent) {
        this.holds = holds;
        this.idempotent = idempotent;
    }

    /** expiresInSeconds defaults to 7 days, the usual card authorization window */
    public record NewHold(
            @NotNull UUID account,
            @NotNull UUID beneficiary,
            @Positive long amount,
            @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
            @Min(60) @Max(30 * 24 * 3600) Long expiresInSeconds) {
    }

    /** amount null or missing captures the whole hold */
    public record Capture(@Positive Long amount) {
    }

    @PostMapping
    ResponseEntity<String> place(@RequestHeader("Idempotency-Key") @Size(min = 1, max = 255) String key,
            @Valid @RequestBody NewHold req) {
        return idempotent.run(key, "POST /holds", req, () -> {
            var ttl = Duration.ofSeconds(req.expiresInSeconds() == null ? 7 * 24 * 3600 : req.expiresInSeconds());
            var h = holds.place(req.account(), req.beneficiary(), req.amount(), req.currency(), ttl);
            return new Idempotent.Result(201, h, "/holds/" + h.id());
        });
    }

    @PostMapping("/{id}/capture")
    ResponseEntity<String> capture(@RequestHeader("Idempotency-Key") @Size(min = 1, max = 255) String key,
            @PathVariable UUID id, @Valid @RequestBody(required = false) Capture req) {
        var body = req == null ? new Capture(null) : req;
        return idempotent.run(key, "POST /holds/" + id + "/capture", body,
                () -> new Idempotent.Result(200, holds.capture(id, body.amount()), null));
    }

    @PostMapping("/{id}/void")
    ResponseEntity<String> voidHold(@RequestHeader("Idempotency-Key") @Size(min = 1, max = 255) String key,
            @PathVariable UUID id) {
        return idempotent.run(key, "POST /holds/" + id + "/void", "",
                () -> new Idempotent.Result(200, holds.voidHold(id), null));
    }

    @GetMapping("/{id}")
    Hold get(@PathVariable UUID id) {
        return holds.get(id);
    }
}
