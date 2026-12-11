-- V1: Identity, Organizations, RBAC/ABAC Scope Assignments, and MFA Factors

CREATE TABLE organizations (
    id          UUID PRIMARY KEY,
    name        VARCHAR(255) NOT NULL,
    type        VARCHAR(32)  NOT NULL CHECK (type IN ('INTERNAL', 'CUSTOMER', 'VENDOR')),
    status      VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED', 'INACTIVE')),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_organizations_type_status ON organizations (type, status);

CREATE TABLE users (
    id                    UUID PRIMARY KEY,
    organization_id       UUID         NOT NULL REFERENCES organizations (id),
    email                 VARCHAR(320) NOT NULL,
    password_hash         TEXT         NOT NULL,
    status                VARCHAR(32)  NOT NULL DEFAULT 'PENDING_ACTIVATION'
                          CHECK (status IN ('PENDING_ACTIVATION', 'ACTIVE', 'LOCKED', 'DISABLED')),
    mfa_enabled           BOOLEAN      NOT NULL DEFAULT FALSE,
    failed_login_attempts INTEGER      NOT NULL DEFAULT 0,
    locked_until          TIMESTAMPTZ,
    last_login_at         TIMESTAMPTZ,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_users_email UNIQUE (email)
);

CREATE INDEX idx_users_organization_id ON users (organization_id);
CREATE INDEX idx_users_status ON users (status);

CREATE TABLE roles (
    id          UUID PRIMARY KEY,
    code        VARCHAR(64)  NOT NULL UNIQUE,
    name        VARCHAR(128) NOT NULL,
    scope       VARCHAR(32)  NOT NULL CHECK (scope IN ('PLATFORM', 'ORGANIZATION', 'PROJECT', 'DOCUMENT')),
    description TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE permissions (
    id          UUID PRIMARY KEY,
    code        VARCHAR(128) NOT NULL UNIQUE,
    description TEXT
);

CREATE TABLE role_permissions (
    role_id       UUID NOT NULL REFERENCES roles (id) ON DELETE CASCADE,
    permission_id UUID NOT NULL REFERENCES permissions (id) ON DELETE CASCADE,
    PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE user_roles (
    id          UUID PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role_id     UUID        NOT NULL REFERENCES roles (id) ON DELETE CASCADE,
    scope_type  VARCHAR(32) NOT NULL CHECK (scope_type IN ('PLATFORM', 'ORGANIZATION', 'PROJECT', 'DOCUMENT')),
    scope_id    UUID,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_user_role_scope UNIQUE NULLS NOT DISTINCT (user_id, role_id, scope_type, scope_id)
);

CREATE INDEX idx_user_roles_user_id ON user_roles (user_id);
CREATE INDEX idx_user_roles_scope ON user_roles (scope_type, scope_id);

CREATE TABLE mfa_factors (
    id               UUID PRIMARY KEY,
    user_id          UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    factor_type      VARCHAR(32) NOT NULL CHECK (factor_type IN ('TOTP', 'RECOVERY_CODE')),
    secret_reference TEXT        NOT NULL,
    status           VARCHAR(32) NOT NULL DEFAULT 'PENDING_VERIFICATION'
                     CHECK (status IN ('PENDING_VERIFICATION', 'ACTIVE', 'REVOKED')),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    verified_at      TIMESTAMPTZ
);

CREATE INDEX idx_mfa_factors_user_id_status ON mfa_factors (user_id, status);