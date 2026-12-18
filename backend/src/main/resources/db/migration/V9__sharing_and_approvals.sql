-- V9: Scoped sharing (PROJECT / FOLDER / DOCUMENT) and approval workflow (outbound shares & inbound external uploads)

CREATE TABLE document_shares (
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

CREATE INDEX idx_document_shares_target_user
    ON document_shares (target_user_id, status);

CREATE INDEX idx_document_shares_target_email
    ON document_shares (lower(target_email), status);

CREATE INDEX idx_document_shares_project_scope
    ON document_shares (project_id, scope_type, status);

CREATE INDEX idx_document_shares_document_id
    ON document_shares (document_id, status);

CREATE INDEX idx_document_shares_owner_user_id
    ON document_shares (owner_user_id, created_at DESC);

CREATE TABLE approval_requests (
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

CREATE INDEX idx_approval_requests_status_type
    ON approval_requests (status, request_type);

CREATE INDEX idx_approval_requests_share_id
    ON approval_requests (share_id);

CREATE INDEX idx_approval_requests_document_id
    ON approval_requests (document_id);

CREATE TABLE approval_decisions (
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

CREATE INDEX idx_approval_decisions_request_id
    ON approval_decisions (approval_request_id);