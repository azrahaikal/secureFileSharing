package com.example.backend.organizations;

import com.example.backend.accesscontrol.RoleEntity;
import com.example.backend.accesscontrol.RoleRepository;
import com.example.backend.accesscontrol.UserRoleEntity;
import com.example.backend.accesscontrol.UserRoleRepository;
import com.example.backend.audit.AuditLogService;
import com.example.backend.auth.OrganizationEntity;
import com.example.backend.auth.OrganizationRepository;
import com.example.backend.auth.SessionCookieFilter;
import com.example.backend.auth.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import java.util.Comparator;

@RestController
@RequestMapping("/api/v1/tenants")
public class TenantQuotaController {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";

    private final OrganizationRepository organizationRepository;
    private final UserRoleRepository userRoleRepository;
    private final RoleRepository roleRepository;
    private final SessionService sessionService;
    private final AuditLogService auditLogService;

    public TenantQuotaController(
            OrganizationRepository organizationRepository,
            UserRoleRepository userRoleRepository,
            RoleRepository roleRepository,
            SessionService sessionService,
            AuditLogService auditLogService) {
        this.organizationRepository = organizationRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.sessionService = sessionService;
        this.auditLogService = auditLogService;
    }

    public record UpdateQuotaRequest(Long storageQuotaBytes) {}

    public record TenantQuotaDto(
            UUID organizationId,
            String name,
            String type,
            String status,
            Long storageQuotaBytes,
            long storageUsedBytes,
            Double utilizationPercent) {}

    @GetMapping
    public ResponseEntity<?> listTenants(
            @RequestParam(value = "includeExternal", defaultValue = "false") boolean includeExternal,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String traceId = resolveCorrelationId(correlationId);

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Authentication required."));
        }

        List<String> actorRoles = rolesForUser(session.userId());
        if (!userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN")) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "TENANT_QUOTA_VIEWED",
                    "FAILED",
                    "TENANT",
                    null,
                    traceId,
                    "SUPER_ADMIN role required");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Only SUPER_ADMIN can view tenant storage quotas."));
        }

        // List<OrganizationEntity> orgs = includeExternal
        //         ? organizationRepository.findAll()
        //         : organizationRepository.findAllByTypeOrderByNameAsc("INTERNAL");

        List<OrganizationEntity> orgs = organizationRepository.findAll().stream()
                .filter(org -> includeExternal || "INTERNAL".equalsIgnoreCase(org.getType()))
                .sorted(Comparator.comparing(OrganizationEntity::getName, String.CASE_INSENSITIVE_ORDER))
                .toList();

        List<TenantQuotaDto> body = orgs.stream()
                .map(this::toDto)
                .toList();

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .body(body);
    }

    @PatchMapping("/{organizationId}/quota")
    @Transactional
    public ResponseEntity<?> updateQuota(
            @PathVariable UUID organizationId,
            @RequestBody UpdateQuotaRequest req,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String traceId = resolveCorrelationId(correlationId);

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Authentication required."));
        }

        List<String> actorRoles = rolesForUser(session.userId());
        if (!userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN")) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "TENANT_QUOTA_UPDATED",
                    "FAILED",
                    "TENANT",
                    organizationId.toString(),
                    traceId,
                    "SUPER_ADMIN role required");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Only SUPER_ADMIN can update tenant storage quotas."));
        }

        if (req != null && req.storageQuotaBytes() != null && req.storageQuotaBytes() < 0) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "TENANT_QUOTA_UPDATED",
                    "FAILED",
                    "TENANT",
                    organizationId.toString(),
                    traceId,
                    "Negative storageQuotaBytes=" + req.storageQuotaBytes());
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "storageQuotaBytes must be null (unlimited) or >= 0."));
        }

        OrganizationEntity org = organizationRepository.findById(organizationId).orElse(null);
        if (org == null) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "TENANT_QUOTA_UPDATED",
                    "FAILED",
                    "TENANT",
                    organizationId.toString(),
                    traceId,
                    "Organization not found");
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Organization not found."));
        }

        Long previousQuota = org.getStorageQuotaBytes();
        Long newQuota = req != null ? req.storageQuotaBytes() : null;

        org.setStorageQuotaBytes(newQuota);
        org.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        OrganizationEntity saved = organizationRepository.save(org);

        auditLogService.record(
                session.userId(),
                session.email(),
                actorRoles,
                request,
                "TENANT_QUOTA_UPDATED",
                "SUCCESS",
                "TENANT",
                saved.getId().toString(),
                traceId,
                "name=" + saved.getName()
                        + ", previousQuotaBytes=" + previousQuota
                        + ", newQuotaBytes=" + newQuota
                        + ", usedBytes=" + saved.getStorageUsedBytes());

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .body(toDto(saved));
    }

    private TenantQuotaDto toDto(OrganizationEntity org) {
        Long quota = org.getStorageQuotaBytes();
        long used = org.getStorageUsedBytes();
        Double utilization = (quota != null && quota > 0)
                ? (used * 100.0) / quota
                : null;
        String type = org.getType() != null ? org.getType().toUpperCase(Locale.ROOT) : "INTERNAL";
        return new TenantQuotaDto(
                org.getId(),
                org.getName(),
                type,
                org.getStatus(),
                quota,
                used,
                utilization);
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

    private String resolveCorrelationId(String incoming) {
        return StringUtils.hasText(incoming) ? incoming.trim() : UUID.randomUUID().toString();
    }
}