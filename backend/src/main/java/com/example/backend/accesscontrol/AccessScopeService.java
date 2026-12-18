package com.example.backend.accesscontrol;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccessScopeService {

    private final JdbcTemplate jdbcTemplate;
    private final UserRoleRepository userRoleRepository;
    private final ApprovalRequestRepository approvalRequestRepository;

    public AccessScopeService(
            JdbcTemplate jdbcTemplate,
            UserRoleRepository userRoleRepository,
            ApprovalRequestRepository approvalRequestRepository) {
        this.jdbcTemplate = jdbcTemplate;
        this.userRoleRepository = userRoleRepository;
        this.approvalRequestRepository = approvalRequestRepository;
    }

    public List<UUID> listAccessibleProjectIds(UUID userId) {
        if (userId == null) {
            return List.of();
        }
        if (userRoleRepository.userHasRole(userId, "INTERNAL_ADMIN")) {
            return jdbcTemplate.queryForList("SELECT id FROM projects", UUID.class);
        }

        return jdbcTemplate.queryForList(
                """
                SELECT DISTINCT p.id
                FROM projects p
                LEFT JOIN documents d ON d.project_id = p.id
                LEFT JOIN document_shares ds
                       ON ds.target_user_id = ?
                      AND ds.status = 'ACTIVE'
                      AND (ds.expires_at IS NULL OR ds.expires_at > NOW())
                      AND (
                            (ds.scope_type = 'PROJECT' AND ds.project_id = p.id)
                         OR (ds.scope_type = 'FOLDER' AND ds.project_id = p.id)
                         OR (ds.scope_type = 'DOCUMENT' AND d.id IS NOT NULL AND ds.document_id = d.id)
                      )
                WHERE p.created_by = ?
                   OR ds.id IS NOT NULL
                """,
                UUID.class,
                userId,
                userId);
    }

    public boolean canAccessProject(UUID userId, UUID projectId) {
        if (userId == null || projectId == null) {
            return false;
        }
        if (userRoleRepository.userHasRole(userId, "INTERNAL_ADMIN")) {
            return true;
        }

        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM projects p
                LEFT JOIN documents d ON d.project_id = p.id
                LEFT JOIN document_shares ds
                       ON ds.target_user_id = ?
                      AND ds.status = 'ACTIVE'
                      AND (ds.expires_at IS NULL OR ds.expires_at > NOW())
                      AND (
                            (ds.scope_type = 'PROJECT' AND ds.project_id = p.id)
                         OR (ds.scope_type = 'FOLDER' AND ds.project_id = p.id)
                         OR (ds.scope_type = 'DOCUMENT' AND d.id IS NOT NULL AND ds.document_id = d.id)
                      )
                WHERE p.id = ?
                  AND (p.created_by = ? OR ds.id IS NOT NULL)
                """,
                Integer.class,
                userId,
                projectId,
                userId);

        return count != null && count > 0;
    }

    public boolean canAccessDocument(UUID userId, UUID documentId) {
        if (userId == null || documentId == null) {
            return false;
        }
        if (userRoleRepository.userHasRole(userId, "INTERNAL_ADMIN")) {
            return true;
        }

        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM documents d
                JOIN projects p ON p.id = d.project_id
                LEFT JOIN document_shares ds
                       ON ds.target_user_id = ?
                      AND ds.status = 'ACTIVE'
                      AND (ds.expires_at IS NULL OR ds.expires_at > NOW())
                      AND (
                            (ds.scope_type = 'DOCUMENT' AND ds.document_id = d.id)
                         OR (ds.scope_type = 'PROJECT' AND ds.project_id = d.id)
                         OR (
                                ds.scope_type = 'FOLDER'
                                AND ds.project_id = d.project_id
                                AND ds.folder_path IS NOT NULL
                                AND d.relative_path IS NOT NULL
                                AND (
                                      TRIM(BOTH '/' FROM d.relative_path) = TRIM(BOTH '/' FROM ds.folder_path)
                                      OR TRIM(BOTH '/' FROM d.relative_path) LIKE TRIM(BOTH '/' FROM ds.folder_path) || '/%'
                                    )
                            )
                      )
                WHERE d.id = ?
                  AND (
                        d.owner_user_id = ?
                     OR p.created_by = ?
                     OR ds.id IS NOT NULL
                  )
                """,
                Integer.class,
                userId,
                documentId,
                userId,
                userId);

        return count != null && count > 0;
    }

    @Transactional
    public UUID createInboundUploadApproval(UUID documentId, UUID uploaderUserId, String classification) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int requiredApprovals = "CONFIDENTIAL".equalsIgnoreCase(classification) ? 2 : 1;

        jdbcTemplate.update(
                "UPDATE documents SET status = 'PENDING_APPROVAL', required_approvals = ?, updated_at = ? WHERE id = ?",
                requiredApprovals,
                now,
                documentId);

        ApprovalRequestEntity request = new ApprovalRequestEntity();
        request.setId(UUID.randomUUID());
        request.setRequestType("INBOUND_UPLOAD");
        request.setShareId(null);
        request.setDocumentId(documentId);
        request.setRequesterId(uploaderUserId);
        request.setRequiredApprovals(requiredApprovals);
        request.setStatus("PENDING");
        request.setCreatedAt(now);
        request.setUpdatedAt(now);
        approvalRequestRepository.save(request);

        return request.getId();
    }
}