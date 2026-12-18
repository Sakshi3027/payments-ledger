package io.github.sakshi3027.ledger.transfer;

import java.time.Instant;
import java.util.UUID;

/** one line on an account's statement. negative amount = money out */
public record Entry(long id, UUID transferId, UUID accountId, long amount, Instant createdAt) {
}
