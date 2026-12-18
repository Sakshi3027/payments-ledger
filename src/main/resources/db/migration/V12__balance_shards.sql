-- a hot account (one merchant everyone pays) makes every transfer queue on
-- one row lock. a sharded account keeps part of its balance in N shard rows:
-- money coming in lands on a random shard, so concurrent payments lock
-- different rows. money going out folds the shards back into accounts.balance
-- first, under lock, so the overdraft check still sees all of it.
alter table accounts add column shards int not null default 0 check (shards between 0 and 64);

create table account_shards (
    account_id uuid   not null references accounts (id),
    shard      int    not null,
    balance    bigint not null default 0 check (balance >= 0),  -- shards only ever receive
    primary key (account_id, shard)
);

-- what an account really holds: the main balance plus whatever is sitting in shards
create view account_balances as
select a.id, a.name, a.currency, a.allow_negative,
       a.balance + coalesce((select sum(s.balance) from account_shards s where s.account_id = a.id), 0) as balance,
       a.held, a.created_at, a.tenant_id, a.shards
from accounts a;
