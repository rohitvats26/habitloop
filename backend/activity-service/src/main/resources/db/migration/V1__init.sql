-- HabitLoop activity-service schema (consolidated baseline; see docs/04-database-design.md).
-- Single migration — the app has not been deployed, so there is no migration history to preserve.

CREATE TABLE habits (
    id                UUID         PRIMARY KEY,
    tenant_id         UUID         NOT NULL,
    user_id           UUID         NOT NULL,
    name              VARCHAR(120) NOT NULL,
    description       VARCHAR(500),
    frequency         VARCHAR(20)  NOT NULL DEFAULT 'DAILY',
    schedule          JSONB        NOT NULL DEFAULT '{}',
    target_per_period INT          NOT NULL DEFAULT 1,
    active            BOOLEAN      NOT NULL DEFAULT TRUE,
    paused_until      DATE,
    created_at        TIMESTAMPTZ  NOT NULL,
    updated_at        TIMESTAMPTZ  NOT NULL,
    deleted_at        TIMESTAMPTZ
);
CREATE INDEX ix_habits_tenant_user ON habits(tenant_id, user_id) WHERE deleted_at IS NULL;

CREATE TABLE habit_completions (
    id              UUID        PRIMARY KEY,
    tenant_id       UUID        NOT NULL,
    habit_id        UUID        NOT NULL REFERENCES habits(id),
    user_id         UUID        NOT NULL,
    completion_date DATE        NOT NULL,
    source          VARCHAR(20) NOT NULL DEFAULT 'MANUAL',
    note            VARCHAR(280),
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_completion_per_day UNIQUE (habit_id, completion_date)
);
CREATE INDEX ix_completions_tenant_user_date ON habit_completions(tenant_id, user_id, completion_date);

CREATE TABLE habit_streaks (
    habit_id              UUID        PRIMARY KEY REFERENCES habits(id),
    tenant_id             UUID        NOT NULL,
    user_id               UUID        NOT NULL,
    current_streak        INT         NOT NULL DEFAULT 0,
    longest_streak        INT         NOT NULL DEFAULT 0,
    last_completed        DATE,
    snapshot_date         DATE,
    snapshot_day_longest  INTEGER,
    snapshot_week_longest INTEGER,
    updated_at            TIMESTAMPTZ NOT NULL
);

CREATE TABLE habit_pause_periods (
    id          UUID        PRIMARY KEY,
    tenant_id   UUID        NOT NULL,
    user_id     UUID        NOT NULL,
    habit_id    UUID        NOT NULL REFERENCES habits(id),
    start_date  DATE        NOT NULL,
    resume_date DATE        NOT NULL,
    resumed_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_habit_pause_periods_tenant_habit
    ON habit_pause_periods(tenant_id, habit_id, start_date, resume_date);

CREATE TABLE habit_schedule_versions (
    id                UUID        PRIMARY KEY,
    habit_id          UUID        NOT NULL REFERENCES habits(id),
    tenant_id         UUID        NOT NULL,
    effective_date    DATE        NOT NULL,
    frequency         VARCHAR(20) NOT NULL,
    schedule          JSONB       NOT NULL,
    target_per_period INTEGER     NOT NULL,
    CONSTRAINT uq_habit_schedule_effective UNIQUE (habit_id, effective_date)
);
CREATE INDEX ix_schedule_versions_tenant_habit ON habit_schedule_versions (tenant_id, habit_id, effective_date);

CREATE TABLE activity_log (
    id                UUID         PRIMARY KEY,
    tenant_id         UUID         NOT NULL,
    user_id           UUID         NOT NULL,
    habit_id          UUID,
    activity_type     VARCHAR(40)  NOT NULL,
    value             NUMERIC(12,2),
    unit              VARCHAR(20),
    occurred_at       TIMESTAMPTZ  NOT NULL,
    source            VARCHAR(20)  NOT NULL,
    external_event_id VARCHAR(128),
    created_at        TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_activity_idempotency UNIQUE (tenant_id, user_id, source, external_event_id)
);
CREATE INDEX ix_activitylog_tenant_user_time ON activity_log(tenant_id, user_id, occurred_at);

-- Transactional outbox: activity.logged events, relayed to Kafka/EventBridge.
CREATE TABLE activity_outbox (
    id              UUID         PRIMARY KEY,
    partition_key   VARCHAR(100) NOT NULL,
    envelope        TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at    TIMESTAMPTZ,
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error      VARCHAR(500)
);
CREATE INDEX ix_activity_outbox_pending ON activity_outbox (next_attempt_at, created_at)
    WHERE published_at IS NULL;
CREATE INDEX ix_activity_outbox_partition ON activity_outbox (partition_key, created_at, id)
    WHERE published_at IS NULL;
