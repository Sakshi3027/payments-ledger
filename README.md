# payments-ledger

[![ci](https://github.com/Sakshi3027/payments-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/Sakshi3027/payments-ledger/actions/workflows/ci.yml)

**A multi-tenant, double-entry payments ledger in Java and Spring Boot where money can't be created, lost or moved twice.** Accounts hold balances, transfers and split payments move money between them, holds authorize now and settle later like a card payment, and refunds can never add up to more than was paid. Every write is safe to retry, every event reaches Kafka exactly when its transfer commits, a downstream service rebuilds every balance from those events, and a reconciliation job proves the books balance.

It starts from the question every payments system has to answer: *the client timed out, so did the payment go through or not?* Answering it properly takes double-entry bookkeeping, row locks in a fixed order, idempotency keys that live in the same transaction as the money, and a transactional outbox. The tests then try hard to break all of it: concurrent overspends and over-refunds, retries racing each other, mutation testing, and `kill -9` on the app, the database and the consumer in the middle of a load test.

![Grafana during a chaos run: the outbox backs up while Kafka is down and drains when it returns](docs/images/grafana.png)

| | |
|---|---|
| ![Chaos run output](docs/images/chaos.png) | ![Swagger UI](docs/images/swagger.png) |
| The app, Postgres and the downstream consumer killed with `kill -9` and Kafka stopped, under load. Nothing acknowledged was lost, and the consumer agrees with the ledger on every account. | The whole API in Swagger UI at `/swagger-ui.html`, generated from the code. |

## What it guarantees

| Situation | What happens |
|---|---|
| Fifty requests try to spend the same ten dollars at once | Exactly ten succeed. The rest get a 422 and nothing moves. |
| Fifty $1 refunds of a $10 purchase arrive at once | Exactly ten go through. A purchase can never be refunded past what was paid. |
| A client times out and retries with the same `Idempotency-Key` | It gets the original response back with `Idempotent-Replayed: true`. The money moved once. |
| The retry arrives while the first request is still running | It waits for the first one to commit, then gets its answer. |
| A transfer is refused, then money arrives, then the client retries | The retry is still refused. Same key, same answer, no surprise payment an hour later. |
| A marketplace order pays two sellers and a platform fee | One transaction, four entries, all or nothing. |
| One tenant asks about another tenant's account | 404, the same as an account that doesn't exist. Money never crosses tenants. |
| Everyone pays the same merchant at once | With balance shards, payments land on different rows instead of queuing on one. |
| Kafka is down | Transfers keep working. Their events wait in the outbox and go out once Kafka is back. |
| The consumer gets the same event twice | It applies it once. The event id is claimed in the same transaction as the write. |
| The app or Postgres is killed mid-transfer | The transaction either committed fully or didn't happen at all. |

The database enforces the core rules on its own, as a last line of defense against bugs in the service: spendable balance can't go negative, a transfer's entries must sum to zero or the commit fails, refunds can't exceed the original amount, and entries can't be edited or deleted.

## Results

**Correctness** (99 tests against real Postgres and Kafka in Testcontainers, all in CI on every push)

| Test | Result |
|---|---|
| 50 concurrent requests spending a $10 balance in $1 transfers | 10 succeed, 40 refused, balance exactly 0 |
| 50 concurrent $1 refunds of a $10 purchase | 10 succeed, refunded total exactly $10 |
| 400 transfers between two accounts in both directions at once | No deadlocks, both balances where they started |
| 20 concurrent requests with the same idempotency key | The work ran once, 19 replays |
| Random workload: 600 requests from 8 threads with retries, fees, overspends, wrong currencies and reused keys, 4 seeds | Books reconcile every time, exactly one transfer per successful key |
| Payments into and out of a sharded account at the same time | No deadlocks, balance equals the sum of its entries |
| Same races with optimistic locking | Same exact answers, after retries |
| The same event delivered three times to the consumer | Applied once |
| Test sanity: row locks removed from the transfer path | Concurrency tests fail with deadlocks |
| **Mutation testing** (pitest on the core money classes) | **88% of mutants killed, 93% test strength** |

**Chaos** (`./load/chaos.sh`, real containers)

| | |
|---|---|
| Load | 200 transfers/s for 75 seconds |
| Faults | `kill -9` the app, `kill -9` Postgres, stop Kafka, `kill -9` the consumer |
| Transfers acknowledged with a 201 | 9,861 |
| Acknowledged but missing from the database | **0** |
| Acknowledged but never published to Kafka | **0** |
| Accounts where the consumer disagrees with the ledger | **0 of 104** |
| Duplicate events the consumer skipped after its own `kill -9` | 294 |
| Reconciliation afterwards | Clean |

**Hot account: one balance row vs 16 balance shards** (`SHARDS=16 ./load/run.sh`)

![Latency with and without balance shards](docs/images/hot-account.png)

When everyone pays one merchant, every transfer queues on that account's row lock. At 450 transfers a second the single row can't keep up and requests pile up (p50 986 ms, p99 1.8 s). With 16 shards, money arriving lands on a random shard row and the same load runs at p50 6 ms, p99 100 ms.

**Pessimistic vs optimistic locking** (`./load/locking.sh`)

![Pessimistic vs optimistic locking](docs/images/locking.png)

Optimistic locking (read without locks, write only if the version is unchanged, retry on conflict) wins when conflicts are rare: p99 79 ms vs 148 ms for customers paying each other. On a hot account it falls apart: 81,000 retries, p50 over 2 seconds. Pessimistic locking stays the default, and hot accounts get shards instead.

All benchmarks run the app, Postgres, Kafka, the consumer and k6 on one 2-core VM, so absolute numbers are modest. Each chart compares like with like, median of 3 runs after a warmup.

## Architecture

```mermaid
flowchart LR
    C[Client] -->|"Bearer key + Idempotency-Key"| API[Ledger API]
    subgraph tx [one Postgres transaction]
        API --> K[claim idempotency key]
        K --> L[lock accounts in id order]
        L --> T[transfer + entries + balances]
        T --> O[outbox row]
    end
    O -.->|relay, skip locked batches| KF[(Kafka: ledger.transfers)]
    KF --> ACT[activity service]
    ACT --> ADB[(activity db)]
    R[reconciliation job] -.->|recompute from entries| PG[(ledger db)]
    tx --- PG
```

A transfer, from request to response:

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Ledger
    participant P as Postgres
    participant K as Kafka
    participant S as Activity service
    C->>A: POST /transfers (Bearer key, Idempotency-Key: abc)
    A->>P: insert key (tenant, abc), a duplicate waits here
    A->>P: lock accounts in id order, check available funds
    A->>P: transfer, entries, balances, outbox event
    P-->>A: commit (entries must sum to zero)
    A-->>C: 201
    Note over A,S: later, separately
    A->>P: claim unpublished events (for update skip locked)
    A->>K: publish, wait for every ack
    A->>P: mark published
    K->>S: deliver (at least once)
    S->>S: claim event_id + apply, one transaction
```

## Key design decisions

- **Double-entry, append-only.** Every transfer writes entries that sum to zero, checked by a deferred constraint trigger at commit. Entries are never updated or deleted. A mistake is fixed with a new transfer, so history stays complete, which is also what makes balance-at-any-moment and monthly statements a simple sum.
- **Money is a `bigint` of minor units.** 1050 USD is $10.50. No floats, no rounding.
- **One path for every money movement.** Transfers, fee transfers, split payments, refunds and hold captures all go through the same posting code. One payer, one to ten payees, all accounts locked in one statement in id order.
- **Pessimistic locks in a fixed order, chosen by benchmark.** The funds check is safe because nobody else can touch those rows until commit, and the fixed order means opposite transfers can't deadlock. Optimistic locking is built in as a switch (`LEDGER_LOCKING=optimistic`) and measured against it above.
- **Balance shards for hot accounts.** A sharded account keeps part of its balance in N shard rows. Payments in pick a random shard and don't lock the account row. Payments out fold the shards back into the account row under lock first, so the overdraft check still sees all of it.
- **Idempotency in the same transaction as the money, scoped per tenant.** The key is inserted first. A concurrent duplicate blocks on the unique index until the first commits, then reads its stored response. Refusals run in a savepoint so they're stored too.
- **Refunds lock the original.** Two refunds of the same transfer queue on its row and see each other's totals, and a check constraint caps the refunded total at the original amount.
- **Tenants by API key.** A bearer key resolves to a tenant, and every read and write is scoped to it. Only SHA-256 hashes of keys are stored. Another tenant's account is a 404, not a 403, so its existence isn't confirmed.
- **Transactional outbox, at least once, and a consumer that makes it exactly once.** The event is written with the transfer. The relay publishes and marks it after every Kafka ack. The activity service claims each `event_id` in the same transaction as its writes, so redeliveries are no-ops.
- **Plain SQL.** `JdbcClient` and hand-written queries. The interesting parts of a ledger are the locks and constraints, and an ORM would hide exactly those.

## Tech stack

Java 21, Spring Boot 3.4, PostgreSQL 16, Flyway, Apache Kafka (KRaft), springdoc OpenAPI, Micrometer + Prometheus, Grafana, Testcontainers, pitest, k6, Docker Compose, GitHub Actions.

## Repository map

| Folder | Contents |
|---|---|
| `src/main/java/.../account` | Accounts: open, read, available vs held, balance shards |
| `src/main/java/.../transfer` | Transfers, fees, split payments, refunds, ordered locking, optimistic mode |
| `src/main/java/.../hold` | Authorize, capture (full or partial), void, expiry |
| `src/main/java/.../idempotency` | Keys in the same transaction as the work, savepoints, optimistic retries, cleanup |
| `src/main/java/.../tenant` | Tenants, hashed API keys, the auth filter |
| `src/main/java/.../statement` | Balance at a past moment, monthly statements |
| `src/main/java/.../outbox` | Outbox writes and the Kafka relay |
| `src/main/java/.../reconcile` | Recompute the books, hourly job, history, admin endpoints |
| `src/main/java/.../metrics` | Ledger metrics |
| `src/main/resources/db/migration` | Flyway migrations, including the constraints and triggers |
| `consumer/` | The activity service: its own Spring Boot app and database, fed only by Kafka |
| `load/` | k6 load test, runner, chaos script, locking benchmark, charts and results |
| `deploy/` | Prometheus config, alert rules with promtool tests, Grafana dashboard, Postgres init |
| `docs/` | [Design notes](docs/design.md) and images |

## Run it locally

```bash
docker compose up -d --build     # ledger, activity service, postgres, kafka, prometheus, grafana
```

Every request needs a tenant API key. Make one with the admin token (`dev-admin-token` in compose, set `LEDGER_ADMIN_TOKEN` anywhere else):

```bash
KEY=$(curl -s localhost:8080/admin/tenants -H 'Authorization: Bearer dev-admin-token' \
  -H 'content-type: application/json' -d '{"name":"my shop"}' | jq -r .apiKey)
H=(-H "Authorization: Bearer $KEY" -H 'content-type: application/json')

BANK=$(curl -s localhost:8080/accounts "${H[@]}" -d '{"name":"bank","currency":"USD","type":"SYSTEM"}' | jq -r .id)
ALICE=$(curl -s localhost:8080/accounts "${H[@]}" -d '{"name":"alice","currency":"USD"}' | jq -r .id)
SHOP=$(curl -s localhost:8080/accounts "${H[@]}" -d '{"name":"shop","currency":"USD","shards":16}' | jq -r .id)
FEES=$(curl -s localhost:8080/accounts "${H[@]}" -d '{"name":"fees","currency":"USD","type":"SYSTEM"}' | jq -r .id)

# $100.00 in, amounts are in cents
curl -s localhost:8080/transfers "${H[@]}" -H 'Idempotency-Key: deposit-1' \
  -d "{\"from\":\"$BANK\",\"to\":\"$ALICE\",\"amount\":10000,\"currency\":\"USD\"}"

# $25 to the shop, $0.75 of it is the platform's fee
curl -s localhost:8080/transfers "${H[@]}" -H 'Idempotency-Key: order-1' \
  -d "{\"from\":\"$ALICE\",\"to\":\"$SHOP\",\"amount\":2500,\"currency\":\"USD\",\"fee\":{\"account\":\"$FEES\",\"amount\":75}}"

curl -s localhost:8080/accounts/$ALICE/statements/$(date +%Y-%m) "${H[@]}"
sleep 1   # the activity service hears about it through kafka, a moment later
curl -s localhost:8081/accounts/$ALICE/activity
```

Swagger UI is at [localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html), Grafana at [localhost:3000](http://localhost:3000).

## API

| Method | Path | Notes |
|---|---|---|
| `POST` | `/accounts` | `name`, `currency`, `type` (`CUSTOMER` or `SYSTEM`), optional `shards` (0 to 64) |
| `GET` | `/accounts/{id}` | Balance, held and available, in minor units |
| `GET` | `/accounts/{id}/entries` | Statement lines, newest first, `?before=` for paging |
| `GET` | `/accounts/{id}/balance?at=` | The balance at any past moment |
| `GET` | `/accounts/{id}/statements/{yyyy-MM}` | Opening, money in, money out, closing, every entry |
| `POST` | `/transfers` | Optional `fee: {account, amount}` |
| `POST` | `/payments` | One payer, `legs: [{to, amount}]`, up to 10 payees |
| `POST` | `/transfers/{id}/refunds` | Optional `amount` (defaults to whatever is left) and `reason` |
| `GET` | `/transfers/{id}`, `/transfers/{id}/entries`, `/transfers/{id}/refunds` | |
| `POST` | `/holds`, `/holds/{id}/capture`, `/holds/{id}/void` | Authorize, then settle or release |
| `POST` | `/admin/tenants`, `/admin/tenants/{id}/keys` | Admin token. The plain key is only ever shown here |
| `DELETE` | `/admin/keys/{keyId}` | Revoke a key |
| `POST` | `/admin/reconciliation` | Reconcile now |

Every `POST` except `/admin` needs an `Idempotency-Key`. Errors are RFC 7807 `application/problem+json`. A 422 means the request was valid but can't happen (`INSUFFICIENT_FUNDS`, `REFUND_TOO_LARGE`, `NOT_PENDING` and so on), and retrying won't change that.

## Observability

| Metric | Meaning |
|---|---|
| `ledger_transfers_total{outcome}` | Transfer attempts, counted after commit for `ok` |
| `ledger_money_moved_minor_units_total{currency}` | Committed volume |
| `ledger_outbox_unpublished`, `ledger_outbox_oldest_unpublished_seconds` | Outbox backlog and how stale it is |
| `ledger_idempotent_replays_total` | Retries answered from a stored response |
| `ledger_optimistic_retries_total` | Conflicts retried in optimistic mode |
| `ledger_holds_pending` | Open authorizations |
| `ledger_reconciliation_problems` | Problems found by the last reconciliation, should always be 0 |
| `activity_events_total{result}` | Events the consumer applied vs skipped as duplicates |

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
./gradlew test                  # 97 tests, starts its own Postgres and Kafka in Docker
./gradlew -p consumer test      # the activity service
./gradlew pitest                # mutation testing, fails under 85% killed (weekly in CI)
./load/run.sh                   # k6, spread and hot-account runs, then reconciles
SHARDS=16 ./load/run.sh         # the same with the hot merchant sharded
./load/locking.sh               # pessimistic vs optimistic
./load/chaos.sh                 # kill -9 everything, prove nothing was lost
python3 load/plot.py            # the charts above
make alerts-test                # promtool unit tests for the alert rules
```

![Test suite](docs/images/tests.png)

## Notes from building it

- **Storing refusals is the subtle part of idempotency.** The simple version only remembers successes: a refused transfer rolls back, its key goes with it, and if money arrives before the client retries, the retry goes through. That turns a declined payment into an approved one. Refusals here run inside a savepoint instead, so the half-done work rolls back and the 422 is stored under the key.
- **Optimistic locking looked better until the hot account.** On spread traffic it beat pessimistic locking at p99. On one busy merchant it retried 81,000 times in three runs and p50 went past two seconds. My first run of that benchmark measured pessimistic twice: the Docker image predated the optimistic code. The retry counter sitting at zero gave it away.
- **The first load summaries were never saved.** k6 runs as a non-root user in its container and couldn't write to the results folder, and the script hid the error. The runner now passes the host user through, and the charts are built from the saved files.
- **Mutation testing found real gaps.** The first pitest run killed 80% of mutants. The survivors showed that nothing checked hold events reached the outbox, that the exact-balance boundary on holds was untested, and that tenants were never tested against holds. After those tests: 88%. Most of the remaining survivors are checks that a second check also covers.
- **The consumer proved its dedupe under real failure.** After its own `kill -9` in the chaos run, Kafka redelivered 294 events whose offsets hadn't been committed yet. All were skipped, and every account still matched the ledger.
- **Captures needed the lock order thought through again.** Releasing a hold's money takes a row lock on the account. Doing that before locking both accounts in id order could deadlock against a normal transfer going the other way, so capture locks the hold, then the accounts, and only then touches anything.

## Known limitations

- **One currency per transfer.** No FX. Mixed-currency transfers are refused.
- **Split payments are refunded leg by leg.** Whether a platform returns its fee on a refund is a business rule, so it isn't guessed.
- **One Postgres.** No sharding of the database itself or read replicas.
- **No per-tenant rate limits.** One tenant can use all of the capacity.
- **The activity service has no auth.** It's meant to sit inside the network, behind the ledger.
- **Holds can't be extended or increased.** A bigger amount means void and place a new one.

## License

MIT
