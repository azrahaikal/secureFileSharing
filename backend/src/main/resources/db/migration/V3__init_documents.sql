CREATE TABLE documents (
    id                 UUID PRIMARY KEY,
    original_filename  VARCHAR(255) NOT NULL,
    title              VARCHAR(255) NOT NULL,
    status             VARCHAR(32)  NOT NULL DEFAULT 'AVAILABLE',
    current_version_id UUID,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE TABLE document_versions (
    id           UUID PRIMARY KEY,
    document_id  UUID         NOT NULL REFERENCES documents (id) ON DELETE CASCADE,
    version_no   INT          NOT NULL,
    storage_key  VARCHAR(255) NOT NULL UNIQUE,
    size_bytes   BIGINT       NOT NULL,
    mime_type    VARCHAR(128),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_document_version UNIQUE (document_id, version_no)
);

CREATE INDEX idx_document_versions_document_id ON document_versions (document_id);