# 04 — Database Design

**Database-per-service** on Amazon RDS (PostgreSQL) for transactional data, plus a **DynamoDB** single-table
for aggregated analytics. Every tenant-owned RDS table carries a non-null `tenant_id` and is indexed on it;
all ids are UUIDs; timestamps are `timestamptz` (UTC) while day/week math uses India Standard Time
(`Asia/Kolkata`).

Conventions: `created_at` / `updated_at` on every table; soft-delete via `deleted_at` where deletion must be
reversible (habits, challenges). The authoritative DDL for each service is its single
`src/main/resources/db/migration/V1__init.sql` (see §6); the SQL below mirrors that schema.

---

## 1. `habitloop_user` (user-service)

```sql
CREATE TABLE tenants (
    id         UUID PRIMARY KEY,
    name       VARCHAR(120) NOT NULL,
    join_code  VARCHAR(16)  NOT NULL UNIQUE,          -- for invite-based join (AS-6)
    status     VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL
);

CREATE TABLE roles (
    id   SERIAL      PRIMARY KEY,
    name VARCHAR(30) NOT NULL UNIQUE                   -- USER, TENANT_ADMIN, SYSTEM
);

CREATE TABLE users (
    id            UUID PRIMARY KEY,
    tenant_id     UUID NOT NULL REFERENCES tenants(id),
    email         VARCHAR(255) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,               -- BCrypt
    status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_users_tenant_email UNIQUE (tenant_id, email)  -- email unique per tenant
);
CREATE INDEX ix_users_tenant ON users(tenant_id);

CREATE TABLE user_roles (
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role_id INT  NOT NULL REFERENCES roles(id),
    PRIMARY KEY (user_id, role_id)
);

CREATE TABLE user_profiles (
    user_id      UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    tenant_id    UUID NOT NULL,
    display_name VARCHAR(80),
    timezone     VARCHAR(64) NOT NULL DEFAULT 'Asia/Kolkata',  -- fixed product timezone (AS-15)
    avatar_url   VARCHAR(512),
    updated_at   TIMESTAMPTZ NOT NULL
);
```

**Notes.** Email is unique *within* a tenant, not globally — two tenants may share a user email. `join_code`
supports invite-based onboarding. Only the BCrypt hash is stored; raw passwords never are.

---

## 2. `habitloop_activity` (activity-service)

