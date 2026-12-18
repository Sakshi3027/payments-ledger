-- authorize now, settle later: a card payment reserves money at the till and
-- the real transfer happens at capture, often for a different amount (tips,
-- partial shipments). a hold that's never captured gets voided or expires.
create table holds (
    id              uuid        primary key,
    account_id      uuid        not null references accounts (id),  -- money reserved here
    beneficiary_id  uuid        not null references accounts (id),  -- and goes here on capture
    amount          bigint      not null check (amount > 0),
    currency        char(3)     not null,
    status          text        not null default 'PENDING'
                                check (status in ('PENDING', 'CAPTURED', 'VOIDED', 'EXPIRED')),
    captured_amount bigint      check (captured_amount > 0 and captured_amount <= amount),
    transfer_id     uuid        references transfers (id),
    expires_at      timestamptz not null,
    created_at      timestamptz not null default now(),
    closed_at       timestamptz,
    check (account_id <> beneficiary_id),
    -- captured exactly when there's a transfer for it
    check ((status = 'CAPTURED') = (transfer_id is not null))
);

-- the expiry job's query
create index holds_pending_by_expiry on holds (expires_at) where status = 'PENDING';
