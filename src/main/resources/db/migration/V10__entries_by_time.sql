-- balance as of a moment and monthly statements both read an account's
-- entries in time order
create index entries_by_account_time on entries (account_id, created_at);
