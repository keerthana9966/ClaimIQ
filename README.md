# ClaimIQ

*Smarter Claims. Faster Decisions. Trusted Intelligence.*

ClaimIQ is a portfolio application for simulated insurance operations. A customer can activate coverage, file a claim with evidence, and track its decision. Claims officers review evidence and eligibility, fraud analysts investigate flagged claims, and administrators manage operations and reporting.

> **Synthetic simulation notice:** All insurance products, policies, claims, invoices, fraud labels, and settlement transactions in ClaimIQ are synthetic data and simulated workflows. No real insurer data or financial payouts are used.

## The problem

Insurance claim workflows span document intake, policy eligibility rules, OCR extraction, fraud triage, settlement accounting, and policyholder questions. Coupling slow OCR or ML calls to HTTP requests creates timeouts, naive settlement updates risk double-spending coverage under concurrent approvals, and unconstrained LLM responses can invent policy terms.

## The solution

ClaimIQ separates a transactional Java 21 / Spring Boot core from a stateless Python FastAPI intelligence service:

- **Immediate claim intake with leased background jobs:** Submissions commit eligibility findings and a `PENDING` job in one transaction, while a scheduled worker leases jobs for Tesseract/Poppler OCR and calibrated fraud scoring (`PENDING_MANUAL` fallback if the AI service is unavailable).
- **Concurrency-safe decisions and settlements:** Row locks (`SELECT ... FOR UPDATE`) and conditional balance updates prevent double submissions, over-reserved approvals, and duplicate settlements.
- **Human-in-the-loop fraud triage:** A validation-selected model assigns a 1–100 review-priority index with four signed SHAP contributions to route alerts to analysts—never to auto-reject claims.
- **Retrieval-first Policy Assistant:** Answers come from database schedules and owner-scoped uploaded PDFs with `[source, p. page]` citations, plus an optional HTTPS provider restricted to approved schedule wording.

## Features and screenshots

- **Customer portal and live timeline:** Activate simulated plans, submit claims through a 5-step wizard, upload PDF/PNG/JPEG evidence (SHA-256 hashed), and track every status change.

  ![ClaimIQ customer claim timeline](docs/screenshots/claim-timeline.png)

- **Officer review and transactional settlement:** Inspect 9 deterministic eligibility rules, edit or verify OCR-extracted invoice fields, view risk factors, approve (with deductible and coverage checks), or request more information.
- **Fraud analyst triage:** Review high-risk alerts, inspect signed SHAP log-odds contributions, record investigation notes, and return cleared claims to officer review.

  ![ClaimIQ fraud analyst investigation](docs/screenshots/fraud-investigation.png)

- **Role-scoped analytics, CSV export, and audit log:** Filter KPIs and seven charts by date, category, status, and minimum risk, export filtered claims as CSV, and inspect immutable audit entries.

  ![ClaimIQ operations dashboard](docs/screenshots/operations-overview.png)

- **Policy Assistant (ClaimIQ Copilot):** Ask coverage, deductible, document, or conditional reimbursement questions with persisted conversation history, source citations, and private owner-scoped PDF retrieval.

  ![ClaimIQ Policy Assistant](docs/screenshots/policy-assistant.png)

## Key engineering decisions and trade-offs

| Decision | Why | Trade-off |
|---|---|---|
| **Modular Spring monolith + FastAPI AI service** | Policy, claim, audit, and notification rows commit in one ACID transaction while isolating Python OCR/ML dependencies (`tesseract`, `poppler`, `scikit-learn`). | Adds internal HTTP calls and retry handling between Java and Python instead of a single runtime. |
| **PostgreSQL-backed `processing_jobs` table instead of a message broker** | 15-minute job leases and bounded retries (`3` attempts -> `PENDING_MANUAL`) recover crashed jobs without running RabbitMQ or Kafka. | 3-second `@Scheduled` polling adds slight latency compared with push-based queues. |
| **Explicit `JdbcTemplate` SQL instead of JPA/ORM** | Makes `SELECT ... FOR UPDATE` row locks, conditional `remaining >= ?` updates, and analytics aggregations explicit and easy to audit. | More manual SQL mapping and dialect care between H2 (tests) and PostgreSQL (production). |
| **Validation-selected Logistic Regression (5:1 miss/alert cost) for review routing only** | Calibrated probabilities and exact linear SHAP explanations (`docs/fraud-study/REPORT.md`); on 5,000 synthetic rows, paired AP change vs. LightGBM was inconclusive (`-0.013` to `+0.056`), so scores prioritize review rather than auto-rejecting. | Extra 44 alerts per 1,000 claims on the benchmark vs. original LightGBM require analyst review capacity. |
| **Retrieval-first Copilot with constrained optional LLM** | Prevents fabricated policy terms by grounding answers in schedules/owner-scoped PDFs and restricting any external provider to approved sentences (`AnswerGenerator`). | Cannot answer open-ended general insurance questions outside seeded schedules and uploaded PDFs. |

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

## Policy Assistant

The contextual Copilot supports cited answers, conditional reimbursement estimates and local private lookups. See the [Copilot guide](docs/COPILOT.md) for configuration, evaluation and the backend-only Docker rebuild.
