ALTER TABLE user_invitations
    DROP CONSTRAINT IF EXISTS chk_invitation_not_admin_role;

ALTER TABLE user_invitations
    ADD CONSTRAINT chk_invitation_not_admin_role
    CHECK (role_code <> 'SUPER_ADMIN');