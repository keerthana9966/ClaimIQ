# Business rules

```mermaid
stateDiagram-v2
    [*] --> DRAFT
    DRAFT --> SUBMITTED
    SUBMITTED --> DOCUMENT_VERIFICATION
    DOCUMENT_VERIFICATION --> UNDER_REVIEW
    DOCUMENT_VERIFICATION --> FRAUD_REVIEW
    FRAUD_REVIEW --> UNDER_REVIEW
    UNDER_REVIEW --> ADDITIONAL_INFORMATION_REQUIRED
    ADDITIONAL_INFORMATION_REQUIRED --> SUBMITTED
    UNDER_REVIEW --> APPROVED
    UNDER_REVIEW --> PARTIALLY_APPROVED
    UNDER_REVIEW --> REJECTED
    APPROVED --> SETTLED
    PARTIALLY_APPROVED --> SETTLED
```

Eligibility records the current policy status, incident coverage dates, submission window, waiting period, remaining balance, documentary requirements, similar claim metadata, deductible, and possible textual exclusion. Potential exclusions and coverage interpretations require officer review. Simulated policy terms use seeded product schedules.

The decision form requires a reason. Full approval equals the claimed amount less deductible. Partial approval is a positive amount below that value. Rejection records zero. Every approval must be within available coverage. At settlement, the database checks balance again under transactional concurrency control.

## Dashboard definitions

| KPI | Formula |
|---|---|
| Total claims | Non-draft claims within role and query filters |
| Pending | Submitted, verifying, under review, awaiting information, or fraud review |
| Approved | Approved, partially approved, or settled |
| Rejected | Rejected claims |
| Total claimed and approved | Sum of matching claim and approved amounts in INR |
| Processing time | Mean hours from submission to decision among decided claims |
| High risk | Scores at or above the current configurable demonstration threshold |
| Approval rate | Approved divided by approved plus rejected, expressed as a percentage |
| Policy totals | Category-filtered portfolio for admin. Distinct policies represented in the filtered claim set for other staff. |
