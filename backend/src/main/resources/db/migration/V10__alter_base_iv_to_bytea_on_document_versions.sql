ALTER TABLE document_versions
    ALTER COLUMN base_iv TYPE BYTEA
    USING CASE
        WHEN base_iv IS NULL OR btrim(base_iv) = '' THEN NULL
        ELSE decode(base_iv, 'hex')
    END;