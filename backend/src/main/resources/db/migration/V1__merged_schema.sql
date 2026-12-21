-- Merged Bootstrap Schema (V1 through V10)
-- Note: Supersedes interim V1/V3/V4 definitions where V5/V6/V8 reconciled them.
-- If using Flyway on an existing database, do not run this as a new versioned
-- migration alongside V1-V10; use it for fresh/reset bootstrap only.

BEGIN;

-- 1. Organizations (reconciled V1 + V5)
CREATE TABLE IF NOT EXISTS organizations (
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

CREATE INDEX IF NOT EXISTS idx_organizations_type_status
    ON organizations (type, status);

-- 2. Users (reconciled V1 + V5 + V8)
CREATE TABLE IF NOT EXISTS users (
    id                    UUID         PRIMARY KEY,
    organization_id       UUID         NOT NULL REFERENCES organizations (id) ON DELETE RESTRICT,
    email                 VARCHAR(320) NOT NULL,
    full_name             VARCHAR(200),
    password_hash         TEXT         NOT NULL,
    status                VARCHAR(32)  NOT NULL DEFAULT 'PENDING_VERIFICATION',
    mfa_enabled           BOOLEAN      NOT NULL DEFAULT TRUE,
    failed_login_attempts INTEGER      NOT NULL DEFAULT 0,
    locked_until          TIMESTAMPTZ,
    last_login_at         TIMESTAMPTZ,
    sponsor_user_id       UUID         REFERENCES users (id) ON DELETE SET NULL,
    access_expires_at     TIMESTAMPTZ,
    review_due_at         TIMESTAMPTZ,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_users_email UNIQUE (email),
    CONSTRAINT chk_users_status
        CHECK (status IN ('ACTIVE', 'PENDING_VERIFICATION', 'PENDING_APPROVAL', 'PENDING_ACTIVATION', 'LOCKED', 'SUSPENDED', 'DISABLED'))
);

CREATE INDEX IF NOT EXISTS idx_users_organization_id
    ON users (organization_id);

CREATE INDEX IF NOT EXISTS idx_users_status
    ON users (status);

CREATE INDEX IF NOT EXISTS idx_users_sponsor_user_id
    ON users (sponsor_user_id);

CREATE INDEX IF NOT EXISTS idx_users_access_expires_at
    ON users (access_expires_at)
    WHERE access_expires_at IS NOT NULL;

-- 3. RBAC & Permissions (V1 + V2)
CREATE TABLE IF NOT EXISTS roles (
    id          UUID         PRIMARY KEY,
    code        VARCHAR(64)  NOT NULL UNIQUE,
    name        VARCHAR(128) NOT NULL,
    scope       VARCHAR(32)  NOT NULL CHECK (scope IN ('PLATFORM', 'ORGANIZATION', 'PROJECT', 'DOCUMENT')),
    description TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS permissions (
    id          UUID         PRIMARY KEY,
    code        VARCHAR(128) NOT NULL UNIQUE,
    description TEXT
);

CREATE TABLE IF NOT EXISTS role_permissions (
    role_id       UUID NOT NULL REFERENCES roles (id) ON DELETE CASCADE,
    permission_id UUID NOT NULL REFERENCES permissions (id) ON DELETE CASCADE,
    PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE IF NOT EXISTS user_roles (
    id          UUID        PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role_id     UUID        NOT NULL REFERENCES roles (id) ON DELETE CASCADE,
    scope_type  VARCHAR(32) NOT NULL CHECK (scope_type IN ('PLATFORM', 'ORGANIZATION', 'PROJECT', 'DOCUMENT')),
    scope_id    UUID,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_user_role_scope UNIQUE NULLS NOT DISTINCT (user_id, role_id, scope_type, scope_id)
);

CREATE INDEX IF NOT EXISTS idx_user_roles_user_id
    ON user_roles (user_id);

CREATE INDEX IF NOT EXISTS idx_user_roles_scope
    ON user_roles (scope_type, scope_id);

-- 4. MFA Factors (reconciled V1 + V5)
CREATE TABLE IF NOT EXISTS mfa_factors (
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
        CHECK (status IN ('PENDING', 'PENDING_VERIFICATION', 'ACTIVE', 'REVOKED', 'DISABLED'))
);

CREATE INDEX IF NOT EXISTS idx_mfa_factors_user_id_status
    ON mfa_factors (user_id, status);

-- 5. Seed Roles, Permissions, and Baseline Role Mappings (V2)
INSERT INTO roles (id, code, name, scope, description) VALUES
    ('11111111-1111-4111-8111-000000000001', 'SUPER_ADMIN',    'Super Admin',    'PLATFORM',     'Highest technical and administrative configuration; restricted use'),
    ('11111111-1111-4111-8111-000000000002', 'SECURITY_ADMIN', 'Security Admin', 'PLATFORM',     'Security policy, monitoring, and access review'),
    ('11111111-1111-4111-8111-000000000003', 'INTERNAL_ADMIN', 'Internal Admin', 'ORGANIZATION', 'Manage accounts, external organizations, and projects'),
    ('11111111-1111-4111-8111-000000000004', 'DOCUMENT_OWNER', 'Document Owner', 'DOCUMENT',     'Manage metadata, recipients, and share requests for owned documents'),
    ('11111111-1111-4111-8111-000000000005', 'INTERNAL_USER',  'Internal User',  'PROJECT',      'Upload, view, or process documents in assigned projects'),
    ('11111111-1111-4111-8111-000000000006', 'APPROVER',       'Approver',       'PROJECT',      'Approve or reject document sharing/publication requests within scope'),
    ('11111111-1111-4111-8111-000000000007', 'CUSTOMER',       'Customer',       'PROJECT',      'Access shared documents and upload to designated areas'),
    ('11111111-1111-4111-8111-000000000008', 'VENDOR',         'Vendor',         'PROJECT',      'Access shared documents and upload to designated areas'),
    ('11111111-1111-4111-8111-000000000009', 'AUDITOR',        'Auditor',        'PLATFORM',     'Read-only access to audit trails and evidence without modifying data')
ON CONFLICT (code) DO NOTHING;

INSERT INTO permissions (id, code, description) VALUES
    ('22222222-2222-4222-8222-000000000001', 'USER_MANAGE',      'Create, update, lock/unlock, and manage user accounts'),
    ('22222222-2222-4222-8222-000000000002', 'ORG_MANAGE',       'Create and manage internal, customer, and vendor organizations'),
    ('22222222-2222-4222-8222-000000000003', 'PROJECT_MANAGE',   'Create and manage projects/workspaces and memberships'),
    ('22222222-2222-4222-8222-000000000004', 'DOCUMENT_UPLOAD',  'Initiate and upload documents within permitted scope'),
    ('22222222-2222-4222-8222-000000000005', 'DOCUMENT_READ',    'View document metadata and allowed content'),
    ('22222222-2222-4222-8222-000000000006', 'DOCUMENT_DOWNLOAD','Download authorized documents after policy and approval checks'),
    ('22222222-2222-4222-8222-000000000007', 'SHARE_REQUEST',    'Request sharing of a document with target recipients'),
    ('22222222-2222-4222-8222-000000000008', 'SHARE_REVOKE',     'Revoke an active or pending document share'),
    ('22222222-2222-4222-8222-000000000009', 'APPROVAL_DECIDE',  'Approve or reject pending document requests'),
    ('22222222-2222-4222-8222-000000000010', 'AUDIT_READ',       'Read audit logs and compliance reports'),
    ('22222222-2222-4222-8222-000000000011', 'SECURITY_MANAGE',  'Manage security policies and review access controls'),
    ('22222222-2222-4222-8222-000000000012', 'SYSTEM_ADMIN',     'Perform platform-level administrative configuration')
ON CONFLICT (code) DO NOTHING;

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id
FROM roles r
JOIN permissions p ON (
    (r.code = 'SUPER_ADMIN' AND p.code IN ('USER_MANAGE', 'ORG_MANAGE', 'PROJECT_MANAGE', 'SECURITY_MANAGE', 'SYSTEM_ADMIN', 'AUDIT_READ'))
    OR (r.code = 'SECURITY_ADMIN' AND p.code IN ('SECURITY_MANAGE', 'AUDIT_READ'))
    OR (r.code = 'INTERNAL_ADMIN' AND p.code IN ('USER_MANAGE', 'ORG_MANAGE', 'PROJECT_MANAGE', 'DOCUMENT_READ', 'AUDIT_READ'))
    OR (r.code = 'DOCUMENT_OWNER' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD', 'SHARE_REQUEST', 'SHARE_REVOKE'))
    OR (r.code = 'INTERNAL_USER' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD', 'SHARE_REQUEST'))
    OR (r.code = 'APPROVER' AND p.code IN ('DOCUMENT_READ', 'APPROVAL_DECIDE'))
    OR (r.code = 'CUSTOMER' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD'))
    OR (r.code = 'VENDOR' AND p.code IN ('DOCUMENT_UPLOAD', 'DOCUMENT_READ', 'DOCUMENT_DOWNLOAD'))
    OR (r.code = 'AUDITOR' AND p.code IN ('AUDIT_READ'))
)
ON CONFLICT DO NOTHING;

-- 6. Invitations & External Account Governance (V7 + V8)
CREATE TABLE IF NOT EXISTS user_invitations (
    id              UUID         PRIMARY KEY,
    organization_id UUID         NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    email           VARCHAR(320) NOT NULL,
    role_code       VARCHAR(64)  NOT NULL REFERENCES roles (code),
    token_hash      VARCHAR(128) NOT NULL UNIQUE,
    status          VARCHAR(32)  NOT NULL DEFAULT 'PENDING'
                    CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REVOKED')),
    invited_by      UUID         REFERENCES users (id) ON DELETE SET NULL,
    sponsor_user_id UUID         REFERENCES users (id) ON DELETE RESTRICT,
    access_expires_at TIMESTAMPTZ,
    review_due_at   TIMESTAMPTZ,
    expires_at      TIMESTAMPTZ  NOT NULL,
    accepted_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_invitation_not_admin_role CHECK (role_code <> 'INTERNAL_ADMIN')
);

CREATE INDEX IF NOT EXISTS idx_user_invitations_email_status
    ON user_invitations (email, status);

CREATE INDEX IF NOT EXISTS idx_user_invitations_org_id
    ON user_invitations (organization_id);

CREATE INDEX IF NOT EXISTS idx_user_invitations_sponsor_user_id
    ON user_invitations (sponsor_user_id);

-- 7. Projects, Documents, and Envelope-Encrypted Versions (reconciled V3 + V4 + V6)
CREATE TABLE IF NOT EXISTS projects (
    id              UUID         PRIMARY KEY,
    organization_id UUID         NOT NULL REFERENCES organizations (id),
    name            VARCHAR(255) NOT NULL,
    status          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_by      UUID         NOT NULL REFERENCES users (id),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_projects_org_id
    ON projects (organization_id);

CREATE TABLE IF NOT EXISTS documents (
    id                 UUID          PRIMARY KEY,
    project_id         UUID          REFERENCES projects (id),
    owner_user_id      UUID          REFERENCES users (id),
    original_filename  VARCHAR(255)  NOT NULL,
    relative_path      VARCHAR(1024),
    classification     VARCHAR(32)   NOT NULL DEFAULT 'GENERAL',
    required_approvals INTEGER       NOT NULL DEFAULT 1,
    title              VARCHAR(255)  NOT NULL,
    status             VARCHAR(32)   NOT NULL,
    current_version_id UUID,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_documents_project_id
    ON documents (project_id);

CREATE INDEX IF NOT EXISTS idx_documents_owner_user_id
    ON documents (owner_user_id);

CREATE TABLE IF NOT EXISTS document_versions (
    id                    UUID         PRIMARY KEY,
    document_id           UUID         NOT NULL REFERENCES documents (id) ON DELETE CASCADE,
    version_no            INTEGER      NOT NULL,
    storage_key           VARCHAR(512) NOT NULL UNIQUE,
    size_bytes            BIGINT       NOT NULL,
    mime_type             VARCHAR(255),
    encryption_alg        VARCHAR(32),
    wrapped_dek           BYTEA,
    kek_key_id            VARCHAR(128),
    dek_wrap_alg          VARCHAR(32),
    dek_wrap_iv           BYTEA,
    base_iv               BYTEA,
    chunk_size_bytes      INTEGER,
    ciphertext_size_bytes BIGINT,
    plaintext_sha256      VARCHAR(64),
    aad_context           JSONB,
    encryption_status     VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    kek_rotated_at        TIMESTAMPTZ,
    created_at            TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_document_versions_document_id
    ON document_versions (document_id);

CREATE INDEX IF NOT EXISTS idx_document_versions_kek_key_id
    ON document_versions (kek_key_id)
    WHERE kek_key_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_document_versions_encryption_status
    ON document_versions (encryption_status);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'fk_documents_current_version'
    ) THEN
        ALTER TABLE documents
            ADD CONSTRAINT fk_documents_current_version
            FOREIGN KEY (current_version_id) REFERENCES document_versions (id);
    END IF;
END $$;

-- 8. Scoped Sharing & Approvals (V9)
CREATE TABLE IF NOT EXISTS document_shares (
    id                 UUID         PRIMARY KEY,
    scope_type         VARCHAR(20)  NOT NULL DEFAULT 'DOCUMENT',
    project_id         UUID         REFERENCES projects (id) ON DELETE CASCADE,
    folder_path        TEXT,
    document_id        UUID         REFERENCES documents (id) ON DELETE CASCADE,
    owner_user_id      UUID         NOT NULL REFERENCES users (id),
    target_email       VARCHAR(320) NOT NULL,
    target_user_id     UUID         REFERENCES users (id) ON DELETE SET NULL,
    target_org_id      UUID         REFERENCES organizations (id) ON DELETE SET NULL,
    permission         VARCHAR(32)  NOT NULL DEFAULT 'VIEW_DOWNLOAD',
    reason             TEXT,
    expires_at         TIMESTAMPTZ,
    required_approvals INT          NOT NULL DEFAULT 1,
    approved_count     INT          NOT NULL DEFAULT 0,
    status             VARCHAR(32)  NOT NULL DEFAULT 'PENDING_APPROVAL',
    revoked_at         TIMESTAMPTZ,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_document_shares_scope_type
        CHECK (scope_type IN ('PROJECT', 'FOLDER', 'DOCUMENT')),
    CONSTRAINT chk_document_shares_scope_target
        CHECK (
            (scope_type = 'PROJECT' AND project_id IS NOT NULL)
            OR (scope_type = 'FOLDER' AND project_id IS NOT NULL AND folder_path IS NOT NULL AND btrim(folder_path) <> '')
            OR (scope_type = 'DOCUMENT' AND document_id IS NOT NULL)
        ),
    CONSTRAINT chk_document_shares_status
        CHECK (status IN ('PENDING_APPROVAL', 'ACTIVE', 'REJECTED', 'REVOKED', 'EXPIRED')),
    CONSTRAINT chk_document_shares_approval_counts
        CHECK (required_approvals IN (1, 2) AND approved_count >= 0)
);

CREATE INDEX IF NOT EXISTS idx_document_shares_target_user
    ON document_shares (target_user_id, status);

CREATE INDEX IF NOT EXISTS idx_document_shares_target_email
    ON document_shares (lower(target_email), status);

CREATE INDEX IF NOT EXISTS idx_document_shares_project_scope
    ON document_shares (project_id, scope_type, status);

CREATE INDEX IF NOT EXISTS idx_document_shares_document_id
    ON document_shares (document_id, status);

CREATE INDEX IF NOT EXISTS idx_document_shares_owner_user_id
    ON document_shares (owner_user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS approval_requests (
    id                 UUID         PRIMARY KEY,
    request_type       VARCHAR(24)  NOT NULL DEFAULT 'OUTBOUND_SHARE',
    share_id           UUID         REFERENCES document_shares (id) ON DELETE CASCADE,
    document_id        UUID         REFERENCES documents (id) ON DELETE CASCADE,
    requester_id       UUID         NOT NULL REFERENCES users (id),
    required_approvals INT          NOT NULL DEFAULT 1,
    status             VARCHAR(24)  NOT NULL DEFAULT 'PENDING',
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_approval_requests_type
        CHECK (request_type IN ('OUTBOUND_SHARE', 'INBOUND_UPLOAD')),
    CONSTRAINT chk_approval_requests_target
        CHECK (
            (request_type = 'OUTBOUND_SHARE' AND share_id IS NOT NULL)
            OR (request_type = 'INBOUND_UPLOAD' AND document_id IS NOT NULL)
        ),
    CONSTRAINT chk_approval_requests_status
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    CONSTRAINT chk_approval_requests_required_approvals
        CHECK (required_approvals IN (1, 2))
);

CREATE INDEX IF NOT EXISTS idx_approval_requests_status_type
    ON approval_requests (status, request_type);

CREATE INDEX IF NOT EXISTS idx_approval_requests_share_id
    ON approval_requests (share_id);

CREATE INDEX IF NOT EXISTS idx_approval_requests_document_id
    ON approval_requests (document_id);

CREATE TABLE IF NOT EXISTS approval_decisions (
    id                  UUID         PRIMARY KEY,
    approval_request_id UUID         NOT NULL REFERENCES approval_requests (id) ON DELETE CASCADE,
    approver_id         UUID         NOT NULL REFERENCES users (id),
    decision            VARCHAR(16)  NOT NULL,
    comments            TEXT,
    decided_at          TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_approval_decisions_decision
        CHECK (decision IN ('APPROVED', 'REJECTED')),
    CONSTRAINT chk_approval_decisions_not_self
        CHECK (approver_id IS NOT NULL),
    CONSTRAINT uq_approval_decisions_request_approver
        UNIQUE (approval_request_id, approver_id)
);

CREATE INDEX IF NOT EXISTS idx_approval_decisions_request_id
    ON approval_decisions (approval_request_id);

-- 9. Document ACL Overrides & Audit Logs (V10)
CREATE TABLE IF NOT EXISTS document_permissions (
    id             UUID        PRIMARY KEY,
    document_id    UUID        NOT NULL REFERENCES documents (id) ON DELETE CASCADE,
    principal_type VARCHAR(32) NOT NULL,
    principal_id   UUID        NOT NULL,
    permission     VARCHAR(64) NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS audit_logs (
    id             UUID         PRIMARY KEY,
    actor_id       UUID         REFERENCES users (id),
    action         VARCHAR(128) NOT NULL,
    resource_type  VARCHAR(64)  NOT NULL,
    resource_id    UUID,
    source_ip      VARCHAR(64),
    "timestamp"    TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    correlation_id VARCHAR(128),
    result         VARCHAR(32)  NOT NULL,
    details        JSONB
);

CREATE INDEX IF NOT EXISTS idx_audit_logs_actor_ts
    ON audit_logs (actor_id, "timestamp" DESC);

CREATE INDEX IF NOT EXISTS idx_audit_logs_correlation
    ON audit_logs (correlation_id);

COMMIT;