package io.github.sakshi3027.ledger.transfer;

/** an account changed between reading it and writing it. the caller rolls back and tries again */
public class OptimisticConflictException extends RuntimeException {
    public OptimisticConflictException(String message) {
        super(message, null, false, false); // thrown a lot under contention, skip the stack trace
    }
}
