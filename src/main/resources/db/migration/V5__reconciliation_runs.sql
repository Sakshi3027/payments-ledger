-- every reconciliation result is kept. when something does drift, the first
-- question is "since when", and this answers it.
create table reconciliation_runs (
    id         bigserial   primary key,
    checked_at timestamptz not null,
    clean      boolean     not null,
    report     jsonb       not null
);

create index reconciliation_runs_latest on reconciliation_runs (checked_at desc);
