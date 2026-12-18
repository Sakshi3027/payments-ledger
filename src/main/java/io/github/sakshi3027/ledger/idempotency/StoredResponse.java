package io.github.sakshi3027.ledger.idempotency;

/** what we answered the first time, replayed byte for byte on a retry */
public record StoredResponse(int status, String body, String location, boolean replayed) {

    public static StoredResponse of(int status, String body, String location) {
        return new StoredResponse(status, body, location, false);
    }
}
