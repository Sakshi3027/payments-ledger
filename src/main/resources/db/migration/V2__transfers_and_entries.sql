-- double-entry: every transfer writes one entry per account it touches, and
-- the entries of a transfer always add up to zero. money only moves, it's
-- never created or lost.

create table transfers (
    id             uuid        primary key,
    debit_account  uuid        not null references accounts (id),  -- money leaves
    credit_account uuid        not null references accounts (id),  -- money arrives
    amount         bigint      not null check (amount > 0),
    currency       char(3)     not null,
    description    text,
    created_at     timestamptz not null default now(),
    check (debit_account <> credit_account)
);

create table entries (
    id          bigserial   primary key,
    transfer_id uuid        not null references transfers (id),
    account_id  uuid        not null references accounts (id),
    -- signed: negative leaves the account, positive arrives
    amount      bigint      not null check (amount <> 0),
    created_at  timestamptz not null default now()
);

create index entries_by_account on entries (account_id, id);
create index entries_by_transfer on entries (transfer_id);

-- entries are history. fixing a mistake is a new transfer the other way,
-- never an edit, so the database refuses edits outright.
create function entries_are_append_only() returns trigger language plpgsql as $$
begin
    raise exception 'entries are append-only, % is not allowed', tg_op;
end $$;

create trigger entries_no_update_or_delete
    before update or delete on entries
    for each row execute function entries_are_append_only();

-- checked at commit, after all of a transfer's entries are written: they
-- have to sum to zero, or the whole transaction is rolled back
create function transfer_balances() returns trigger language plpgsql as $$
declare
    total bigint;
begin
    select coalesce(sum(amount), 0) into total from entries where transfer_id = new.transfer_id;
    if total <> 0 then
        raise exception 'entries of transfer % sum to %, not 0', new.transfer_id, total;
    end if;
    return null;
end $$;

create constraint trigger entries_sum_to_zero
    after insert on entries
    deferrable initially deferred
    for each row execute function transfer_balances();
