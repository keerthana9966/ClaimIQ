# ClaimIQ

*Smarter Claims. Faster Decisions. Trusted Intelligence.*

ClaimIQ is a portfolio application for simulated insurance operations. A customer can activate coverage, file a claim with evidence, and track its decision. Claims officers review evidence and eligibility, fraud analysts investigate flagged claims, and administrators manage operations and reporting.

## Quick start

On Windows, open Docker Desktop in Linux container mode and run the included script in PowerShell:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-windows.ps1 -EnableDemoAccounts
```

For manual setup:


1. Install Docker with the Compose plugin.
2. Copy `.env.example` to `.env`. Generate unique values for `JWT_SECRET` (32+ bytes), `AI_KEY` (24+ bytes), `DB_PASSWORD`, and `S3_SECRET_KEY`. Use a locally generated `DEMO_PASSWORD` of 12–72 ASCII characters to enable the four demo accounts.
3. Run `docker compose up --build --wait`, then open <http://localhost:5173>.
4. To try OCR, upload [the synthetic hospital invoice](datasets/invoices/hospital-demo.png) against a ₹12,000 Health Essential claim. The plan has a ₹1,000 deductible.

| Role | Demo email |
|---|---|
| Customer | `customer@claimiq.test` |
| Claims officer | `claims_officer@claimiq.test` |
| Fraud analyst | `fraud_analyst@claimiq.test` |
| Admin | `admin@claimiq.test` |

All demo accounts use the password you set in `DEMO_PASSWORD`. To populate a dedicated demo database with example claims, run `python3 scripts/demo-data.py --demo-only` with `DEMO_PASSWORD` exported. Demo seeding is disabled when the Spring profile includes `prod`. Policy purchase and settlement are simulations. All supplied invoices, training rows, and screenshots use synthetic data.

The backend products endpoint is <http://localhost:8080/api/v1/products>. OpenAPI JSON is at <http://localhost:8080/v3/api-docs>, and the AI readiness endpoint is at <http://localhost:8000/ready>. To avoid host port clashes with another local app, set `WEB_PORT` (default `5173`), `API_PORT` (default `8080`), and `AI_PORT` (default `8000`) in `.env` before starting Docker Compose.

## What you can demonstrate

- Four role-specific workspaces with backend permission and ownership checks.
- Versioned Spring REST API, Flyway migrations, and transactional claim decisions and settlements.
- Evidence upload, SHA-256 duplicate indicators, private storage, Tesseract OCR, and officer correction of extracted fields.
- Persisted, retryable OCR and fraud jobs. Submission does not wait for the worker. A failed assessment remains pending for manual review.
- Reproducible fraud model training and signed SHAP explanations. Fraud alerts lead to analyst review.
- Policy retrieval with source citations, conversation history, customer-scoped claim lookup, and optional provider-assisted excerpt selection.
- Database-backed metrics, chart filters, CSV export, timeline, notifications, and an audit history.

## Architecture

```mermaid
flowchart LR
    UI["React workspace"] --> API["Spring Boot API"]
    API --> DB["PostgreSQL / H2"]
    API --> Files["Private MinIO / local volume"]
    DB --> Worker["Persisted processing jobs"]
    Worker --> AI["FastAPI OCR and fraud"]
    AI --> Model["Fraud model artifact"]
```

See [architecture](docs/ARCHITECTURE.md), [database design and ER diagram](docs/DATABASE_DESIGN.md), [API guide](docs/API_DOCUMENTATION.md), [business rules](docs/BUSINESS_RULES.md), [testing](docs/TESTING.md), and [deployment](docs/DEPLOYMENT.md).

## Verified status

The native stack passed PostgreSQL and pgvector migrations, a Redis-backed API run, private MinIO evidence tests and restart persistence. Java, Python, frontend and Chromium results are recorded in [testing](docs/TESTING.md). [PROGRESS.md](PROGRESS.md) records the native MinIO validation adjustment and the remaining Docker Desktop and live provider verification.

## Verification and portfolio

- [Fraud study and held-out evaluation](docs/fraud-study/REPORT.md), [model card](docs/AI_MODEL_CARD.md), and [original baseline](docs/fraud-evaluation.json)
- [Retrieval benchmark](datasets/retrieval_benchmark.json) and [measured results](docs/retrieval-evaluation.json)
- [Demo walkthrough](docs/DEMO_SCRIPT.md)
- [Interview guide and resume bullets](docs/INTERVIEW_GUIDE.md)
- [Implementation status and remaining work](PROGRESS.md)

![ClaimIQ operations dashboard](docs/screenshots/operations-overview.png)

![ClaimIQ customer claim timeline](docs/screenshots/claim-timeline.png)

## Policy Assistant

The contextual Copilot supports cited answers, conditional reimbursement estimates and local private lookups. See the [Copilot guide](docs/COPILOT.md) for configuration, evaluation and the backend-only Docker rebuild.
