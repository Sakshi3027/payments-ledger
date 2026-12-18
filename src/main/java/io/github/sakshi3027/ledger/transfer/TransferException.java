package io.github.sakshi3027.ledger.transfer;

/** a transfer that can never succeed as asked. maps to 422 */
public class TransferException extends RuntimeException {

    public enum Reason { INSUFFICIENT_FUNDS, CURRENCY_MISMATCH, SAME_ACCOUNT }

    private final Reason reason;

    public TransferException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
