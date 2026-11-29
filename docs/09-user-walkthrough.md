# 09 — User Walkthrough (end-to-end scenario)

A single, concrete story that exercises the whole platform: **Ria** signs up for *Acme Wellness*, creates a
habit, logs it over a few days (missed → done → completed), checks her analytics, opens the Recommendations
page, and **accepts a personalized timing recommendation**.

Each step shows what Ria does in the UI, the API call behind it, and what happens across the microservices.
The *activity → analytics → recommendation* chain is event-driven, so run the local stack with
`EVENTS_TRANSPORT=kafka` (the Docker Compose default) to see the events flow; the AWS variant is noted at the
end.

---

## Cast & setup
- **Tenant:** Acme Wellness — multi-tenant, so every row Ria touches is scoped to her `tenantId`, taken from
  her JWT and never from the request body.
- **User:** Ria, `TENANT_ADMIN` of the tenant she creates.
- **Base:** local Docker Compose, each service on its own port (no gateway). Ria sees the SvelteKit **static
  SPA** (dev: `http://localhost:5173`; AWS: served from the S3 static website), which calls the services from the
  browser with a Bearer token.

---

## Step 1 — Register
**UI:** `/register` → email, password, display name, tenant name → submit. The app uses India Standard Time and
never asks for a timezone.
**API:** `POST {userBase}/api/auth/register`
```json
{ "email": "ria@acme.com", "password": "Password123!", "displayName": "Ria",
  "timezone": "Asia/Kolkata", "tenantName": "Acme Wellness" }
```
**Behind the scenes (user-service):** creates the `Tenant`, the `User` (BCrypt-hashed password) and a
`UserProfile`, and assigns the `TENANT_ADMIN` role. The SPA supplies the fixed `Asia/Kolkata` timezone, auto
logs in, and stores the JWT client-side (`sessionStorage`), sending it as an `Authorization: Bearer` header on
later calls. On AWS those calls go from the browser directly to the **ALB** (cross-origin, CORS); locally they
hit service ports directly.

## Step 2 — Log in (returning user)
**UI:** `/login`. **API:** `POST {userBase}/api/auth/login` → `{ accessToken, refreshToken, expiresIn }`. The
JWT carries `tenantId`, `userId`, `roles`. The client stores it (`auth.svelte.ts`) and the `(app)` route guard
(`(app)/+layout.ts`) redirects to `/login` whenever there is no token.

## Step 3 — Create an activity (habit)
**UI:** `/habits` → "New habit" → name *Morning run*, schedule Mon/Wed/Fri at 07:00.
**API:** `POST {activityBase}/api/habits`
```json
{ "name": "Morning run", "frequency": "CUSTOM",
  "schedule": { "daysOfWeek": [1,3,5], "targetTime": "07:00", "perWeek": 3 }, "targetPerPeriod": 3 }
```
**Behind the scenes (activity-service):** persists the `Habit` (schedule stored as JSONB) and initializes a
`HabitStreak` at 0. The JSONB schedule keeps the flexible shape without extra tables.

## Step 4 — Mark it over a few days: missed → done → completed
HabitLoop models three day-states for a scheduled habit:

| State | What it means | How it happens |
|-------|---------------|----------------|
| **missed** | a scheduled day with no completion | *implicit* — no completion row exists for that date; the streak calculator treats the gap as a miss |
| **done** | logged complete for a given day | `POST /api/habits/{id}/completions` with that `date` |
| **completed** | the period's target is met (e.g. 3×/week reached) | derived by the streak/target calculator once enough "done" days exist |

**UI:** on `/activity` (or the habit card) Ria taps "Mark done" for today.
**API:** `POST {activityBase}/api/habits/{habitId}/completions`
```json
{ "date": "2026-11-24", "note": "felt great" }
```
**Response** `200` → `{ "completionId": "...", "date": "2026-11-24", "streak": { "current": 5, "longest": 12 } }`

**Behind the scenes:**
1. activity-service writes a `HabitCompletion` (unique `(habit_id, date)` → a replayed tap returns
   `409 DUPLICATE_COMPLETION`, so the action is idempotent).
2. `StreakCalculator` recomputes current/longest streak in IST, folding in the "missed" scheduled days.
3. On commit, activity-service publishes an **`activity.logged`** event (`@TransactionalEventListener`
   AFTER_COMMIT → outbox → transport).

A missed day needs no API call — it is simply the absence of a completion on a scheduled date, which both the
calculator and analytics account for.

