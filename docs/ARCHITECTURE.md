# System architecture

The Java API owns identity, insurance data, workflow, audit, and authorization. FastAPI processes bytes and scores numeric features using an internal service key. It has no customer database credentials. Each service can be built separately.

## Submission and review

```mermaid
sequenceDiagram
    participant C as Customer
    participant API as Spring API
    participant DB as Database
    participant AI as FastAPI
    C->>API: Submit draft
    API->>DB: Lock claim, evaluate rules, insert job
    API-->>C: Submitted
    API->>DB: Lease job and read evidence metadata
    API->>AI: Extract evidence and score features
    AI-->>API: Fields and model contributions
    API->>DB: Persist assessment and route for human review
```

The claim row is the serialization point for decisions and settlement. Settlement also makes a conditional update on remaining policy coverage. Status, balance, audit, and notification changes commit together. Losing a job lease is recoverable. The worker retries temporary failures before returning the claim to an officer with the assessment marked pending.

## Policy assistant

```mermaid
flowchart TD
    Q["Customer question"] --> T{"Claim UUID present"}
    T -->|Yes| A["Account-scoped claim lookup"]
    T -->|No| S["Filter private policy passages by owner"]
    S --> K["Rank visible schedules and PDF chunks"]
    K --> O{"Provider opted in and public built-in passages only"}
    O -->|No| R["Cited passages or abstention"]
    O -->|Yes| P["Select excerpt numbers"]
    P --> R
    A --> H["Store response in customer conversation"]
    R --> H
```

The built-in corpus comes from the product database and the current customer's policies. The knowledge importer extracts up to 30 pages from text-bearing PDFs and preserves page numbers. PostgreSQL can add a pgvector distance candidate pass using a 128-dimensional feature-hash embedding. Final ranking uses term matches. The optional HTTPS provider selects from retrieved public built-in excerpts. The API validates the selection and renders the original text so externally generated prose cannot introduce new policy terms.

## Architectural choices

| Decision | Reason |
|---|---|
| Single Spring deployment | Keeps policy, claim, and audit updates in one transaction |
| JdbcTemplate and explicit SQL | Makes row locking, conditional settlement, and report aggregation explicit |
| Persisted job leasing | Recovers pending work after a restart without a separate broker |
| Private evidence store | Allows local development, MinIO Compose, or a configured S3-compatible endpoint |
| Five-minute access token and rotating refresh | Keeps access short-lived while supporting session continuation |
| Same-origin frontend gateway | Allows cookie-based refresh and CSRF checking with a single origin |
