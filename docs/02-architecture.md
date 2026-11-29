# 02 — Architecture & Technology Decisions

This document defines the system architecture, the service boundaries, the frontend architecture, and the
technology choices with their rationale. The diagrams referenced here are rendered in
[03-diagrams.md](03-diagrams.md).

---

## 1. Architectural style

HabitLoop is a **microservices** system with an **event-driven backbone**, built on three principles:

1. **Database-per-service** — each service owns its data; no service reads another service's tables.
   Cross-service needs are met by read-only API calls (synchronous) or domain events (asynchronous).
2. **Event-driven decoupling** — state changes other services care about are published as events, over Kafka
   locally and EventBridge + SQS on AWS (one pluggable transport). Google Health data is mapped by Integration
   Service and emitted on the same backbone.
3. **Clean layering inside each service** — `controller → service → repository → entity`, DTOs at the
   boundary, domain logic in the service layer, framework concerns at the edges.

### Why microservices here

The brief mandates microservices, and the shape of the system justifies it: the six domains have different
scaling and data profiles — Integration Service is write-heavy and spiky (wearable bursts), Analytics is
read-heavy, Recommendation is compute-light but latency-sensitive. Separating them lets ECS scale each
independently and lets each use the right datastore (RDS vs. DynamoDB).

---

## 2. Service boundaries & responsibilities

| Service | Owns (data) | Publishes (events) | Consumes (events) | Sync calls out |
|---------|-------------|--------------------|--------------------|----------------|
| **user-service** | users, tenants, roles, profiles | `user.registered`, `tenant.created` | — | — |
| **activity-service** | habits, schedules, completions, streaks, activity log | `activity.logged`, `habit.created` | `partner.activity.normalized` (from the normalizer Lambda) | — |
| **challenge-service** | challenges, invites, participants, progress, achievements | `challenge.joined`, `challenge.completed` | `activity.logged` (to update progress) | user-service (validate invitee) |
| **integration-service** | Google Health accounts, webhook inbox, outbox | `partner.event.received` | — | Google Health API (OAuth + sync) |
| **analytics-service** | aggregates (DynamoDB) | `analytics.updated` | `activity.logged` | — |
| **recommendation-service** | — (stateless/cached) | — | `analytics.updated` (cache-bust) | analytics-service (read aggregates) |

**Boundary rules enforced:**
- No service connects to another's database.
- Challenge progress is updated by **consuming** `activity.logged`, not by polling Activity Service — this
  avoids synchronous coupling (NFR-9).
- Recommendation Service never writes; it derives from analytics + recent activity and caches results.
- Wearable (Google Health) activity is kept out of the habit-completion counts and surfaced separately.

---

## 3. Component layering within a service

Every service follows the same structure (shown for user-service):

```
user-service/
└── src/main/java/com/habitloop/user/
    ├── controller/   REST controllers — HTTP, DTO in/out, no business logic
    ├── service/      business logic, transactions, tenant checks, orchestration
    ├── repository/   Spring Data JPA interfaces
    ├── entity/       JPA entities (own the DB schema)
    ├── dto/          request/response records (never expose entities)
    ├── mapper/       entity ↔ DTO mapping
    ├── security/     JWT filter, SecurityConfig, TenantContext
    ├── config/       beans, OpenAPI, event transport
    └── exception/    domain exceptions + @RestControllerAdvice handler
```

Shared concerns — JWT parsing, `TenantContext`, common DTOs/errors, the event envelope — live in a
`backend/common` library consumed by every service, so there is no duplication.

---

## 4. Communication patterns

### Synchronous (REST, JSON)
- Locally, clients call each service on its own port. On AWS, the ALB routes requests to the matching service.
  Each service validates the JWT itself; there is no standalone API gateway.
- A few **read-only** service-to-service calls (e.g. challenge-service verifying an invitee exists in
  user-service) go through an internal client with a **timeout + circuit breaker** (Resilience4j).

### Asynchronous (events)
- **Internal:** domain events over Kafka topics — `activity.logged → challenge progress`,
  `activity.logged → analytics`, `analytics.updated → recommendations`.
- **External (Google Health):** Integration Service connects via OAuth, **polls** daily roll-ups and
  **receives push webhooks**, maps each to a canonical activity, and writes it to its transactional outbox.
  The relay publishes `partner.event.received` to EventBridge (AWS) / Kafka (local); the **normalizer Lambda**
  validates/enriches/normalizes it into `partner.activity.normalized`, and Activity Service creates the activity
  log idempotently.

Locally and on AWS the same events flow over Kafka or EventBridge + SQS respectively (AS-13), so the complete
end-to-end flow is demonstrable without AWS.

---

## 5. Frontend architecture (Session 2)

A **SvelteKit** application built with the static adapter, hosted on an **S3 static website** (public read of objects). The browser calls the backend ALB directly (cross-origin, CORS). CloudFront for HTTPS + global edge is planned but not in the deployed dev stack (account pending CloudFront verification; see [11-cloud-deployment.md](11-cloud-deployment.md)).

