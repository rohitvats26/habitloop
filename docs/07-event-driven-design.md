# 07 — Event-Driven Design (idempotency, retries, DLQs)

Case-study trade-off: *"Event-driven architecture makes external data ingestion smoother, but requires
idempotency and retry handling."* This document is how HabitLoop pays that cost.

## 1. Events

All events share one envelope (`common/.../EventEnvelope`): `eventId`, `eventType`, `tenantId`, `occurredAt`,
`correlationId`, **`idempotencyKey`** (identifies the business fact, so a replay is recognisable), `payload`.

| Event | Producer | Consumer(s) | Local transport | AWS transport |
|---|---|---|---|---|
| `activity.logged` | activity-service | analytics-service, challenge-service | Kafka topic | EventBridge rule → one SQS queue per consumer |
| `partner.event.received` | integration-service | **normalizer Lambda** | Kafka topic | EventBridge rule → **Lambda** (retry 2×, DLQ) |
| `partner.activity.normalized` | normalizer Lambda | activity-service | Kafka topic | EventBridge rule → activity SQS queue |
| `analytics.updated` | analytics-service | recommendation-service | Kafka topic | EventBridge rule → recommendation SQS queue |

`EVENTS_TRANSPORT=kafka | eventbridge | none` selects the transport per environment; the business code is identical.

## 2. End-to-end flow (PDF steps 3-8)

1. Wearable data reaches **integration-service** (OAuth + polling sync, or push webhook) and is written to **RDS**
   (`partner_event_outbox`, `google_health_webhook_inbox`) in the same transaction as the state change.
2. The **outbox relay** publishes `partner.event.received` to the EventBridge bus.
3. EventBridge invokes the **normalizer Lambda** (`PartnerEventLambdaHandler`), which **validates** required
   fields, **enriches** and **normalizes** the partner payload, and puts `partner.activity.normalized` back on the bus.
4. activity-service consumes it from its SQS queue and stores an **activity log** (idempotently).
5. `activity.logged` fans out → analytics-service updates **DynamoDB** aggregates and emits `analytics.updated`.
6. recommendation-service recomputes timing/frequency suggestions.
7. Every ECS task and the Lambda log to **CloudWatch**; alarms cover the pipeline (see doc 06 §6).

## 3. Idempotency (3 layers)

| Layer | Mechanism |
|---|---|
| Database | `uq_activity_idempotency UNIQUE (tenant_id, user_id, source, external_event_id)` on `activity_logs`; ingest also pre-checks and skips duplicates (`ActivityIngestService`) |
| Aggregates | analytics writes a DynamoDB `PROCESSED#<activityLogId>` marker per activity, so a replayed `activity.logged` does not double-count |
| Envelope | `idempotencyKey` travels with every event; consumers key their dedupe on it |

## 4. Retries and dead-letter handling

| Hop | Retry | Terminal failure |
|---|---|---|
| Outbox → bus (activity, integration) | relay runs every 5 s; a failed row is rescheduled +30 s and `attempts` is incremented | row stays in the outbox, `*_OUTBOX_BACKLOG` log line → CloudWatch alarm |
| EventBridge → Lambda | rule target retry policy: 2 attempts / 1 h max event age | **partner-events DLQ** (queue policy lets EventBridge write to it) |
| Lambda (async invoke) | `maximum_retry_attempts = 2` | `on_failure` destination = the same DLQ |
| SQS consumers | message reappears after the 60 s visibility timeout (poller extends it while processing) | after **5 receives** → internal DLQ |
| Kafka (local) | `DefaultErrorHandler` with 1 s fixed back-off | `DeadLetterPublishingRecoverer` → `<topic>.DLT` |

Poison messages therefore never block a queue, and nothing is dropped silently: every terminal path ends in a DLQ
that has a CloudWatch alarm (`*-dlq-not-empty`).

## 5. Ordering and consistency

* The outbox pattern gives **at-least-once** delivery with the producer's DB commit as the source of truth.
* Consumers are idempotent, so at-least-once is safe; there is no cross-service distributed transaction.
* Analytics and recommendations are **eventually consistent** (seconds). The dashboard therefore re-fetches while
  visible and shortly after a local log (`frontend/src/lib/live-refresh.ts`).

## 6. Tenant isolation inside events

Every envelope carries `tenantId`; consumers rebuild `TenantContext` from it before touching data, and analytics
partition keys are `TENANT#<tenant>#USER#<user>`, so an event can never write into another tenant's aggregates.
