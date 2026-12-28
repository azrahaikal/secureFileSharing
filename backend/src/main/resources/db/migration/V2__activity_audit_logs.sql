CREATE TABLE IF NOT EXISTS activity_audit_logs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    occurred_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    actor_id        UUID NULL,
    actor_email     VARCHAR(255) NOT NULL,
    roles_snapshot  VARCHAR(512) NOT NULL DEFAULT '',
    source_ip       VARCHAR(64) NOT NULL DEFAULT '',
    action          VARCHAR(120) NOT NULL,
    status          VARCHAR(16) NOT NULL CHECK (status IN ('SUCCESS', 'FAILED')),
    target_type     VARCHAR(64) NULL,
    target_id       VARCHAR(128) NULL,
    correlation_id  VARCHAR(128) NULL,
    details         TEXT NULL
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_occurred_at
    ON activity_audit_logs (occurred_at DESC);

CREATE INDEX IF NOT EXISTS idx_audit_logs_actor_email
    ON activity_audit_logs (LOWER(actor_email));

CREATE INDEX IF NOT EXISTS idx_audit_logs_action
    ON activity_audit_logs (action);

CREATE INDEX IF NOT EXISTS idx_audit_logs_status
    ON activity_audit_logs (status);

CREATE INDEX IF NOT EXISTS idx_audit_logs_filters
    ON activity_audit_logs (occurred_at DESC, status, action);