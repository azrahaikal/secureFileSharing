-- V4: Add AES-256-GCM envelope encryption and KEK rotation metadata to document_versions

ALTER TABLE document_versions
    ADD COLUMN encryption_alg        VARCHAR(32),
    ADD COLUMN wrapped_dek           BYTEA,
    ADD COLUMN kek_key_id            VARCHAR(128),
    ADD COLUMN dek_wrap_alg          VARCHAR(32),
    ADD COLUMN dek_wrap_iv           BYTEA,
    ADD COLUMN base_iv               BYTEA,
    ADD COLUMN chunk_size_bytes      INT,
    ADD COLUMN ciphertext_size_bytes BIGINT,
    ADD COLUMN plaintext_sha256      VARCHAR(64),
    ADD COLUMN aad_context           JSONB,
    ADD COLUMN encryption_status     VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    ADD COLUMN kek_rotated_at        TIMESTAMPTZ;

CREATE INDEX idx_document_versions_kek_key_id
    ON document_versions (kek_key_id)
    WHERE kek_key_id IS NOT NULL;

CREATE INDEX idx_document_versions_encryption_status
    ON document_versions (encryption_status);