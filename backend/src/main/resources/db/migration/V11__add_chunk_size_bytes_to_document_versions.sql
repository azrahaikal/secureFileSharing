ALTER TABLE document_versions
    ADD COLUMN IF NOT EXISTS chunk_size_bytes INTEGER;