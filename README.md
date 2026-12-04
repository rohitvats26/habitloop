# HabitLoop — Multi-Tenant Activity Platform

HabitLoop is a community-oriented, **multi-tenant SaaS** where users register, track personal habits,
join public/private challenges, connect **Google Health**, and receive analytics-driven
recommendations. It is built as a **Spring Boot 3 microservices** backend, a **SvelteKit + Svelte 5**
frontend with reusable **Stencil** web components, and an **AWS (S3 [+ optional CloudFront]/ECS/RDS/DynamoDB/EventBridge/Lambda)**
deployment documented as a step-by-step console runbook with screenshots.

This repository answers the three assignment sessions end to end:

| Session | Scope | Where | Verified |
|---|---|---|---|
| **1 — Microservices Design** | 6 Spring Boot services + shared `common`, DB-per-service, event-driven, multi-tenancy, JWT/RBAC | [`backend/`](backend/) | Unit/integration tests in every module (run `mvn test`; not re-run in the last review) |
| **2 — Frontend Design** | SvelteKit (Svelte 5 Runes) **static SPA** on S3 (CloudFront optional), 14 pages, live-refreshing dashboard, client-side JWT auth + 7 Stencil web components | [`frontend/`](frontend/), [`components-stencil/`](components-stencil/) | ✅ `npm run check` (0 errors), 49 unit tests and the build pass |
| **3 — AWS Deployment & Security** | S3 static website (+ optional CloudFront), ECS Fargate (per-service IAM roles), RDS, DynamoDB, EventBridge + Lambda + SQS, Secrets Manager, CloudWatch | [`docs/11-cloud-deployment.md`](docs/11-cloud-deployment.md), [`backend/lambda-normalizer/`](backend/lambda-normalizer/) | ✅ console runbook + screenshot checklist (doc 11) |

> **Status.** Backend compiles and its tests pass. The frontend and Stencil library build locally. The AWS
> deployment is documented step by step — console setup for every resource plus a screenshot evidence checklist
> — in [docs/11-cloud-deployment.md](docs/11-cloud-deployment.md).

---

## Repository layout

```
habitloop/
├── README.md                     ← you are here (project index)
├── RUNNING.md                    local run guide (Docker Compose)
├── backend/docker-compose.yml    full local stack: Postgres, Kafka (KRaft), 6 services + normalizer
├── docker/ , scripts/            Postgres init SQL, e2e smoke-test.sh
├── docs/                         design documents (Session 1–3 design)
├── backend/                      Maven multi-module reactor (Session 1)
│   ├── common/                   shared security (JWT), tenant context, exceptions, DTOs, events
│   ├── user-service/             auth, tenants, roles, profiles          (RDS)
│   ├── activity-service/         habits, completions, streaks, ingest    (RDS)
│   ├── challenge-service/        challenges, invitations, participation  (RDS)
│   ├── integration-service/      Google Health OAuth, sync & webhooks     (RDS)
│   ├── analytics-service/        aggregated stats/trends                 (DynamoDB)
│   └── recommendation-service/   heuristic recommendations               (reads analytics)
├── frontend/                     SvelteKit static SPA (adapter-static → S3, optional CloudFront) — 14 pages, client JWT auth
└── components-stencil/           @habitloop/components — 7 Stencil web components
```

---

## Design documentation (read in this order)

