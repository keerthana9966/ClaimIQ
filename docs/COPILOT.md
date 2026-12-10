# ClaimIQ Policy Assistant

The existing endpoint and response shape are preserved. Copilot resolves a named plan or unique category before answering. A follow-up can reuse the last resolved plan in the same owned session. Older sessions can recover an explicit plan from their previous customer turn. Current policy balances and claim status are looked up locally with customer ownership checks. If more than one plan, policy, claim, or amount could apply, Copilot asks for clarification.

## Answers and sources

- The local path produces question-specific answers for catalog limits, deductibles, evidence, waiting periods, premiums, and recorded exclusions. Other coverage questions require a matching fact. Uploaded documents can provide one citation-backed excerpt through the existing owner-filtered retrieval path.
- Flyway V7 adds a nullable session context column. Existing messages, policies, claims, uploaded documents, and vector data are preserved. The existing 128-dimensional pgvector representation and reindex behavior are unchanged.
- The legacy PassageSelector remains available. The separate AnswerGenerator sends only a canonical intent and approved public numeric facts for explicitly named seeded plans when the checkbox is enabled. It never receives raw questions, private histories, policy balances, claim information, identifiers, or uploaded documents.
- Groq selects a natural-language phrasing from fact-equivalent, server-approved sentences. Java verifies both the complete sentence and source ID before showing it. Java renders the citation from the original source. This intentionally constrains provider-assisted answers to catalog limit and deductible questions.
- Unavailable or invalid provider replies use the local answer and display the fallback reason. Logs contain only an HTTP status or a fixed failure label.

## Reimbursement estimate

Java decimal arithmetic applies the existing claim deductible calculation and caps the estimate at the plan limit or the account's remaining coverage after unsettled approvals. For an owned policy, the estimator checks active status and, when one ISO incident date is supplied, applies the coverage window, waiting period, and filing deadline. Known exclusions stop the estimate. A hypothetical eligible ₹25,000 Health Essential claim with sufficient coverage yields ₹24,000 after the ₹1,000 deductible. Estimates are conditional on document and claim eligibility, and do not approve a claim, reserve funds, or initiate a settlement.

## Rebuild on Windows

Run in the folder containing your existing `docker-compose.yml`. Keep your existing `.env` and database volumes.

```powershell
docker compose ps
docker compose up -d --no-deps --build backend
docker compose ps
docker compose logs --tail 80 backend
Invoke-RestMethod http://localhost:8080/actuator/health
```

For optional Groq phrasing, set the following values in your local `.env` and repeat the rebuild command. Use a Chat Completions model available in your Groq account. [Groq OpenAI compatibility](https://console.groq.com/docs/openai)

```dotenv
LLM_URL=https://api.groq.com/openai/v1/chat/completions
LLM_MODEL=<your-enabled-model-id>
LLM_API_KEY=<your-local-key>
```

## Verify in the existing UI

1. Open <http://localhost:5173> and sign in as a customer. Open **Policy assistant** and start a new conversation.
2. Ask **What is the maximum coverage under Health Essential?** Then ask **What documents are required?** The answer should name the medical invoice and cite only Health Essential.
3. Ask **Calculate reimbursement for an eligible claim of ₹25,000.** Expect ₹24,000 if no owned policy imposes a lower balance. Ask for a reimbursement estimate without specifying an amount and confirm Copilot asks for one.
4. Ask whether elective cosmetic surgeries or flight cancellations are covered. Expect the recorded cosmetic exclusion and an abstention for flight cancellations.
5. Ask for remaining coverage or claim status with a customer who owns a policy or submitted claim. Verify the result against the customer portal. Repeat using another customer's reference and confirm it supplies no account data.
6. Ask the explicit Health Essential limit question with the consent box off. It should answer locally. Check the box and repeat with Groq configured to exercise the provider. With an unavailable provider, the answer should remain available and mention the fallback.

## Evaluation

The committed dataset contains 69 synthetic catalog, contextual, calculation, unsupported, clarification and provider-disabled cases. The evaluator calls a running backend with the demo customer. Run on a disposable instance, with no policies or claims on the demo account and provider variables blank.

```bash
WEB_URL=http://127.0.0.1:8080 python3 scripts/evaluate_copilot.py
```

The evaluation uses exact expected source names and page references plus curated answer-string checks. It measures these fixtures, including 12 calculation cases, and does not estimate general insurance-question accuracy. Live Groq quality and Windows Docker operation require a configured provider and a Docker-enabled host.

[Measured evaluation](copilot-evaluation.json)
