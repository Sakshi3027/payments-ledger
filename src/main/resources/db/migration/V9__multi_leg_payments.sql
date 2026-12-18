-- one payer, one or more payees: a marketplace order pays the seller and the
-- platform's fee in one transaction. credit_account is the first payee, the
-- rest are only in entries. legs says how many payees, so reconciliation
-- knows how many entries to expect (legs + 1).
alter table transfers add column legs int not null default 1 check (legs between 1 and 10);
