# 10 — Google Health Integration

Google Health is HabitLoop's **only** external integration. It uses **OAuth 2.0** and the server-to-server
**Google Health API** (`health.googleapis.com/v4`) to bring a user's **steps, sleep and heart-rate** into their
activity history, through two complementary paths: a **scheduled poll** of daily roll-ups (the reliable
primary) and **real-time push webhooks**. It is the cloud successor to the retired Fitbit Web API.

> **Not "Health Connect".** Health Connect is an Android *on-device* API with no cloud endpoint, so a backend
> cannot call it. The server-to-server route is the Google Health API, which this document targets.

> **Status.** The integration is implemented in `integration-service` — OAuth connect/refresh, the polling
> sync, and the webhook receiver + drainer. It has not been exercised against the live Google Health API yet:
> doing so needs a Google Cloud project with an OAuth client, a service account for the webhook subscriber,
> outbound internet from ECS (§3), and a deployment. All secrets come from env / Secrets Manager and are never
> committed.

---

## 1. How the Google Health API works

- **OAuth 2.0:** authorize at `https://accounts.google.com/o/oauth2/v2/auth`, exchange/refresh at
  `https://oauth2.googleapis.com/token`. Request `access_type=offline` + `prompt=consent` to receive a refresh
  token. The access token lives **1 hour**. Consent must open in a real browser (full-page redirect), never an
  embedded WebView.
- **Read scopes (all Restricted):**
  - steps / activity → `https://www.googleapis.com/auth/googlehealth.activity_and_fitness.readonly`
  - sleep → `https://www.googleapis.com/auth/googlehealth.sleep.readonly`
  - heart rate → `https://www.googleapis.com/auth/googlehealth.health_metrics_and_measurements.readonly`
- **User identity:** the token does not contain the user id. After consent, call `GET /v4/users/me/identity`
  to obtain the `healthUserId` (`me` is inferred from the token).
