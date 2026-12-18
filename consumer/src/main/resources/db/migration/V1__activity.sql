-- the activity service's own database. it never reads the ledger's tables,
-- everything here was built from kafka events.

-- every event id we've applied. kafka delivers at least once, so the same
-- event can arrive twice. inserting here in the same transaction as the
-- writes below is what makes applying it twice impossible.
create table processed_events (
    event_id     uuid        primary key,
    transfer_id  uuid        not null,
    processed_at timestamptz not null default now()
);

-- one line per entry of each transfer, like a bank's activity feed
create table activity (
    transfer_id uuid        not null,
    account_id  uuid        not null,
    amount      bigint      not null,
    currency    char(3)     not null,
    description text,
    at          timestamptz not null,
    primary key (transfer_id, account_id)
);

create index activity_by_account on activity (account_id, at desc);

-- running totals per account, the downstream copy of every balance
create table account_totals (
    account_id uuid    primary key,
    currency   char(3) not null,
    balance    bigint  not null,
    entries    bigint  not null
);
