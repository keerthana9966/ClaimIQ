create index claims_policy_decisions on claims(policy_id,status);
create index claim_documents_claim on claim_documents(claim_id,digest);
create index processing_jobs_ready on processing_jobs(state,run_after);
create index claim_history_claim on claim_status_history(claim_id,id);