```sql
CREATE TABLE habits (
    id          UUID PRIMARY KEY,
    tenant_id   UUID NOT NULL,
    user_id     UUID NOT NULL,
    name        VARCHAR(120) NOT NULL,
    description VARCHAR(500),
    frequency   VARCHAR(20) NOT NULL DEFAULT 'DAILY',  -- DAILY, WEEKLY, CUSTOM
    schedule    JSONB NOT NULL DEFAULT '{}',           -- {daysOfWeek:[1,3,5], targetTime:"07:00", perWeek:3}
    target_per_period INT NOT NULL DEFAULT 1,
    active      BOOLEAN NOT NULL DEFAULT true,
    paused_until DATE,                                 -- temporary pause end date (Asia/Kolkata)
    created_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL,
    deleted_at  TIMESTAMPTZ
);
CREATE INDEX ix_habits_tenant_user ON habits(tenant_id, user_id) WHERE deleted_at IS NULL;

CREATE TABLE habit_schedule_versions (
    id UUID PRIMARY KEY,
    habit_id UUID NOT NULL REFERENCES habits(id),
    tenant_id UUID NOT NULL,
    effective_date DATE NOT NULL,                      -- IST date, inclusive
    frequency VARCHAR(20) NOT NULL,
    schedule JSONB NOT NULL,
    target_per_period INTEGER NOT NULL,
    UNIQUE (habit_id, effective_date)
);
CREATE INDEX ix_schedule_versions_tenant_habit
    ON habit_schedule_versions(tenant_id, habit_id, effective_date);

CREATE TABLE habit_pause_periods (
    id          UUID PRIMARY KEY,
    tenant_id   UUID NOT NULL,
    user_id     UUID NOT NULL,
    habit_id    UUID NOT NULL REFERENCES habits(id),
    start_date  DATE NOT NULL,
    resume_date DATE NOT NULL,                         -- exclusive: the first active day
    resumed_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_habit_pause_periods_tenant_habit
    ON habit_pause_periods(tenant_id, habit_id, start_date, resume_date);

CREATE TABLE habit_completions (
    id            UUID PRIMARY KEY,
    tenant_id     UUID NOT NULL,
    habit_id      UUID NOT NULL REFERENCES habits(id),
    user_id       UUID NOT NULL,
    completion_date DATE NOT NULL,                     -- IST day
    source        VARCHAR(20) NOT NULL DEFAULT 'MANUAL',  -- MANUAL, WEARABLE
    note          VARCHAR(280),
    created_at    TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_completion_per_day UNIQUE (habit_id, completion_date)  -- one completion per habit per day
);
CREATE INDEX ix_completions_tenant_user_date ON habit_completions(tenant_id, user_id, completion_date);

CREATE TABLE habit_streaks (
    habit_id              UUID PRIMARY KEY REFERENCES habits(id),
    tenant_id             UUID NOT NULL,
    user_id               UUID NOT NULL,
    current_streak        INT NOT NULL DEFAULT 0,
    longest_streak        INT NOT NULL DEFAULT 0,
    last_completed        DATE,
    snapshot_date         DATE,                        -- IST Monday baseline; null means rebuild needed
    snapshot_day_longest  INT,
    snapshot_week_longest INT,
    updated_at            TIMESTAMPTZ NOT NULL
);

-- Normalized activity log: the single source of truth for "an activity happened",
-- whether recorded manually or ingested from Google Health. Idempotent on the external key.
CREATE TABLE activity_log (
    id                UUID PRIMARY KEY,
    tenant_id         UUID NOT NULL,
    user_id           UUID NOT NULL,
    habit_id          UUID,                             -- nullable: wearable/generic activity
    activity_type     VARCHAR(40) NOT NULL,             -- ACTIVITY (steps), SLEEP, HEART_RATE, ...
    value             NUMERIC(12,2),                    -- normalized metric (steps, minutes, bpm)
    unit              VARCHAR(20),
    occurred_at       TIMESTAMPTZ NOT NULL,
    source            VARCHAR(20) NOT NULL,             -- MANUAL, WEARABLE
    external_event_id VARCHAR(128),                     -- e.g. healthUserId:dataType:date, for idempotency
    created_at        TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_activity_idempotency
        UNIQUE (tenant_id, user_id, source, external_event_id)   -- NFR-2: no duplicate logs
);
CREATE INDEX ix_activitylog_tenant_user_time ON activity_log(tenant_id, user_id, occurred_at);

-- Transactional outbox: activity.logged events, relayed to Kafka / EventBridge.
CREATE TABLE activity_outbox (
    id              UUID PRIMARY KEY,
    partition_key   VARCHAR(100) NOT NULL,
    envelope        TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at    TIMESTAMPTZ,
    attempts        INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error      VARCHAR(500)
);
CREATE INDEX ix_activity_outbox_pending ON activity_outbox(next_attempt_at, created_at)
    WHERE published_at IS NULL;
CREATE INDEX ix_activity_outbox_partition ON activity_outbox(partition_key, created_at, id)
    WHERE published_at IS NULL;
```

**Notes.** Two uniqueness guards provide idempotency: `uq_completion_per_day` (one manual tick per habit per
day) and `uq_activity_idempotency` (one log per external event). The `schedule` JSONB keeps frequency flexible
without extra tables. Streaks are stored denormalized for fast reads and recomputed on write, using the
schedule effective on each completion date. Wearable activity (`source = WEARABLE`) is logged here but is
excluded from habit-completion counts downstream.

---

## 3. `habitloop_challenge` (challenge-service)

