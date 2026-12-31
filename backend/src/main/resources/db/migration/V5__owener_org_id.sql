ALTER TABLE organizations
    ADD COLUMN owner_organization_id UUID REFERENCES organizations(id);

CREATE INDEX idx_organizations_owner_org_id
    ON organizations(owner_organization_id);