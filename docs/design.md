# design notes

how the ledger keeps money from being created, lost or moved twice, and why each piece is the way it is.

## the model

three tables carry the money:

- `accounts`: id, currency, `balance`, `held`, and whether it may go negative (system accounts like a bank settlement account can, customer accounts can't)
- `transfers`: one row per movement, always a positive amount from a debit account to a credit account
- `entries`: two per transfer, `-amount` on the debit side and `+amount` on the credit side

entries are the truth. `accounts.balance` is a cache of the sum of an account's entries, kept because summing a long history on every transfer would be slow, and because it's the row we lock.

every amount is a `bigint` of minor units. 1050 USD is $10.50. no floats anywhere near money.

### rules the database enforces by itself

the service checks all of these too, but a bug in the service shouldn't be able to break the books, so postgres refuses on its own:

- `no_overdraft`: `allow_negative or balance - held >= 0`. a customer can't spend money they don't have, and holds can't promise it either
- `entries_sum_to_zero`: a constraint trigger, `deferrable initially deferred`, so it runs at commit after both entries exist. a transfer whose entries don't net to zero fails to commit
- `entries_no_update_or_delete`: entries are history. a mistake is fixed with a new transfer the other way, never an edit
- `amount > 0`, `debit_account <> credit_account`, currency is three uppercase letters

`SchemaTest` goes around the service on purpose to check each of these.

## a transfer

```
begin
  select * from accounts where id in (a, b) order by id for update   -- both rows, in id order
  check currencies match
  check source.balance - source.held >= amount (unless it may go negative)
  insert transfer
  insert entry (a, -amount)
  insert entry (b, +amount)
  update balances
  insert outbox event
commit                                                               -- entries must sum to zero here
```

### why pessimistic locks

the funds check and the update have to be atomic. with `for update`, nobody else can touch either account until we commit, so "check then write" is safe at plain read committed. optimistic locking (a version column, retry on conflict) works too, but on a busy account most attempts conflict and retry, which is worse than just waiting in line.

### why id order

if transfer 1 locks A then B, and transfer 2 locks B then A, each can end up holding one lock and waiting for the other. postgres detects the deadlock and kills one, which is a 500 for a perfectly good request. locking both rows in one statement ordered by id means everyone takes them in the same order, so there's no cycle. `ConcurrencyTest.transfersBothWaysDontDeadlock` runs 400 transfers in both directions at once. with `for update` removed, it fails with deadlocks.

## idempotency

every write takes an `Idempotency-Key` header. the table:

```
key (primary key), request_hash, status, body, location, created_at
```

`IdempotencyService.execute`, in one transaction:

1. `insert ... on conflict (key) do nothing`
2. if we inserted it, we own the key: run the work, store the response, commit everything together
3. if we didn't: someone has this key. read their stored response and return it, after checking the request hash matches

the interesting cases:

- **a duplicate while the first is still running.** the first transaction's insert isn't committed yet, so the second insert blocks on the primary key index until it is. then `on conflict` fires and the second reads the committed response. no "in progress" status, so nothing can get stuck in it if a process dies
- **the first one crashes.** its transaction rolls back, the key with it. the retry finds no key and runs for real. correct, since nothing happened the first time
- **a refusal.** the work runs in a savepoint (`PROPAGATION_NESTED`). a final business error (`TransferException`, `HoldException`, `NotFoundException`) rolls back to the savepoint, undoing any half-done writes, and the problem response is stored under the key. the retry gets the same 422 even if the account has money by then
- **an error that isn't final** (database hiccup) propagates, the whole transaction rolls back including the key, and the client can retry
- **same key, different request.** the hash covers the route and the body. a mismatch is a 422 instead of replaying an answer to a different question

keys are deleted after 24 hours in batches of 1000.

`IdempotencyServiceTest.twentyConcurrentRetriesRunTheWorkOnce` and `RandomWorkloadTest` (retries mixed into concurrent random traffic, exactly one transfer per successful key) cover it.

## holds

a hold reserves money without moving it, like a card authorization at a restaurant.

- **place**: lock both accounts in id order, check `available >= amount`, insert the hold, `held += amount`
- **capture**: lock the hold row, then both accounts in id order, `held -= hold.amount`, then a normal transfer for the captured amount (which may be less than the hold), mark captured
- **void**: lock the hold, then the accounts, `held -= amount`, mark voided
- **expire**: a job every minute claims overdue pending holds with `for update skip locked` and voids them as `EXPIRED`

lock order for everything involving a hold is the hold row first, then accounts in id order. plain transfers only take account locks, in the same id order, so there's still no cycle. the important detail in capture is locking both accounts before touching `held`: the update takes a row lock on the source account, and taking it outside the id order could deadlock against a transfer going the other way.

capture reuses `TransferService.transfer`, so a capture gets exactly the same entries, checks, metrics and outbox event as any transfer. there's one money-moving path, not two.

## outbox

the problem: after committing a transfer, publish an event to kafka. publishing first and then committing can announce a transfer that rolls back. committing first and then publishing can lose the event if the process dies in between. a two-phase commit across postgres and kafka is the heavy answer.

the outbox answer: write the event to an `outbox` table in the same transaction as the transfer. it exists if and only if the transfer does. a relay then:

```
begin
  select ... from outbox where published_at is null order by id limit 100 for update skip locked
  send all to kafka, wait for every ack (acks=all, idempotent producer)
  update outbox set published_at = now() where id in (...)
commit
```

- `skip locked` lets several app instances run the relay without blocking each other
- sending the batch and then waiting for all acks gets one round trip per batch, not per event
- if kafka is down, the send fails, nothing is marked, the rows unlock and the next tick tries again. `OutboxRelayTest.kafkaDownMeansEventsWaitNotDisappear` stops kafka mid-test
- delivery is at least once: if we crash after kafka acked but before the commit, the batch goes out again. every message has an `event_id` header to dedupe on, and the kafka key is the transfer id so one transfer's events stay in order

## reconciliation

`ReconciliationService.run` checks, in one repeatable read snapshot (so a transfer committing mid-check can't look like a mismatch):

- every account's cached `balance` equals the sum of its entries
- every account's `held` equals the sum of its pending holds
- every transfer's entries sum to zero
- every transfer has exactly two entries
- per currency, the sum of all balances is zero (system accounts are the other side of customer money)

it runs hourly, every result goes in `reconciliation_runs` (so when something drifts, "since when" has an answer), and the number of problems is the `ledger_reconciliation_problems` gauge. `LedgerBooksDontBalance` pages on anything above zero.

## refunds

a refund is a normal transfer going back the other way, with `refund_of` pointing at the original. the original's `refunded` column counts what's gone back so far.

```
begin
  select * from transfers where id = :original for update   -- refunds of one transfer queue here
  check it isn't a refund itself, and isn't a split payment
  check amount <= original.amount - original.refunded
  post the transfer back (same funds check: the merchant needs the money)
  update transfers set refunded = refunded + amount where id = :original
commit
```

locking the original row is what makes 50 concurrent refunds come out right: each one sees the total the previous one committed. `refund_within_amount` (`refunded <= amount`) is the database's backstop. split payments aren't refundable as a whole, because which payee gives back how much (does the platform return its fee?) is a business decision, not something to guess.

## split payments and fees

every money movement goes through one method, `TransferService.post`: one payer, one to ten payees. a fee is just a second payee. the transfer row keeps the payer, the first payee and the total, `legs` says how many payees there are, and the entries carry the rest. reconciliation checks each transfer has exactly `legs + 1` entries.

all accounts in a payment are locked in one statement, ordered by id, same as a two-party transfer. the outbox event carries every entry, so a consumer sees all the legs.

## history and statements

because entries are append-only, history is a sum: the balance at any moment is the sum of an account's entries up to it. a monthly statement is the opening balance (sum before the month), the month's entries, and the closing balance, read in one repeatable-read snapshot so opening + in - out always equals closing. `entries_by_account_time` makes both an index range scan.

one caveat: an entry's `created_at` is when its transaction started, not when it committed, so a transaction in flight exactly at the moment you ask about can land a few milliseconds before that moment after you've asked.

## tenants

a tenant is a client of the ledger. requests carry `Authorization: Bearer <api key>`, `ApiKeyFilter` hashes the key, looks up the tenant, and puts it in a thread local for the rest of the request (cleared in a `finally`, since request threads are pooled).

- accounts, transfers, holds and idempotency keys all have a `tenant_id`
- reads filter on it, and someone else's row is a 404, so existence isn't leaked
- a transfer checks every account it locks belongs to the payer's tenant, even for internal callers with no tenant set
- idempotency keys are `(tenant_id, key)`, so two clients can both send `order-1`
- only sha-256 hashes of keys are stored. the plain key is returned once, when it's created, and keys can be rotated and revoked
- `/admin` needs a separate admin token, compared in constant time. no token configured means no admin api

background jobs (reconciliation, hold expiry, the outbox relay) run with no tenant set and see everything.

## balance shards

the hot account problem: if everyone pays one merchant, every transfer locks the merchant's row and they all queue. the benchmark shows it falling over at 450 transfers/s.

a sharded account (`shards` between 1 and 64) has rows in `account_shards`. the account's real balance is `accounts.balance + sum(shard balances)`, exposed by the `account_balances` view.

- **money in**: the payee isn't locked at all. a random shard row gets `balance + amount`. concurrent payments mostly hit different rows
- **money out**: lock the account row, then lock every shard row (in shard order), move their total into `accounts.balance`, then do the normal funds check and debit
- shard rows only ever receive, so they have a `balance >= 0` check and don't need an overdraft rule of their own

no deadlocks: a payment in takes its shard row last, after every other lock it needs, so it never waits while holding it. a payment out takes the account row first and then the shards, and nothing that holds a shard waits for the account row.

## optimistic locking, and why it isn't the default

`ledger.locking=optimistic` swaps the up-front row locks for version checks: read the accounts without locks, do the checks, then `update ... where id = ? and version = ?`. zero rows updated means someone else got there first, so the work is rolled back to its savepoint and run again (up to 20 times, with a small random backoff).

it's correct, the same concurrency tests pass. it's faster when conflicts are rare, because nothing waits on a lock it didn't need. on a hot account almost every attempt conflicts, the retries compete with each other, and throughput collapses (81,000 retries in the benchmark). pessimistic locking plus shards for the few hot accounts handles both cases, so that's the default.

## the activity service

`consumer/` is a separate spring boot app with its own database. it only knows the ledger through `ledger.transfers`.

- offsets are committed after the listener returns, which is after its database commit. so it's at least once: a crash means the event comes again
- the listener claims the event id first (`insert into processed_events ... on conflict do nothing`) in the same transaction as the activity rows and balance updates. a redelivery finds the id taken and does nothing
- the chaos script kills it with `kill -9` mid-load. it came back to 294 redeliveries, skipped them all, and agreed with the ledger on every account

## mutation testing

`./gradlew pitest` mutates the core money classes (flips conditions, removes calls, changes returned values) and reruns the tests that cover each change. a mutant no test notices is a gap.

the first run killed 80%. the survivors pointed at untested hold events, untested exact-balance boundaries on holds, untested tenant checks on holds, and untested fee limits. after adding those tests it kills 88%, and the build fails below 85%. most of what survives now is defense in depth: a boundary that a later check also enforces, or a tenant filter backed by a second tenant check.

## what the tests do

- **SchemaTest**: the database constraints hold even when the service is bypassed
- **ConcurrencyTest**: 50 concurrent overspends, two-way transfers for deadlocks, cached balances vs entries after a rush
- **IdempotencyServiceTest**: replays, conflicts, savepoint rollback, non-final errors, 20 concurrent retries
- **RandomWorkloadTest**: 600 seeded random requests from 8 threads (retries, overspends, wrong currencies, reused keys), books must reconcile and every key moved money at most once
- **HoldServiceTest**: partial capture, void, expiry, capture racing void
- **OutboxRelayTest**: 250 transfers reach a real kafka, and kafka stopped mid-run loses nothing
- **ReconciliationServiceTest**: corrupts a balance, a hold and a refund total by hand, checks each gets caught
- **RefundTest**, **PaymentTest**: partial refunds, over-refunds, 50 concurrent refunds, fees, three-way splits
- **StatementTest**: balances at past moments, statements that add up month to month
- **TenantIsolationTest**, **ApiKeyAuthTest**: no cross-tenant reads or writes, 401s, key rotation, per-tenant idempotency keys
- **ShardedAccountTest**: hundreds of concurrent payments into a sharded account, payouts across shards, both at once
- **OptimisticLockingTest**: the overspend race in optimistic mode
- **consumer ActivityTest**: balances from events, a triple-delivered event applied once
- **load/chaos.sh**: `kill -9` the app, postgres and the activity service and stop kafka under k6 load, then checks every 201 is in the database and on kafka, the books reconcile, and the activity service agrees with the ledger on every account

## what's missing

- FX between currencies
- refunding split payments as a whole
- per-tenant rate limits
- extending or increasing a hold
- read replicas for statements and reconciliation
