# Database design

Flyway migrations live under `backend/src/main/resources/db`. The base migrations support H2 PostgreSQL mode and PostgreSQL. The PostgreSQL-specific location adds pgvector. Money uses `NUMERIC(14,2)` and Java `BigDecimal`. API timestamps use UTC-aware storage, and coverage and incident days use date columns.

```mermaid
erDiagram
    USERS ||--o{ INSURANCE_POLICIES : owns
    INSURANCE_PRODUCTS ||--o{ INSURANCE_POLICIES : defines
    INSURANCE_POLICIES ||--o{ CLAIMS : covers
    USERS o|--o{ CLAIMS : assigned_officer
    CLAIMS ||--o{ CLAIM_DOCUMENTS : attaches
    CLAIMS ||--o{ CLAIM_STATUS_HISTORY : records
    CLAIMS ||--o{ CLAIM_RULE_RESULTS : evaluates
    CLAIMS ||--o| PROCESSING_JOBS : queues
    CLAIMS ||--o| FRAUD_ASSESSMENTS : scores
    CLAIMS ||--o| FRAUD_ALERTS : flags
    FRAUD_ALERTS ||--o{ INVESTIGATION_NOTES : records
    USERS ||--o{ NOTIFICATIONS : receives
    USERS ||--o{ REFRESH_TOKENS : authorizes
    USERS ||--o{ CHAT_SESSIONS : starts
    CHAT_SESSIONS ||--o{ CHAT_MESSAGES : contains
    KNOWLEDGE_DOCUMENTS ||--o{ DOCUMENT_CHUNKS : indexes
```

A document row stores its UUID, MIME type, SHA-256 digest, evidence kind, extracted fields, and reviewed flag. Raw bytes remain in private object storage or a local evidence directory. Audit rows are appended through the application. Database-level tamper resistance requires role separation or external logging.

The CSV export uses claims visible to the current role and applies the same filters as the dashboard.

| Export field | Meaning |
|---|---|
| id | Claim UUID |
| category | Product insurance category |
| status | Current lifecycle state |
| amount | Claimed amount in INR |
| approved | Officer-approved amount in INR, blank until decided |
| risk_score | Model signal from 0 to 100, blank while unavailable |
