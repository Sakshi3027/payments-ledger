-- every client of the ledger is a tenant with its own accounts. a request
-- carries an api key, the key decides the tenant, and a tenant only ever
-- sees and moves its own money.
create table tenants (
    id         uuid        primary key,
    name       text        not null,
    created_at timestamptz not null default now()
);

-- background jobs and anything created before tenants existed live here
insert into tenants (id, name) values ('00000000-0000-0000-0000-000000000000', 'default');

-- only a hash of the key is stored. a leaked database doesn't leak keys,
-- and the plain key is shown once, when it's created
create table api_keys (
    id         uuid        primary key,
    tenant_id  uuid        not null references tenants (id),
    key_hash   text        not null unique,
    prefix     text        not null,  -- first few characters, so a person can tell keys apart
    created_at timestamptz not null default now(),
    revoked_at timestamptz
);

alter table accounts  add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000000' references tenants (id);
alter table transfers add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000000' references tenants (id);
alter table holds     add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000000' references tenants (id);

create index accounts_by_tenant on accounts (tenant_id);

-- idempotency keys are per tenant: two clients both sending "order-1"
-- must not get each other's responses
alter table idempotency_keys add column tenant_id uuid not null default '00000000-0000-0000-0000-000000000000';
alter table idempotency_keys drop constraint idempotency_keys_pkey;
alter table idempotency_keys add primary key (tenant_id, key);
