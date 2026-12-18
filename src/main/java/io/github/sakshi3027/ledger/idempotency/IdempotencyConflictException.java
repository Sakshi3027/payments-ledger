package io.github.sakshi3027.ledger.idempotency;

public class IdempotencyConflictException extends RuntimeException {
    public IdempotencyConflictException(String key) {
        super("idempotency key " + key + " was already used for a different request");
    }
}
