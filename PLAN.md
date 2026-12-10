# ClaimIQ implementation plan

1. Establish a Java 21 Spring Boot API, React workspace, Flyway migrations, and authenticated role-specific navigation.
2. Implement product catalog, simulated policy activation, drafts, claim transitions, eligibility, assignment, decisions, settlement, and audit.
3. Persist private evidence and process OCR and duplicate hashes asynchronously.
4. Generate synthetic data, train and compare models, and triage flagged claims for human review.
5. Add policy passage retrieval, citations, access checks, and offline evaluation.
6. Add scoped operational reporting, CSV exports, and persistent notifications.
7. Validate service integration and role boundaries, then package reproducible deployment and portfolio documentation.

## Validation gates

- Verify authentication against real access tokens and cookies. Then check ownership and role boundaries through the external API.
- Run actual OCR over the synthetic invoice. Confirm the evidence remains private and a failed inference leaves a usable review workflow.
- Record classifier metrics from the held-out partition and assistant metrics from the 50-question benchmark. Keep synthetic-data caveats beside both reports.
- Exercise the four personas in a headless browser and confirm transactional settlement against a real PostgreSQL process.
- Package the repository without local secret files, downloaded dependencies or transient build artifacts.

## Stabilization release

The [stabilization audit](docs/STABILIZATION.md) records fixed priorities. Remaining verification is to run the stock Compose images on a Docker-enabled host and, when credentials are available, exercise the live optional LLM provider. See [PROGRESS.md](PROGRESS.md) for the native results.
