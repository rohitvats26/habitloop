# 05 — REST API Specification

There is **no standalone API gateway**. Locally, the static SvelteKit app calls each service on its own port;
on AWS, the static app is served from an **S3 static website** and the browser calls the **ALB directly** for
`/api/*` (cross-origin, CORS), and the ALB selects a service by path. (A CloudFront same-origin layer is planned
but not in the deployed dev stack; see doc 11.) Local
base URLs: user `:8081`, activity `:8082`, challenge `:8083`, integration `:8084`, analytics `:8085`,
recommendation `:8086`. All endpoints except auth and webhooks require `Authorization: Bearer <JWT>`. The JWT
carries `tenantId`, `userId`, `roles`; the tenant is **never** taken from the request body — it is derived from
the token server-side. Every service serves live Swagger UI at `/swagger-ui.html` via springdoc-openapi, and a
ready-to-run **Postman collection** is in [`postman/`](../postman/HabitLoop.postman_collection.json).

Standard error envelope (all services):

```json
{
  "timestamp": "2026-11-23T10:15:30Z",
  "path": "/api/habits",
  "status": 400,
  "code": "VALIDATION_ERROR",
  "message": "Please correct the invalid fields: name: must not be blank",
  "details": ["name: must not be blank"]
}
```

Common status codes: `400` validation, `401` missing/invalid JWT, `403` wrong role / cross-tenant, `404` not
found (or hidden cross-tenant), `409` conflict/duplicate, `422` business rule, `429` rate limit. Malformed JSON
and invalid UUID/date/enum parameters also return `400`. Paged endpoints cap page size at 100; activity and
analytics date ranges require `from` to be on or before `to`, and the weekly analytics range accepts 1–52 weeks.

---

## 1. user-service (`/api/auth`, `/api/users`, `/api/tenants`)

| Method | Path | Role | Purpose |
|--------|------|------|---------|
| POST | `/api/auth/register` | public | register user (+ create/join tenant) |
| POST | `/api/auth/login` | public | authenticate, return JWT |
| POST | `/api/auth/refresh` | public | exchange a refresh token |
| GET  | `/api/users/me` | USER | current profile |
| PUT  | `/api/users/me` | USER | update profile (display name, fixed timezone, avatar) |
| GET  | `/api/users/{id}` | TENANT_ADMIN | fetch a tenant user |
| GET  | `/internal/users/{id}` | service | internal verify (same-tenant) |
| POST | `/internal/users/display-names` | service | resolve display names for up to 200 user IDs (same-tenant; returns only `id` and `displayName`) |
| GET  | `/api/tenants/me` | USER, TENANT_ADMIN | current tenant details and join code |

**Register — request**
```json
POST /api/auth/register
{ "email": "ria@acme.com", "password": "S3cure!pass", "displayName": "Ria",
  "timezone": "Asia/Kolkata", "tenantName": "Acme Wellness" }
```
The UI never asks users to choose a timezone — it always sends `Asia/Kolkata`; the service rejects any other
value and defaults to IST if the field is omitted. Registration requires a valid email, a password of 8–72
characters, a display name of at most 80 characters, and exactly one of `tenantName` or `joinCode`. Login
fields are bounded to their storage limits, and profile updates must include at least one field.

**Register — response `201`**
```json
{ "id": "9f1c...", "tenantId": "a21b...", "email": "ria@acme.com",
  "timezone": "Asia/Kolkata", "roles": ["TENANT_ADMIN"] }
```
**Login — response `200`**
```json
{ "accessToken": "eyJhbGciOi...", "refreshToken": "eyJ...", "expiresIn": 3600,
  "tokenType": "Bearer" }
```

---

