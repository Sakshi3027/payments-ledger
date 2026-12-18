-- a refund is a transfer back the other way, linked to the one it refunds.
-- refunded on the original counts what's gone back so far, and the check
-- makes over-refunding impossible even if the service got it wrong.
alter table transfers add column refund_of uuid references transfers (id);
alter table transfers add column refunded bigint not null default 0;
alter table transfers add constraint refund_within_amount check (refunded >= 0 and refunded <= amount);
-- refunds can't themselves be refunded, that would just be a transfer
alter table transfers add constraint no_refund_of_refund check (refund_of is null or refunded = 0);

create index transfers_refunds on transfers (refund_of) where refund_of is not null;