| # | Document | What it covers |
|---|----------|----------------|
| 1 | [docs/01-requirements-analysis.md](docs/01-requirements-analysis.md) | Requirements from the brief, 15 assumptions, resolved ambiguities, open questions |
| 2 | [docs/02-architecture.md](docs/02-architecture.md) | System & microservices architecture, service boundaries, tech-stack decisions |
| 3 | [docs/03-diagrams.md](docs/03-diagrams.md) | Mermaid diagrams: architecture, end-to-end event flow, network tiers |
| 4 | [docs/04-database-design.md](docs/04-database-design.md) | Per-service RDS schemas (DB-per-service) + DynamoDB single-table design |
| 5 | [docs/05-api-specification.md](docs/05-api-specification.md) | REST endpoints per service with request/response examples |
| 6 | [docs/06-aws-infrastructure.md](docs/06-aws-infrastructure.md) | VPC, ALB, ECS, ECR, RDS, DynamoDB, EventBridge, Lambda, SQS, Secrets Manager, CloudWatch |
| 7 | [docs/07-event-driven-design.md](docs/07-event-driven-design.md) | Kafka topics, EventBridge+Lambda+SQS flow, idempotency, retries, DLQ, reliability |
| 8 | [docs/08-security-multitenancy.md](docs/08-security-multitenancy.md) | JWT, RBAC, tenant isolation, secret management, input validation |
| 9 | [docs/09-user-walkthrough.md](docs/09-user-walkthrough.md) | End-to-end click-by-click user story across the services |
| 10 | [docs/10-google-health-integration.md](docs/10-google-health-integration.md) | Google Health integration — OAuth, polling sync, webhooks (design + status) |
| 11 | [docs/11-cloud-deployment.md](docs/11-cloud-deployment.md) | Cloud deployment runbook — step-by-step console setup + the screenshot evidence checklist |
| 12 | [docs/12-demo-script.md](docs/12-demo-script.md) | 10-minute demo recording script — read-aloud narration + on-screen cues |

---

## Technology stack

**Backend:** Java 17 · Spring Boot 3.3.5 · Spring Security (JWT) · Spring Data JPA/Hibernate · Flyway · Apache Kafka · Resilience4j · springdoc-openapi · JUnit 5 + Mockito + Testcontainers · Maven
**Frontend:** SvelteKit 2 · Svelte 5 Runes · adapter-static (SPA) · TypeScript · Stencil 4 web components
**Data:** Amazon RDS (PostgreSQL) · Amazon DynamoDB (single-table)
**AWS:** VPC · S3 · CloudFront · ALB · ECS Fargate · ECR · EventBridge · Lambda · SQS (DLQ) · SNS · Secrets Manager · IAM · CloudWatch
**DevOps:** Docker · Docker Compose · Git

## Microservices

| Service | Port | Data store | Responsibility |
|---------|------|-----------|----------------|
| `user-service`           | 8081 | RDS `habitloop_user`        | Registration, JWT auth, tenants, roles, profiles |
| `activity-service`       | 8082 | RDS `habitloop_activity`    | Habits, schedules, daily completions, streaks |
| `challenge-service`      | 8083 | RDS `habitloop_challenge`   | Public/private challenges, invites, participation |
| `integration-service`    | 8084 | RDS `habitloop_integration` | Google Health OAuth, polling sync & webhook ingest |
| `analytics-service`      | 8085 | DynamoDB `habitloop-analytics` | Aggregated stats, trends, cohort insights |
| `recommendation-service` | 8086 | (reads analytics)           | Pattern analysis, timing/frequency recommendations |

> **No standalone API gateway.** AWS uses **ALB path-based listener rules**; locally the browser calls each
> service port directly and Docker Compose provides service-to-service networking.

## How the services interact

Two interaction styles — **synchronous** (REST, circuit-breaker protected) for request/response, and
**asynchronous** (events) for propagation and decoupling:

**Synchronous (REST):**
- The **SvelteKit static SPA** is served from **S3 static website hosting** and calls the ALB cross-origin with the
  JWT as a Bearer token; the services accept only the frontend origin (`HABITLOOP_CORS_ALLOWED_ORIGINS`). With
  `enable_cloudfront = true` (optional; new AWS accounts can be blocked from CloudFront until verified, doc 11 §12)
  CloudFront adds HTTPS and global edge delivery and routes `/api/*` to the ALB, making calls same-origin
  (build with empty `VITE_*_SERVICE_URL`). Local development calls service ports directly.
- **challenge-service → user-service** `/internal/users/*` — verify a user exists in the same tenant before
  inviting (Resilience4j `@CircuitBreaker` with a fallback).
- **recommendation-service → analytics-service** — pull the user's aggregated patterns on demand (also
  circuit-breaker protected, with a short TTL cache).

