# Stabilization audit

| Priority | Finding | Change |
|---|---|---|
| P0 | Chat always used retrieval-only mode despite provider settings | Connect the selector, require per-question opt-in, restrict input to public built-in excerpts, and validate passage IDs |
| P0 | Claims could approve independently against the same remaining coverage | Lock the policy row and account for approved-but-unsettled reservations |
| P0 | A file with a valid header could be corrupt or declare enormous image dimensions | Decode images under pixel limits and check PDF trailers before storage |
| P1 | Vector candidates still needed literal word matches | Add owner-filtered pgvector fallback with a similarity floor and preserve citations |
| P1 | Compose did not wait for the model before starting the API | Add AI readiness checks and verify gateway health |
| P1 | Restarts had no byte-level persistence test | Record an authenticated evidence digest and compare it after restart |
| P1 | Several role actions and failure cases lacked automated coverage | Add information requests, rejection, investigation notes, scoped retrieval, admin actions, concurrent approval, and AI outage scenarios |
| P2 | Frequently queried data lacked supporting indexes | Index policy reservations, evidence lookup, status history, and job polling |

## Security and performance review

The API verifies the JWT signature, issuer, expiration, and current account role. Refresh tokens are hashed and rotated. Authorization applies before evidence retrieval, claim transitions, and assistant conversation access. Analytics filters use bound SQL parameters. React renders catalog descriptions as text. Uploads are scoped to claim ownership and validated before storage.

The API latency report covers a local workflow sample including one concurrent approval race. Authentication timings include BCrypt. Asynchronous worker time is excluded from request timings. These figures do not establish throughput under load.

The MinIO adapter uses private object access and authorization via the API. PDF inspection is bounded to a trailer check at upload and limited page processing in the OCR service. Malware scanning and production-scale security testing remain separate work.

## Differences from the original project brief

The existing Spring JDBC and custom React UI are retained. Classifier evaluation uses synthetic data. Vector lookup uses a synonym-aware feature-hash embedding and cosine distance over scoped rows. Provider-assisted answers select verified excerpts. Product management supports creation and listings, and existing product terms remain available. Financial actions are simulations.
