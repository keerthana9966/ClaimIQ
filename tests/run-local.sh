#!/usr/bin/env bash
# Use an isolated demo database. Set JDBC_URL only for a disposable verification database.
set -euo pipefail
cd "$(dirname "$0")/.."
root="$PWD"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:--Xms64m -Xmx320m -XX:ActiveProcessorCount=2}"
export OMP_NUM_THREADS="${OMP_NUM_THREADS:-2}"
export OPENBLAS_NUM_THREADS="${OPENBLAS_NUM_THREADS:-2}"
export AI_KEY="${AI_KEY:-$(openssl rand -hex 24)}"
export JWT_SECRET="${JWT_SECRET:-$(openssl rand -hex 32)}"
export DEMO_PASSWORD="${DEMO_PASSWORD:-$(openssl rand -hex 16)}"
export SECURE_COOKIE=false
export JDBC_URL="${JDBC_URL:-jdbc:h2:mem:claimiq;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1}"
export DOCUMENT_DIR="$(mktemp -d)"
export MODEL_PATH="$root/ai-service/artifacts/fraud.joblib"
export SCREENSHOT_DIR="$root/docs/screenshots"
export AI_URL="${AI_URL:-http://127.0.0.1:8000}"
logs="$(mktemp -d)"
echo "Service logs: $logs"
pids=()
cleanup(){ for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done; rm -rf "$DOCUMENT_DIR"; }
trap cleanup EXIT
python3 -m uvicorn app:app --app-dir ai-service --host 127.0.0.1 --port 8000 > "$logs/ai.log" 2>&1 &
pids+=("$!")
java -jar backend/target/claimiq-0.1.0.jar > "$logs/api.log" 2>&1 &
pids+=("$!")
node frontend/node_modules/vite/bin/vite.js frontend --config frontend/vite.config.js --host 127.0.0.1 > "$logs/web.log" 2>&1 &
pids+=("$!")
for url in http://127.0.0.1:8000/health http://127.0.0.1:8080/actuator/health http://127.0.0.1:5173/api/v1/products; do
  for attempt in $(seq 1 45); do
    if curl -fsS "$url" >/dev/null 2>&1; then break; fi
    sleep 1
  done
  curl -fsS "$url" >/dev/null
done
python3 scripts/evaluate_retrieval.py
case "${1:-browser}" in
  browser) (cd frontend && npx playwright test);;
  api) python3 tests/smoke_api.py;;
  failure) python3 tests/failure_api.py;;
  fraud-browser) node tests/fraud-browser.mjs;;
  *) echo "Expected browser, api, failure, or fraud-browser mode" >&2; exit 2;;
esac
