CREATE TABLE organizations (
    id         UUID         PRIMARY KEY,
    name       VARCHAR(200) NOT NULL,
    type       VARCHAR(32)  NOT NULL,
    status     VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_organizations_type
        CHECK (type IN ('INTERNAL', 'CUSTOMER', 'VENDOR')),
    CONSTRAINT chk_organizations_status
        CHECK (status IN ('ACTIVE', 'SUSPENDED', 'INACTIVE'))
);

CREATE INDEX idx_organizations_type_status
    ON organizations (type, status);

CREATE TABLE users (
    id                    UUID         PRIMARY KEY,
    organization_id       UUID         NOT NULL REFERENCES organizations (id) ON DELETE RESTRICT,
    email                 VARCHAR(320) NOT NULL,
    full_name             VARCHAR(200),
    password_hash         TEXT         NOT NULL,
    status                VARCHAR(32)  NOT NULL DEFAULT 'PENDING_VERIFICATION',
    mfa_enabled           BOOLEAN      NOT NULL DEFAULT TRUE,
    failed_login_attempts INT          NOT NULL DEFAULT 0,
    locked_until          TIMESTAMPTZ,
    last_login_at         TIMESTAMPTZ,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT chk_users_status
        CHECK (status IN ('ACTIVE', 'PENDING_VERIFICATION', 'PENDING_APPROVAL', 'LOCKED', 'SUSPENDED', 'DISABLED'))
);

CREATE INDEX idx_users_organization_id
    ON users (organization_id);

CREATE INDEX idx_users_status
    ON users (status);

CREATE TABLE mfa_factors (
    id               UUID         PRIMARY KEY,
    user_id          UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    factor_type      VARCHAR(32)  NOT NULL DEFAULT 'TOTP',
    secret_reference VARCHAR(512) NOT NULL,
    status           VARCHAR(32)  NOT NULL DEFAULT 'PENDING',
    verified_at      TIMESTAMPTZ,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_mfa_factors_type
        CHECK (factor_type IN ('TOTP')),
    CONSTRAINT chk_mfa_factors_status
        CHECK (status IN ('PENDING', 'ACTIVE', 'REVOKED', 'DISABLED'))
);

CREATE INDEX idx_mfa_factors_user_id_status
    ON mfa_factors (user_id, status);