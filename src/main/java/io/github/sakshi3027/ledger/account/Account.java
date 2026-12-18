package io.github.sakshi3027.ledger.account;

import java.time.Instant;
import java.util.UUID;

/**
 * balance is in minor units of currency, e.g. 1050 USD is $10.50. held is
 * the part of it reserved by open holds, available() is what can be spent.
 * shards > 0 means incoming money is spread over that many balance rows.
 */
public record Account(UUID id, String name, String currency, boolean allowNegative, long balance, long held,
        Instant createdAt, UUID tenantId, int shards, long version) {

    public long available() {
        return balance - held;
    }
}
