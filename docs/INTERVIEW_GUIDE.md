# ClaimIQ portfolio guide

## ATS-friendly resume bullets

- Built a four-role insurance claims platform using Java 21, Spring Boot, React, and SQL, supporting simulated policy activation, evidence intake, officer decisions, and transaction-safe settlements.
- Implemented an asynchronous FastAPI evidence and fraud pipeline with Tesseract OCR, file hashing, validation-selected risk scoring, and signed SHAP explanations for analyst review.
- Developed a citation-based policy assistant and role-scoped operations dashboards with CSV export, audit logs, and automated coverage of authorization and claim workflows.

## Technical interview practice

| Question | Answer |
|---|---|
| 1. Why keep the core as a modular monolith? | Policy coverage, the claim state, notifications and the audit event can commit together. |
| 2. Why run the AI in Python? | Its OCR and ML dependencies can change independently, while Java remains the owner of claim decisions. |
| 3. Which part is asynchronous? | The backend stores a processing job during submission and a scheduled worker leases it for OCR and scoring. |
| 4. What happens if the job crashes? | Its lease expires, so a later worker can retry it. Bounded failures move the claim to human review with a pending assessment. |
| 5. How is a repeated submit handled? | A row lock protects the state read and the transition rejects an already submitted claim. |
| 6. How is duplicate settlement prevented? | The settled state and conditional coverage update are checked within the same transaction. |
| 7. Why use BigDecimal? | It preserves decimal arithmetic for INR amounts and aligns with SQL NUMERIC. |
| 8. How does a customer prove ownership? | The API derives the customer ID from the JWT subject and checks the requested resource against it. |
| 9. How is officer access different? | The backend checks that the claim is assigned to the requesting officer. |
| 10. What does the analyst control? | The analyst investigates alerts, records notes, and can return a claim to officer review. |
| 11. How are admin UI actions secured? | Spring Security restricts `/api/v1/admin/**` to `ADMIN` and `/api/v1/fraud/**` to `ADMIN`/`FRAUD_ANALYST`; `Support.allow` enforces `ADMIN` on controller endpoints outside `/admin/**` (such as product creation, assignment, and knowledge ingestion) as well as role rules on shared routes. |
| 12. Why short-lived access tokens? | They reduce how long a stolen bearer token is useful. The decoder also checks current account roles. |
| 13. How is refresh replay limited? | The server stores the token digest and deletes the old row when issuing a replacement. |
| 14. Why use CSRF protection? | Browsers automatically send the refresh cookie. A token header is required for auth POSTs. |
| 15. Where is raw evidence stored? | A private MinIO or S3-compatible bucket in configured mode, or a private local directory in development. |
| 16. What is a document digest used for? | It catches repeat uploads to the same claim and feeds the cross-claim duplication signal. |
| 17. Why keep OCR fields editable? | OCR and field parsing can misread invoices. Officers may correct values and mark the extraction reviewed. |
| 18. Which model candidates were compared? | Logistic Regression, Random Forest, LightGBM, XGBoost and CatBoost, with weighting and fold-local oversampling compared. |
| 19. How are thresholds chosen in evaluation? | On the 500-row operating-point validation partition, unique score cutoffs are searched to minimize a 5:1 cost (`fp + 5 * fn`, preferring recall on ties); among models within 1 cost unit per 100 claims of the best validation cost, highest validation Average Precision wins. |
| 20. Which metric matters with imbalance? | Average precision summarizes precision-recall tradeoffs across thresholds; the confusion matrix gives operating-point counts. |
| 21. What does a SHAP contribution mean? | It attributes a signed change from reference log-odds to an input feature. |
| 22. Why shouldn't the risk score reject claims? | The model is training-data dependent, evaluated on synthetic data, and intended only for review prioritization. |
| 23. How do assistant citations work? | `Assistant` appends `[source, p. page]` to the answer and returns `sources` (`source`, `page`, `section`, `text`). For uploaded PDFs the answer includes the verbatim excerpt; the UI also lists `source · p. page` under `Sources for the latest answer`. |
| 24. When would the assistant abstain? | When neither lexical matching nor the optional pgvector cosine-distance pass (`<= 0.48`) finds a visible passage, when prompt-injection patterns match, when a plan is ambiguous or unknown, or when a coverage question does not match the schedule. |
| 25. How is private retrieval scoped? | Owner predicates filter database candidates before lexical ranking and vector comparison. |
| 26. How is external provider output constrained? | `Assistant` uses `AnswerGenerator` (note `PassageSelector` exists as a tested component but is not wired into `Assistant`), sending only public seed `LIMIT`/`DEDUCTIBLE` facts and `validAnswers` and accepting only `"S1"` with a verbatim match in `approvedSentences`. |
| 27. Which business event drives notifications? | Policy activation, cancellation, claim state transitions, and scheduled expiry/7-day expiry reminders (`PolicyMaintenance`) create durable notification rows inside their transactions. |
| 28. How do you define approval rate? | Approved, partially approved, and settled counts divided by those outcomes plus rejections. |
| 29. Why JDBC for this implementation? | Explicit SQL makes the locking, guarded updates and reporting queries easy to inspect. |
| 30. What does the deployment test cover? | The CI Compose job builds images, starts the dependency graph, checks gateway/OpenAPI/AI health and `pgvector`, runs `tests/smoke_api.py`, and verifies claim/evidence persistence across container restarts (`tests/persistence_api.py`). |
| 31. What do you test outside the browser? | MockMvc tests permissions, token rotation, eligibility and settlement. Pytest exercises OCR, inference and validation. |
| 32. What would you validate before real deployment? | Threat model, tenant boundaries, malware handling, evidence retention, operational availability, real model performance, and domain-specific workflows. |
