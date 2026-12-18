-- for the optimistic locking mode (ledger.locking=optimistic): every balance
-- change bumps version, and an optimistic writer only updates a row if the
-- version is still the one it read
alter table accounts add column version bigint not null default 0;

create or replace view account_balances as
select a.id, a.name, a.currency, a.allow_negative,
       a.balance + coalesce((select sum(s.balance) from account_shards s where s.account_id = a.id), 0) as balance,
       a.held, a.created_at, a.tenant_id, a.shards, a.version
from accounts a;
