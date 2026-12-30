ALTER TABLE organizations
    ADD COLUMN IF NOT EXISTS storage_quota_bytes BIGINT NULL,
    ADD COLUMN IF NOT EXISTS storage_used_bytes BIGINT NOT NULL DEFAULT 0;

ALTER TABLE organizations
    DROP CONSTRAINT IF EXISTS chk_organizations_storage_quota_non_negative,
    ADD CONSTRAINT chk_organizations_storage_quota_non_negative
        CHECK (storage_quota_bytes IS NULL OR storage_quota_bytes >= 0);

ALTER TABLE organizations
    DROP CONSTRAINT IF EXISTS chk_organizations_storage_used_non_negative,
    ADD CONSTRAINT chk_organizations_storage_used_non_negative
        CHECK (storage_used_bytes >= 0);

-- Backfill existing usage from stored document versions where possible.
-- Uses ciphertext_size_bytes when present, falling back to size_bytes.
WITH usage_by_org AS (
    SELECT
        p.organization_id AS org_id,
        COALESCE(SUM(COALESCE(dv.ciphertext_size_bytes, dv.size_bytes, 0)), 0) AS used_bytes
    FROM documents d
    JOIN projects p ON p.id = d.project_id
    LEFT JOIN document_versions dv ON dv.document_id = d.id
    WHERE p.organization_id IS NOT NULL
      AND COALESCE(d.status, '') <> 'DELETED'
    GROUP BY p.organization_id
)
UPDATE organizations o
SET storage_used_bytes = u.used_bytes
FROM usage_by_org u
WHERE o.id = u.org_id;

CREATE INDEX IF NOT EXISTS idx_organizations_type_status
    ON organizations (type, status);