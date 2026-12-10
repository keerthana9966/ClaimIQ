# ClaimIQ implementation and verification status

This application uses synthetic insurance data and simulated policy activation and settlement. The stabilization pass continued the existing project, fixed the gaps found in its core workflows, and added browser, API and provider contract coverage.

## Verified in this environment

| Area | Result |
|---|---|
| Java API | Java 21 Maven package passed all 5 tests |
| Python OCR and fraud | 6 tests passed, including 24 held-out claim score requests and additive TreeSHAP verification |
| Frontend | TypeScript production build passed and 3 Vitest tests passed |
| Browser | 5 Chromium tests passed across all four roles. See docs/browser-verification.json |
| PostgreSQL and pgvector | PostgreSQL 17.6 and pgvector 0.8.7 ran natively. All seven Flyway migrations ran. A synonym-only query retrieved a cited PDF page only for its owner |
| Redis | Redis 7.4.5 ran natively with the API configured for Redis-backed rate limiting |
| MinIO | The pinned April 2025 source ran natively. Verified PDF, PNG and JPEG uploads, OCR, exact-byte retrieval, duplicate rejection, invalid MIME rejection and unauthenticated S3 denial |
| Concurrency | Parallel approvals contending for one policy produced one approval and one HTTP 409. A second settlement attempt also returned 409 |
| Persistence | Restarted PostgreSQL, Redis, MinIO and Spring. A previously created claim returned and its evidence digest matched |
| AI unavailability | The separate outage scenario preserved a reviewable claim with no fabricated risk score and allowed a manual decision |
| Retrieval and provider | All 50 retrieval benchmark cases passed. Java tests exercised disabled provider, allow-listed selections, invalid selections and provider error fallback |
| Local diagnostics | Swagger HTML and OpenAPI JSON responded, and frontend, API and FastAPI readiness endpoints responded |
| Security checks | Source scan detected no obvious production credential patterns. npm audit returned zero advisories for the checked frontend lockfile |

The sandbox blocks network interface enumeration used by MinIO. The native verification build used the same pinned source with a loopback discovery fallback, which was limited to the validation environment. It did not alter the repository's Docker image reference or the S3 storage implementation.

## Remaining verification and scope

- Docker Compose v2.40.3 parsed the configuration. Starting containers failed because the Docker daemon Unix socket is unavailable in this environment. Windows startup and stock container images still require a Docker Desktop run. The Windows script and CI workflow include the commands and persistence checks.
- External LLM support was verified with a mocked HTTP transport. A live call requires an HTTPS endpoint, model ID and provider API key. Local OCR, fraud scoring and retrieval-only mode work without them.
- The ranking uses lightweight feature-hash embeddings and extracted excerpts. Neural embeddings and generated explanatory answers remain outside the current implementation.
- Signed object links, malware scanning, full rendered PDF preview, SMTP delivery, extended dashboards and production-scale load testing remain outside this stabilization pass.
- The existing JDBC implementation and custom React components remain in place. Forecasts, fraud signals and coverage are based on synthetic examples.

See [stabilization audit](docs/STABILIZATION.md), [verification commands](docs/TESTING.md), [deployment](docs/DEPLOYMENT.md), [API timings](docs/api-latency.json), [fraud evaluation](docs/fraud-evaluation.json), and [retrieval evaluation](docs/retrieval-evaluation.json).

## Fraud model study

The original dataset, split and published LightGBM results were preserved. Five model families competed using fold-local resampling and weighting, randomized cross-validation, an independent calibration split, and a validation-selected review threshold. The deployment recipe now builds logistic regression. The API continues to accept legacy LightGBM artifacts.

On the unchanged 1,000-row benchmark, precision moved from .331 to .309, recall from .360 to .459, F1 from .345 to .370 and AP from .331 to .351. The AP difference has a paired 95% interval of −.013 to +.056. The new review threshold reduced illustrative 5:1 cost from 43.6 to 41.4 per 100 claims while producing 44 additional alerts.

[Study report](docs/fraud-study/REPORT.md), [model card](docs/AI_MODEL_CARD.md), and [locked recipe](ai-service/fraud-recipe.json) describe the evaluation and 0–100 index. The findings do not validate performance on real claims.

Regression verification passed for Spring tests, FastAPI tests, frontend tests and build, the API smoke workflow, and the targeted Chromium score and SHAP display. Information request, resubmission and manual rejection passed in the focused integration check. The broader Chromium suite did not pass in one clean sandbox run. See the fraud study report for details. Production React, Spring and database files were unchanged.

## Context-aware Policy Assistant

The backend now resolves a single insurance product, remembers it in an owned conversation, and produces cited policy answers and conditional decimal reimbursement estimates. Groq phrasing uses only approved public numeric facts. The privacy and fallback checks run locally or with a mocked HTTP provider. Flyway V7 adds a nullable context field. The frontend, fraud model, embeddings and Compose configuration are unchanged.

Verified with ten Spring tests, the API smoke suite, and 69 evaluated Copilot cases. See [the Copilot guide](docs/COPILOT.md) and [observed results](docs/copilot-evaluation.json). Docker and live Groq were unavailable in this verification environment.
