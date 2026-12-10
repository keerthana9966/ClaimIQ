# API guide

Routes are prefixed with `/api/v1`. Use `Authorization: Bearer <access token>` for authenticated resources. For POST requests under `/auth`, get `/auth/csrf` and send the returned token in `X-XSRF-TOKEN` with the origin's cookie. Keep the refresh cookie HttpOnly and retry a protected request once after refreshing.

| Area | Routes |
|---|---|
| Authentication | `GET /auth/csrf`, `POST /auth/{register,login,refresh,logout}`, `GET/PATCH /auth/me` |
| Catalog and coverage | `GET/POST /products`, `GET/POST /policies`, `GET /policies/{id}` |
| Claims | `GET/POST /claims`, `GET /claims/{id}`, `GET /claims/{id}/{timeline,eligibility,assessment}` |
| Claim actions | `POST /claims/{id}/{submit,assign,decision,request-information,settle}` |
| Evidence | `GET/POST /claims/{id}/documents`, `GET/PATCH /claims/{id}/documents/{document}` |
| Fraud | `GET /fraud/alerts`, `GET /fraud/assessments/{claimId}`, `GET /fraud/alerts/{id}/notes`, `POST /fraud/alerts/{id}/{investigate,resolve}` |
| Analytics | `GET /analytics/{overview,claims-trend,risk-distribution,processing-time,export}` |
| Copilot | `POST /assistant/chat`, `GET /assistant/sessions`, `GET /assistant/sessions/{id}` |
| Knowledge | `GET/POST /knowledge/documents` |
| Notifications | `GET /notifications`, `PATCH /notifications/{id}/read`, `POST /notifications/read-all` |
| Admin | `GET /admin/{users,audit-logs,settings}`, `PATCH /admin/users/{id}/roles`, `PATCH /admin/settings/{name}` |

Claims accept zero-based `page` and exact `status`. Admin users accept zero-based `page`. Analytics accept `category`, `status`, ISO dates `from` and `to`, and `minRisk`. Document upload uses multipart `file` and `kind` fields. Knowledge PDF import uses multipart `file`, `title`, and optional `ownerId`.

Springdoc generates OpenAPI JSON at the backend's `/v3/api-docs` and serves the Swagger UI at `/swagger-ui.html`. Validation and workflow failures use problem details where applicable. Typical statuses include 400 for invalid input, 401 for expired or missing authentication, 403 for disallowed roles, 404 for an inaccessible claim, and 409 for an invalid transition.
