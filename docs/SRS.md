# Software requirements specification

The service comprises a same-origin web app, a versioned Java REST API, a relational store, private evidence storage, and an internal Python service.

1. Accounts authenticate with password and obtain short-lived access tokens.
2. A customer can activate a product schedule and file a claim against one of their own policies.
3. Submission writes durable status, eligibility, notification, audit, and processing data. OCR and inference run after the response.
4. Authorized staff can verify evidence, request more information, record a reasoned decision, and simulate a settlement.
5. The system may route a claim to a fraud analyst. Risk alone never produces a rejection.
6. Reports aggregate real claim records and apply role and request filters.
7. The assistant can retrieve visible policy text with citations and preserve conversation history.
8. Deployment uses environment-configured secrets. The local evaluation path uses synthetic fixtures and records verifiable results.

See [requirements](PRODUCT_REQUIREMENTS.md) and [workflow and formulas](BUSINESS_RULES.md) for scenario detail.
