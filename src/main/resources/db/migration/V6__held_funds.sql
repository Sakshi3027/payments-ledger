-- money reserved by holds that haven't been captured or voided yet. still the
-- account's money (it's in balance), but it can't be spent twice: what's
-- available to spend is balance - held.
alter table accounts add column held bigint not null default 0;

alter table accounts add constraint held_not_negative check (held >= 0);

-- no_overdraft gets one level stricter: what's spendable can't go below zero
-- either, so holds can never promise money the account doesn't have
alter table accounts drop constraint no_overdraft;
alter table accounts add constraint no_overdraft check (allow_negative or balance - held >= 0);
