# ClaimIQ code walkthrough: one claim end to end

This guide traces a single claim from evidence upload through OCR, fraud scoring, human review, and simulated settlement, including what happens when background processing fails.

## 1. Draft creation and evidence upload

1. **Create a draft:** In the React wizard (`Wizard` in `frontend/src/main.tsx`), submitting step 5 sends `POST /api/v1/claims` to `ClaimsController.draft()` (`backend/src/main/java/com/claimiq/ClaimsController.java`). It verifies the customer owns the policy (`ClaimsController.policy()`), inserts a `DRAFT` row in `claims`, and logs `"Draft created"` via `ClaimsController.history()`.
2. **Upload evidence:** The browser sends `POST /api/v1/claims/{id}/documents` to `Documents.upload()` (`backend/src/main/java/com/claimiq/Documents.java`):
   - `Support.allow(jwt, "CUSTOMER")` and `ClaimsController.access(jwt, id, true)` verify the caller is the claiming customer and lock the claim row (`SELECT ... FOR UPDATE`).
   - `ClaimsController.checkState()` ensures the claim is in `DRAFT` or `ADDITIONAL_INFORMATION_REQUIRED`.
   - File checks enforce `8` bytes to `8 MiB`, match the magic bytes (`%PDF-`, PNG, or JPEG) to the declared `Content-Type`, and run `Documents.validateStructure()` (`%%EOF` check for PDFs; `ImageIO` dimension/pixel limit `<= 24,000,000` and subsampled decode for images).
   - `Support.digest()` computes the SHA-256 hash. Queries reject more than 10 documents on one claim (`400`) or an identical digest already attached to the same claim (`409`).
   - `EvidenceStore.put()` (`backend/src/main/java/com/claimiq/EvidenceStore.java`) writes the bytes to private MinIO/S3 storage (or the local `DOCUMENT_DIR` when `S3_ENDPOINT` is blank). A `TransactionSynchronization` hook calls `EvidenceStore.remove()` if the DB transaction rolls back.
   - The metadata row goes into `claim_documents` and `Support.audit()` records `DOCUMENT_UPLOADED`.

## 2. Submission and background job queueing

`POST /api/v1/claims/{id}/submit` hits `ClaimsController.submit()`:

- Locks the claim row (`ClaimsController.access(jwt, id, true)`) and checks `DRAFT` or `ADDITIONAL_INFORMATION_REQUIRED` (rejecting double-submits with `409 Conflict`).
- Runs `Eligibility.evaluate()` (`backend/src/main/java/com/claimiq/Eligibility.java`), checking 9 rules (`POLICY_ACTIVE`, `INCIDENT_WINDOW`, `SUBMISSION_WINDOW`, `WAITING_PERIOD`, `AVAILABLE_COVERAGE`, `REQUIRED_DOCUMENT`, `DUPLICATE_CLAIM`, `DEDUCTIBLE`, `POSSIBLE_EXCLUSION`) and saving them to `claim_rule_results`.
- Auto-assigns the `CLAIMS_OFFICER` with the fewest open claims if `officer_id` is still null, and records `CLAIM_ASSIGNED`.
- Replaces any old row in `processing_jobs` with a `PENDING` job for `claim_id`.
- Calls `ClaimsController.transition()` to move the claim to `SUBMITTED`, insert a `claim_status_history` row, log `CLAIM_STATUS` in `audit_logs`, and create a customer row in `notifications` (`Support.sendNotification()`)—all in the same transaction.

## 3. Asynchronous OCR and fraud scoring

Every 3 seconds after the previous run finishes, `Processing.process()` (`backend/src/main/java/com/claimiq/Processing.java`, `@Scheduled(fixedDelay = 3000)`) polls `processing_jobs`:

1. **Job leasing:** Selects one row where `state IN ('PENDING', 'PROCESSING') AND run_after <= current_timestamp`, then atomically sets `state = 'PROCESSING'`, `attempts = attempts + 1`, and a 15-minute lease (`run_after = now + 15m`).
2. **Start verification (`Processing.assess()`):** Inside `TransactionTemplate`, locks the claim and transitions `SUBMITTED` → `DOCUMENT_VERIFICATION`.
3. **OCR extraction (`POST /ocr`):** For each document with `extraction == null`, `Processing.assess()` reads the bytes via `EvidenceStore.read()` and sends them with the `X-Service-Key` header via `Processing.call(..., tolerateUnreadable = true)` to FastAPI (`ai-service/app.py`):
   - `internal()` checks `X-Service-Key` using constant-time comparison (`secrets.compare_digest`).
   - `ocr()` streams up to 8 MiB and calls `extract()` in a thread pool:
     - PDFs run `pdftotext` on pages 1–3; if blank, `pdftoppm` renders page 1 to PNG and `tesseract` runs OCR.
     - PNG/JPEG images are checked against the 24M pixel limit, downscaled to at most `2200x2200` with Pillow, and passed to `tesseract`.
   - `parse_invoice()` extracts `invoice_number`, `invoice_date`, `merchant`, `total`, `tax`, and `reference` with regexes.
   - `Processing.assess()` writes the JSON to `claim_documents.extraction` (only if `reviewed = false`).
