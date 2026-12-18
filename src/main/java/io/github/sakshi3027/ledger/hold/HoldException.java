package io.github.sakshi3027.ledger.hold;

/** a hold operation that can't happen as asked. maps to 422 */
public class HoldException extends RuntimeException {

    public enum Reason { NOT_PENDING, EXPIRED, CAPTURE_TOO_LARGE }

    private final Reason reason;

    public HoldException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