```sql
CREATE TABLE challenges (
    id          UUID PRIMARY KEY,
    tenant_id   UUID NOT NULL,
    creator_id  UUID NOT NULL,
    title       VARCHAR(120) NOT NULL,
    description VARCHAR(1000),
    visibility  VARCHAR(10) NOT NULL,                  -- PUBLIC, PRIVATE
    metric      VARCHAR(40) NOT NULL,                  -- e.g. DAYS_COMPLETED, STEPS
    target      NUMERIC(12,2) NOT NULL,                -- goal within the window
    starts_on   DATE NOT NULL,
    ends_on     DATE NOT NULL,
    status      VARCHAR(12) NOT NULL DEFAULT 'ACTIVE', -- DRAFT, ACTIVE, ENDED
    created_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL,
    deleted_at  TIMESTAMPTZ
);
CREATE INDEX ix_challenges_tenant_vis ON challenges(tenant_id, visibility) WHERE deleted_at IS NULL;

CREATE TABLE challenge_invitations (
    id           UUID PRIMARY KEY,
    tenant_id    UUID NOT NULL,
    challenge_id UUID NOT NULL REFERENCES challenges(id),
    inviter_id   UUID NOT NULL,
    invitee_id   UUID NOT NULL,
    status       VARCHAR(10) NOT NULL DEFAULT 'PENDING',  -- PENDING, ACCEPTED, REJECTED
    created_at   TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ,
    CONSTRAINT uq_invite UNIQUE (challenge_id, invitee_id)
);
CREATE INDEX ix_invites_tenant_invitee ON challenge_invitations(tenant_id, invitee_id, status);

CREATE TABLE challenge_participants (
    id           UUID PRIMARY KEY,
    tenant_id    UUID NOT NULL,
    challenge_id UUID NOT NULL REFERENCES challenges(id),
    user_id      UUID NOT NULL,
    joined_at    TIMESTAMPTZ NOT NULL,
    progress     NUMERIC(12,2) NOT NULL DEFAULT 0,     -- accumulated metric
    completed    BOOLEAN NOT NULL DEFAULT false,
    CONSTRAINT uq_participant UNIQUE (challenge_id, user_id)
);
CREATE INDEX ix_participants_tenant_user ON challenge_participants(tenant_id, user_id);

CREATE TABLE challenge_progress_events (
    id              UUID PRIMARY KEY,
    tenant_id       UUID NOT NULL,
    participant_id  UUID NOT NULL REFERENCES challenge_participants(id),
    activity_log_id UUID NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_progress_event UNIQUE (participant_id, activity_log_id)
);

CREATE TABLE achievement_awards (
    id          UUID PRIMARY KEY,
    tenant_id   UUID NOT NULL,
    user_id     UUID NOT NULL,
    code        VARCHAR(40) NOT NULL,
    source_key  VARCHAR(128) NOT NULL,
    title       VARCHAR(100) NOT NULL,
    description VARCHAR(300) NOT NULL,
    awarded_at  TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_achievement_award UNIQUE (tenant_id, user_id, code, source_key)
);
CREATE INDEX ix_achievement_awards_tenant_user_time
    ON achievement_awards(tenant_id, user_id, awarded_at DESC);

CREATE TABLE achievement_activity_events (
    id              UUID PRIMARY KEY,
    tenant_id       UUID NOT NULL,
    user_id         UUID NOT NULL,
    activity_log_id UUID NOT NULL,
    habit_id        UUID,
    completion_date DATE NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_achievement_activity_event UNIQUE (tenant_id, user_id, activity_log_id)
);
CREATE INDEX ix_achievement_activity_dates
    ON achievement_activity_events(tenant_id, user_id, completion_date DESC);
CREATE INDEX ix_achievement_activity_habit_dates
    ON achievement_activity_events(tenant_id, user_id, habit_id, completion_date DESC);

CREATE TABLE achievement_activity_users (
    tenant_id UUID NOT NULL,
    user_id   UUID NOT NULL,
    PRIMARY KEY (tenant_id, user_id)
);
```

**Notes.** Progress accumulates from consumed `activity.logged` events (`challenge_progress_events` makes that
idempotent per `(participant, activity_log)`); `completed` flips when `progress >= target`. Invitations are
unique per `(challenge, invitee)`. The service also records earned achievements and the activity-event
receipts that drive milestone awards; unique keys keep both idempotent, and the per-user lock rows serialize
milestone calculation.

---

## 4. `habitloop_integration` (integration-service)

```sql
-- One Google Health (OAuth) connection per user. Tokens are NOT stored here — only a reference into
-- Secrets Manager. `last_synced_date` is the polling cursor (latest completed day emitted).
CREATE TABLE google_health_accounts (
    id                UUID PRIMARY KEY,
    tenant_id         UUID NOT NULL,
    user_id           UUID NOT NULL,
    health_user_id    VARCHAR(80)  NOT NULL,               -- Google Health user id (from users/me/identity)
    token_secret_ref  VARCHAR(200) NOT NULL,               -- Secrets Manager reference, not the tokens
    scopes            VARCHAR(500) NOT NULL,
    access_expires_at TIMESTAMPTZ  NOT NULL,
    status            VARCHAR(12)  NOT NULL DEFAULT 'CONNECTED',  -- CONNECTED, ERROR, REVOKED
    connected_at      TIMESTAMPTZ  NOT NULL,
    last_sync_at      TIMESTAMPTZ,
    last_synced_date  DATE,                                -- polling cursor: latest completed day emitted
    CONSTRAINT uq_google_health_account UNIQUE (tenant_id, user_id)
);
CREATE INDEX ix_google_health_accounts_tenant_user ON google_health_accounts(tenant_id, user_id);
CREATE INDEX ix_google_health_accounts_status ON google_health_accounts(status);

-- Durable inbox for Google Health push webhooks: acknowledged fast (204), then drained asynchronously.
CREATE TABLE google_health_webhook_inbox (
    id               UUID PRIMARY KEY,
    health_user_id   VARCHAR(80)  NOT NULL,
    data_type        VARCHAR(40)  NOT NULL,                -- steps / sleep / heart-rate
    operation        VARCHAR(12)  NOT NULL,                -- UPSERT / DELETE
    civil_date       DATE,
    raw              TEXT         NOT NULL,
    received_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at     TIMESTAMPTZ,
    attempts         INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error       VARCHAR(500)
);
CREATE INDEX ix_gh_webhook_inbox_pending ON google_health_webhook_inbox(next_attempt_at)
    WHERE processed_at IS NULL;

-- Transactional outbox: integration-service writes partner.event.received here; the relay publishes it to the
-- normalizer Lambda, which emits partner.activity.normalized.
CREATE TABLE partner_event_outbox (
    id              UUID PRIMARY KEY,
    partition_key   VARCHAR(100) NOT NULL,
    envelope        TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at    TIMESTAMPTZ,
    attempts        INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error      VARCHAR(500)
);
CREATE INDEX ix_partner_outbox_pending ON partner_event_outbox(next_attempt_at, created_at)
    WHERE published_at IS NULL;
CREATE INDEX ix_partner_outbox_partition ON partner_event_outbox(partition_key, created_at, id)
    WHERE published_at IS NULL;
```

