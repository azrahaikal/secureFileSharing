ALTER TABLE document_versions
    ADD COLUMN IF NOT EXISTS aad_context TEXT;