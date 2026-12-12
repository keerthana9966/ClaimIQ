# ClaimIQ 2–3 minute demo walkthrough

All data, policies, invoices, fraud labels, and settlements in this walkthrough are **synthetic**.

## Before recording (port `5273`)

1. Start ClaimIQ on host port `5273` (`WEB_PORT=5273`, `API_PORT=8180`, `AI_PORT=8100` in `.env`):

   ```powershell
   powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\start-windows.ps1
   ```

2. Seed realistic demo data (creates simulated policies and 5 claims: `SETTLED`, `REJECTED`, `ADDITIONAL_INFORMATION_REQUIRED`, `DRAFT`, and `FRAUD_REVIEW`) using `DEMO_PASSWORD` from `.env`:

   ```powershell
   $env:WEB_URL = 'http://127.0.0.1:5273'
   $env:DEMO_PASSWORD = (Select-String -LiteralPath '.\.env' -Pattern '^DEMO_PASSWORD=(.+)$').Matches[0].Groups[1].Value
   python .\scripts\demo-data.py --demo-only
   ```

> **Note for live submission during the demo:** `scripts/demo-data.py --demo-only` attaches `datasets/invoices/hospital-demo.png` to four claims on `customer@claimiq.test`. Because cross-claim SHA-256 duplicate detection and `prior_claim_count` feed the fraud model, submitting another claim on `customer@claimiq.test` with `hospital-demo.png` scores `96 / 100` and routes straight to **Fraud Review** (`71 / 100` even with a non-duplicate invoice). To demonstrate the routine **Under Review → Approved → Settled** path live after seeding, register a fresh customer at `http://localhost:5273/register` and attach `datasets/invoices/hospital-demo.jpg` (or `.pdf`) if unused, or use the pre-seeded claims directly.

## Walkthrough script (2–3 minutes)

1. **0:00 – 0:45 · Customer intake (`http://localhost:5273`)**
   - Register a new customer (or sign in as `customer@claimiq.test` on a clean database), open **Insurance plans**, and click **Activate simulated policy** on **Health Essential** (₹5,00,000 coverage, ₹1,000 deductible).
   - Open **New claim**, enter today's date, `₹12,000`, attach `datasets/invoices/hospital-demo.jpg` (or `hospital-demo.png` on a fresh database), and click **Submit claim**.
   - Point out on the **Claim timeline** that eligibility rules and a `PENDING` `processing_jobs` row committed immediately while OCR and risk scoring run asynchronously (`Draft → Submitted → Document Verification → Under Review`).

2. **0:45 – 1:35 · Claims officer review & settlement (`claims_officer@claimiq.test`)**
   - Sign in as `claims_officer@claimiq.test` and open the submitted claim.
   - Show the 9 **Eligibility report** rules, the OCR-extracted fields (`DEMO-2026-014`, `12000.00`) in **Supporting documents** (editable via **Review extracted fields**), and the **Fraud assessment** (`25 / 100 · Low`, `synthetic-study-v2`, 4 signed SHAP contributions).
   - Record **APPROVED** for `11000` (after the ₹1,000 deductible), then click **Settle claim** to atomically deduct ₹11,000 from remaining policy coverage.

3. **1:35 – 2:10 · Fraud analyst investigation (`fraud_analyst@claimiq.test`)**
   - Sign in as `fraud_analyst@claimiq.test` and open **Fraud alerts**.
   - Select the seeded **Open** alert (`CLM-...`, Risk `94`), open the claim to show the `duplicate` and `prior_claim_count` SHAP drivers, then record an investigation note (`"Checked the model factors and invoice."`) and resolve or save it to return the claim to officer review.

4. **2:10 – 2:45 · Copilot & Operations overview (`customer@claimiq.test` / `admin@claimiq.test`)**
   - As the customer, open **Policy assistant** (`http://localhost:5273/workspace/assistant`) and ask `"What document does Health Essential require?"` to show the cited schedule answer (`[Health Essential · simulated policy schedule, p. 1]`).
   - Sign in as `admin@claimiq.test` to show **Operations overview** KPIs and charts, filter by **Health**, click **Export CSV**, and open **Audit log** to show the recorded `CLAIM_STATUS` and `FRAUD_ASSESSED` entries.
