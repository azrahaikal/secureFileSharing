package com.example.backend.auth;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrganizationRepository extends JpaRepository<OrganizationEntity, UUID> {

    Optional<OrganizationEntity> findFirstByTypeAndStatusOrderByCreatedAtAsc(String type, String status);

//    List<OrganizationEntity> findAllByTypeOrderByNameAsc(String type);
    List<OrganizationEntity> findAllByIdOrOwnerOrganizationIdOrderByNameAsc(
        UUID id, UUID ownerOrganizationId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE organizations
            SET storage_used_bytes = storage_used_bytes + :deltaBytes,
                updated_at = NOW()
            WHERE id = :orgId
              AND (storage_quota_bytes IS NULL OR storage_used_bytes + :deltaBytes <= storage_quota_bytes)
            """, nativeQuery = true)
    int tryReserveStorage(@Param("orgId") UUID orgId, @Param("deltaBytes") long deltaBytes);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE organizations
            SET storage_used_bytes = GREATEST(0, storage_used_bytes - :deltaBytes),
                updated_at = NOW()
            WHERE id = :orgId
            """, nativeQuery = true)
    int releaseStorage(@Param("orgId") UUID orgId, @Param("deltaBytes") long deltaBytes);
}