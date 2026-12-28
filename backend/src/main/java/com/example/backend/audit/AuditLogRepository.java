package com.example.backend.audit;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditLogRepository
        extends JpaRepository<AuditLogEntity, UUID>, JpaSpecificationExecutor<AuditLogEntity> {

    @Query("""
            SELECT DISTINCT a.action
            FROM AuditLogEntity a
            ORDER BY a.action ASC
            """)
    List<String> findDistinctActions();

    long countByOccurredAtBetween(OffsetDateTime from, OffsetDateTime to);

    @Query("""
            SELECT a
            FROM AuditLogEntity a
            WHERE a.occurredAt >= :from
              AND a.occurredAt <= :to
            ORDER BY a.occurredAt DESC
            """)
    List<AuditLogEntity> findAllInRange(
            @Param("from") OffsetDateTime from,
            @Param("to") OffsetDateTime to
    );
}