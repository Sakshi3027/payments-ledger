-- a client sends the same Idempotency-Key when it retries. we remember what
-- the first request returned and hand back exactly that, so a retry after a
-- timeout can never move money twice.
create table idempotency_keys (
    key          text        primary key check (length(key) between 1 and 255),
    -- sha-256 of the request. same key with a different request is a client
    -- bug, and guessing which one they meant would be worse than refusing
    request_hash text        not null,
    status       int         not null,
    body         text        not null,
    location     text,
    created_at   timestamptz not null default now()
);

create index idempotency_keys_by_age on idempotency_keys (created_at);
