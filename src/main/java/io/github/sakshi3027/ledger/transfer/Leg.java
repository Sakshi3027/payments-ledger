package io.github.sakshi3027.ledger.transfer;

import java.util.UUID;

/** one payee of a payment and what it receives, in minor units */
public record Leg(UUID to, long amount) {
}
