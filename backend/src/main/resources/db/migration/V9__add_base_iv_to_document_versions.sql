ALTER TABLE document_versions
    ADD COLUMN IF NOT EXISTS base_iv VARCHAR(255);