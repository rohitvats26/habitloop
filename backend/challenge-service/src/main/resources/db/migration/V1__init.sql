-- HabitLoop challenge-service schema (consolidated baseline; see docs/04-database-design.md).
-- Single migration — the app has not been deployed, so there is no migration history to preserve.

CREATE TABLE challenges (
    id          UUID          PRIMARY KEY,
    tenant_id   UUID          NOT NULL,
    creator_id  UUID          NOT NULL,
    title       VARCHAR(120)  NOT NULL,
    description VARCHAR(1000),
    visibility  VARCHAR(10)   NOT NULL,
    metric      VARCHAR(40)   NOT NULL,
    target      NUMERIC(12,2) NOT NULL,
    starts_on   DATE          NOT NULL,
    ends_on     DATE          NOT NULL,
    status      VARCHAR(12)   NOT NULL DEFAULT 'ACTIVE',
    created_at  TIMESTAMPTZ   NOT NULL,
    updated_at  TIMESTAMPTZ   NOT NULL,
    deleted_at  TIMESTAMPTZ
);
CREATE INDEX ix_challenges_tenant_vis ON challenges(tenant_id, visibility) WHERE deleted_at IS NULL;

CREATE TABLE challenge_invitations (
    id           UUID        PRIMARY KEY,
    tenant_id    UUID        NOT NULL,
    challenge_id UUID        NOT NULL REFERENCES challenges(id),
    inviter_id   UUID        NOT NULL,
    invitee_id   UUID        NOT NULL,
    status       VARCHAR(10) NOT NULL DEFAULT 'PENDING',
    created_at   TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ,
    CONSTRAINT uq_invite UNIQUE (challenge_id, invitee_id)
);
CREATE INDEX ix_invites_tenant_invitee ON challenge_invitations(tenant_id, invitee_id, status);

CREATE TABLE challenge_participants (
    id           UUID          PRIMARY KEY,
    tenant_id    UUID          NOT NULL,
    challenge_id UUID          NOT NULL REFERENCES challenges(id),
    user_id      UUID          NOT NULL,
    joined_at    TIMESTAMPTZ   NOT NULL,
    progress     NUMERIC(12,2) NOT NULL DEFAULT 0,
    completed    BOOLEAN       NOT NULL DEFAULT FALSE,
    CONSTRAINT uq_participant UNIQUE (challenge_id, user_id)
);
CREATE INDEX ix_participants_tenant_user ON challenge_participants(tenant_id, user_id);

CREATE TABLE challenge_progress_events (
    id              UUID        PRIMARY KEY,
    tenant_id       UUID        NOT NULL,
    participant_id  UUID        NOT NULL REFERENCES challenge_participants(id),
    activity_log_id UUID        NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_progress_event UNIQUE (participant_id, activity_log_id)
);

CREATE TABLE achievement_awards (
    id          UUID         PRIMARY KEY,
    tenant_id   UUID         NOT NULL,
    user_id     UUID         NOT NULL,
    code        VARCHAR(40)  NOT NULL,
    source_key  VARCHAR(128) NOT NULL,
    title       VARCHAR(100) NOT NULL,
    description VARCHAR(300) NOT NULL,
    awarded_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_achievement_award UNIQUE (tenant_id, user_id, code, source_key)
);
CREATE INDEX ix_achievement_awards_tenant_user_time
    ON achievement_awards(tenant_id, user_id, awarded_at DESC);

CREATE TABLE achievement_activity_events (
    id              UUID        PRIMARY KEY,
    tenant_id       UUID        NOT NULL,
    user_id         UUID        NOT NULL,
    activity_log_id UUID        NOT NULL,
    completion_date DATE        NOT NULL,
    habit_id        UUID,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_achievement_activity_event UNIQUE (tenant_id, user_id, activity_log_id)
);
CREATE INDEX ix_achievement_activity_dates
    ON achievement_activity_events(tenant_id, user_id, completion_date DESC);
CREATE INDEX ix_achievement_activity_habit_dates
    ON achievement_activity_events (tenant_id, user_id, habit_id, completion_date DESC);

CREATE TABLE achievement_activity_users (
    tenant_id UUID NOT NULL,
    user_id   UUID NOT NULL,
    PRIMARY KEY (tenant_id, user_id)
);
