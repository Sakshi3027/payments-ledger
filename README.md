# payments-ledger

[![ci](https://github.com/Sakshi3027/payments-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/Sakshi3027/payments-ledger/actions/workflows/ci.yml)

**A double-entry payments ledger in Java and Spring Boot where money can't be created, lost or moved twice.** Accounts hold balances, transfers move money between them, and holds reserve money now and settle it later, like a card payment. Every write is safe to retry, every transfer's event reaches Kafka exactly when the transfer commits, and a reconciliation job proves the books balance.

It starts from the question every payments system has to answer: *the client timed out, so did the payment go through or not?* Answering it properly takes double-entry bookkeeping, row locks in a fixed order, idempotency keys that live in the same transaction as the money, and a transactional outbox. The tests then try hard to break all of it: concurrent overspends, retries racing each other, and `kill -9` on the app and the database in the middle of a load test.

![Grafana during a chaos run: the outbox backs up while Kafka is down and drains when it returns](docs/images/grafana.png)

| | |
|---|---|
| ![Chaos run output](docs/images/chaos.png) | ![Load test output](docs/images/load.png) |
| The app and Postgres killed with `kill -9` and Kafka stopped, under load. Every acknowledged transfer survived and reached Kafka. | 300 transfers a second with 10% retries, spread out and all hitting one account. |

## What it guarantees

| Situation | What happens |
|---|---|
| Fifty requests try to spend the same ten dollars at once | Exactly ten succeed. The rest get a 422 and nothing moves. |
| A client times out and retries with the same `Idempotency-Key` | It gets the original response back with `Idempotent-Replayed: true`. The money moved once. |
| The retry arrives while the first request is still running | It waits for the first one to commit, then gets its answer. No "in progress" state to get stuck in. |
| A transfer is refused, then money arrives, then the client retries | The retry is still refused. Same key, same answer, no surprise payment an hour later. |
| The same key is reused for a different request | Refused with a 422 instead of guessing which one was meant. |
| Transfers run in both directions between two accounts at once | No deadlocks. Every transaction locks accounts in the same order. |
| A card authorization is captured for less than it held | The captured amount moves and the rest is released, in one transaction. |
| Kafka is down | Transfers keep working. Their events wait in the outbox and go out once Kafka is back. |
| The app or Postgres is killed mid-transfer | The transaction either committed fully or didn't happen at all. Nothing is half written. |

The database enforces the core rules on its own, as a last line of defense against bugs in the service: a customer balance can't go negative, a transfer's entries must sum to zero or the commit fails, and entries can't be edited or deleted.

## Results

**Correctness** (56 tests against real Postgres and Kafka in Testcontainers, all in CI on every push)

| Test | Result |
|---|---|
| 50 concurrent requests spending a $10 balance in $1 transfers | 10 succeed, 40 refused, balance exactly 0 |
| 400 transfers between two accounts in both directions at once | No deadlocks, both balances where they started |
| 20 concurrent requests with the same idempotency key | The work ran once, 19 replays |
| Random workload: 600 requests from 8 threads with retries, overspends, wrong currencies and reused keys, 4 seeds | Books reconcile every time, exactly one transfer per successful key |
| Kafka stopped while transfers keep coming | All 20 queued events published once it's back |
| Capture and void racing on the same hold, 20 rounds | Exactly one wins every round |
| Test sanity: row locks removed from the transfer path | Concurrency tests fail with deadlocks |

**Chaos** (`./load/chaos.sh`, real containers)

| | |
|---|---|
| Load | 200 transfers/s for 75 seconds |
| Faults | `kill -9` the app, `kill -9` Postgres, stop Kafka |
| Transfers acknowledged with a 201 | 10,393 |
| Acknowledged but missing from the database | **0** |
| Acknowledged but never published to Kafka | **0** |
| Reconciliation afterwards | Clean across 106,087 transfers |

**Performance** (k6, everything on one 2-core VM: the app, Postgres, Kafka and k6 itself)

| Workload at 300 transfers/s | p50 | p90 | p99 | Failed |
|---|---|---|---|---|
| Spread: random customers paying each other | 3.0 ms | 8.8 ms | 31.7 ms | 0% |
| Hot: everyone pays one merchant | 3.1 ms | 27.4 ms | 97.4 ms | 0% |

- **The hot account is 3x slower at p99.** Every transfer to the merchant locks the same row, so they queue up. That's the honest cost of strict balances, and the usual fix (splitting a hot account into sub-accounts) is on the list below.
- **The ceiling on this machine is about 620 transfers/s**, still with zero failures. Past that, requests queue and latency climbs, because the app, Postgres, Kafka and the load generator are all sharing two cores.

## Architecture

```mermaid
flowchart LR
    C[Client] -->|"POST /transfers + Idempotency-Key"| API[Spring Boot API]
    subgraph tx [one Postgres transaction]
        API --> K[claim idempotency key]
        K --> L[lock both accounts, in id order]
        L --> T[transfer + 2 entries + balances]
        T --> O[outbox row]
    end
    O -.->|relay, skip locked batches| KF[(Kafka: ledger.transfers)]
    R[reconciliation job] -.->|recompute from entries| PG[(Postgres)]
    tx --- PG
```

A transfer, from request to response:

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Ledger
    participant P as Postgres
    participant K as Kafka
    C->>A: POST /transfers (Idempotency-Key: abc)
    A->>P: insert key abc (a duplicate waits here)
    A->>P: lock accounts in id order, check available funds
    A->>P: transfer, entry -amount, entry +amount, balances, outbox event
    P-->>A: commit (entries must sum to zero)
    A-->>C: 201
    Note over A,K: later, separately
    A->>P: claim unpublished events (for update skip locked)
    A->>K: publish, wait for every ack
    A->>P: mark published
```

## Key design decisions

- **Double-entry, append-only.** A transfer writes one negative and one positive entry that sum to zero, and a deferred constraint trigger checks it at commit. Entries are never updated or deleted. A mistake is fixed with a new transfer the other way, so the history stays complete.
- **Money is a `bigint` of minor units.** 1050 USD is $10.50. No floats, no rounding.
- **Cached balances, entries as the truth.** Each account row keeps a running balance so a transfer doesn't sum the whole history. The reconciliation job recomputes every balance from the entries to prove the two never drift.
- **Pessimistic locks in a fixed order.** A transfer locks both accounts with `select ... for update`, always in id order. The funds check is safe because nobody else can touch those rows until commit, and the fixed order means two opposite transfers can't deadlock.
- **Idempotency in the same transaction as the money.** The key is inserted first. A concurrent duplicate blocks on Postgres's unique index until the first commits, then reads its stored response. If the first one crashes, its key rolls back with it and the retry runs for real.
- **Refusals are remembered too.** Business errors (not enough money, unknown account) run inside a savepoint. The savepoint rolls back the half-done work, and the error response is stored under the key, so a retry can't turn a refusal into a success later.
- **Transactional outbox, at least once.** The event is written in the same transaction as the transfer, so it exists if and only if the transfer does. A relay publishes batches with `for update skip locked` and marks them only after every Kafka ack. Consumers dedupe on the `event_id` header.
- **Holds reserve, captures move.** A hold raises the account's `held` amount, and what's spendable is `balance - held`. Capture releases the hold and runs a normal transfer in one transaction, so captures get the same entries, checks and events as anything else.
- **Plain SQL.** `JdbcClient` and hand-written queries. The interesting parts of a ledger are the locks and constraints, and an ORM would hide exactly those.

## Tech stack

Java 21, Spring Boot 3.4, PostgreSQL 16, Flyway, Apache Kafka (KRaft), Micrometer + Prometheus, Grafana, Testcontainers, k6, Docker Compose, GitHub Actions.

## Repository map

| Folder | Contents |
|---|---|
| `src/main/java/.../account` | Accounts: open, read, available vs held |
| `src/main/java/.../transfer` | Transfers with ordered locking, entries, statements |
| `src/main/java/.../idempotency` | Keys in the same transaction as the work, savepoints for refusals, cleanup after 24h |
| `src/main/java/.../hold` | Authorize, capture (full or partial), void, expiry |
| `src/main/java/.../outbox` | Outbox writes and the Kafka relay |
| `src/main/java/.../reconcile` | Recompute the books, hourly job, history, admin endpoints |
| `src/main/java/.../metrics` | Ledger metrics: outcomes, money moved, outbox lag, replays |
| `src/main/resources/db/migration` | Flyway migrations, including the constraints and triggers |
| `src/test` | Testcontainers tests: concurrency, idempotency races, random workload, Kafka outage |
| `load/` | k6 load test, runner, chaos script and results |
| `deploy/` | Prometheus config, alert rules with promtool tests, Grafana dashboard |
| `docs/` | [Design notes](docs/design.md) and images |

## Run it locally

```bash
docker compose up -d --build                     # ledger, postgres, kafka, prometheus, grafana
curl localhost:8080/actuator/health
```

Open accounts and move money:

```bash
BANK=$(curl -s localhost:8080/accounts -H 'content-type: application/json' \
  -d '{"name":"bank","currency":"USD","type":"SYSTEM"}' | jq -r .id)
ALICE=$(curl -s localhost:8080/accounts -H 'content-type: application/json' \
  -d '{"name":"alice","currency":"USD"}' | jq -r .id)

# $100.00 in, amounts are in cents
curl -s localhost:8080/transfers -H 'content-type: application/json' -H 'Idempotency-Key: deposit-1' \
  -d "{\"from\":\"$BANK\",\"to\":\"$ALICE\",\"amount\":10000,\"currency\":\"USD\"}"

curl -s localhost:8080/accounts/$ALICE/entries      # statement, newest first, paged with ?before=
```

Authorize $40, capture $32.50:

```bash
HOLD=$(curl -s localhost:8080/holds -H 'content-type: application/json' -H 'Idempotency-Key: h-1' \
  -d "{\"account\":\"$ALICE\",\"beneficiary\":\"$BANK\",\"amount\":4000,\"currency\":\"USD\"}" | jq -r .id)
curl -s localhost:8080/holds/$HOLD/capture -H 'content-type: application/json' -H 'Idempotency-Key: c-1' \
  -d '{"amount":3250}'
```

## API

| Method | Path | Notes |
|---|---|---|
| `POST` | `/accounts` | `{"name", "currency", "type": "CUSTOMER" or "SYSTEM"}`. System accounts may go negative. |
| `GET` | `/accounts/{id}` | Balance, held and available, in minor units |
| `GET` | `/accounts/{id}/entries` | Statement, `?limit=` and `?before=` for paging |
| `POST` | `/transfers` | Needs `Idempotency-Key`. 201, or 422 with a `reason` |
| `GET` | `/transfers/{id}` | |
| `POST` | `/holds` | Needs `Idempotency-Key`. Reserves funds, `expiresInSeconds` defaults to 7 days |
| `POST` | `/holds/{id}/capture` | Needs `Idempotency-Key`. Optional `amount` for a partial capture |
| `POST` | `/holds/{id}/void` | Needs `Idempotency-Key` |
| `POST` | `/admin/reconciliation` | Reconcile now. `GET /admin/reconciliation/latest` for the last result |

Errors are RFC 7807 `application/problem+json`. A 422 means the request was valid but can't happen (`INSUFFICIENT_FUNDS`, `CURRENCY_MISMATCH`, `NOT_PENDING` and so on), and retrying won't change that.

## Observability

`/actuator/prometheus` exports the usual HTTP and JVM metrics plus the ledger's own:

| Metric | Meaning |
|---|---|
| `ledger_transfers_total{outcome}` | Transfer attempts, counted after commit for `ok` |
| `ledger_money_moved_minor_units_total{currency}` | Committed volume |
| `ledger_outbox_unpublished`, `ledger_outbox_oldest_unpublished_seconds` | Outbox backlog and how stale it is |
| `ledger_idempotent_replays_total` | Retries answered from a stored response |
| `ledger_holds_pending` | Open authorizations |
| `ledger_reconciliation_problems` | Problems found by the last reconciliation, should always be 0 |

Prometheus loads [`deploy/alerts.yml`](deploy/alerts.yml), and each alert has a promtool unit test (`make alerts-test`, also in CI):

| Alert | Fires when |
|---|---|
| `LedgerBooksDontBalance` | Reconciliation found anything wrong. This one pages. |
| `LedgerReconciliationStale` | No reconciliation for 2 hours |
| `LedgerOutboxLagging` | The oldest unpublished event is over a minute old |
| `LedgerServerErrors` | Over 1% of requests return 5xx for 5 minutes (4xx refusals don't count) |
| `LedgerSlowTransfers` | p99 transfer latency above 500 ms |
| `LedgerDown` | The app stops answering scrapes |

## Tests and load

```bash
./gradlew test          # 56 tests, starts its own Postgres and Kafka in Docker
./load/run.sh           # k6: spread and hot-account runs, then reconciles
./load/chaos.sh         # kill -9 the app and postgres, stop kafka, prove nothing was lost
make alerts-test        # promtool unit tests for the alert rules
```

![Test suite](docs/images/tests.png)

## Notes from building it

- **Storing refusals is the subtle part of idempotency.** The simple version only remembers successes: a refused transfer rolls back, its key goes with it, and if money arrives before the client retries, the retry goes through. That turns a declined payment into an approved one. Refusals here run inside a savepoint instead, so the half-done work rolls back and the 422 is stored under the key. `TransferApiTest.aRefusalIsReplayedToo` covers exactly that sequence.
- **Captures needed the lock order thought through again.** Releasing a hold's money takes a row lock on the account. Doing that before locking both accounts in id order could deadlock against a normal transfer going the other way. Capture now locks the hold row, then both accounts in id order, and only then touches anything.
- **The tests check their own teeth.** With `for update` removed from the transfer path, the concurrency tests fail straight away with deadlocks. The reconciliation test corrupts a balance by hand and checks it gets caught.
- **Shared test databases hide bugs in both directions.** Some tests write raw rows on purpose, which made the reconciliation test fail for reasons that had nothing to do with it. Tests that need clean books now get their own Spring context and their own Postgres.
- **Testcontainers vs Docker 29.** The old Testcontainers API version was refused outright, and the Kafka module advertised `0.0.0.0` as the broker address. Kafka runs from a plain container in tests now, configured with the exact address clients will use.

## Known limitations

- **One currency per transfer.** No FX. A transfer between a USD and a EUR account is refused.
- **Hot accounts serialize.** Everything paying one merchant queues on one row lock. Splitting a hot account into sub-accounts that roll up is the usual next step.
- **One Postgres.** No sharding or read replicas. Statements and reconciliation read from the primary.
- **No authentication.** Any caller can move any account's money. A real deployment would put this behind auth and scope idempotency keys per client.
- **Holds can't be extended or increased.** A bigger amount means void and place a new one.
- **Events are at least once.** A crash between Kafka's ack and marking the row can publish an event twice. Consumers dedupe on `event_id`.

## License

MIT
