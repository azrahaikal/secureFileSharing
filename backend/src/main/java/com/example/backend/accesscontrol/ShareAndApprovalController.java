package com.example.backend.accesscontrol;

import com.example.backend.audit.AuditLogService;
import com.example.backend.auth.SessionCookieFilter;
import com.example.backend.auth.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ShareAndApprovalController {

    private final JdbcTemplate jdbcTemplate;
    private final DocumentShareRepository shareRepository;
    private final ApprovalRequestRepository approvalRequestRepository;
    private final ApprovalDecisionRepository approvalDecisionRepository;
    private final SessionService sessionService;
    private final UserRoleRepository userRoleRepository;
    private final RoleRepository roleRepository;
    private final AuditLogService auditLogService;

    public ShareAndApprovalController(
            JdbcTemplate jdbcTemplate,
            DocumentShareRepository shareRepository,
            ApprovalRequestRepository approvalRequestRepository,
            ApprovalDecisionRepository approvalDecisionRepository,
            SessionService sessionService,
            UserRoleRepository userRoleRepository,
            RoleRepository roleRepository,
            AuditLogService auditLogService) {
        this.jdbcTemplate = jdbcTemplate;
        this.shareRepository = shareRepository;
        this.approvalRequestRepository = approvalRequestRepository;
        this.approvalDecisionRepository = approvalDecisionRepository;
        this.sessionService = sessionService;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.auditLogService = auditLogService;
    }

    public record CreateShareRequest(
            String scopeType, // PROJECT, FOLDER, DOCUMENT
            UUID projectId,
            String folderPath,
            UUID documentId,
            String targetEmail,
            String permission,
            String expiresAt,
            String reason) {}

    public record ApprovalDecisionRequest(
            String decision, // APPROVED or REJECTED
            String comments) {}

    private record ResolvedUser(UUID userId, UUID organizationId, String email, String status) {}

    private record DocumentMeta(
            UUID id,
            UUID projectId,
            UUID ownerUserId,
            String relativePath,
            String classification,
            String status) {}

    // -------------------------------------------------------------------------
    // 1. Create Outbound Share Request (Manual Email Input + Anti-Enumeration)
    // -------------------------------------------------------------------------
    @PostMapping("/shares")
    @Transactional
    public ResponseEntity<?> createShare(
            @RequestBody CreateShareRequest req,
            HttpServletRequest request,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {

        String corrId = correlationId(request);
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        UUID actorId = session.userId();
        List<String> actorRoles = rolesForUser(actorId);

        if (req == null || req.targetEmail() == null || req.targetEmail().isBlank()) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "SHARE_REQUESTED", "FAILED", "SHARE", null, corrId,
                    "Recipient email is required");
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Recipient email is required."));
        }

        String normalizedEmail = req.targetEmail().trim().toLowerCase(Locale.ROOT);
        String scopeType = (req.scopeType() == null || req.scopeType().isBlank())
                ? "DOCUMENT"
                : req.scopeType().trim().toUpperCase(Locale.ROOT);

        if (!List.of("PROJECT", "FOLDER", "DOCUMENT").contains(scopeType)) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "SHARE_REQUESTED", "FAILED", "SHARE", null, corrId,
                    "Invalid scopeType=" + scopeType + ", targetEmail=" + normalizedEmail);
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Invalid scopeType. Expected PROJECT, FOLDER, or DOCUMENT."));
        }

        UUID resolvedProjectId = req.projectId();
        String normalizedFolderPath = null;
        UUID resolvedDocumentId = req.documentId();

        if ("DOCUMENT".equals(scopeType)) {
            if (resolvedDocumentId == null) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "SHARE", null, corrId,
                        "Missing documentId for DOCUMENT share; targetEmail=" + normalizedEmail);
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "documentId is required for DOCUMENT share."));
            }
            DocumentMeta doc = findDocumentMeta(resolvedDocumentId).orElse(null);
            if (doc == null) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "DOCUMENT", resolvedDocumentId.toString(), corrId,
                        "Document not found; targetEmail=" + normalizedEmail);
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("message", "Document not found."));
            }
            if (!actorId.equals(doc.ownerUserId()) && !hasRole(actorId, "INTERNAL_ADMIN")) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "DOCUMENT", resolvedDocumentId.toString(), corrId,
                        "Forbidden share request; targetEmail=" + normalizedEmail);
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "Only the document owner can request sharing."));
            }
            resolvedProjectId = doc.projectId();
        } else if ("FOLDER".equals(scopeType)) {
            if (resolvedProjectId == null || req.folderPath() == null || req.folderPath().isBlank()) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "FOLDER", null, corrId,
                        "Missing projectId or folderPath for FOLDER share; targetEmail=" + normalizedEmail);
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "projectId and folderPath are required for FOLDER share."));
            }
            if (!isProjectOwnerOrAdmin(resolvedProjectId, actorId)) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "FOLDER", resolvedProjectId.toString(), corrId,
                        "Forbidden folder share request; targetEmail=" + normalizedEmail);
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "Only the project owner can share this folder."));
            }
            normalizedFolderPath = normalizeFolderPath(req.folderPath());
        } else {
            if (resolvedProjectId == null) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "PROJECT", null, corrId,
                        "Missing projectId for PROJECT share; targetEmail=" + normalizedEmail);
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "projectId is required for PROJECT share."));
            }
            if (!isProjectOwnerOrAdmin(resolvedProjectId, actorId)) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "PROJECT", resolvedProjectId.toString(), corrId,
                        "Forbidden project share request; targetEmail=" + normalizedEmail);
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "Only the project owner can share this project."));
            }
        }

        int requiredApprovals = computeRequiredApprovals(
                scopeType, resolvedProjectId, normalizedFolderPath, resolvedDocumentId);

        OffsetDateTime parsedExpiry = null;
        if (req.expiresAt() != null && !req.expiresAt().isBlank()) {
            try {
                parsedExpiry = OffsetDateTime.parse(req.expiresAt().trim());
            } catch (Exception ex) {
                auditLogService.record(
                        actorId, session.email(), actorRoles, request,
                        "SHARE_REQUESTED", "FAILED", "SHARE", null, corrId,
                        "Invalid expiresAt=" + req.expiresAt() + ", targetEmail=" + normalizedEmail);
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Invalid expiresAt timestamp."));
            }
        }

        String permission = (req.permission() == null || req.permission().isBlank())
                ? "VIEW_DOWNLOAD"
                : req.permission().trim().toUpperCase(Locale.ROOT);

        Optional<ResolvedUser> targetUser = findActiveUserByEmail(normalizedEmail);

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID shareId = UUID.randomUUID();

        DocumentShareEntity share = new DocumentShareEntity();
        share.setId(shareId);
        share.setScopeType(scopeType);
        share.setProjectId(resolvedProjectId);
        share.setFolderPath(normalizedFolderPath);
        share.setDocumentId(resolvedDocumentId);
        share.setOwnerUserId(actorId);
        share.setTargetEmail(normalizedEmail);
        share.setTargetUserId(targetUser.map(ResolvedUser::userId).orElse(null));
        share.setTargetOrgId(targetUser.map(ResolvedUser::organizationId).orElse(null));
        share.setPermission(permission);
        share.setReason(req.reason() != null ? req.reason().trim() : null);
        share.setExpiresAt(parsedExpiry);
        share.setRequiredApprovals(requiredApprovals);
        share.setApprovedCount(0);
        share.setStatus("PENDING_APPROVAL");
        share.setCreatedAt(now);
        share.setUpdatedAt(now);
        shareRepository.save(share);

        ApprovalRequestEntity approvalReq = new ApprovalRequestEntity();
        approvalReq.setId(UUID.randomUUID());
        approvalReq.setRequestType("OUTBOUND_SHARE");
        approvalReq.setShareId(shareId);
        approvalReq.setDocumentId(resolvedDocumentId);
        approvalReq.setRequesterId(actorId);
        approvalReq.setRequiredApprovals(requiredApprovals);
        approvalReq.setStatus("PENDING");
        approvalReq.setCreatedAt(now);
        approvalReq.setUpdatedAt(now);
        approvalRequestRepository.save(approvalReq);

        auditLogService.record(
                actorId,
                session.email(),
                actorRoles,
                request,
                "SHARE_REQUESTED",
                "SUCCESS",
                "SHARE",
                shareId.toString(),
                corrId,
                "scopeType=" + scopeType
                        + ", targetEmail=" + normalizedEmail
                        + ", permission=" + permission
                        + ", requiredApprovals=" + requiredApprovals
                        + ", approvalRequestId=" + approvalReq.getId());

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "shareId", shareId,
                "approvalRequestId", approvalReq.getId(),
                "scopeType", scopeType,
                "status", "PENDING_APPROVAL",
                "requiredApprovals", requiredApprovals,
                "message", "Share request submitted for approval."
        ));
    }

    // -------------------------------------------------------------------------
    // 2. List Outgoing Share Requests & Active Incoming Shares
    // -------------------------------------------------------------------------
    @GetMapping("/shares")
    public ResponseEntity<?> listShares(
            HttpServletRequest request,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        UUID actorId = session.userId();

        List<DocumentShareEntity> outgoing = shareRepository.findByOwnerUserIdOrderByCreatedAtDesc(actorId);
        List<DocumentShareEntity> incoming = shareRepository.findActiveSharesForUser(
                actorId, OffsetDateTime.now(ZoneOffset.UTC));

        return ResponseEntity.ok(Map.of(
                "outgoing", outgoing,
                "incoming", incoming
        ));
    }

    // -------------------------------------------------------------------------
    // 3. Revoke a Share
    // -------------------------------------------------------------------------
    @DeleteMapping("/shares/{shareId}")
    @Transactional
    public ResponseEntity<?> revokeShare(
            @PathVariable UUID shareId,
            HttpServletRequest request,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {

        String corrId = correlationId(request);
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        UUID actorId = session.userId();
        List<String> actorRoles = rolesForUser(actorId);

        DocumentShareEntity share = shareRepository.findById(shareId).orElse(null);
        if (share == null) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "SHARE_REVOKED", "FAILED", "SHARE", shareId.toString(), corrId,
                    "Share not found");
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Share not found."));
        }

        if (!actorId.equals(share.getOwnerUserId()) && !hasRole(actorId, "INTERNAL_ADMIN")) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "SHARE_REVOKED", "FAILED", "SHARE", share.getId().toString(), corrId,
                    "Forbidden revoke for targetEmail=" + share.getTargetEmail());
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Not authorized to revoke this share."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        share.setStatus("REVOKED");
        share.setRevokedAt(now);
        share.setUpdatedAt(now);
        shareRepository.save(share);

        auditLogService.record(
                actorId,
                session.email(),
                actorRoles,
                request,
                "SHARE_REVOKED",
                "SUCCESS",
                "SHARE",
                share.getId().toString(),
                corrId,
                "scopeType=" + share.getScopeType() + ", targetEmail=" + share.getTargetEmail());

        return ResponseEntity.ok(Map.of(
                "shareId", share.getId(),
                "status", share.getStatus(),
                "revokedAt", now
        ));
    }

    // -------------------------------------------------------------------------
    // 4. List Pending Approvals (OUTBOUND_SHARE + INBOUND_UPLOAD)
    // -------------------------------------------------------------------------
    @GetMapping("/approvals/pending")
    public ResponseEntity<?> listPendingApprovals(
            HttpServletRequest request,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        UUID actorId = session.userId();

        if (!hasRole(actorId, "APPROVER") && !hasRole(actorId, "INTERNAL_ADMIN") && !hasRole(actorId, "SUPER_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "APPROVER role required."));
        }

        List<ApprovalRequestEntity> pending = approvalRequestRepository.findByStatusOrderByCreatedAtDesc("PENDING");
        List<Map<String, Object>> items = new ArrayList<>();

        for (ApprovalRequestEntity ar : pending) {
            if (actorId.equals(ar.getRequesterId())) {
                continue;
            }
            if (approvalDecisionRepository.existsByApprovalRequestIdAndApproverId(ar.getId(), actorId)) {
                continue;
            }

            long approvalsSoFar = approvalDecisionRepository.countByApprovalRequestIdAndDecision(
                    ar.getId(), "APPROVED");

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", ar.getId());
            row.put("requestType", ar.getRequestType());
            row.put("requesterId", ar.getRequesterId());
            row.put("requesterEmail", findUserEmail(ar.getRequesterId()).orElse("unknown"));
            row.put("requiredApprovals", ar.getRequiredApprovals());
            row.put("approvedCount", approvalsSoFar);
            row.put("createdAt", ar.getCreatedAt());

            if ("OUTBOUND_SHARE".equals(ar.getRequestType()) && ar.getShareId() != null) {
                shareRepository.findById(ar.getShareId()).ifPresent(s -> {
                    row.put("shareId", s.getId());
                    row.put("scopeType", s.getScopeType());
                    row.put("projectId", s.getProjectId());
                    row.put("folderPath", s.getFolderPath());
                    row.put("documentId", s.getDocumentId());
                    row.put("targetEmail", s.getTargetEmail());
                    row.put("permission", s.getPermission());
                    row.put("reason", s.getReason());
                    row.put("expiresAt", s.getExpiresAt());
                });
            } else if (ar.getDocumentId() != null) {
                findDocumentMeta(ar.getDocumentId()).ifPresent(d -> {
                    row.put("documentId", d.id());
                    row.put("projectId", d.projectId());
                    row.put("relativePath", d.relativePath());
                    row.put("classification", d.classification());
                });
            }

            items.add(row);
        }

        return ResponseEntity.ok(items);
    }

    // -------------------------------------------------------------------------
    // 5. Decide on an Approval Request (Enforces SoD + 1 or 2 Distinct Approvers)
    // -------------------------------------------------------------------------
    @PostMapping("/approvals/{approvalId}/decision")
    @Transactional
    public ResponseEntity<?> decideApproval(
            @PathVariable UUID approvalId,
            @RequestBody ApprovalDecisionRequest req,
            HttpServletRequest request,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {

        String corrId = correlationId(request);
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        UUID actorId = session.userId();
        List<String> actorRoles = rolesForUser(actorId);

        if (!hasRole(actorId, "APPROVER") && !hasRole(actorId, "INTERNAL_ADMIN") && !hasRole(actorId, "SUPER_ADMIN")) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "APPROVAL_DECIDED", "FAILED", "APPROVAL", approvalId.toString(), corrId,
                    "APPROVER role required");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "APPROVER role required."));
        }

        String decision = req != null && req.decision() != null
                ? req.decision().trim().toUpperCase(Locale.ROOT)
                : "";
        if (!List.of("APPROVED", "REJECTED").contains(decision)) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "APPROVAL_DECIDED", "FAILED", "APPROVAL", approvalId.toString(), corrId,
                    "Invalid decision=" + decision);
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Decision must be APPROVED or REJECTED."));
        }

        ApprovalRequestEntity ar = approvalRequestRepository.findById(approvalId).orElse(null);
        if (ar == null) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "APPROVAL_DECIDED", "FAILED", "APPROVAL", approvalId.toString(), corrId,
                    "Approval request not found");
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Approval request not found."));
        }

        if (!"PENDING".equals(ar.getStatus())) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "APPROVAL_DECIDED", "FAILED", "APPROVAL", approvalId.toString(), corrId,
                    "Already finalized status=" + ar.getStatus());
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "Approval request is already finalized (" + ar.getStatus() + ")."));
        }

        if (actorId.equals(ar.getRequesterId())) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "APPROVAL_DECIDED", "FAILED", "APPROVAL", approvalId.toString(), corrId,
                    "SoD violation: requester attempted to decide own request");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Separation of duties violation: requester cannot decide own request."));
        }

        if (approvalDecisionRepository.existsByApprovalRequestIdAndApproverId(approvalId, actorId)) {
            auditLogService.record(
                    actorId, session.email(), actorRoles, request,
                    "APPROVAL_DECIDED", "FAILED", "APPROVAL", approvalId.toString(), corrId,
                    "Duplicate decision by approver");
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "You have already recorded a decision on this request."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        ApprovalDecisionEntity decisionEntity = new ApprovalDecisionEntity();
        decisionEntity.setId(UUID.randomUUID());
        decisionEntity.setApprovalRequestId(approvalId);
        decisionEntity.setApproverId(actorId);
        decisionEntity.setDecision(decision);
        decisionEntity.setComments(req.comments() != null ? req.comments().trim() : null);
        decisionEntity.setDecidedAt(now);
        approvalDecisionRepository.save(decisionEntity);

        if ("REJECTED".equals(decision)) {
            ar.setStatus("REJECTED");
            ar.setUpdatedAt(now);
            approvalRequestRepository.save(ar);

            if ("OUTBOUND_SHARE".equals(ar.getRequestType()) && ar.getShareId() != null) {
                shareRepository.findById(ar.getShareId()).ifPresent(s -> {
                    s.setStatus("REJECTED");
                    s.setUpdatedAt(now);
                    shareRepository.save(s);
                });
            } else if (ar.getDocumentId() != null) {
                jdbcTemplate.update(
                        "UPDATE documents SET status = 'REJECTED', updated_at = ? WHERE id = ?",
                        now, ar.getDocumentId());
            }

            auditLogService.record(
                    actorId,
                    session.email(),
                    actorRoles,
                    request,
                    "APPROVAL_DECIDED",
                    "SUCCESS",
                    "APPROVAL",
                    approvalId.toString(),
                    corrId,
                    "requestType=" + ar.getRequestType()
                            + ", decision=REJECTED, finalStatus=REJECTED, shareId=" + ar.getShareId()
                            + ", documentId=" + ar.getDocumentId());

            return ResponseEntity.ok(Map.of(
                    "approvalId", approvalId,
                    "status", "REJECTED"
            ));
        }

        long approvedCount = approvalDecisionRepository.countByApprovalRequestIdAndDecision(
                approvalId, "APPROVED");

        if ("OUTBOUND_SHARE".equals(ar.getRequestType()) && ar.getShareId() != null) {
            shareRepository.findById(ar.getShareId()).ifPresent(s -> {
                s.setApprovedCount((int) approvedCount);
                if (approvedCount >= ar.getRequiredApprovals()) {
                    s.setStatus("ACTIVE");
                }
                s.setUpdatedAt(now);
                shareRepository.save(s);
            });
        }

        if (approvedCount >= ar.getRequiredApprovals()) {
            ar.setStatus("APPROVED");
            ar.setUpdatedAt(now);
            approvalRequestRepository.save(ar);

            if ("INBOUND_UPLOAD".equals(ar.getRequestType()) && ar.getDocumentId() != null) {
                jdbcTemplate.update(
                        "UPDATE documents SET status = 'AVAILABLE', updated_at = ? WHERE id = ?",
                        now, ar.getDocumentId());
            }
        } else {
            ar.setUpdatedAt(now);
            approvalRequestRepository.save(ar);
        }

        auditLogService.record(
                actorId,
                session.email(),
                actorRoles,
                request,
                "APPROVAL_DECIDED",
                "SUCCESS",
                "APPROVAL",
                approvalId.toString(),
                corrId,
                "requestType=" + ar.getRequestType()
                        + ", decision=APPROVED, approvedCount=" + approvedCount
                        + "/" + ar.getRequiredApprovals()
                        + ", finalStatus=" + ar.getStatus()
                        + ", shareId=" + ar.getShareId()
                        + ", documentId=" + ar.getDocumentId());

        return ResponseEntity.ok(Map.of(
                "approvalId", approvalId,
                "status", ar.getStatus(),
                "approvedCount", approvedCount,
                "requiredApprovals", ar.getRequiredApprovals()
        ));
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private String correlationId(HttpServletRequest request) {
        if (request == null) {
            return UUID.randomUUID().toString();
        }
        String header = request.getHeader("X-Correlation-ID");
        return (header != null && !header.isBlank()) ? header.trim() : UUID.randomUUID().toString();
    }

    private List<String> rolesForUser(UUID userId) {
        if (userId == null) {
            return List.of();
        }
        return userRoleRepository.findByUserId(userId).stream()
                .map(UserRoleEntity::getRoleId)
                .filter(Objects::nonNull)
                .map(roleId -> roleRepository.findById(roleId).map(RoleEntity::getCode).orElse(null))
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(code -> !code.isEmpty())
                .distinct()
                .sorted()
                .toList();
    }

    private SessionService.AuthenticatedSession resolveSession(
            HttpServletRequest request, String sessionCookie) {
        Object attr = request.getAttribute(SessionCookieFilter.SESSION_ATTR);
        if (attr instanceof SessionService.AuthenticatedSession session) {
            return session;
        }
        return sessionService.findValidSession(sessionCookie).orElse(null);
    }

    private boolean hasRole(UUID userId, String roleCode) {
        return userRoleRepository.userHasRole(userId, roleCode);
    }

    private boolean isProjectOwnerOrAdmin(UUID projectId, UUID userId) {
        if (hasRole(userId, "INTERNAL_ADMIN")) {
            return true;
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM projects WHERE id = ? AND created_by = ?",
                Integer.class,
                projectId,
                userId);
        return count != null && count > 0;
    }

    private Optional<ResolvedUser> findActiveUserByEmail(String emailLower) {
        List<ResolvedUser> rows = jdbcTemplate.query(
                """
                SELECT id, organization_id, email, status
                FROM users
                WHERE lower(email) = ?
                  AND status = 'ACTIVE'
                  AND (access_expires_at IS NULL OR access_expires_at > NOW())
                LIMIT 1
                """,
                (rs, rowNum) -> new ResolvedUser(
                        rs.getObject("id", UUID.class),
                        rs.getObject("organization_id", UUID.class),
                        rs.getString("email"),
                        rs.getString("status")),
                emailLower);
        return rows.stream().findFirst();
    }

    private Optional<String> findUserEmail(UUID userId) {
        List<String> rows = jdbcTemplate.query(
                "SELECT email FROM users WHERE id = ? LIMIT 1",
                (rs, rowNum) -> rs.getString("email"),
                userId);
        return rows.stream().findFirst();
    }

    private Optional<DocumentMeta> findDocumentMeta(UUID documentId) {
        List<DocumentMeta> rows = jdbcTemplate.query(
                """
                SELECT id, project_id, owner_user_id, relative_path, classification, status
                FROM documents
                WHERE id = ?
                LIMIT 1
                """,
                this::mapDocumentMeta,
                documentId);
        return rows.stream().findFirst();
    }

    private int computeRequiredApprovals(
            String scopeType, UUID projectId, String folderPath, UUID documentId) {
        List<String> classifications = new ArrayList<>();
        if ("DOCUMENT".equals(scopeType) && documentId != null) {
            classifications = jdbcTemplate.query(
                    "SELECT classification FROM documents WHERE id = ?",
                    (rs, rowNum) -> rs.getString("classification"),
                    documentId);
        } else if ("FOLDER".equals(scopeType) && projectId != null && folderPath != null) {
            classifications = jdbcTemplate.query(
                    "SELECT classification FROM documents WHERE project_id = ? AND (relative_path = ? OR relative_path LIKE ?)",
                    (rs, rowNum) -> rs.getString("classification"),
                    projectId,
                    folderPath,
                    folderPath + "/%");
        } else if ("PROJECT".equals(scopeType) && projectId != null) {
            classifications = jdbcTemplate.query(
                    "SELECT classification FROM documents WHERE project_id = ?",
                    (rs, rowNum) -> rs.getString("classification"),
                    projectId);
        }

        boolean hasConfidential = classifications.stream()
                .anyMatch(c -> c != null && "CONFIDENTIAL".equalsIgnoreCase(c.trim()));
        return hasConfidential ? 2 : 1;
    }

    private DocumentMeta mapDocumentMeta(ResultSet rs, int rowNum) throws SQLException {
        return new DocumentMeta(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("owner_user_id", UUID.class),
                rs.getString("relative_path"),
                rs.getString("classification"),
                rs.getString("status"));
    }

    private String normalizeFolderPath(String raw) {
        return raw.trim().replace('\\', '/').replaceAll("^/+|/+$", "");
    }
}