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
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizations")
public class OrganizationController {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";
    private static final Set<String> ALLOWED_TYPES = Set.of("INTERNAL", "CUSTOMER", "VENDOR");

    private final OrganizationRepository organizationRepository;
    private final UserRoleRepository userRoleRepository;
    private final RoleRepository roleRepository;
    private final SessionService sessionService;
    private final AuditLogService auditLogService;

    public OrganizationController(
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

    public record CreateOrganizationRequest(String name, String type) {}

    public record OrganizationSummaryDto(
            UUID id,
            String name,
            String type,
            String status,
            OffsetDateTime createdAt) {}

    @GetMapping
    public ResponseEntity<?> listOrganizations(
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

        boolean isAdmin = userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")
                || userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN");

        boolean isSuperAdmin = userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN");
        boolean isInternalAdmin = userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN");

        List<OrganizationEntity> orgs;
        if (isSuperAdmin) {
        orgs = organizationRepository.findAll();
        } else if (isInternalAdmin && session.organizationId() != null) {
        orgs = organizationRepository.findAllByIdOrOwnerOrganizationIdOrderByNameAsc(
                session.organizationId(), session.organizationId());
        } else if (session.organizationId() != null) {
        orgs = organizationRepository.findById(session.organizationId())
                .map(List::of)
                .orElse(List.of());
        } else {
        orgs = List.of();
        }

        List<OrganizationSummaryDto> body = orgs.stream()
                .map(org -> new OrganizationSummaryDto(
                        org.getId(),
                        org.getName(),
                        org.getType(),
                        org.getStatus(),
                        org.getCreatedAt()))
                .toList();

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .body(body);
    }

    @PostMapping
    @Transactional
    public ResponseEntity<?> createOrganization(
            @RequestBody CreateOrganizationRequest req,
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

        boolean isAdmin = userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")
                || userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN");
        if (!isAdmin) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "ORG_CREATED",
                    "FAILED",
                    "ORGANIZATION",
                    null,
                    traceId,
                    "Forbidden organization registration attempt");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Only SUPER_ADMIN or INTERNAL_ADMIN can register organizations."));
        }

        if (req == null || !StringUtils.hasText(req.name()) || !StringUtils.hasText(req.type())) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "ORG_CREATED",
                    "FAILED",
                    "ORGANIZATION",
                    null,
                    traceId,
                    "Missing organization name or type");
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Organization name and type (INTERNAL, CUSTOMER, VENDOR) are required."));
        }

        String normalizedName = req.name().trim();
        String normalizedType = req.type().trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_TYPES.contains(normalizedType)) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "ORG_CREATED",
                    "FAILED",
                    "ORGANIZATION",
                    null,
                    traceId,
                    "Invalid organization type=" + normalizedType + ", name=" + normalizedName);
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Invalid organization type. Allowed: INTERNAL, CUSTOMER, VENDOR."));
        }

        boolean duplicate = organizationRepository.findAll().stream()
                .anyMatch(o -> o.getName().equalsIgnoreCase(normalizedName)
                        && o.getType().equalsIgnoreCase(normalizedType));
        if (duplicate) {
            auditLogService.record(
                    session.userId(),
                    session.email(),
                    actorRoles,
                    request,
                    "ORG_CREATED",
                    "FAILED",
                    "ORGANIZATION",
                    null,
                    traceId,
                    "Duplicate organization name=" + normalizedName + ", type=" + normalizedType);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "An organization with this name and type already exists."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OrganizationEntity org = new OrganizationEntity();
        org.setId(UUID.randomUUID());
        org.setName(normalizedName);
        org.setType(normalizedType);
        org.setStatus("ACTIVE");
        org.setCreatedAt(now);
        org.setUpdatedAt(now);
        org.setOwnerOrganizationId(session.organizationId());
        OrganizationEntity savedOrg = organizationRepository.save(org);

        auditLogService.record(
                session.userId(),
                session.email(),
                actorRoles,
                request,
                "ORG_CREATED",
                "SUCCESS",
                "ORGANIZATION",
                savedOrg.getId().toString(),
                traceId,
                "name=" + savedOrg.getName() + ", type=" + savedOrg.getType() + ", status=" + savedOrg.getStatus());

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(CORRELATION_HEADER, traceId)
                .body(new OrganizationSummaryDto(
                        savedOrg.getId(),
                        savedOrg.getName(),
                        savedOrg.getType(),
                        savedOrg.getStatus(),
                        savedOrg.getCreatedAt()));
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