4. **Feature assembly:** `Processing.assess()` computes cross-claim duplication (`claim_documents` with matching SHA-256 `digest` on any other `claim_id`), invoice total mismatch (`> ₹1` difference from `claims.amount`), `previous_claims`, `policy_age`, `missing` required document flag, `submission_delay`, and reads `settings.high_risk` (default `70`).
5. **Fraud scoring (`POST /risk`):** `Processing.call(..., tolerateUnreadable = false)` sends those features to `risk()` in `ai-service/app.py`:
   - `artifact()` loads `ai-service/artifacts/fraud.joblib`.
   - `transform()` and `calibrated()` (`ai-service/fraud_model.py`) compute calibrated probability; `risk_index()` maps it to `1–100` where the locked cutoff equals `70`.
   - `explain()` computes exact interventional linear SHAP values against a 32-row training reference, and `risk()` returns the top 4 features by absolute `log_odds_contribution`.
6. **Persist and route:** Inside a transaction, `Processing.assess()` checks the claim is still in `DOCUMENT_VERIFICATION`, writes `fraud_assessments` and `claims.risk_score`, creates/reopens an `OPEN` row in `fraud_alerts` if `risk >= threshold`, audits `FRAUD_ASSESSED`, transitions the claim to `FRAUD_REVIEW` (if `risk >= threshold`) or `UNDER_REVIEW`, and marks `processing_jobs` as `DONE`.

## 4. What happens when a job fails

- **Unreadable file (`422` from `/ocr`):** `Processing.call()` has `tolerateUnreadable = true` for OCR, so instead of failing the job it stores `{"ocr_error":"Manual review required"}` and continues to risk scoring.
- **AI outage, timeout (`28s`), or invalid `/risk` payload:** `Processing.process()` catches `Exception` and calls `Processing.retry(id)`:
  - If `attempts < 3`, it resets `state = 'PENDING'` and sets `run_after` to `5 * attempts` seconds in the future (`5s` after attempt 1, `10s` after attempt 2).
  - On the 3rd failure (`attempts >= 3`), it marks `processing_jobs.state = 'PENDING_MANUAL'`, transitions `DOCUMENT_VERIFICATION` → `UNDER_REVIEW` with `"Automated assessment pending. Manual review is available."`, and writes `PROCESSING_UNAVAILABLE` (`"Retry limit reached"`) to `audit_logs`.
  - When a `CLAIMS_OFFICER` opens the claim, `Operations.claimAssessment()` returns `{"state": "PENDING_MANUAL"}` so the UI shows the pending status while still allowing manual evidence inspection, eligibility review, and a claim decision.
- **Server crash mid-job:** Because `Processing.process()` sets a 15-minute `run_after` lease before running `assess()`, another worker (or restarted server) picks up the `PROCESSING` job once the lease expires.

## 5. Fraud review, officer decision, and settlement

1. **Optional fraud triage:** If routed to `FRAUD_REVIEW`, a `FRAUD_ANALYST` opens `Fraud` (`frontend/src/main.tsx`) and submits notes to `Operations.investigate()` (`backend/src/main/java/com/claimiq/Operations.java`). Calling `POST /api/v1/fraud/alerts/{id}/resolve` saves the note in `investigation_notes`, marks the alert `RESOLVED`, and transitions the claim to `UNDER_REVIEW`.
2. **Officer review:** A `CLAIMS_OFFICER` opens `ClaimDetail` (`frontend/src/main.tsx`) and can correct OCR fields (`PATCH /api/v1/claims/{id}/documents/{document}` → `Documents.verify()`, setting `reviewed = true`) or request more documents (`POST /api/v1/claims/{id}/request-information` → `ClaimsController.requestInfo()`, moving the claim to `ADDITIONAL_INFORMATION_REQUIRED`).
3. **Decision:** `POST /api/v1/claims/{id}/decision` hits `ClaimsController.decide()`:
   - Locks both the claim row and the `insurance_policies` row (`FOR UPDATE`).
   - Computes `eligible = Eligibility.afterDeductible(requested, deductible)` (`max(0, requested - deductible)`).
   - Validates `REJECTED` (`amount == 0`), `APPROVED` (`amount == eligible`), or `PARTIALLY_APPROVED` (`0 < amount < eligible`).
   - Subtracts already-approved unsettled claims (`APPROVED` / `PARTIALLY_APPROVED`) on the same policy from `remaining` to verify enough unreserved coverage exists (returning `409 Conflict` if two concurrent approvals contend for the same balance).
   - Saves `approved`, `decided_at`, and transitions the claim via `ClaimsController.transition()`.
4. **Settlement:** `POST /api/v1/claims/{id}/settle` hits `ClaimsController.settle()`:
   - Locks the claim row and checks `APPROVED` or `PARTIALLY_APPROVED` (`409` on a second settle call).
   - Executes `UPDATE insurance_policies SET remaining = remaining - ? WHERE id = ? AND remaining >= ?` (`409` if `changed != 1`).
   - Calls `ClaimsController.transition()` to mark the claim `SETTLED`, record history and audit log, and notify the customer—all atomically.
