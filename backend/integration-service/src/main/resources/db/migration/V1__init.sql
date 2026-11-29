-- HabitLoop integration-service schema (see docs/04-database-design.md)

CREATE TABLE partner_event_outbox (
    id              UUID         PRIMARY KEY,
    partition_key   VARCHAR(100) NOT NULL,
    envelope        TEXT         NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at    TIMESTAMPTZ,
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error      VARCHAR(500)
);
CREATE INDEX ix_partner_outbox_pending ON partner_event_outbox (next_attempt_at, created_at)
    WHERE published_at IS NULL;
CREATE INDEX ix_partner_outbox_partition ON partner_event_outbox (partition_key, created_at, id)
    WHERE published_at IS NULL;

CREATE TABLE google_health_accounts (
    id                UUID         PRIMARY KEY,
    tenant_id         UUID         NOT NULL,
    user_id           UUID         NOT NULL,
    health_user_id    VARCHAR(80)  NOT NULL,
    token_secret_ref  VARCHAR(200) NOT NULL,
    scopes            VARCHAR(500) NOT NULL,
    access_expires_at TIMESTAMPTZ  NOT NULL,
    status            VARCHAR(12)  NOT NULL DEFAULT 'CONNECTED',
    connected_at      TIMESTAMPTZ  NOT NULL,
    last_sync_at      TIMESTAMPTZ,
    last_synced_date  DATE,
    CONSTRAINT uq_google_health_account UNIQUE (tenant_id, user_id)
);
CREATE INDEX ix_google_health_accounts_status ON google_health_accounts(status);
CREATE INDEX ix_google_health_accounts_tenant_user ON google_health_accounts(tenant_id, user_id);

CREATE TABLE google_health_webhook_inbox (
    id              UUID         PRIMARY KEY,
    health_user_id  VARCHAR(80)  NOT NULL,
    data_type       VARCHAR(40)  NOT NULL,
    operation       VARCHAR(12)  NOT NULL,
    civil_date      DATE,
    raw             TEXT         NOT NULL,
    received_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    processed_at    TIMESTAMPTZ,
    attempts        INTEGER      NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error      VARCHAR(500)
);
CREATE INDEX ix_gh_webhook_inbox_pending ON google_health_webhook_inbox (next_attempt_at)
    WHERE processed_at IS NULL;
