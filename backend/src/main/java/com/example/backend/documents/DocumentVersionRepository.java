package com.example.backend.documents;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DocumentVersionRepository extends JpaRepository<DocumentVersionEntity, UUID> {
    Optional<DocumentVersionEntity> findTopByDocumentIdOrderByVersionNoDesc(UUID documentId);
}