# Verification

Install the prerequisites listed in the deployment guide. The local integration runner starts isolated, disposable services. Run it from the repository root after installing the dependencies.

```bash
mvn -f backend/pom.xml clean verify
pip install -r ai-service/requirements.txt pytest==8.4.2 httpx==0.28.1
python3 ai-service/fraud_study.py --deploy-recipe ai-service/fraud-recipe.json --artifacts ai-service/artifacts
python3 -m pytest ai-service
npm --prefix frontend ci
npm --prefix frontend run build
npm --prefix frontend test
npx --prefix frontend playwright install chromium
tests/run-local.sh api
tests/run-local.sh browser
```

The API smoke test checks registration, scope boundaries, OCR, model scoring, analyst routing, rule output, officer decision, idempotent coverage deduction, timeline, notifications, analytics, audit, and retrieval. The browser suite checks the customer, officer, analyst, and admin flows, and verifies a different customer's access is denied.

Reports are written to Maven Surefire, Playwright JSON, and the retrieval evaluation document. The synthetic retrieval benchmark measures Recall@3, matching citation and excerpt rates, abstention on six designated questions, and median latency against a local service.

## Recorded local results

| Check | Result |
|---|---|
| Java 21 Maven package | Passed, including 5 Java tests |
| Python OCR and inference | 6 tests passed |
| React TypeScript production build and Vitest | Build passed and 3 tests passed |
| Chromium workflows | 5 tests passed across all four roles |
| Native service smoke | PostgreSQL 17.6, pgvector 0.8.7, Redis 7.4.5, and MinIO passed workflow and restart-persistence checks |
| Frontend dependency audit | 0 advisories returned by the npm audit run |
| Policy retrieval benchmark | 50 queries, including 44 answerable and 6 unanswerable |
| AI outage | Manual decision remained available after retries exhausted |
| Docker Compose | CLI 2.40.3 parsed the file. The daemon socket was blocked. |

The [browser report](browser-verification.json) contains recorded case durations. The [retrieval report](retrieval-evaluation.json) contains results and timing for individual questions.

## Stabilization checks

```bash
python -m pytest ai-service
npm --prefix frontend run build
npm --prefix frontend test
tests/run-local.sh browser
tests/run-local.sh api
AI_URL=http://127.0.0.1:18999 tests/run-local.sh failure
```

The failure test points to an unused local port. It checks that the worker leaves the claim reviewable with an unset fraud score. The API smoke test can run against Compose with DEMO_PASSWORD and KNOWLEDGE_VECTOR=true exported. Use an isolated demo database because the tests create data and change the fraud threshold.

```bash
python3 tests/persistence_api.py record /tmp/claimiq-persistence.json
docker compose restart postgres redis minio backend
docker compose up -d --wait
python3 tests/persistence_api.py verify /tmp/claimiq-persistence.json
```

## Fraud model display check

After generating the selected model artifact and installing the frontend test dependencies, run:

```bash
tests/run-local.sh fraud-browser
```

The check creates a synthetic claim, obtains the real backend assessment, signs in as an officer in Chromium, and compares the visible score, model version and four signed SHAP contributions against the API response.