## 2. activity-service (`/api/habits`, `/api/activity`)

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/habits` | create habit |
| GET  | `/api/habits` | list my habits (paged) |
| GET  | `/api/habits/{id}` | get habit (+streak) |
| PUT  | `/api/habits/{id}` | update habit/schedule |
| DELETE | `/api/habits/{id}` | soft-delete habit |
| POST | `/api/habits/{id}/pause` | pause for 1–90 days (`{"days":7}`); resumes automatically in IST |
| POST | `/api/habits/{id}/resume` | resume a paused habit |
| POST | `/api/habits/{id}/completions` | mark complete (today / a date) |
| GET  | `/api/habits/{id}/completions` | completion history (paged) |
| GET  | `/api/activity` | activity log (filters: from, to, type; paged) |

**Create habit — request**
```json
POST /api/habits
{ "name": "Morning run", "description": "5k jog",
  "frequency": "CUSTOM",
  "schedule": { "daysOfWeek": [1,3,5], "targetTime": "07:00", "perWeek": 3 },
  "targetPerPeriod": 3 }
```
Schedules accept `daysOfWeek` (unique ISO weekdays 1–7), `targetTime` (`HH:mm`), and `perWeek` (1–7). A
`CUSTOM` schedule requires either `daysOfWeek` or `perWeek`; unknown fields are rejected, and unselected
weekdays are rest days. Weekly consistency is returned as `weeklyProgress`, comparing completed habits against
the scheduled opportunities elapsed in the current IST week. Updates must contain at least one field, and
targets must be positive.

Streaks count consecutive scheduled completions (excluding paused days). For weekly-target habits without
specific weekdays, streaks count consecutive weeks that meet the target; an unfinished current week does not
break the streak, a fully paused week is skipped, and a partly paused week keeps its target. Streaks use the
schedule effective on each completion date, so backdated completions and pause periods are honoured. A schedule
change that affects a weekly streak takes effect the next IST Monday; other changes take effect the next IST
day. The response exposes the current schedule plus an optional `pendingSchedule` (`effectiveDate`, `frequency`,
`schedule`, `targetPerPeriod`); a new edit replaces a pending change, and submitting the active schedule cancels
it. Switching between day- and week-based streaks starts a new current streak; best day and week streaks are
tracked separately.

**Response `201`**
```json
{ "id": "4d2e...", "name": "Morning run", "frequency": "CUSTOM",
  "schedule": { "daysOfWeek": [1,3,5], "targetTime": "07:00", "perWeek": 3 },
  "active": true, "pausedUntil": null, "streak": { "current": 0, "longest": 0 },
  "weeklyProgress": { "completed": 1, "expected": 2, "consistencyPercent": 50 },
  "pendingSchedule": null }
```
`targetTime` records the intended habit time; it does not send a reminder. In completion history, `occurredAt`
is the recorded completion date at the start of that IST day (not the time the entry was created), which
preserves backdated completion dates without implying a completion time.

**Mark complete — request/response**
```json
POST /api/habits/4d2e.../completions   { "date": "2026-11-23", "note": "felt great" }
200 → { "completionId": "7a...", "date": "2026-11-23", "streak": { "current": 5, "longest": 12 } }
```
A duplicate same-day completion → `409 DUPLICATE_COMPLETION`. Completion dates use IST and cannot be in the
future; historical dates are accepted for backfilling.

---

## 3. challenge-service (`/api/challenges`, `/api/invitations`, `/api/achievements`)

| Method | Path | Purpose |
|--------|------|---------|
| POST | `/api/challenges` | create challenge |
| GET  | `/api/challenges` | feed (public in tenant, plus private challenges created or joined by the caller) |
| GET  | `/api/challenges/{id}` | details + my progress + leaderboard |
| POST | `/api/challenges/{id}/join` | join a public challenge |
| POST | `/api/challenges/{id}/invites` | invite a user (private/public) |
| GET  | `/api/invitations` | my pending invitations |
| POST | `/api/invitations/{id}/accept` | accept |
| POST | `/api/invitations/{id}/reject` | reject |
| GET  | `/api/achievements` | current user's earned milestones (paged) |

**Create challenge — request**
```json
POST /api/challenges
{ "title": "30-day Move", "description": "Move every day for 30 days",
  "visibility": "PUBLIC", "metric": "DAYS_COMPLETED", "target": 30,
  "startsOn": "2026-12-01", "endsOn": "2026-12-30" }
