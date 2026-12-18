-- money is always a bigint of minor units (cents for USD). no floats, no
-- numeric rounding surprises, and the column type says what it holds.

create table accounts (
    id             uuid        primary key,
    name           text        not null,
    currency       char(3)     not null check (currency ~ '^[A-Z]{3}$'),
    -- customer accounts can't go below zero. system accounts (cash coming in
    -- from a bank, fees going out) can, they're the other side of the books.
    allow_negative boolean     not null default false,
    -- cached sum of this account's entries. the entries are the truth, this
    -- is what we lock and read. reconciliation checks they agree.
    balance        bigint      not null default 0,
    created_at     timestamptz not null default now(),

    -- last line of defense: even with a bug in the service, postgres won't
    -- commit an overdraft
    constraint no_overdraft check (allow_negative or balance >= 0)
);
