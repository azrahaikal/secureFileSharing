package com.example.backend.organizations;

import com.example.backend.accesscontrol.UserRoleRepository;
import com.example.backend.auth.OrganizationEntity;
import com.example.backend.auth.OrganizationRepository;
import com.example.backend.auth.SessionCookieFilter;
import com.example.backend.auth.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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
    private final SessionService sessionService;

    public OrganizationController(
            OrganizationRepository organizationRepository,
            UserRoleRepository userRoleRepository,
            SessionService sessionService) {
        this.organizationRepository = organizationRepository;
        this.userRoleRepository = userRoleRepository;
        this.sessionService = sessionService;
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

        List<OrganizationEntity> orgs = isAdmin
                ? organizationRepository.findAll()
                : organizationRepository.findById(session.organizationId())
                        .map(List::of)
                        .orElse(List.of());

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

        boolean isAdmin = userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")
                || userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN");
        if (!isAdmin) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Only INTERNAL_ADMIN can register organizations."));
        }

        if (req == null || !StringUtils.hasText(req.name()) || !StringUtils.hasText(req.type())) {
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Organization name and type (INTERNAL, CUSTOMER, VENDOR) are required."));
        }

        String normalizedName = req.name().trim();
        String normalizedType = req.type().trim().toUpperCase();
        if (!ALLOWED_TYPES.contains(normalizedType)) {
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Invalid organization type. Allowed: INTERNAL, CUSTOMER, VENDOR."));
        }

        boolean duplicate = organizationRepository.findAll().stream()
                .anyMatch(o -> o.getName().equalsIgnoreCase(normalizedName)
                        && o.getType().equalsIgnoreCase(normalizedType));
        if (duplicate) {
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
        organizationRepository.save(org);

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(CORRELATION_HEADER, traceId)
                .body(new OrganizationSummaryDto(
                        org.getId(),
                        org.getName(),
                        org.getType(),
                        org.getStatus(),
                        org.getCreatedAt()));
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