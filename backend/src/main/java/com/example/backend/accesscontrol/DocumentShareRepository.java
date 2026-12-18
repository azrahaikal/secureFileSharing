package com.example.backend.accesscontrol;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DocumentShareRepository extends JpaRepository<DocumentShareEntity, UUID> {

    List<DocumentShareEntity> findByOwnerUserIdOrderByCreatedAtDesc(UUID ownerUserId);

    @Query("""
        SELECT s FROM DocumentShareEntity s
        WHERE s.targetUserId = :userId
          AND s.status = 'ACTIVE'
          AND (s.expiresAt IS NULL OR s.expiresAt > :now)
        ORDER BY s.createdAt DESC
    """)
    List<DocumentShareEntity> findActiveSharesForUser(
            @Param("userId") UUID userId,
            @Param("now") OffsetDateTime now);

    @Query("""
        SELECT s FROM DocumentShareEntity s
        WHERE s.projectId = :projectId
          AND s.status = 'ACTIVE'
          AND s.targetUserId = :userId
          AND (s.expiresAt IS NULL OR s.expiresAt > :now)
    """)
    List<DocumentShareEntity> findActiveSharesForUserInProject(
            @Param("projectId") UUID projectId,
            @Param("userId") UUID userId,
            @Param("now") OffsetDateTime now);
}