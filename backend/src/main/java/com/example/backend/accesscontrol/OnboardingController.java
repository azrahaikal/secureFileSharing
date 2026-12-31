package com.example.backend.accesscontrol;

import com.example.backend.audit.AuditLogService;
import com.example.backend.auth.MfaFactorEntity;
import com.example.backend.auth.MfaFactorRepository;
import com.example.backend.auth.OrganizationEntity;
import com.example.backend.auth.OrganizationRepository;
import com.example.backend.auth.SessionCookieFilter;
import com.example.backend.auth.SessionService;
import com.example.backend.auth.TotpService;
import com.example.backend.auth.UserEntity;
import com.example.backend.auth.UserRepository;
import com.example.backend.users.InvitationEmailService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class OnboardingController {

    private static final int MAX_INTERNAL_ADMINS = 2;
    private static final Duration INVITE_TTL = Duration.ofHours(48);

    private final OrganizationRepository organizationRepository;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final UserInvitationRepository invitationRepository;
    private final MfaFactorRepository mfaFactorRepository;
    private final PasswordEncoder passwordEncoder;
    private final TotpService totpService;
    private final SessionService sessionService;
    private final String adminBootstrapSecret;
    private final String frontendUrl;
    private final SecureRandom secureRandom = new SecureRandom();
    private final InvitationEmailService invitationEmailService;
    private final AuditLogService auditLogService;

    public OnboardingController(
            OrganizationRepository organizationRepository,
            UserRepository userRepository,
            RoleRepository roleRepository,
            UserRoleRepository userRoleRepository,
            UserInvitationRepository invitationRepository,
            MfaFactorRepository mfaFactorRepository,
            PasswordEncoder passwordEncoder,
            TotpService totpService,
            SessionService sessionService,
            @Value("${app.security.admin-bootstrap-secret:}") String adminBootstrapSecret,
            @Value("${app.portal.frontend-url:http://localhost:3000}") String frontendUrl,
            InvitationEmailService invitationEmailService,
            AuditLogService auditLogService) {
        this.organizationRepository = organizationRepository;
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.userRoleRepository = userRoleRepository;
        this.invitationRepository = invitationRepository;
        this.mfaFactorRepository = mfaFactorRepository;
        this.passwordEncoder = passwordEncoder;
        this.totpService = totpService;
        this.sessionService = sessionService;
        this.adminBootstrapSecret = adminBootstrapSecret;
        this.frontendUrl = frontendUrl;
        this.invitationEmailService = invitationEmailService;
        this.auditLogService = auditLogService;
    }

    public record BootstrapAdminRequest(
            String secretKey,
            String organizationName,
            String fullName,
            String email,
            String password) {}

    public record AcceptInviteRequest(
            String token,
            String fullName,
            String password) {}

    public record CreateInviteRequest(
            String email,
            String roleCode,
            UUID organizationId,
            UUID sponsorOrganizationId,
            UUID sponsorUserId,
            OffsetDateTime accessExpiresAt,
            OffsetDateTime reviewDueAt) {}

    public record InternalSponsorDto(
            UUID id,
            String fullName,
            String email) {}

    public record ExternalAccountDto(
            UUID userId,
            String email,
            String fullName,
            String roleCode,
            UUID organizationId,
            String organizationName,
            String status,
            UUID sponsorUserId,
            String sponsorLabel,
            OffsetDateTime accessExpiresAt,
            OffsetDateTime reviewDueAt) {}

    public record UpdateExternalLifecycleRequest(
            String status,
            OffsetDateTime accessExpiresAt,
            OffsetDateTime reviewDueAt) {}

    private SessionService.AuthenticatedSession resolveSession(
            HttpServletRequest request, String sessionCookie) {
        Object attr = request.getAttribute(SessionCookieFilter.SESSION_ATTR);
        if (attr instanceof SessionService.AuthenticatedSession session) {
            return session;
        }
        return sessionService.findValidSession(sessionCookie).orElse(null);
    }

    private String correlationId(HttpServletRequest request) {
        if (request == null) {
            return UUID.randomUUID().toString();
        }
        String header = request.getHeader("X-Correlation-ID");
        return StringUtils.hasText(header) ? header.trim() : UUID.randomUUID().toString();
    }

    private String generateRawToken() {
        byte[] buf = new byte[32];
        secureRandom.nextBytes(buf);
        return HexFormat.of().formatHex(buf);
    }

    private String sha256Hex(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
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

    private String resolvePrimaryRole(UUID userId) {
        return userRoleRepository.findByUserId(userId).stream()
                .map(ur -> roleRepository.findById(ur.getRoleId())
                        .map(RoleEntity::getCode)
                        .orElse(null))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse("UNKNOWN");
    }

    private boolean isTargetAdminOrSuperAdmin(UUID targetUserId) {
        return userRoleRepository.userHasRole(targetUserId, "INTERNAL_ADMIN")
                || userRoleRepository.userHasRole(targetUserId, "SUPER_ADMIN");
    }

    private boolean canInternalAdminManageTarget(
            SessionService.AuthenticatedSession session,
            UserEntity target,
            String targetRole) {
        if (session.organizationId() == null) {
            return false;
        }
        if (session.organizationId().equals(target.getOrganizationId())) {
            return true;
        }
        boolean isExternal = "CUSTOMER".equals(targetRole) || "VENDOR".equals(targetRole);
        if (isExternal && target.getSponsorUserId() != null) {
            return userRepository.findById(target.getSponsorUserId())
                    .map(sponsor -> session.organizationId().equals(sponsor.getOrganizationId()))
                    .orElse(false);
        }
        return false;
    }

    // 1. Secret-link registration for up to 2 INTERNAL_ADMIN accounts only
    @PostMapping("/auth/bootstrap-admin")
    @Transactional
    public ResponseEntity<?> registerBootstrapAdmin(@RequestBody BootstrapAdminRequest req) {
        if (!StringUtils.hasText(adminBootstrapSecret)
                || req == null
                || !MessageDigest.isEqual(
                        adminBootstrapSecret.getBytes(StandardCharsets.UTF_8),
                        (req.secretKey() != null ? req.secretKey() : "").getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Invalid or unauthorized secret bootstrap key."));
        }

        if (!StringUtils.hasText(req.email())
                || !StringUtils.hasText(req.password())
                || req.password().length() < 12) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Valid email and password (min 12 chars) are required."));
        }

        long currentAdminCount = userRoleRepository.countActiveUsersWithRole("SUPER_ADMIN");
        if (currentAdminCount >= MAX_INTERNAL_ADMINS) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "Registration failed: maximum of 2 SUPER_ADMIN accounts already reached."));
        }

        String normalizedEmail = req.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "An account with this email already exists."));
        }

        RoleEntity adminRole = roleRepository.findByCode("SUPER_ADMIN")
                .orElseThrow(() -> new IllegalStateException("SUPER_ADMIN role not seeded"));

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        OrganizationEntity internalOrg = organizationRepository
                .findFirstByTypeAndStatusOrderByCreatedAtAsc("INTERNAL", "ACTIVE")
                .orElseGet(() -> {
                    OrganizationEntity org = new OrganizationEntity();
                    org.setId(UUID.randomUUID());
                    org.setName(StringUtils.hasText(req.organizationName())
                            ? req.organizationName().trim()
                            : "Internal Organization");
                    org.setType("INTERNAL");
                    org.setStatus("ACTIVE");
                    org.setCreatedAt(now);
                    org.setUpdatedAt(now);
                    return organizationRepository.save(org);
                });

        UUID userId = UUID.randomUUID();
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setOrganizationId(internalOrg.getId());
        user.setEmail(normalizedEmail);
        user.setFullName(StringUtils.hasText(req.fullName()) ? req.fullName().trim() : normalizedEmail);
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setStatus("ACTIVE");
        user.setMfaEnabled(true);
        user.setFailedLoginAttempts(0);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        userRepository.save(user);

        UserRoleEntity roleAssignment = new UserRoleEntity();
        roleAssignment.setId(UUID.randomUUID());
        roleAssignment.setUserId(userId);
        roleAssignment.setRoleId(adminRole.getId());
        roleAssignment.setScopeType("ORGANIZATION");
        roleAssignment.setScopeId(internalOrg.getId());
        roleAssignment.setAssignedAt(now);
        userRoleRepository.save(roleAssignment);

        String totpSecret = totpService.generateBase32Secret();
        MfaFactorEntity factor = new MfaFactorEntity();
        factor.setId(UUID.randomUUID());
        factor.setUserId(userId);
        factor.setFactorType("TOTP");
        factor.setSecretReference(totpSecret);
        factor.setStatus("ACTIVE");
        factor.setVerifiedAt(now);
        factor.setCreatedAt(now);
        factor.setUpdatedAt(now);
        mfaFactorRepository.save(factor);

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "userId", userId,
                "email", normalizedEmail,
                "role", "SUPER_ADMIN",
                "organizationId", internalOrg.getId(),
                "totpSecret", totpSecret,
                "otpauthUri", totpService.buildOtpAuthUri("SecureFileSharingPortal", normalizedEmail, totpSecret),
                "message", "SUPER_ADMIN account created. Enroll TOTP secret in your authenticator app before login."));
    }

    @GetMapping("/users/internal-sponsors")
    public ResponseEntity<?> listInternalSponsors(
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")
                && !userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only INTERNAL_ADMIN or SUPER_ADMIN can access this resource."));
        }

        boolean isSuperAdmin = userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN");

        List<InternalSponsorDto> sponsors = userRepository.findAll().stream()
                .filter(u -> "ACTIVE".equals(u.getStatus()))
                .filter(u -> isSuperAdmin
                        || (session.organizationId() != null && session.organizationId().equals(u.getOrganizationId())))
                .filter(u -> organizationRepository.findById(u.getOrganizationId())
                        .map(org -> "INTERNAL".equals(org.getType()) && "ACTIVE".equals(org.getStatus()))
                        .orElse(false))
                .map(u -> new InternalSponsorDto(
                        u.getId(),
                        StringUtils.hasText(u.getFullName()) ? u.getFullName() : u.getEmail(),
                        u.getEmail()))
                .toList();

        return ResponseEntity.ok(sponsors);
    }

    // 2. SUPER_ADMIN / INTERNAL_ADMIN invites internal users (INTERNAL_ADMIN restricted to SUPER_ADMIN)
    //    OR external customer/vendor accounts
    @PostMapping("/users/invitations")
    @Transactional
    public ResponseEntity<?> inviteUser(
            @RequestBody CreateInviteRequest req,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String corrId = correlationId(request);
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Authentication required."));
        }

        List<String> actorRoles = rolesForUser(session.userId());
        boolean isSuperAdmin = actorRoles.contains("SUPER_ADMIN");
        boolean isInternalAdmin = actorRoles.contains("INTERNAL_ADMIN");

        String attemptedEmail = (req != null && StringUtils.hasText(req.email()))
                ? req.email().trim().toLowerCase(Locale.ROOT)
                : "";
        String attemptedRole = (req != null && StringUtils.hasText(req.roleCode()))
                ? req.roleCode().trim().toUpperCase(Locale.ROOT)
                : "INTERNAL_USER";

        if (!isInternalAdmin && !isSuperAdmin) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                    "Forbidden invite attempt for email=" + attemptedEmail + ", role=" + attemptedRole);
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only INTERNAL_ADMIN or SUPER_ADMIN can invite users."));
        }
        if (req == null || !StringUtils.hasText(req.email())) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                    "Invite rejected: missing email");
            return ResponseEntity.badRequest().body(Map.of("message", "Invitee email is required."));
        }

        String targetRole = attemptedRole;
        if ("SUPER_ADMIN".equals(targetRole)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                    "Invite rejected for email=" + attemptedEmail + ", role=" + targetRole);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("message", "SUPER_ADMIN accounts cannot be created via invitation."));
        }

        if ("INTERNAL_ADMIN".equals(targetRole) && !isSuperAdmin) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                    "Forbidden INTERNAL_ADMIN invite attempt for email=" + attemptedEmail);
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only SUPER_ADMIN can invite INTERNAL_ADMIN accounts."));
        }

        boolean isInternalRole = "INTERNAL_ADMIN".equals(targetRole)
                || "INTERNAL_USER".equals(targetRole)
                || "APPROVER".equals(targetRole);
        boolean isExternalRole = "CUSTOMER".equals(targetRole) || "VENDOR".equals(targetRole);
        if (!isInternalRole && !isExternalRole) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                    "Invite rejected for email=" + attemptedEmail + ", unsupported role=" + targetRole);
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Unsupported role: " + targetRole));
        }

        if (roleRepository.findByCode(targetRole).isEmpty()) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                    "Invite rejected: role not found " + targetRole);
            return ResponseEntity.badRequest().body(Map.of("message", "Role not found: " + targetRole));
        }

        if (userRepository.existsByEmailIgnoreCase(attemptedEmail)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                    "Invite rejected: user already exists for email=" + attemptedEmail);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "A user with this email already exists."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID targetOrgId;
        UUID sponsorUserId = null;
        OffsetDateTime accessExpiresAt = null;
        OffsetDateTime reviewDueAt = null;

        if (isInternalRole) {
            UUID requestedInternalOrgId = req.organizationId();
            if (isInternalAdmin && !isSuperAdmin) {
                if (session.organizationId() == null) {
                    auditLogService.record(
                            session.userId(), session.email(), actorRoles, request,
                            "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                            "Invite rejected: INTERNAL_ADMIN has no organizationId");
                    return ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body(Map.of("message", "Your account is not bound to an internal organization."));
                }
                if (requestedInternalOrgId != null && !requestedInternalOrgId.equals(session.organizationId())) {
                    auditLogService.record(
                            session.userId(), session.email(), actorRoles, request,
                            "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                            "Forbidden cross-unit internal invite for email=" + attemptedEmail);
                    return ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body(Map.of("message", "INTERNAL_ADMIN can only invite users into their own organization."));
                }
                targetOrgId = session.organizationId();
            } else {
                targetOrgId = requestedInternalOrgId != null ? requestedInternalOrgId : session.organizationId();
            }

            if (targetOrgId == null) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": missing internal organizationId");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Internal organization is required for internal invitations."));
            }

            OrganizationEntity internalOrg = organizationRepository.findById(targetOrgId).orElse(null);
            if (internalOrg == null || !"INTERNAL".equalsIgnoreCase(internalOrg.getType())) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": invalid internal org");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Target organization must exist and be of type INTERNAL."));
            }
        } else {
            if (req.organizationId() == null) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": missing organizationId");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Target CUSTOMER or VENDOR organization is required for external invitations."));
            }
            OrganizationEntity targetOrg = organizationRepository.findById(req.organizationId()).orElse(null);
            if (targetOrg == null || !"ACTIVE".equals(targetOrg.getStatus())) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": org missing or inactive");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Target organization must exist and be ACTIVE."));
            }
            if (!targetOrg.getType().equals(targetRole)) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": role/org mismatch");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Selected role (" + targetRole + ") must match organization type (" + targetOrg.getType() + ")."));
            }

            if (req.sponsorUserId() == null) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": missing sponsor");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Section 13.1 requires an Internal Sponsor for external accounts."));
            }
            UserEntity sponsor = userRepository.findById(req.sponsorUserId()).orElse(null);
            boolean validInternalSponsor = sponsor != null
                    && "ACTIVE".equals(sponsor.getStatus())
                    && sponsor.getOrganizationId() != null
                    && organizationRepository.findById(sponsor.getOrganizationId())
                            .map(org -> "INTERNAL".equals(org.getType()) && "ACTIVE".equals(org.getStatus()))
                            .orElse(false);
            if (!validInternalSponsor) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": invalid sponsor");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Internal Sponsor must be an active INTERNAL user."));
            }

            if (isInternalAdmin && !isSuperAdmin) {
                if (session.organizationId() == null || !session.organizationId().equals(sponsor.getOrganizationId())) {
                    auditLogService.record(
                            session.userId(), session.email(), actorRoles, request,
                            "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                            "Forbidden cross-unit sponsor assignment for email=" + attemptedEmail);
                    return ResponseEntity.status(HttpStatus.FORBIDDEN)
                            .body(Map.of("message", "INTERNAL_ADMIN can only assign sponsors from their own organization."));
                }
            }

            if (req.sponsorOrganizationId() != null && !req.sponsorOrganizationId().equals(sponsor.getOrganizationId())) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": sponsorOrganizationId mismatch");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Sponsoring organization does not match the selected Internal Sponsor's organization."));
            }

            if (req.accessExpiresAt() == null || !req.accessExpiresAt().isAfter(now)) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": invalid accessExpiresAt");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Section 13.1 requires a future Access Expiry date for external accounts."));
            }
            if (req.reviewDueAt() != null && req.reviewDueAt().isAfter(req.accessExpiresAt())) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "USER_INVITED", "FAILED", "USER_INVITATION", null, corrId,
                        "Invite rejected for email=" + attemptedEmail + ": reviewDueAt after expiry");
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Review date cannot be later than the Access Expiry date."));
            }

            targetOrgId = targetOrg.getId();
            sponsorUserId = sponsor.getId();
            accessExpiresAt = req.accessExpiresAt();
            reviewDueAt = req.reviewDueAt() != null ? req.reviewDueAt() : req.accessExpiresAt();
        }

        String rawToken = generateRawToken();

        UserInvitationEntity invite = new UserInvitationEntity();
        invite.setId(UUID.randomUUID());
        invite.setOrganizationId(targetOrgId);
        invite.setEmail(attemptedEmail);
        invite.setRoleCode(targetRole);
        invite.setTokenHash(sha256Hex(rawToken));
        invite.setStatus("PENDING");
        invite.setInvitedBy(session.userId());
        invite.setSponsorUserId(sponsorUserId);
        invite.setAccessExpiresAt(accessExpiresAt);
        invite.setReviewDueAt(reviewDueAt);
        invite.setExpiresAt(now.plus(INVITE_TTL));
        invite.setCreatedAt(now);
        UserInvitationEntity savedInvite = invitationRepository.save(invite);

        String inviteLink = frontendUrl + "/accept-invite?token=" + rawToken;
        boolean emailSent = invitationEmailService.sendInvitationEmail(
                savedInvite.getEmail(),
                savedInvite.getRoleCode(),
                inviteLink,
                savedInvite.getExpiresAt());

        auditLogService.record(
                session.userId(),
                session.email(),
                actorRoles,
                request,
                "USER_INVITED",
                "SUCCESS",
                "USER_INVITATION",
                savedInvite.getId().toString(),
                corrId,
                "inviteeEmail=" + savedInvite.getEmail()
                        + ", role=" + savedInvite.getRoleCode()
                        + ", orgId=" + savedInvite.getOrganizationId()
                        + ", emailSent=" + emailSent);

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "invitationId", savedInvite.getId(),
                "email", savedInvite.getEmail(),
                "roleCode", savedInvite.getRoleCode(),
                "expiresAt", savedInvite.getExpiresAt(),
                "inviteToken", rawToken,
                "inviteLink", inviteLink,
                "emailSent", emailSent));
    }

    @PatchMapping("/users/external/{userId}/lifecycle")
    @Transactional
    public ResponseEntity<?> updateExternalLifecycle(
            @PathVariable UUID userId,
            @RequestBody UpdateExternalLifecycleRequest req,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String corrId = correlationId(request);
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        List<String> actorRoles = rolesForUser(session.userId());
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")
                && !userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only INTERNAL_ADMIN or SUPER_ADMIN can update external accounts."));
        }

        UserEntity target = userRepository.findById(userId).orElse(null);
        if (target == null) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Target external user not found");
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "User not found."));
        }

        String role = resolvePrimaryRole(target.getId());
        if (!"CUSTOMER".equals(role)
                && !"VENDOR".equals(role)
                && !"APPROVER".equals(role)
                && !"INTERNAL_USER".equals(role)
                && !"INTERNAL_ADMIN".equals(role)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Rejected non-external role: " + role);
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "You can't disable super admin."));
        }

        boolean isSuperAdmin = actorRoles.contains("SUPER_ADMIN");
        String nextStatus = null;
        boolean nextIsDeactivating = false;

        if (req != null && StringUtils.hasText(req.status())) {
            nextStatus = req.status().trim().toUpperCase(Locale.ROOT);
            if (!"ACTIVE".equals(nextStatus)
                    && !"DISABLED".equals(nextStatus)
                    && !"SUSPENDED".equals(nextStatus)) {
                auditLogService.record(
                        session.userId(), session.email(), actorRoles, request,
                        "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                        "Invalid status: " + nextStatus);
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Invalid status: " + nextStatus));
            }
            nextIsDeactivating = !"ACTIVE".equals(nextStatus);
        }

        if (nextIsDeactivating && session.userId().equals(userId)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Blocked self-" + nextStatus.toLowerCase(Locale.ROOT));
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "You cannot disable or suspend your own account."));
        }

        if (nextIsDeactivating && isTargetAdminOrSuperAdmin(userId) && !isSuperAdmin) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Blocked non-SUPER_ADMIN attempt to deactivate admin account");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only SUPER_ADMIN can disable an INTERNAL_ADMIN or SUPER_ADMIN account."));
        }

        if (!isSuperAdmin && !canInternalAdminManageTarget(session, target, role)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Blocked cross-unit lifecycle update");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "You can only manage accounts within your own unit."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        if (req != null && req.accessExpiresAt() != null) {
            target.setAccessExpiresAt(req.accessExpiresAt());
        }
        if (req != null && req.reviewDueAt() != null) {
            target.setReviewDueAt(req.reviewDueAt());
        }

        String previousStatus = target.getStatus();
        if (nextStatus != null) {
            if ("ACTIVE".equals(nextStatus)) {
                boolean orgActive = organizationRepository.findById(target.getOrganizationId())
                        .map(org -> "ACTIVE".equals(org.getStatus()))
                        .orElse(false);
                if (!orgActive) {
                    auditLogService.record(
                            session.userId(), session.email(), actorRoles, request,
                            "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                            "Blocked activation; organization is inactive (" + target.getOrganizationId() + ")");
                    return ResponseEntity.badRequest()
                            .body(Map.of("message", "Cannot activate account while its organization is inactive."));
                }

                if (target.getAccessExpiresAt() != null && !target.getAccessExpiresAt().isAfter(now)) {
                    auditLogService.record(
                            session.userId(), session.email(), actorRoles, request,
                            "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                            "Blocked activation; accessExpiresAt is not in the future");
                    return ResponseEntity.badRequest()
                            .body(Map.of("message", "Cannot set status to ACTIVE while accessExpiresAt is in the past."));
                }
            }

            target.setStatus(nextStatus);
        }

        target.setUpdatedAt(now);
        userRepository.save(target);

        auditLogService.record(
                session.userId(),
                session.email(),
                actorRoles,
                request,
                "EXTERNAL_ACCOUNT_LIFECYCLE_UPDATED",
                "SUCCESS",
                "USER",
                target.getId().toString(),
                corrId,
                "targetEmail=" + target.getEmail()
                        + ", role=" + role
                        + ", status=" + previousStatus + "->" + target.getStatus()
                        + ", accessExpiresAt=" + target.getAccessExpiresAt()
                        + ", reviewDueAt=" + target.getReviewDueAt());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", target.getId());
        body.put("email", target.getEmail());
        body.put("status", target.getStatus());
        body.put("accessExpiresAt", target.getAccessExpiresAt());
        body.put("reviewDueAt", target.getReviewDueAt());
        return ResponseEntity.ok(body);
    }

    @PatchMapping("/users/internal/{userId}/lifecycle")
    @Transactional
    public ResponseEntity<?> updateInternalLifecycle(
            @PathVariable UUID userId,
            @RequestBody UpdateExternalLifecycleRequest req,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String corrId = correlationId(request);
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        List<String> actorRoles = rolesForUser(session.userId());
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")
                && !userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only INTERNAL_ADMIN or SUPER_ADMIN can update internal accounts."));
        }

        UserEntity target = userRepository.findById(userId).orElse(null);
        if (target == null) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "INTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Target user not found");
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "User not found."));
        }

        String role = resolvePrimaryRole(target.getId());
        if ("CUSTOMER".equals(role) || "VENDOR".equals(role)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "INTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Rejected external account on internal lifecycle endpoint");
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Target user is an external account; use /users/external/{userId}/lifecycle."));
        }

        if (req == null || !StringUtils.hasText(req.status())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Status is required."));
        }

        String nextStatus = req.status().trim().toUpperCase(Locale.ROOT);
        if (!"ACTIVE".equals(nextStatus)
                && !"DISABLED".equals(nextStatus)
                && !"SUSPENDED".equals(nextStatus)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "INTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Invalid status: " + nextStatus);
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Invalid status: " + nextStatus));
        }

        boolean isSuperAdmin = actorRoles.contains("SUPER_ADMIN");
        boolean nextIsDeactivating = !"ACTIVE".equals(nextStatus);

        if (nextIsDeactivating && session.userId().equals(userId)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "INTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Blocked self-" + nextStatus.toLowerCase(Locale.ROOT));
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "You cannot disable or suspend your own account."));
        }

        if (nextIsDeactivating && isTargetAdminOrSuperAdmin(userId) && !isSuperAdmin) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "INTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Blocked non-SUPER_ADMIN attempt to deactivate admin account");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only SUPER_ADMIN can disable an INTERNAL_ADMIN or SUPER_ADMIN account."));
        }

        if (!isSuperAdmin && !canInternalAdminManageTarget(session, target, role)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "INTERNAL_ACCOUNT_LIFECYCLE_UPDATED", "FAILED", "USER", userId.toString(), corrId,
                    "Blocked cross-unit lifecycle update");
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "You can only manage accounts within your own unit."));
        }

        String previousStatus = target.getStatus();
        target.setStatus(nextStatus);
        target.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        userRepository.save(target);

        auditLogService.record(
                session.userId(),
                session.email(),
                actorRoles,
                request,
                "INTERNAL_ACCOUNT_LIFECYCLE_UPDATED",
                "SUCCESS",
                "USER",
                target.getId().toString(),
                corrId,
                "targetEmail=" + target.getEmail() + ", status=" + previousStatus + "->" + nextStatus);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("userId", target.getId());
        body.put("email", target.getEmail());
        body.put("status", target.getStatus());
        body.put("accessExpiresAt", target.getAccessExpiresAt());
        body.put("reviewDueAt", target.getReviewDueAt());
        return ResponseEntity.ok(body);
    }

    @GetMapping("/users/accounts")
    public ResponseEntity<?> listRegisteredAccounts(
            @RequestParam(name = "scope", defaultValue = "ALL") String scope,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")
                && !userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only INTERNAL_ADMIN or SUPER_ADMIN can view registered accounts."));
        }

        String normalizedScope = scope.trim().toUpperCase(Locale.ROOT);
        List<UserEntity> allUsers = userRepository.findAll();

        Map<UUID, String> orgNames = new LinkedHashMap<>();
        organizationRepository.findAll().forEach(org -> orgNames.put(org.getId(), org.getName()));

        boolean isSuperAdmin = userRoleRepository.userHasRole(session.userId(), "SUPER_ADMIN");
        boolean isInternalAdmin = userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN");

        Set<UUID> unitSponsorIds = (!isSuperAdmin && isInternalAdmin && session.organizationId() != null)
                ? allUsers.stream()
                        .filter(u -> session.organizationId().equals(u.getOrganizationId()))
                        .map(UserEntity::getId)
                        .collect(Collectors.toSet())
                : Set.of();

        List<Map<String, Object>> result = new ArrayList<>();
        for (UserEntity user : allUsers) {
            String role = resolvePrimaryRole(user.getId());
            boolean isExternal = "CUSTOMER".equals(role) || "VENDOR".equals(role);

            if (!isSuperAdmin) {
                boolean sameUnit = session.organizationId() != null
                        && session.organizationId().equals(user.getOrganizationId());
                boolean sponsoredByUnit = isExternal
                        && user.getSponsorUserId() != null
                        && unitSponsorIds.contains(user.getSponsorUserId());
                if (!sameUnit && !sponsoredByUnit) {
                    continue;
                }
            }

            if ("EXTERNAL".equals(normalizedScope) && !isExternal) continue;
            if ("INTERNAL".equals(normalizedScope) && isExternal) continue;

            String sponsorLabel = null;
            if (isExternal && user.getSponsorUserId() != null) {
                sponsorLabel = userRepository.findById(user.getSponsorUserId())
                        .map(s -> s.getFullName() != null && !s.getFullName().isBlank()
                                ? s.getFullName() + " (" + s.getEmail() + ")"
                                : s.getEmail())
                        .orElse(null);
            }

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", user.getId());
            item.put("email", user.getEmail());
            item.put("fullName", user.getFullName());
            item.put("accountType", isExternal ? "EXTERNAL" : "INTERNAL");
            item.put("roleCode", role);
            item.put("organizationId", user.getOrganizationId());
            item.put("organizationName", orgNames.getOrDefault(user.getOrganizationId(), "Unknown"));
            item.put("status", user.getStatus());
            item.put("sponsorUserId", user.getSponsorUserId());
            item.put("sponsorLabel", sponsorLabel);
            item.put("accessExpiresAt", user.getAccessExpiresAt());
            item.put("reviewDueAt", user.getReviewDueAt());
            item.put("createdAt", user.getCreatedAt());
            result.add(item);
        }

        return ResponseEntity.ok(result);
    }
}