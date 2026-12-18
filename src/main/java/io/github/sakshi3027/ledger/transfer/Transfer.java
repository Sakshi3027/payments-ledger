package io.github.sakshi3027.ledger.transfer;

import java.time.Instant;
import java.util.UUID;

/** amount in minor units, always positive. money moves from debitAccount to creditAccount */
public record Transfer(UUID id, UUID debitAccount, UUID creditAccount, long amount, String currency,
        String description, Instant createdAt) {
}