**Asynchronous (events) — the core loop, incl. the Recommendation Microservice:**
```
activity-service  --activity.logged-->        analytics-service
integration-svc   --partner.event.received--> normalizer Lambda --partner.activity.normalized--> activity-service
analytics-service --analytics.updated-->       recommendation-service
```
- A habit completion in **activity-service** emits `activity.logged` (after-commit).
- **analytics-service** consumes it, upserts aggregates (DynamoDB, idempotent), then emits
  `analytics.updated`. Wearable (Google Health) activity is excluded from habit-completion counts.
- **recommendation-service** consumes `analytics.updated` and recomputes timing/frequency/consistency
  suggestions — it is purely analytics-driven and holds no DB of its own.
- **Google Health** is connected via OAuth; **integration-service** pulls daily roll-ups (polling) and
  receives push webhooks, maps them to a canonical activity, and emits `partner.event.received` onto its
  transactional outbox. The **normalizer Lambda** (EventBridge-triggered on AWS; a Kafka consumer locally)
  validates/enriches it into `partner.activity.normalized`, which activity-service ingests idempotently.
  Failures retry via the outbox / **SQS DLQ**.

A full click-by-click story is in [docs/09-user-walkthrough.md](docs/09-user-walkthrough.md); the
diagrams are in [docs/03-diagrams.md](docs/03-diagrams.md), and the network topology is in
[docs/diagrams/network-architecture.drawio](docs/diagrams/network-architecture.drawio).

---

## How to run / verify

### Backend tests (works today)
```bash
cd backend
mvn test        # unit/integration tests across all modules
```

### Full local stack (Docker Compose)
Postgres + Kafka (KRaft) + 6 services + the normalizer. See [RUNNING.md](RUNNING.md).
```bash
docker compose -f backend/docker-compose.yml up --build
./scripts/smoke-test.sh      # end-to-end: register → habit → log → analytics
```
Demo tenant seeded: `ACME2026` / `ria@acme.com` / `Password123!`.

### Frontend
```bash
cd components-stencil && npm install && npm run build
cd ../frontend && npm install && npm run dev      # static SPA dev server on :5173
```

### AWS (Session 3)
The AWS deployment is documented end to end — console setup for every resource (VPC, RDS, ECS, ALB,
EventBridge/Lambda/SQS, S3 + CloudFront, CloudWatch) plus a screenshot evidence checklist — in
[docs/11-cloud-deployment.md](docs/11-cloud-deployment.md).

---

## Design decisions at a glance

- **Database:** PostgreSQL (over MySQL) — stronger JSON/JSONB, partial indexes, standard in Spring shops.
- **Web components:** Stencil (over Lit) — compiler emitting standards-based, framework-agnostic custom
  elements with typed props, lazy-loading and a generated loader; a good fit for a design-system library
  consumed by SvelteKit.
- **Frontend hosting:** SvelteKit **static SPA (adapter-static) on S3**, per the brief's "S3 for hosting and
  globally distributing the frontend." Global distribution needs CloudFront, which is an optional Terraform
  module because the account was blocked from it. Because the app is static, SvelteKit **server** form actions
  (`+page.server.ts`) cannot run; creating habits, accepting invitations and linking Google Health are
  client-side `<form>`/handler flows with pending and error states (see doc 01 §4). Documented in `frontend/README.md`.
- **Multi-tenancy:** shared-schema with a `tenant_id` discriminator + Hibernate `@Filter`, enabled per
  transaction via an AOP aspect, driven by a `TenantContext` populated from the JWT. (Rationale in doc 08.)
- **Idempotency:** 3 layers — unique DB constraints, DynamoDB PROCESSED markers, and event replay safety.
- **Secrets:** never stored in RDS or source — only references; JWT secret and DB password come from
  Secrets Manager on AWS and env vars locally.

Per the brief, **no AWS deployment is claimed as successful** — the infrastructure is written and validated
only. Implemented vs. simulated functionality is called out in each component's own README and in the status
table above.
