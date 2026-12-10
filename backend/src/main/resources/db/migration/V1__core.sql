create table users (
 id uuid primary key, email varchar(254) not null unique, name varchar(100) not null,
 password_hash varchar(100) not null, role varchar(30) not null check(role in ('CUSTOMER','CLAIMS_OFFICER','FRAUD_ANALYST','ADMIN'))
);
create table refresh_tokens (
 digest varchar(64) primary key, user_id uuid not null references users(id),
 expires_at timestamp with time zone not null
);
create table insurance_products (
 id uuid primary key, name varchar(120) not null, category varchar(20) not null, description varchar(1000) not null,
 coverage numeric(14,2) not null check(coverage>0), premium numeric(14,2) not null check(premium>0),
 deductible numeric(14,2) not null check(deductible>=0), waiting_days int not null check(waiting_days>=0),
 duration_days int not null check(duration_days>0), required_document varchar(60) not null, exclusion varchar(250) not null
);
create table insurance_policies (
 id uuid primary key, customer_id uuid not null references users(id), product_id uuid not null references insurance_products(id),
 starts_on date not null, expires_on date not null, coverage numeric(14,2) not null,
 remaining numeric(14,2) not null check(remaining>=0 and remaining<=coverage), premium numeric(14,2) not null,
 status varchar(20) not null check(status in ('PENDING','ACTIVE','EXPIRED','CANCELLED'))
);
create table claims (
 id uuid primary key, customer_id uuid not null references users(id), policy_id uuid not null references insurance_policies(id),
 officer_id uuid references users(id), incident_on date not null, description varchar(2000) not null,
 amount numeric(14,2) not null check(amount>0), approved numeric(14,2), status varchar(40) not null,
 reason varchar(2000), submitted_at timestamp with time zone, decided_at timestamp with time zone,
 created_at timestamp with time zone default current_timestamp not null, risk_score int check(risk_score between 0 and 100)
);
create table claim_status_history (
 id bigint generated always as identity primary key, claim_id uuid not null references claims(id),
 actor_id uuid references users(id), status varchar(40) not null, reason varchar(2000),
 created_at timestamp with time zone default current_timestamp not null
);
create table audit_logs (
 id bigint generated always as identity primary key, actor_id uuid references users(id),
 actor_role varchar(30) not null, action varchar(50) not null, resource_id uuid not null,
 detail varchar(2000), correlation_id uuid not null, created_at timestamp with time zone default current_timestamp not null
);
create table notifications (
 id uuid primary key, user_id uuid not null references users(id), message varchar(240) not null,
 is_read boolean default false not null, created_at timestamp with time zone default current_timestamp not null
);
create table claim_documents (
 id uuid primary key, claim_id uuid not null references claims(id), name varchar(220) not null,
 mime varchar(40) not null, kind varchar(60) not null, digest varchar(64) not null,
 extraction text, reviewed boolean default false not null
);
create table claim_rule_results (
 claim_id uuid not null references claims(id), rule_id varchar(50) not null, passed boolean not null,
 severity varchar(20) not null, explanation varchar(400) not null, primary key(claim_id,rule_id)
);
create table processing_jobs (
 claim_id uuid primary key references claims(id), state varchar(20) not null, attempts int default 0 not null,
 run_after timestamp with time zone default current_timestamp not null
);
create table fraud_assessments (
 claim_id uuid primary key references claims(id), payload text not null
);
create table fraud_alerts (
 id uuid primary key, claim_id uuid not null unique references claims(id), status varchar(20) not null
);
create table investigation_notes (
 id bigint generated always as identity primary key, alert_id uuid not null references fraud_alerts(id),
 actor_id uuid not null references users(id), note varchar(2000) not null, created_at timestamp with time zone default current_timestamp not null
);
create index claims_customer on claims(customer_id, created_at);
create index claims_officer on claims(officer_id, created_at);
create index documents_digest on claim_documents(digest);
create index notifications_user on notifications(user_id, created_at);
create table settings (name varchar(50) primary key, setting_value int not null);
insert into settings values ('submission_days',30), ('high_risk',70);
