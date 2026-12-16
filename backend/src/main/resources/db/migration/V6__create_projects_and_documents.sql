DROP TABLE IF EXISTS document_versions CASCADE;
DROP TABLE IF EXISTS documents CASCADE;
DROP TABLE IF EXISTS projects CASCADE;

CREATE TABLE projects (
    id UUID PRIMARY KEY,
    organization_id UUID NOT NULL REFERENCES organizations(id),
    name VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_by UUID NOT NULL REFERENCES users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_projects_org_id ON projects(organization_id);

CREATE TABLE documents (
    id UUID PRIMARY KEY,
    project_id UUID REFERENCES projects(id),
    owner_user_id UUID REFERENCES users(id),
    original_filename VARCHAR(255) NOT NULL,
    relative_path VARCHAR(1024),
    classification VARCHAR(32) NOT NULL DEFAULT 'GENERAL',
    required_approvals INTEGER NOT NULL DEFAULT 1,
    title VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL,
    current_version_id UUID,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_documents_project_id ON documents(project_id);
CREATE INDEX idx_documents_owner_user_id ON documents(owner_user_id);

CREATE TABLE document_versions (
    id UUID PRIMARY KEY,
    document_id UUID NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    version_no INTEGER NOT NULL,
    storage_key VARCHAR(512) NOT NULL UNIQUE,
    size_bytes BIGINT NOT NULL,
    mime_type VARCHAR(255),
    encryption_alg VARCHAR(32),
    wrapped_dek BYTEA,
    kek_key_id VARCHAR(128),
    dek_wrap_alg VARCHAR(32),
    dek_wrap_iv BYTEA,
    base_iv BYTEA,
    chunk_size_bytes INTEGER,
    ciphertext_size_bytes BIGINT,
    plaintext_sha256 VARCHAR(64),
    aad_context JSONB,
    encryption_status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    kek_rotated_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_document_versions_document_id ON document_versions(document_id);

ALTER TABLE documents
    ADD CONSTRAINT fk_documents_current_version
    FOREIGN KEY (current_version_id) REFERENCES document_versions(id);