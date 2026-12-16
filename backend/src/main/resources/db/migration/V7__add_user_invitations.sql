-- V7: Invitations for internal and external onboarding

CREATE TABLE user_invitations (
    id              UUID         PRIMARY KEY,
    organization_id UUID         NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    email           VARCHAR(320) NOT NULL,
    role_code       VARCHAR(64)  NOT NULL REFERENCES roles (code),
    token_hash      VARCHAR(128) NOT NULL UNIQUE,
    status          VARCHAR(32)  NOT NULL DEFAULT 'PENDING'
                    CHECK (status IN ('PENDING', 'ACCEPTED', 'EXPIRED', 'REVOKED')),
    invited_by      UUID         REFERENCES users (id) ON DELETE SET NULL,
    expires_at      TIMESTAMPTZ  NOT NULL,
    accepted_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_invitation_not_admin_role CHECK (role_code <> 'INTERNAL_ADMIN')
);

CREATE INDEX idx_user_invitations_email_status ON user_invitations (email, status);
CREATE INDEX idx_user_invitations_org_id ON user_invitations (organization_id);