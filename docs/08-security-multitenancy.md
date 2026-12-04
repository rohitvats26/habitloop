# 08 — Security & Multi-Tenancy

Case-study trade-off: *"Multi-tenant integrations expand the platform's scope, but raise data isolation and
event-validation requirements."*

## 1. Identity and access

* **user-service** registers a user either by **creating a tenant** (`tenantName` → the user becomes `TENANT_ADMIN`)
  or by **joining one** (`joinCode` → `USER`), and issues **JWT access + refresh tokens** (jjwt, HS256 signed with the
  shared secret). Claims carry `sub` (user), `tenantId`, `roles` and `type` (access / refresh).
* Every other service validates the token with the shared `common` module (`JwtAuthenticationFilter`) — stateless,
  no call back to user-service. Access tokens are short-lived; refresh tokens are type-checked (`Not a refresh token`).
* RBAC: roles are seeded in `roles` (`TENANT_ADMIN`, `USER`) and enforced with `@PreAuthorize` on admin-only endpoints
  (e.g. cohort analytics, user administration).
* The JWT signing secret is **never in source**: Secrets Manager on AWS (injected by ECS as `JWT_SECRET`), env var locally.

## 2. Tenant isolation (shared schema + discriminator)

| Layer | Control |
|---|---|
| Request | `TenantContext` is populated from the JWT `tenantId` claim, never from a client-supplied parameter |
| Persistence | every tenant table has `tenant_id`; a Hibernate `@Filter` is enabled per transaction by `TenantFilterAspect` (activity, challenge, integration) so queries cannot read other tenants' rows |
| Cross-tenant references | `CrossTenantAccessException`; challenge-service verifies an invitee exists **in the same tenant** via `/internal/users/*` |
| Analytics | DynamoDB keys start with `TENANT#<id>#…` |
| Events | `tenantId` on every envelope, re-established before processing (doc 07 §6) |
| Integrations | `google_health_accounts` is unique per `(tenant_id, user_id)`; partner events are validated against it before becoming activity |

## 3. Partner-event validation

The normalizer Lambda rejects events missing `tenantId`, `userId`, `externalEventId` or a parseable raw payload
(`EventNormalizer` returns null → the invocation fails → retry → DLQ). Webhooks must present the shared
`GOOGLE_HEALTH_WEBHOOK_SECRET` in the `Authorization` header.

## 4. Secrets and configuration

* **Secrets Manager:** JWT secret, RDS master credentials (ECS `secrets` → `valueFrom`), Google client id/secret, webhook secret.
  Per-connection OAuth tokens are stored in Secrets Manager under `<name>/…`; RDS keeps only a **reference**
  (`token_secret_ref`), never the token.
* **Plain configuration** (URLs, queue URLs, bus name, CORS origin) is passed as ECS task **environment variables** —
  the ECS equivalent of ConfigMaps — so images contain no environment-specific values.

## 5. Network and transport

* Three tiers: public subnets (ALB only), private **app** subnets (ECS, no public IPs), private **data** subnets (RDS).
  Security groups chain ALB → ECS → RDS; **NACLs** add a second, stateless layer per tier.
* VPC endpoints (S3, DynamoDB, interface endpoints) keep AWS API traffic off the internet; a NAT instance is created
  only when Google Health sync needs outbound access.
* TLS: ALB terminates HTTPS when `certificate_arn` is set (HTTP→HTTPS redirect, TLS 1.3 policy). With the optional
  CloudFront layer the browser always uses HTTPS. **Residual risk:** without a domain + ACM certificate the
  ALB listener (and CloudFront→ALB hop) is HTTP — see doc 01 §4.
* CORS: backend services accept only the configured frontend origin on AWS (`HABITLOOP_CORS_ALLOWED_ORIGINS`).

## 6. IAM (least privilege, per service)

Each ECS service has its **own task role**; the execution role only pulls images, writes logs and reads the secrets
injected at start-up. See the matrix in doc 06 §4.

## 7. Input validation and errors

Bean Validation on every request DTO (tests: `*RequestValidationTest`), a shared `GlobalExceptionHandler` returns a
uniform `ErrorResponse` without stack traces, and 401s are logged as `API error [UNAUTHORIZED]` — the signal behind
the CloudWatch **authentication-failure** alarm.
