-- events to publish, written in the same transaction as the change they
-- describe. if the transfer rolls back, so does its event. if kafka is down,
-- the event waits here. the relay publishes and marks them.
create table outbox (
    id           bigserial   primary key,
    event_id     uuid        not null unique,  -- consumers dedupe on this
    topic        text        not null,
    event_key    text        not null,         -- kafka key, keeps one aggregate's events in order
    event_type   text        not null,
    payload      jsonb       not null,
    created_at   timestamptz not null default now(),
    published_at timestamptz
);

-- the relay only ever looks at what's left to send
create index outbox_unpublished on outbox (id) where published_at is null;