```
The feed includes `joined` for the current user (creators and invitees included). The target is a count of
qualifying activity events per participant: each event contributes one, regardless of the metric label.
`startsOn`/`endsOn` define the inclusive IST activity-date window, with the end date as the deadline. Activities
before the participant's IST join date do not count, and delayed events are evaluated by their occurrence date,
not their delivery date. Targets must fit the database precision (up to 10 integer digits, 2 decimals), and
`endsOn` must not precede `startsOn`. After the end date, active challenges show as ended and new participants
cannot join or accept; delayed qualifying events may still update progress.

**Details — response `200`**
```json
{ "id": "c3...", "title": "30-day Move", "visibility": "PUBLIC", "status": "ACTIVE",
  "target": 30, "myProgress": 8, "completed": false, "canInvite": true,
  "leaderboard": [ { "userId": "u9", "displayName": "Ria", "progress": 12, "completed": false },
                   { "userId": "u4", "displayName": null, "progress": 8, "completed": false } ] }
```
`myProgress` is `null` when the caller has not joined. `canInvite` is `true` only for the creator while the
challenge is `ACTIVE`. Leaderboard `displayName` is resolved from user-service for the same tenant and is
`null` when the member has no display name or user-service is unavailable (the leaderboard still loads).

**Pending invitations — response item**
```json
{ "id": "i1...", "challengeId": "c3...", "challengeTitle": "30-day Move",
  "inviterId": "u9...", "inviterName": "Ria", "inviteeId": "u4...", "status": "PENDING" }
```
`challengeTitle` and `inviterName` may be `null` if the challenge was deleted or the name is unavailable.
Inviting a user outside your tenant → `404` (not revealed); joining a `PRIVATE` challenge without an invite →
`403`. Invitations require `userId` as a standard UUID (the ID shown in Profile & settings); email addresses are
not accepted.

**Achievements.** Milestones are awarded idempotently for completion counts (1, 10, 50, 100), 7- and 30-day
completion streaks, challenge participation, and challenge completion. Activity-based awards are derived from
the `activity.logged` event stream; streak badges require 7 or 30 consecutive IST calendar days for the same
habit. Events without a habit id count toward completion milestones but not streak badges. Previously granted
badges are always preserved.

---

## 4. integration-service (`/api/integrations`, `/api/webhooks`)

HabitLoop integrates with **Google Health only** (OAuth 2.0) — see
[docs/10-google-health-integration.md](10-google-health-integration.md) for the full design.

| Method | Path | Auth | Purpose |
|--------|------|------|---------|
| GET | `/api/integrations/google-health/authorize-url?state=` | JWT | build the Google consent URL (CSRF `state`) |
| POST | `/api/integrations/google-health/callback` | JWT | exchange `{code}` → tokens, fetch identity, store, create account |
| GET | `/api/integrations/google-health/status` | JWT | connection status |
| DELETE | `/api/integrations/google-health` | JWT | disconnect (best-effort token revoke + delete) |
| POST | `/api/webhooks/google-health` | shared-secret | **Google** posts notifications (no JWT) |

**Authorize URL — response `200`**
```json
{ "authorizeUrl": "https://accounts.google.com/o/oauth2/v2/auth?response_type=code&client_id=...&scope=...&access_type=offline&prompt=consent&state=..." }
```

**Status — response `200`**
```json
{ "connected": true, "healthUserId": "gh_8f...",
  "scopes": "...googlehealth.activity_and_fitness.readonly ...googlehealth.sleep.readonly ...",
  "connectedAt": "2026-11-23T06:40:00Z", "lastSyncAt": "2026-11-27T12:00:00Z" }