- **Reading data:** steps and heart-rate come from `POST /v4/users/me/dataTypes/{type}/dataPoints:dailyRollUp`
  with a body `{"range":{"start":<CivilDateTime>,"end":<CivilDateTime>},"windowSizeDays":1}` (range is
  start-inclusive, end-exclusive; `CivilDateTime` = `{"date":{year,month,day}}`). The response is
  `rollupDataPoints[]`, each with `civilStartTime` and the value under `steps.countSum` or
  `heartRate.beatsPerMinuteAvg`. **Sleep is not a dailyRollUp type** — it is read via
  `GET /v4/users/me/dataTypes/sleep/dataPoints:reconcile?filter=sleep.interval.civil_end_time >= "…" AND … < "…"`,
  taking `sleep.summary.minutesAsleep` per session (bucketed by the session's civil end date).
- **Account linking:** if the user has no Google Health profile, calls return `400 FAILED_PRECONDITION`
  `ACCOUNT_NOT_LINKED` — they must link Google Health in the mobile app first.
- **Webhooks** are delivered to a **project-level subscriber**, created with
  `POST /v4/projects/{project-number}/subscribers?subscriberId=` using a **service-account** token that holds a
  Google Health API role (not a per-user OAuth token). The request body gives the `endpointUri`, the data types
  with an `AUTOMATIC` policy (covering every consenting user), and an `endpointAuthorization.secret`. On create,
  Google runs an **endpoint-verification handshake** (two POSTs with body `{"type":"verification"}`: one
  carrying the secret must return 200, one without must return 401). Each real notification is an HTTPS POST of a
  **JSON array** of `{data:{healthUserId, dataType, operation, intervals[...]}}` — it carries the changed day,
  **not the values**, so the receiver fetches them. The secret is echoed back in the `Authorization` header, and
  a `GOOGLE-HEALTH-API-SIGNATURE` (Tink ECDSA over the raw body) is also included. Acknowledge with `<400`
  quickly; Google retries `408/429/5xx`/timeouts for up to 24 h, so delivery is at-least-once.

## 2. Google Cloud setup (what you provide)

Create a Google Cloud project, enable the Google Health API, and configure an OAuth client — `client_id`,
`client_secret`, an authorized redirect URI (`https://<frontend-host>/integrations/google-health/callback`),
and the three read scopes. Because the scopes are Restricted, a privacy/security review is required before
production. Provide these to the service via `habitloop.google-health.*`; the client secret comes from env /
Secrets Manager and is never committed. Webhook subscriber management additionally needs a service account with
a Google Health API role.

## 3. Outbound internet prerequisite

On AWS the services run in private subnets that reach AWS services through VPC endpoints, with no NAT Gateway.
Google Health calls need public egress to `accounts.google.com`, `oauth2.googleapis.com` and
`health.googleapis.com`. Setting `google_health_enabled = true` turns on a **free-tier NAT instance** in the
network module — a `t3.micro` in a public subnet (IP forwarding + MASQUERADE, source/dest check off) with the
app route table's `0.0.0.0/0` pointing at it — cheaper than a managed NAT Gateway. The same flag wires the
`GOOGLE_HEALTH_*` config and the client id/secret/webhook secret (from Secrets Manager) into the
integration-service task. Local development already has internet, so it works there without any of this.

## 4. Data model (integration-service)

- **`google_health_accounts`** — one row per connected user (`UNIQUE(tenant_id, user_id)`): `health_user_id`,
  `token_secret_ref`, `scopes`, `access_expires_at`, `status` (CONNECTED / ERROR / REVOKED), `connected_at`,
  `last_sync_at`, and `last_synced_date` (the polling cursor).
- **`google_health_webhook_inbox`** — durable buffer of received notifications, drained asynchronously.
- **`partner_event_outbox`** — the transactional outbox the service writes `partner.event.received` to (the
  normalizer Lambda then produces `partner.activity.normalized`).
- The access + refresh tokens live as a JSON blob in the `SecretStore` (Secrets Manager) under
  `token_secret_ref`; RDS holds only the reference, never the tokens.

## 5. Endpoints

| Method | Path | Auth | Purpose |
|---|---|---|---|
| GET | `/api/integrations/google-health/authorize-url?state=` | JWT | Build the Google authorize URL |
| POST | `/api/integrations/google-health/callback` `{code}` | JWT | Exchange code → tokens, fetch identity, store account |
| GET | `/api/integrations/google-health/status` | JWT | `{connected, healthUserId?, scopes?, connectedAt?, lastSyncAt?}` |
| POST | `/api/integrations/google-health/sync` | JWT | On-demand sync — pull the latest completed-day data now |
| DELETE | `/api/integrations/google-health` | JWT | Disconnect (best-effort token revoke + delete account) |
| POST | `/api/webhooks/google-health` | public, shared-secret | Verification handshake (200) + notifications (204, stored then drained) |

## 6. How it works

**Connect.** The frontend generates a random `state` (kept in `sessionStorage`), calls `authorize-url`, and
redirects the browser to Google's consent screen. Google returns to the callback route with `code` and `state`;
the frontend verifies `state` and POSTs the `code`. The backend exchanges it for tokens, calls
`/v4/users/me/identity` for the `healthUserId`, stores the tokens in Secrets Manager, and upserts the account.

**Token refresh.** The access token lasts an hour; the service refreshes it on demand (`grant_type=refresh_token`)
and persists the new token, reusing the existing refresh token when Google omits a new one.

**Polling sync (primary).** A scheduled job scans all CONNECTED accounts (across tenants, scoping each by its
own `TenantContext`, each in its own transaction). For each account it fetches the daily roll-ups for
steps/sleep/heart-rate, maps them to a canonical activity, and writes `partner.event.received` to the
transactional outbox; the relay publishes it to EventBridge (AWS) / Kafka (local), the **normalizer Lambda**
turns it into `partner.activity.normalized`, and activity-service ingests it. Only **completed** days are emitted
— up to yesterday (IST), exactly once, tracked by the
`last_synced_date` cursor (the first run backfills a configurable look-back window). Because a day's roll-up
keeps changing until the day ends and downstream ingest is idempotent on `externalEventId`, this avoids partial
or duplicate counts. An `ACCOUNT_NOT_LINKED` result marks the account `ERROR` (until it is reconnected);
transient failures are retried on the next run without advancing the cursor. The sync is off by default and runs
only where an events transport and outbound internet are configured.

**Webhooks (real-time).**
- *Subscriber* — a one-time operational step creates the project-level subscriber (via a service-account token)
  for the three data types. Because creating it triggers Google's endpoint-verification handshake, the webhook
  endpoint must already be publicly reachable.
- *Receiver* — the public endpoint authenticates each request by comparing the `Authorization` header to the
  configured secret (constant-time), answers the verification handshake with 200, and for real notifications
  stores each one in the webhook inbox and returns **204** immediately — no slow work in the request.
- *Drainer* — a scheduled worker claims an inbox row (with a lock + lease), resolves the `healthUserId` to the
  connected account(s), fetches the changed day's roll-up, and emits `partner.event.received` through the same
  path as the poller (relay → EventBridge/Kafka → normalizer Lambda → `partner.activity.normalized`). The
  fallible Google calls run outside the database transaction; only the claim, the
  emit and the status update are transactional. Idempotency on `externalEventId` makes Google's retries and
  duplicate deliveries safe.

## 7. Data mapping

| Google Health type | activity_type | value / unit |
|---|---|---|
| `steps` | `ACTIVITY` | steps |
| `sleep` | `SLEEP` | minutes asleep |
| `heart-rate` | `HEART_RATE` | resting bpm |

Each emitted event uses `source = WEARABLE` and `externalEventId = healthUserId:dataType:date`, so
activity-service's uniqueness constraint makes re-delivery idempotent. Wearable activity is shown on its own
dashboard widgets and is **not** counted as a habit completion.

## 8. Security

- The OAuth client secret and every user's tokens live in Secrets Manager; RDS stores only references.
- Connect / status / disconnect are JWT-authenticated. The webhook is public but authenticated by the shared
  secret and the endpoint-verification handshake.
- CSRF on the OAuth flow is covered by the `state` parameter.
- Restricted-scope review (and, past 100 users, an annual CASA security assessment) is required before a
  production launch.

## 9. Planned hardening

- Verify the `GOOGLE-HEALTH-API-SIGNATURE` (Tink ECDSA against Google's rotating public keyset) in addition to
  the shared-secret check.
- Add PKCE to the OAuth flow.
- Broaden data-type coverage and add quota/rate-limit handling and token revocation flows.