- **Routing:** file-based routes under `src/routes` — one route per page.
- **State:** **Svelte 5 Runes** (`$state`, `$derived`, `$effect`) for page-local view state, with shared
  auth/session and toast state in `src/lib/auth.svelte.ts` and `src/lib/stores/toast.svelte.ts`.
- **Reusable UI:** framework-agnostic widgets are a **Stencil** component library (`components-stencil/`, its
  own compiler build) emitting standards-based custom elements (progress ring, chart, stat card, …). Svelte
  layout pieces that compose them live in `src/lib/components/`.
- **Server interaction:** the app is a **static SPA** (adapter-static → S3 static website). Data loads
  in `onMount` and actions use the browser API client (`src/lib/api.ts`); in the deployed dev stack the build's
  `VITE_*_SERVICE_URL` values point at the **ALB**, so the browser calls `/api/*` **cross-origin** and the backend
  allows the site's origin via CORS. Local development calls service ports directly, also with CORS.
- **Auth:** the JWT is held client-side (`sessionStorage`) and sent as a Bearer header; the `(app)` route group
  is guarded by `(app)/+layout.ts`, and expired tokens are rejected by the client.
- **UI states:** every data view handles loading / empty / error / success explicitly.

### Page → service mapping

| Page | Primary service(s) |
|------|--------------------|
| Register / Login | user-service |
| Onboarding | user-service |
| Dashboard | activity, analytics, recommendation |
| Habit Management | activity-service |
| Activity History | activity-service |
| Challenge Feed / Details / Create | challenge-service |
| Invitations | challenge-service |
| Integrations / Google Health | integration-service |
| Analytics | analytics-service |
| Recommendations | recommendation-service |
| Profile & Settings | user-service |

### Reusable component inventory

Activity Summary Card · Habit Card · Challenge Card · Stat Card (`<hl-stat-card>`) · Progress Indicator
(`<hl-progress-ring>`) · Chart Widget (`<hl-chart>`) · Recommendation Card · Nav + Sidebar · Toast. Stencil
components expose typed props and emit DOM `CustomEvent`s, so SvelteKit binds to them with `on:` handlers after
importing the generated loader.

---

## 6. Technology decisions

| Decision | Chosen | Alternatives | Why |
|----------|--------|--------------|-----|
| RDS engine | **PostgreSQL** | MySQL | JSONB for habit schedule/metadata, partial & GIN indexes, stronger constraints. |
| Web components | **Stencil** | Lit | Compiler emits typed, standards-based custom elements + loader; ideal for a reusable design-system library. |
| Internal messaging | **Kafka** | SQS/SNS only | The brief asks for Kafka for internal async; a durable log enables replay. |
| External transport (AWS) | **EventBridge + Lambda + SQS** | Kafka only | The brief asks for EventBridge + Lambda; Integration Service emits `partner.event.received`, the EventBridge-triggered normalizer Lambda produces `partner.activity.normalized`, and per-service SQS queues decouple consumers. |
| Multi-tenancy | **Shared schema + `tenant_id` + Hibernate filter** | schema-/db-per-tenant | Operationally simplest with adequate, enforced isolation (doc 08). |
| Resilience | **Resilience4j** | Hystrix (EOL) | Modern, Spring Boot 3 compatible: timeouts, circuit breakers, retries. |
| API docs | **springdoc-openapi** | manual | Generates OpenAPI/Swagger UI from controllers. |
| Mapping | **MapStruct** | manual mappers | Compile-time, fast, no reflection. |
| Integration tests | **Testcontainers** | H2/embedded | Real Postgres/Kafka/DynamoDB-Local in tests = realistic behaviour. |
| API entry/routing | **Direct ports locally; ALB path routing on AWS** | Spring Cloud Gateway | Matches the topology without a separate gateway service. |
| Auth token | **JWT (HS256 dev / RS256 prod)** | opaque + session store | Stateless and service-friendly; secret/key in Secrets Manager. |

---

## 7. Cross-cutting concerns

- **Validation:** Bean Validation on all request DTOs; fail fast with `400`.
- **Exceptions:** per-service `@RestControllerAdvice` returning a consistent `ErrorResponse`
  (`timestamp, path, status, code, message, details[]`), with a common base in `backend/common`.
- **Logging:** structured JSON logs with `tenantId`, `userId`, `traceId` in MDC, shipped to CloudWatch Logs.
- **Config & secrets:** nothing in code or images — local uses `.env` + Docker Compose; AWS uses Secrets
  Manager injected as ECS task secrets.
- **Correlation:** an `X-Correlation-Id` is propagated through REST headers and the event envelope.

---

## 8. Build & run topology

- **Local:** `docker compose up` brings up Postgres, Kafka, DynamoDB Local, all six services, the normalizer
  (local Lambda stand-in), and the SvelteKit dev/preview server. Clients reach services on their published
  ports; internal events flow over Kafka topics.
- **AWS:** images in ECR → ECS services behind an ALB in a VPC (private subnets); RDS + DynamoDB in the data
  tier; EventBridge rules → the normalizer Lambda and per-service SQS queues; the SvelteKit build on an S3 static
  website, with the browser calling the ALB directly (CORS). CloudFront (HTTPS/global edge) is planned, not in the
  deployed dev stack. Full detail in doc 06.
