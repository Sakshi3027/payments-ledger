package io.github.sakshi3027.ledger.hold;

import java.time.Instant;
import java.util.UUID;

public record Hold(UUID id, UUID accountId, UUID beneficiaryId, long amount, String currency, Status status,
        Long capturedAmount, UUID transferId, Instant expiresAt, Instant createdAt, Instant closedAt,
        @com.fasterxml.jackson.annotation.JsonIgnore UUID tenantId) {

    public enum Status { PENDING, CAPTURED, VOIDED, EXPIRED }
}
