package com.example.backend.accesscontrol;

import com.example.backend.auth.MfaFactorEntity;
import com.example.backend.auth.MfaFactorRepository;
import com.example.backend.auth.OrganizationEntity;
import com.example.backend.auth.OrganizationRepository;
import com.example.backend.auth.SessionCookieFilter;
import com.example.backend.auth.SessionService;
import com.example.backend.auth.TotpService;
import com.example.backend.auth.UserEntity;
import com.example.backend.auth.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;
import java.util.List;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import java.util.Objects;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import com.example.backend.users.InvitationEmailService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.ArrayList;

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
            InvitationEmailService invitationEmailService) {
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
    }

    public record BootstrapAdminRequest(
            String secretKey,
            String organizationName,
            String fullName,
            String email,
            String password) {}

    public record CreateInternalInviteRequest(
            String email,
            String roleCode) {} // e.g., "INTERNAL_USER" or "APPROVER"

    public record AcceptInviteRequest(
            String token,
            String fullName,
            String password) {}

    private SessionService.AuthenticatedSession resolveSession(
            HttpServletRequest request, String sessionCookie) {
        Object attr = request.getAttribute(SessionCookieFilter.SESSION_ATTR);
        if (attr instanceof SessionService.AuthenticatedSession session) {
            return session;
        }
        return sessionService.findValidSession(sessionCookie).orElse(null);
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

        long currentAdminCount = userRoleRepository.countActiveUsersWithRole("INTERNAL_ADMIN");
        if (currentAdminCount >= MAX_INTERNAL_ADMINS) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "Registration failed: maximum of 2 INTERNAL_ADMIN accounts already reached."));
        }

        String normalizedEmail = req.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "An account with this email already exists."));
        }

        RoleEntity adminRole = roleRepository.findByCode("INTERNAL_ADMIN")
                .orElseThrow(() -> new IllegalStateException("INTERNAL_ADMIN role not seeded"));

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        // Reuse existing INTERNAL org if present, or create one with the provided name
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
                "role", "INTERNAL_ADMIN",
                "organizationId", internalOrg.getId(),
                "totpSecret", totpSecret,
                "otpauthUri", totpService.buildOtpAuthUri("SecureFileSharingPortal", normalizedEmail, totpSecret),
                "message", "INTERNAL_ADMIN account created. Enroll TOTP secret in your authenticator app before login."));
    }

    public record CreateInviteRequest(
            String email,
            String roleCode,
            UUID organizationId,
            UUID sponsorUserId,
            OffsetDateTime accessExpiresAt,
            OffsetDateTime reviewDueAt) {}

    public record InternalSponsorDto(
            UUID id,
            String fullName,
            String email) {}

    @GetMapping("/users/internal-sponsors")
    public ResponseEntity<?> listInternalSponsors(
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", "Only INTERNAL_ADMIN can access this resource."));
        }

        List<InternalSponsorDto> sponsors = userRepository.findAll().stream()
                .filter(u -> "ACTIVE".equals(u.getStatus()))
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

    // 2. INTERNAL_ADMIN invites an internal user OR external customer/vendor (with Section 13.1 controls)
    @PostMapping("/users/invitations")
    @Transactional
    public ResponseEntity<?> inviteUser(
            @RequestBody CreateInviteRequest req,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", "Only INTERNAL_ADMIN can invite users."));
        }
        if (req == null || !StringUtils.hasText(req.email())) {
            return ResponseEntity.badRequest().body(Map.of("message", "Invitee email is required."));
        }

        String targetRole = StringUtils.hasText(req.roleCode()) ? req.roleCode().trim().toUpperCase() : "INTERNAL_USER";
        if ("INTERNAL_ADMIN".equals(targetRole)) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("message", "INTERNAL_ADMIN accounts cannot be created via invitation."));
        }

        boolean isInternalRole = "INTERNAL_USER".equals(targetRole) || "APPROVER".equals(targetRole);
        boolean isExternalRole = "CUSTOMER".equals(targetRole) || "VENDOR".equals(targetRole);
        if (!isInternalRole && !isExternalRole) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Unsupported role: " + targetRole));
        }

        if (roleRepository.findByCode(targetRole).isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Role not found: " + targetRole));
        }

        String normalizedEmail = req.email().trim().toLowerCase();
        if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "A user with this email already exists."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID targetOrgId;
        UUID sponsorUserId = null;
        OffsetDateTime accessExpiresAt = null;
        OffsetDateTime reviewDueAt = null;

        if (isInternalRole) {
            targetOrgId = session.organizationId();
        } else {
            if (req.organizationId() == null) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Target CUSTOMER or VENDOR organization is required for external invitations."));
            }
            OrganizationEntity targetOrg = organizationRepository.findById(req.organizationId()).orElse(null);
            if (targetOrg == null || !"ACTIVE".equals(targetOrg.getStatus())) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Target organization must exist and be ACTIVE."));
            }
            if (!targetOrg.getType().equals(targetRole)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Selected role (" + targetRole + ") must match organization type (" + targetOrg.getType() + ")."));
            }

            if (req.sponsorUserId() == null) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Section 13.1 requires an Internal Sponsor for external accounts."));
            }
            UserEntity sponsor = userRepository.findById(req.sponsorUserId()).orElse(null);
            boolean validInternalSponsor = sponsor != null
                    && "ACTIVE".equals(sponsor.getStatus())
                    && organizationRepository.findById(sponsor.getOrganizationId())
                            .map(org -> "INTERNAL".equals(org.getType()) && "ACTIVE".equals(org.getStatus()))
                            .orElse(false);
            if (!validInternalSponsor) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Internal Sponsor must be an active INTERNAL user."));
            }

            if (req.accessExpiresAt() == null || !req.accessExpiresAt().isAfter(now)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Section 13.1 requires a future Access Expiry date for external accounts."));
            }
            if (req.reviewDueAt() != null && req.reviewDueAt().isAfter(req.accessExpiresAt())) {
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
        invite.setEmail(normalizedEmail);
        invite.setRoleCode(targetRole);
        invite.setTokenHash(sha256Hex(rawToken));
        invite.setStatus("PENDING");
        invite.setInvitedBy(session.userId());
        invite.setSponsorUserId(sponsorUserId);
        invite.setAccessExpiresAt(accessExpiresAt);
        invite.setReviewDueAt(reviewDueAt);
        invite.setExpiresAt(now.plus(INVITE_TTL));
        invite.setCreatedAt(now);
        invitationRepository.save(invite);

        String inviteLink = frontendUrl + "/accept-invite?token=" + rawToken;

        // return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
        //         "invitationId", invite.getId(),
        //         "email", normalizedEmail,
        //         "roleCode", targetRole,
        //         "organizationId", targetOrgId,
        //         "expiresAt", invite.getExpiresAt(),
        //         "inviteToken", rawToken,
        //         "inviteLink", inviteLink));

        boolean emailSent = invitationEmailService.sendInvitationEmail(
                invite.getEmail(),
                invite.getRoleCode(),
                inviteLink,
                invite.getExpiresAt()
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "invitationId", invite.getId(),
                "email", invite.getEmail(),
                "roleCode", invite.getRoleCode(),
                "expiresAt", invite.getExpiresAt(),
                "inviteToken", rawToken,
                "inviteLink", inviteLink,
                "emailSent", emailSent
        ));
    }

    @GetMapping("/auth/invitations/preview")
    @Transactional
    public ResponseEntity<?> previewInvitation(@RequestParam("token") String token) {
        if (!StringUtils.hasText(token)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Invitation token is required."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UserInvitationEntity invite = invitationRepository
                .findByTokenHash(sha256Hex(token.trim()))
                .orElse(null);

        if (invite == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "This invitation link is invalid."));
        }

        if ("ACCEPTED".equals(invite.getStatus()) || userRepository.existsByEmailIgnoreCase(invite.getEmail())) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("message", "This invitation has already been used. Please sign in to your account."));
        }

        if (!"PENDING".equals(invite.getStatus()) || invite.getExpiresAt().isBefore(now)) {
            if ("PENDING".equals(invite.getStatus()) && invite.getExpiresAt().isBefore(now)) {
                invite.setStatus("EXPIRED");
                invitationRepository.save(invite);
            }
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("message", "This invitation link has expired or been revoked."));
        }

        if (invite.getAccessExpiresAt() != null && !invite.getAccessExpiresAt().isAfter(now)) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("message", "The external access period on this invitation has already expired."));
        }

        String organizationName = organizationRepository.findById(invite.getOrganizationId())
                .map(OrganizationEntity::getName)
                .orElse("Organization");

        return ResponseEntity.ok(Map.of(
                "email", invite.getEmail(),
                "roleCode", invite.getRoleCode(),
                "organizationName", organizationName,
                "expiresAt", invite.getExpiresAt()));
    }

    // 3. Invited internal user accepts invite -> sets password + provisions TOTP MFA
    @PostMapping("/auth/invitations/accept")
    @Transactional
    public ResponseEntity<?> acceptInvitation(@RequestBody AcceptInviteRequest req) {
        if (req == null
                || !StringUtils.hasText(req.token())
                || !StringUtils.hasText(req.password())
                || req.password().length() < 12) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Valid invitation token and password (min 12 chars) are required."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        UserInvitationEntity invite = invitationRepository
                .findByTokenHash(sha256Hex(req.token().trim()))
                .orElse(null);

        if (invite == null || !"PENDING".equals(invite.getStatus()) || invite.getExpiresAt().isBefore(now)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Invitation token is invalid, already used, or expired."));
        }

        if (invite.getAccessExpiresAt() != null && !invite.getAccessExpiresAt().isAfter(now)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "The external access period on this invitation has already expired."));
        }

        if ("INTERNAL_ADMIN".equals(invite.getRoleCode())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "INTERNAL_ADMIN role assignment is restricted."));
        }

        if (userRepository.existsByEmailIgnoreCase(invite.getEmail())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "Account already exists for this email."));
        }

        RoleEntity role = roleRepository.findByCode(invite.getRoleCode())
                .orElseThrow(() -> new IllegalStateException("Role not found: " + invite.getRoleCode()));

        UUID userId = UUID.randomUUID();
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setOrganizationId(invite.getOrganizationId());
        user.setEmail(invite.getEmail());
        user.setFullName(StringUtils.hasText(req.fullName()) ? req.fullName().trim() : invite.getEmail());
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setSponsorUserId(invite.getSponsorUserId());
        user.setAccessExpiresAt(invite.getAccessExpiresAt());
        user.setReviewDueAt(invite.getReviewDueAt());
        user.setStatus("ACTIVE");
        user.setMfaEnabled(true);
        user.setFailedLoginAttempts(0);
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        userRepository.save(user);

        UserRoleEntity roleAssignment = new UserRoleEntity();
        roleAssignment.setId(UUID.randomUUID());
        roleAssignment.setUserId(userId);
        roleAssignment.setRoleId(role.getId());
        roleAssignment.setScopeType("ORGANIZATION");
        roleAssignment.setScopeId(invite.getOrganizationId());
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

        invite.setStatus("ACCEPTED");
        invite.setAcceptedAt(now);
        invitationRepository.save(invite);

        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "userId", userId,
                "email", user.getEmail(),
                "role", role.getCode(),
                "totpSecret", totpSecret,
                "otpauthUri", totpService.buildOtpAuthUri("SecureFileSharingPortal", user.getEmail(), totpSecret),
                "message", "Account activated. Save your TOTP secret to complete MFA setup."));
    }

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
            String status, // e.g., "ACTIVE" or "DISABLED"
            OffsetDateTime accessExpiresAt,
            OffsetDateTime reviewDueAt) {}

    @GetMapping("/users/external")
    public ResponseEntity<?> listExternalAccounts(
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", "Only INTERNAL_ADMIN can view external accounts."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        List<ExternalAccountDto> externalUsers = userRepository.findAll().stream()
                .filter(u -> {
                    String role = resolvePrimaryRole(u.getId());
                    return "CUSTOMER".equals(role) || "VENDOR".equals(role);
                })
                .map(u -> {
                    String effectiveStatus = u.getStatus();
                    if ("ACTIVE".equals(effectiveStatus)
                            && u.getAccessExpiresAt() != null
                            && !u.getAccessExpiresAt().isAfter(now)) {
                        u.setStatus("DISABLED");
                        u.setUpdatedAt(now);
                        userRepository.save(u);
                        effectiveStatus = "DISABLED";
                    }

                    String orgName = organizationRepository.findById(u.getOrganizationId())
                            .map(OrganizationEntity::getName)
                            .orElse("Unknown Org");

                    String sponsorLabel = "None";
                    if (u.getSponsorUserId() != null) {
                        sponsorLabel = userRepository.findById(u.getSponsorUserId())
                                .map(sp -> StringUtils.hasText(sp.getFullName())
                                        ? sp.getFullName() + " (" + sp.getEmail() + ")"
                                        : sp.getEmail())
                                .orElse(u.getSponsorUserId().toString());
                    }

                    return new ExternalAccountDto(
                            u.getId(),
                            u.getEmail(),
                            u.getFullName(),
                            resolvePrimaryRole(u.getId()),
                            u.getOrganizationId(),
                            orgName,
                            effectiveStatus,
                            u.getSponsorUserId(),
                            sponsorLabel,
                            u.getAccessExpiresAt(),
                            u.getReviewDueAt());
                })
                .toList();

        return ResponseEntity.ok(externalUsers);
    }

    @PatchMapping("/users/external/{userId}/lifecycle")
    @Transactional
    public ResponseEntity<?> updateExternalLifecycle(
            @PathVariable UUID userId,
            @RequestBody UpdateExternalLifecycleRequest req,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only INTERNAL_ADMIN can update external accounts."));
        }

        UserEntity target = userRepository.findById(userId).orElse(null);
        if (target == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "User not found."));
        }

        String role = resolvePrimaryRole(target.getId());
        if (!"CUSTOMER".equals(role) && !"VENDOR".equals(role)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Target user is not a CUSTOMER or VENDOR account."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        // Apply explicit expiry/review updates first (e.g., +30d extension or Activate -> end of day tomorrow)
        if (req.accessExpiresAt() != null) {
            target.setAccessExpiresAt(req.accessExpiresAt());
        }
        if (req.reviewDueAt() != null) {
            target.setReviewDueAt(req.reviewDueAt());
        }

        if (StringUtils.hasText(req.status())) {
            String nextStatus = req.status().trim().toUpperCase();
            if (!"ACTIVE".equals(nextStatus)
                    && !"DISABLED".equals(nextStatus)
                    && !"SUSPENDED".equals(nextStatus)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Invalid status: " + nextStatus));
            }

            if ("ACTIVE".equals(nextStatus)) {
                // Ensure external account still belongs to an ACTIVE organization
                boolean orgActive = organizationRepository.findById(target.getOrganizationId())
                        .map(org -> "ACTIVE".equals(org.getStatus()))
                        .orElse(false);
                if (!orgActive) {
                    return ResponseEntity.badRequest()
                            .body(Map.of("message", "Cannot activate account while its organization is inactive."));
                }

                if (target.getAccessExpiresAt() != null && !target.getAccessExpiresAt().isAfter(now)) {
                    return ResponseEntity.badRequest()
                            .body(Map.of("message", "Cannot set status to ACTIVE while accessExpiresAt is in the past."));
                }
            }

            // When disabling, intentionally keep accessExpiresAt and reviewDueAt intact for audit records
            target.setStatus(nextStatus);
        }

        target.setUpdatedAt(now);
        userRepository.save(target);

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
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "Only INTERNAL_ADMIN can update internal accounts."));
        }

        UserEntity target = userRepository.findById(userId).orElse(null);
        if (target == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("message", "User not found."));
        }

        String role = resolvePrimaryRole(target.getId());
        if ("CUSTOMER".equals(role) || "VENDOR".equals(role)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Target user is an external account; use /users/external/{userId}/lifecycle."));
        }

        if (!StringUtils.hasText(req.status())) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Status is required."));
        }

        String nextStatus = req.status().trim().toUpperCase();
        if (!"ACTIVE".equals(nextStatus)
                && !"DISABLED".equals(nextStatus)
                && !"SUSPENDED".equals(nextStatus)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Invalid status: " + nextStatus));
        }

        if (!"ACTIVE".equals(nextStatus) && session.userId().equals(userId)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "You cannot disable or suspend your own account."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        target.setStatus(nextStatus);
        target.setUpdatedAt(now);
        userRepository.save(target);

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
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(Map.of("message", "Only INTERNAL_ADMIN can view registered accounts."));
        }

        String normalizedScope = scope.trim().toUpperCase();
        List<UserEntity> allUsers = userRepository.findAll();

        // Map org IDs -> name so each row shows organizationName
        Map<UUID, String> orgNames = new LinkedHashMap<>();
        organizationRepository.findAll().forEach(org -> orgNames.put(org.getId(), org.getName()));

        List<Map<String, Object>> result = new ArrayList<>();
        for (UserEntity user : allUsers) {
                String role = resolvePrimaryRole(user.getId());
                boolean isExternal = "CUSTOMER".equals(role) || "VENDOR".equals(role);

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

    private String resolvePrimaryRole(UUID userId) {
        return userRoleRepository.findByUserId(userId).stream()
                .map(ur -> roleRepository.findById(ur.getRoleId())
                        .map(RoleEntity::getCode)
                        .orElse(null))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse("UNKNOWN");
    }

}