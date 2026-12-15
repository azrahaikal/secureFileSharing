ALTER TABLE document_versions
    ALTER COLUMN aad_context TYPE JSONB
    USING CASE
        WHEN aad_context IS NULL OR btrim(aad_context) = '' THEN NULL
        ELSE aad_context::jsonb
    END;