## Step 5 — View analytics
**UI:** `/analytics`. **API:** `GET {analyticsBase}/api/analytics/summary` (plus `/daily`, `/weekly`).
```json
{ "activeHabits": 4, "completedToday": 2, "weeklyCompletionRate": 0.71,
  "longestStreak": 12, "currentStreak": 5,
  "trend": [ { "week": "2026-W45", "rate": 0.64 }, { "week": "2026-W46", "rate": 0.71 } ] }
```
**Behind the scenes:** analytics-service **consumed** the `activity.logged` event and upserted aggregates into
**DynamoDB** (single-table, idempotent via a PROCESSED marker so replays don't double-count). On commit it
publishes **`analytics.updated`**. The dashboard renders with Stencil components (`hl-stat-card`, `hl-chart`,
`hl-progress-ring`).

## Step 6 — Visit the Recommendations page
**UI:** `/recommendations`. **API:** `GET {recommendationBase}/api/recommendations`.
```json
{ "generatedAt": "2026-11-24T10:00:00Z", "items": [
  { "type": "TIMING", "habitId": "4d2e...", "title": "Run earlier",
    "message": "You complete 'Morning run' most on days you start before 7:30am.",
    "action": { "label": "Set target time 07:00", "suggestedTime": "07:00" }, "confidence": 0.82 } ] }
```
**Behind the scenes (recommendation-service):** it consumed **`analytics.updated`**, read the user's patterns
from analytics (via `AnalyticsClient`, Resilience4j circuit-breaker protected), and ran its heuristics
(TIMING / FREQUENCY / CONSISTENCY), caching results briefly (5-min TTL). This is the Recommendation
Microservice the brief calls out — it holds no database of its own and is purely analytics-driven.

## Step 7 — Accept a personalized timing recommendation
**UI:** Ria clicks **"Set target time 07:00"** on the `hl-recommendation-card`.
**API:** the accept action applies the suggestion to the habit — `PUT {activityBase}/api/habits/{habitId}` with
`targetTime: "07:00"` (a FREQUENCY recommendation would instead set `perWeek`).
**Result:** the habit's target time is updated and Ria sees a confirmation toast.

## Other product workflows
- **Habits:** open recent completion history from each habit card; dates are shown in IST.
- **Activity:** filter the activity log by type and IST date range, page through results, and export the current
  page as CSV.
- **Challenges:** search the loaded challenge feed and narrow it by visibility or lifecycle status.
- **Invitations:** accept and open a challenge in one action, or accept/reject from the invitation list.
- **Integrations:** connect **Google Health** via OAuth and disconnect it again (with a confirmation).
- **Analytics:** choose a daily date range and weekly horizon, inspect weekday/hour patterns, and export daily
  or weekly results to CSV.
- **Recommendations:** request suggestions for all habits or a selected active habit, then apply supported
  schedule changes.
- **Profile:** preview an avatar URL and copy account identifiers for invitations and tenant onboarding.

---

## The event loop, in one line
```
mark done → activity.logged → analytics upserts (DynamoDB) → analytics.updated
          → recommendation-service recomputes → Ria accepts → habit updated → (loop)
```

## Multi-tenancy & safety shown by this flow
- Every read/write is filtered by `tenant_id` (the Hibernate filter driven by `TenantContext` from the JWT), so
  Ria can never see or touch another tenant's data; a cross-tenant id returns `404`, so existence isn't leaked.
- Completions, Google Health webhook events, and analytics upserts are all **idempotent**, so retries and
  replays are safe.

## Where Google Health fits
Beyond manual habit tracking, Ria can connect **Google Health** on the Integrations page (OAuth 2.0).
integration-service then polls her daily roll-ups and receives push webhooks, maps them to activity, and emits
`partner.event.received`; the **normalizer Lambda** turns it into `partner.activity.normalized` — which becomes
an activity log the same way a manual completion does, and surfaces as separate **steps / sleep / heart-rate**
widgets on the dashboard (kept out of the habit-completion counts).

## Event transport (local vs AWS)
The same loop runs over a pluggable transport chosen by `EVENTS_TRANSPORT`:
- **Local (Docker Compose):** `EVENTS_TRANSPORT=kafka` — services publish/consume via Kafka; integration-service
  emits `partner.event.received` and the normalizer (local Kafka consumer, the Lambda's stand-in) produces
  `partner.activity.normalized` for activity-service.
- **AWS:** `EVENTS_TRANSPORT=eventbridge` — services **PutEvents** to the EventBridge bus and each consumer
  long-polls its own **SQS** queue (rule → SQS); the `partner.event.received` rule triggers the **normalizer
  Lambda**, whose `partner.activity.normalized` output reaches activity-service — so Steps 4–7 run end-to-end on
  the deployed app. See
  [06-aws-infrastructure.md](06-aws-infrastructure.md) and [infra/README.md](../infra/README.md).

Run it locally via [RUNNING.md](../RUNNING.md) and `scripts/smoke-test.sh`.
