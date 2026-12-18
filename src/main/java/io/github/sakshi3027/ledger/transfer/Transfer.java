package io.github.sakshi3027.ledger.transfer;

import java.time.Instant;
import java.util.UUID;

/**
 * amount in minor units, always positive. money moves from debitAccount to
 * creditAccount. refundOf is set on a refund, refunded is how much of this
 * transfer has been refunded so far. legs > 1 means a split payment: amount
 * is the total the payer paid, creditAccount the first payee, the entries
 * have the rest.
 */
public record Transfer(UUID id, UUID debitAccount, UUID creditAccount, long amount, String currency,
        String description, Instant createdAt, UUID refundOf, long refunded, int legs,
        @com.fasterxml.jackson.annotation.JsonIgnore UUID tenantId) {
}
