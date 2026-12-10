create table policy_notices (
 policy_id uuid not null references insurance_policies(id),
 event_type varchar(20) not null,
 primary key(policy_id,event_type)
);
