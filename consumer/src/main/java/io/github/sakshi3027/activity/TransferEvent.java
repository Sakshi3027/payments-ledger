package io.github.sakshi3027.activity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** the part of the ledger's transfer.created event this service uses */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TransferEvent(UUID id, String currency, String description, Instant createdAt, List<Line> entries) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Line(UUID accountId, long amount) {
    }
}
