package io.github.sakshi3027.ledger.idempotency;

import java.net.URI;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.sakshi3027.ledger.api.ErrorHandler;
import io.github.sakshi3027.ledger.metrics.LedgerMetrics;

/**
 * wraps a write endpoint in an idempotency key. the key's hash covers the
 * route and the body, so the same key on a different endpoint or with a
 * different body is refused instead of replaying the wrong thing.
 */
@Component
public class Idempotent {

    /** what a write returns the first time */
    public record Result(int status, Object body, String location) {
    }

    private final IdempotencyService idempotency;
    private final ObjectMapper json;
    private final LedgerMetrics metrics;

    public Idempotent(IdempotencyService idempotency, ObjectMapper json, LedgerMetrics metrics) {
        this.idempotency = idempotency;
        this.json = json;
        this.metrics = metrics;
    }

    public ResponseEntity<String> run(String key, String route, Object request, Supplier<Result> work) {
        var hash = IdempotencyService.hash(route + "\n" + write(request));
        Function<RuntimeException, StoredResponse> finalError = e -> {
            var problem = ErrorHandler.finalProblem(e);
            return problem == null ? null : StoredResponse.of(problem.getStatus(), write(problem), null);
        };
        var result = idempotency.execute(key, hash, () -> {
            var r = work.get();
            return StoredResponse.of(r.status(), write(r.body()), r.location());
        }, finalError);

        if (result.replayed()) {
            metrics.idempotentReplay();
        }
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
}