**Notes.** Google Health **tokens are referenced, not stored** — the access/refresh tokens live in Secrets
Manager under `token_secret_ref` (NFR-4); RDS holds only the reference. The webhook endpoint acknowledges fast
by persisting to `google_health_webhook_inbox`; a scheduled drainer fetches the changed day and writes the
mapped activity to `partner_event_outbox` in one transaction, from which the relay publishes
`partner.event.received`; the normalizer Lambda turns it into `partner.activity.normalized`. De-duplication is
by `externalEventId = healthUserId:dataType:date`, enforced in `activity_log`, so a re-polled day or a
redelivered webhook never creates a duplicate.

---

## 5. DynamoDB — `habitloop-analytics` (analytics-service)

A single-table design optimized for the dashboard's read patterns.

| Attribute | Example | Meaning |
|-----------|---------|---------|
| `PK` (partition) | `TENANT#t1#USER#u9` | scopes every item to tenant + user (isolation + locality) |
| `SK` (sort) | `STAT#DAILY#2026-11-23` / `STAT#WEEKLY#2026-W47` / `CHALLENGE#c3` / `PATTERN#SUMMARY` | item type |
| `completions` | `3` | count for that period |
| `targetMet` | `true` | whether the target was met |
| `currentStreak` | `12` | streak snapshot |
| `byHour` | `{ "07": 5, "18": 9 }` | completions by hour (feeds recommendations) |
| `byWeekday` | `{ "MON": 4, "SAT": 1 }` | completions by weekday |
| `updatedAt` | ISO timestamp | last recompute |

**Access patterns:**
- *Daily stats for a user, last N days* → `PK = TENANT#t#USER#u AND begins_with(SK, "STAT#DAILY#")`.
- *Weekly trend* → `begins_with(SK, "STAT#WEEKLY#")`.
- *All challenge rollups for a user* → `begins_with(SK, "CHALLENGE#")`.
- *Pattern summary (for recommendations)* → `SK = PATTERN#SUMMARY` (single item, O(1)).

**GSI-1** (`GSI1PK = TENANT#t#DATE#2026-11-23`, `GSI1SK = USER#u`) supports **cohort** queries — "all users'
daily stats for a date" → tenant-wide insights (FR-E3) without scanning.

**Why DynamoDB here.** Aggregates are read on every dashboard load and are naturally key-value by
tenant+user+period. DynamoDB gives single-digit-millisecond reads, autoscaling for spiky traffic, and the
single-table pattern keeps all of a user's analytics in one partition.

---

## 6. Initialization & seeding

- Each RDS-backed service applies a single **Flyway baseline migration**, `V1__init.sql` (the app has not been
  deployed, so there is no migration history to preserve — the baseline is the full current schema). Spring
  Boot runs it on startup; JPA then validates the entities against it.
- user-service's `V1__init.sql` seeds the base roles (`USER`, `TENANT_ADMIN`, `SYSTEM`). The demo tenant and
  users are seeded at runtime by `DemoDataSeeder` (`habitloop.seed-demo=true`) so passwords are hashed with the
  real encoder.
- **analytics-service** and **recommendation-service** have no RDS migrations — analytics uses DynamoDB and
  recommendation is stateless.
- The DynamoDB table + GSI are created on AWS (see the deployment runbook, doc 11) and by an init script against DynamoDB Local in dev.