```

**Webhook — request** (public; `Authorization` must equal the subscriber's registered shared secret). The body
is a JSON array of notifications; each identifies the changed user and data type — no values, so the service
then fetches the changed day:
```json
POST /api/webhooks/google-health
Authorization: Bearer <shared-secret>
[ { "data": { "healthUserId": "gh_8f...", "dataType": "steps", "operation": "UPSERT",
    "intervals": [ { "civilIso8601TimeInterval": "2026-11-27T00:00:00" } ] } } ]
```
**Responses:** `200` (endpoint-verification handshake, body `{"type":"verification"}`), `204` (notifications
accepted — stored in a durable inbox and drained asynchronously), `401` (missing/bad `Authorization`). The
drainer fetches the changed day's daily roll-up and emits `partner.event.received`, which the normalizer Lambda
turns into `partner.activity.normalized`; ingest is idempotent on `externalEventId = healthUserId:dataType:date`,
so Google's retries/duplicates are safe. The scheduled **polling** sync emits the same event for completed days
without needing a webhook.

---

## 5. analytics-service (`/api/analytics`)

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/api/analytics/summary` | dashboard summary (streaks, today, week) |
| GET | `/api/analytics/daily?from=&to=` | daily stats series |
| GET | `/api/analytics/weekly?weeks=` | weekly trend |
| GET | `/api/analytics/challenges/{id}` | challenge progress rollup |
| GET | `/api/analytics/cohort` | TENANT_ADMIN: tenant-wide insights |

Habit completions drive these counts; wearable (Google Health) activity is excluded from the completion
aggregates and shown separately on the dashboard.

**Summary — response `200`**
```json
{ "activeHabits": 4, "completedToday": 2, "weeklyCompletionRate": 0.71,
  "longestStreak": 12, "currentStreak": 5,
  "trend": [ { "week": "2026-W45", "rate": 0.64 }, { "week": "2026-W46", "rate": 0.71 } ] }
```

---

## 6. recommendation-service (`/api/recommendations`)

| Method | Path | Purpose |
|--------|------|---------|
| GET | `/api/recommendations` | actionable recommendations for the user |
| GET | `/api/recommendations/habits/{id}` | per-habit frequency/timing suggestion |

**Response `200`**
```json
{ "generatedAt": "2026-11-23T10:00:00Z",
  "items": [
    { "type": "TIMING", "habitId": "4d2e...", "title": "Run earlier",
      "message": "You complete 'Morning run' most on days you start before 7:30am.",
      "action": { "label": "Set target time 07:00", "suggestedTime": "07:00" }, "confidence": 0.82 },
    { "type": "FREQUENCY", "habitId": "9a...", "title": "Try 4×/week",
      "message": "Your 5×/week target is missed on Fridays; 4×/week fits your pattern.",
      "action": { "label": "Change target to 4", "suggestedPerWeek": 4 }, "confidence": 0.74 }
  ] }
```

---

## 7. OpenAPI / Swagger

Each service exposes its own `/v3/api-docs` (JSON) and `/swagger-ui.html` at runtime via springdoc-openapi
(e.g. activity-service at `http://localhost:8082/swagger-ui.html`). There is no aggregated gateway UI; the
services are independent. For a client-side alternative, import
[`postman/HabitLoop.postman_collection.json`](../postman/HabitLoop.postman_collection.json) — it covers all six
services (login stores the token automatically) and the Google Health webhook.

---

## 8. Pagination, filtering, versioning

- **Pagination:** `?page=0&size=20&sort=createdAt,desc`; responses use a `PageResponse<T>` wrapper
  (`content`, `page`, `size`, `totalElements`, `totalPages`).
- **Filtering:** documented per endpoint (date ranges, status, type).
- **Versioning:** path-based (`/api/...` is v1); breaking changes would move to `/api/v2`.
- **Rate limiting:** not implemented in-app; intended to be enforced at the edge (AWS WAF rate-based rules on
  the ALB), returning `429` on breach. Noted as a gap in [infra/README.md](../infra/README.md).
