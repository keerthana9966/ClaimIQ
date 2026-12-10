# Deployment

## Local Compose

Copy `.env.example` to `.env` and set unique secrets. Start with `docker compose up --build --wait`. Open <http://localhost:5173>. Compose uses PostgreSQL with pgvector, MinIO, Redis, FastAPI, Spring Boot, and an Nginx gateway. PostgreSQL, MinIO and Redis stay on the Compose network. FastAPI and the Spring API publish loopback ports for local diagnostics. PostgreSQL and MinIO use persistent volumes.

## Windows PowerShell

Start Docker Desktop in Linux container mode. Extract the project and open PowerShell in the folder containing `docker-compose.yml`.

```powershell
docker info --format '{{.OSType}}'
docker compose version
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-windows.ps1 -EnableDemoAccounts
```

The script generates a new `.env` when absent and leaves existing settings intact. Read the generated `DEMO_PASSWORD` locally and use it for all four demo accounts. If startup fails, run `docker compose ps` and `docker compose logs --tail 150`. Use `docker compose stop` to pause services and keep their databases and evidence.

| Endpoint | Loopback URL |
|---|---|
| Frontend | <http://localhost:5173> |
| API | <http://localhost:8080/api/v1/products> |
| Swagger | <http://localhost:8080/swagger-ui/index.html> |
| AI liveness | <http://localhost:8000/health> |
| AI readiness | <http://localhost:8000/ready> |

## Optional LLM provider

Set `LLM_URL` to an OpenAI-compatible HTTPS chat completions endpoint, and set `LLM_MODEL` and `LLM_API_KEY`. Enable provider use for an individual question in Copilot. The provider selects from public built-in excerpts. Uploaded PDF content and account-specific data are kept in local retrieval. Missing configuration, malformed responses and provider errors fall back to retrieval-only mode. Local fraud scoring and OCR do not require this provider.

## Local development without Docker

Requirements are Java 21 JDK, Maven 3.9+, Node 22, Python 3.11, Tesseract, and Poppler. Export `JWT_SECRET`, `AI_KEY`, `SECURE_COOKIE=false`, and optionally `DEMO_PASSWORD`. This mode defaults to persistent H2 and the local evidence directory.

```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r ai-service/requirements.txt
python3 ai-service/fraud_study.py --deploy-recipe ai-service/fraud-recipe.json --artifacts ai-service/artifacts
MODEL_PATH=ai-service/artifacts/fraud.joblib python3 -m uvicorn app:app --app-dir ai-service
```

Run these in separate terminals with the same environment:

```bash
mvn -f backend/pom.xml spring-boot:run
npm --prefix frontend ci
npm --prefix frontend run dev
```

For local PostgreSQL, configure `JDBC_URL`, `DB_USER`, and `DB_PASSWORD`. If the database can create pgvector, set `SPRING_FLYWAY_LOCATIONS=classpath:db/migration,classpath:db/postgresql` and `KNOWLEDGE_VECTOR=true`. For S3-compatible storage, provide `S3_ENDPOINT`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `S3_REGION`, and `S3_BUCKET`. Enable `S3_CREATE_BUCKET` only for an account intended to provision buckets.

## Hosted options

AWS mapping is an HTTPS web gateway plus Spring and AI containers on ECS, private PostgreSQL on RDS, a private S3 bucket, and an optional managed Redis. Provision credentials with the cloud secret system and keep AI off the public network. Use a database migration identity authorized to install vector when supported.

For a budget demo, the React build can run on Vercel with same-origin API rewrites, and the Java and Python applications can run on container hosts with a managed database and S3-compatible storage. Preserve the browser-visible origin for refresh cookies. Evidence and PostgreSQL persistence require durable backing services.

Start with approximately 2–4 vCPU and 4–8 GB RAM across the demo stack, then measure under realistic OCR traffic. Hosting cost depends on region, minimum instance sizes, database plan, evidence storage and egress. A live cloud deployment and price quote are outside this repository.
