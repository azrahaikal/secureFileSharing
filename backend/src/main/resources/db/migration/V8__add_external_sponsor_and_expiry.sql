-- V8: Section 13.1 External Account Governance (Internal Sponsor, Access Expiry, and Review Date)

ALTER TABLE user_invitations
    ADD COLUMN sponsor_user_id   UUID REFERENCES users (id) ON DELETE RESTRICT,
    ADD COLUMN access_expires_at TIMESTAMPTZ,
    ADD COLUMN review_due_at     TIMESTAMPTZ;

ALTER TABLE users
    ADD COLUMN sponsor_user_id   UUID REFERENCES users (id) ON DELETE SET NULL,
    ADD COLUMN access_expires_at TIMESTAMPTZ,
    ADD COLUMN review_due_at     TIMESTAMPTZ;

CREATE INDEX idx_user_invitations_sponsor_user_id ON user_invitations (sponsor_user_id);
CREATE INDEX idx_users_sponsor_user_id ON users (sponsor_user_id);
CREATE INDEX idx_users_access_expires_at ON users (access_expires_at) WHERE access_expires_at IS NOT NULL;