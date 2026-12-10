# Security model

- Access tokens are signed HS256 JWTs and validated against current account roles. Refresh tokens are random, hashed at rest, rotated on use, and revoked on logout or role changes.
- Cookie-authenticated writes require a CSRF token. Keep `SECURE_COOKIE=true` and HTTPS outside loopback development.
- Customer resources are scoped to the account. Officer claim access requires assignment, and analyst access requires a fraud alert. Document reads recheck parent claim access.
- Uploads check media signature, MIME, size and per-claim count. Object keys are random UUIDs and the bucket is private. The download route streams an attachment with cache disabled.
- Raw evidence goes only to the internal OCR service. Run document tooling within the intended container boundary and limit access to its service key.
- Public demo passwords, current credentials, sensitive documents, and exported data must never be included in Git. Metrics are derived from synthetic workloads.
- Optional provider-assisted retrieval sends only an explicitly opted-in question and public built-in excerpts. Private documents, uploaded excerpts, and customer claim data remain on the local service.
- The application appends audit records. Stronger production audit retention, at-rest encryption policies, offsite backups, abuse controls and operational monitoring belong in the deployment configuration.

Current scope limitations include rate limiting per source address, with an optional Redis counter and in-process fallback, no malware scanning or signed object-browser links, and role changes that do not revoke an already completed request. Application events are never proof that a person committed insurance fraud.
