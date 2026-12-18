-- the activity service gets its own database on the same server. it never
-- touches the ledger's tables, it only knows the ledger through kafka.
create database activity owner ledger;
