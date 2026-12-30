package com.example.backend.auth;

import com.example.backend.accesscontrol.RoleEntity;
import com.example.backend.accesscontrol.RoleRepository;
import com.example.backend.accesscontrol.UserInvitationEntity;
import com.example.backend.accesscontrol.UserInvitationRepository;
import com.example.backend.accesscontrol.UserRoleEntity;
import com.example.backend.accesscontrol.UserRoleRepository;
import com.example.backend.audit.AuditLogService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";
    private static final Duration CHALLENGE_TTL = Duration.ofMinutes(5);
    private static final Duration SESSION_TTL = Duration.ofHours(8); // Aligns with HLD/LLD max session lifetime
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final Duration LOCKOUT_DURATION = Duration.ofMinutes(15);

    private final OrganizationRepository organizationRepository;
    private final UserRepository userRepository;
    private final MfaFactorRepository mfaFactorRepository;
    private final UserRoleRepository userRoleRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final TotpService totpService;
    private final SessionService sessionService;
    private final AuditLogService auditLogService;
    private final UserInvitationRepository userInvitationRepository;

    public AuthController(
            OrganizationRepository organizationRepository,
            UserRepository userRepository,
            MfaFactorRepository mfaFactorRepository,
            UserRoleRepository userRoleRepository,
            RoleRepository roleRepository,
            PasswordEncoder passwordEncoder,
            TotpService totpService,
            SessionService sessionService,
            AuditLogService auditLogService,
            UserInvitationRepository userInvitationRepository) {
        this.organizationRepository = organizationRepository;
        this.userRepository = userRepository;
        this.mfaFactorRepository = mfaFactorRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.passwordEncoder = passwordEncoder;
        this.totpService = totpService;
        this.sessionService = sessionService;
        this.auditLogService = auditLogService;
        this.userInvitationRepository = userInvitationRepository;
    }

    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, PendingMfaChallenge> pendingChallenges = new ConcurrentHashMap<>();

    public record RegisterRequest(String name, String email, String password, String inviteToken) {}

    public record LoginRequest(String email, String password) {}

    public record MfaVerifyRequest(String mfaChallengeToken, String code) {}

    public record AcceptInvitationRequest(String token, String fullName, String password) {}

    private record PendingMfaChallenge(UUID userId, String email, Instant expiresAt) {}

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

    private static String sha256Hex(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash invitation token", e);
        }
    }

    @PostMapping("/register")
    @Transactional
    public ResponseEntity<?> register(
            @RequestBody(required = false) RegisterRequest request,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .header(CORRELATION_HEADER, traceId)
                .body(Map.of(
                        "message",
                        "Self-registration is disabled. Accounts require an administrator invitation."));
    }

    @PostMapping("/login")
    @Transactional
    public ResponseEntity<?> login(
            @RequestBody LoginRequest request,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            HttpServletRequest httpRequest) {
        String traceId = resolveCorrelationId(correlationId);

        if (request == null
                || !StringUtils.hasText(request.email())
                || !StringUtils.hasText(request.password())) {
            String emailAttempt = (request != null && request.email() != null)
                    ? request.email().trim().toLowerCase(Locale.ROOT)
                    : "";
            auditLogService.record(
                    null,
                    emailAttempt,
                    List.of(),
                    httpRequest,
                    "USER_LOGIN",
                    "FAILED",
                    "USER",
                    null,
                    traceId,
                    "Missing email or password"
            );
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Email and password are required."));
        }

        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        UserEntity user = userRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        OffsetDateTime now = OffsetDateTime.now();

        if (user == null) {
            auditLogService.record(
                    null,
                    normalizedEmail,
                    List.of(),
                    httpRequest,
                    "USER_LOGIN",
                    "FAILED",
                    "USER",
                    null,
                    traceId,
                    "User not found"
            );
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Invalid email or password."));
        }

        List<String> userRoles = rolesForUser(user.getId());

        if ("LOCKED".equals(user.getStatus())
                && user.getLockedUntil() != null
                && user.getLockedUntil().isAfter(now)) {
            auditLogService.record(
                    user.getId(),
                    user.getEmail(),
                    userRoles,
                    httpRequest,
                    "USER_LOGIN",
                    "FAILED",
                    "USER",
                    user.getId().toString(),
                    traceId,
                    "Account temporarily locked until " + user.getLockedUntil()
            );
            return ResponseEntity.status(HttpStatus.LOCKED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Account is temporarily locked due to failed login attempts."));
        }

        if (!"ACTIVE".equals(user.getStatus()) && !"LOCKED".equals(user.getStatus())) {
            if (user.getAccessExpiresAt() != null && !user.getAccessExpiresAt().isAfter(now)) {
                user.setStatus("DISABLED");
                user.setUpdatedAt(now);
                userRepository.save(user);
                auditLogService.record(
                        user.getId(),
                        user.getEmail(),
                        userRoles,
                        httpRequest,
                        "USER_LOGIN",
                        "FAILED",
                        "USER",
                        user.getId().toString(),
                        traceId,
                        "External account expired; status set to DISABLED"
                );
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .header(CORRELATION_HEADER, traceId)
                        .body(Map.of("message", "External account access has expired. Contact your internal sponsor or administrator."));
            }
            auditLogService.record(
                    user.getId(),
                    user.getEmail(),
                    userRoles,
                    httpRequest,
                    "USER_LOGIN",
                    "FAILED",
                    "USER",
                    user.getId().toString(),
                    traceId,
                    "Account status is " + user.getStatus()
            );
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Account is not active."));
        }

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            int attempts = user.getFailedLoginAttempts() + 1;
            user.setFailedLoginAttempts(attempts);
            user.setUpdatedAt(now);
            boolean lockedNow = false;
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                user.setStatus("LOCKED");
                user.setLockedUntil(now.plus(LOCKOUT_DURATION));
                lockedNow = true;
            }
            userRepository.save(user);

            auditLogService.record(
                    user.getId(),
                    user.getEmail(),
                    userRoles,
                    httpRequest,
                    "USER_LOGIN",
                    "FAILED",
                    "USER",
                    user.getId().toString(),
                    traceId,
                    lockedNow
                            ? "Invalid password; account locked after " + attempts + " attempts"
                            : "Invalid password (attempt " + attempts + ")"
            );
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Invalid email or password."));
        }

        // Password verified: reset failed attempt counter
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setUpdatedAt(now);
        userRepository.save(user);

        if (user.isMfaEnabled()) {
            String challengeToken = generateRandomToken(24);
            pendingChallenges.put(
                    challengeToken,
                    new PendingMfaChallenge(
                            user.getId(),
                            user.getEmail(),
                            Instant.now().plus(CHALLENGE_TTL)));

            auditLogService.record(
                    user.getId(),
                    user.getEmail(),
                    userRoles,
                    httpRequest,
                    "USER_LOGIN_MFA_CHALLENGE",
                    "SUCCESS",
                    "USER",
                    user.getId().toString(),
                    traceId,
                    "Password verified; MFA challenge issued"
            );

            return ResponseEntity.ok()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of(
                            "mfaRequired", true,
                            "mfaChallengeToken", challengeToken));
        }

        auditLogService.record(
                user.getId(),
                user.getEmail(),
                userRoles,
                httpRequest,
                "USER_LOGIN",
                "SUCCESS",
                "USER",
                user.getId().toString(),
                traceId,
                "Session established"
        );

        return issueSessionResponse(user, traceId);
    }

    @PostMapping("/logout")
    public ResponseEntity<?> logout(
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);
        sessionService.invalidateSession(sessionCookie);

        ResponseCookie expiredCookie = ResponseCookie.from(SessionService.SESSION_COOKIE_NAME, "")
                .httpOnly(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(Duration.ZERO)
                .build();

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .header(HttpHeaders.SET_COOKIE, expiredCookie.toString())
                .body(Map.of("authenticated", false, "message", "Logged out."));
    }

    @PostMapping("/mfa/verify")
    @Transactional
    public ResponseEntity<?> verifyMfa(
            @RequestBody MfaVerifyRequest request,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);

        if (request == null
                || !StringUtils.hasText(request.mfaChallengeToken())
                || !StringUtils.hasText(request.code())) {
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "MFA challenge token and code are required."));
        }

        PendingMfaChallenge challenge = pendingChallenges.get(request.mfaChallengeToken().trim());
        if (challenge == null || challenge.expiresAt().isBefore(Instant.now())) {
            if (challenge != null) {
                pendingChallenges.remove(request.mfaChallengeToken().trim());
            }
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "MFA challenge has expired. Please sign in again."));
        }

        MfaFactorEntity factor = mfaFactorRepository
                .findTopByUserIdAndFactorTypeAndStatusOrderByCreatedAtDesc(
                        challenge.userId(), "TOTP", "ACTIVE")
                .orElse(null);

        if (factor == null || !totpService.verifyCode(factor.getSecretReference(), request.code().trim())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Invalid or expired verification code."));
        }

        // Consume single-use challenge token
        pendingChallenges.remove(request.mfaChallengeToken().trim());

        UserEntity user = userRepository.findById(challenge.userId()).orElse(null);
        if (user == null || !"ACTIVE".equals(user.getStatus())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Account is not active."));
        }

        OffsetDateTime now = OffsetDateTime.now();
        user.setLastLoginAt(now);
        user.setUpdatedAt(now);
        userRepository.save(user);

        return issueSessionResponse(user, traceId);
    }

    private ResponseEntity<?> issueSessionResponse(UserEntity user, String traceId) {
        String sessionToken = sessionService.createSession(
                user.getId(),
                user.getEmail(),
                user.getOrganizationId());

        ResponseCookie cookie = ResponseCookie.from(SessionService.SESSION_COOKIE_NAME, sessionToken)
                .httpOnly(true)
                .sameSite("Lax")
                .path("/")
                .maxAge(SESSION_TTL)
                .build();

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(Map.of(
                        "authenticated", true,
                        "userId", user.getId(),
                        "email", user.getEmail()));
    }

    private String generateRandomToken(int byteLength) {
        byte[] buf = new byte[byteLength];
        secureRandom.nextBytes(buf);
        return HexFormat.of().formatHex(buf) + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[4]);
    }

    private String resolveCorrelationId(String incoming) {
        return StringUtils.hasText(incoming) ? incoming.trim() : UUID.randomUUID().toString();
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);

        return sessionService.findValidSession(sessionCookie)
                .<ResponseEntity<?>>map(session -> {
                    String displayName = userRepository.findById(session.userId())
                            .map(u -> (u.getFullName() != null && !u.getFullName().isBlank())
                                    ? u.getFullName()
                                    : u.getEmail())
                            .orElse(session.email());

                    List<String> roles = userRoleRepository.findByUserId(session.userId()).stream()
                            .map(ur -> roleRepository.findById(ur.getRoleId())
                                    .map(RoleEntity::getCode)
                                    .orElse(null))
                            .filter(Objects::nonNull)
                            .distinct()
                            .toList();

                    return ResponseEntity.ok()
                            .header(CORRELATION_HEADER, traceId)
                            .body(Map.of(
                                    "authenticated", true,
                                    "userId", session.userId(),
                                    "username", displayName,
                                    "email", session.email(),
                                    "organizationId", session.organizationId(),
                                    "roles", roles));
                })
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .header(CORRELATION_HEADER, traceId)
                        .body(Map.of("message", "Authentication required.")));
    }

    @GetMapping("/invitations/preview")
    public ResponseEntity<?> previewInvitation(@RequestParam(name = "token", required = false) String token) {
        if (token == null || token.isBlank()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Invitation is invalid, expired, or has already been used."));
        }

        String tokenHash = sha256Hex(token.trim());
        UserInvitationEntity invite = userInvitationRepository.findByTokenHash(tokenHash).orElse(null);
        if (invite == null
                || !"PENDING".equalsIgnoreCase(invite.getStatus())
                || (invite.getExpiresAt() != null && !invite.getExpiresAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC)))) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Invitation is invalid, expired, or has already been used."));
        }

        String orgName = invite.getOrganizationId() != null
                ? organizationRepository.findById(invite.getOrganizationId())
                        .map(OrganizationEntity::getName)
                        .orElse("")
                : "";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", invite.getEmail());
        body.put("roleCode", invite.getRoleCode());
        body.put("organizationId", invite.getOrganizationId());
        body.put("organizationName", orgName);
        body.put("expiresAt", invite.getExpiresAt());
        return ResponseEntity.ok(body);
    }

    @PostMapping("/invitations/accept")
    @Transactional
    public ResponseEntity<?> acceptInvitation(
            @RequestBody AcceptInvitationRequest req,
            HttpServletRequest request) {
        String corrId = request.getHeader(CORRELATION_HEADER);
        if (req == null || !StringUtils.hasText(req.token()) || !StringUtils.hasText(req.password())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Invitation token and password are required."));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String tokenHash = sha256Hex(req.token().trim());

        UserInvitationEntity invite = userInvitationRepository.findByTokenHash(tokenHash).orElse(null);
        if (invite == null
                || !"PENDING".equalsIgnoreCase(invite.getStatus())
                || (invite.getExpiresAt() != null && !invite.getExpiresAt().isAfter(now))) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Invitation is invalid, expired, or has already been used."));
        }

        if (userRepository.existsByEmailIgnoreCase(invite.getEmail())) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "An account with this email already exists."));
        }

        RoleEntity role = roleRepository.findByCode(invite.getRoleCode()).orElse(null);
        if (role == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Invitation role is no longer valid."));
        }

        UserEntity user = new UserEntity();
        user.setId(UUID.randomUUID());
        user.setEmail(invite.getEmail().trim().toLowerCase(Locale.ROOT));
        if (StringUtils.hasText(req.fullName())) {
            user.setFullName(req.fullName().trim());
        }
        user.setPasswordHash(passwordEncoder.encode(req.password()));
        user.setOrganizationId(invite.getOrganizationId());
        user.setSponsorUserId(invite.getSponsorUserId());
        user.setAccessExpiresAt(invite.getAccessExpiresAt());
        user.setReviewDueAt(invite.getReviewDueAt());
        user.setStatus("ACTIVE");
        user.setCreatedAt(now);
        user.setUpdatedAt(now);
        UserEntity savedUser = userRepository.save(user);

        UserRoleEntity userRole = new UserRoleEntity();
        userRole.setId(UUID.randomUUID());
        userRole.setUserId(savedUser.getId());
        userRole.setRoleId(role.getId());
        userRole.setScopeType(savedUser.getOrganizationId() != null ? "ORGANIZATION" : "GLOBAL");
        userRole.setScopeId(savedUser.getOrganizationId());
        userRole.setAssignedAt(now);
        userRoleRepository.save(userRole);

        String totpSecret = totpService.generateBase32Secret();
        String otpauthUri = totpService.buildOtpAuthUri(
                "SecureFileSharing",
                savedUser.getEmail(),
                totpSecret);

        savedUser.setMfaEnabled(true);
        savedUser.setUpdatedAt(now);
        userRepository.save(savedUser);

        MfaFactorEntity mfaFactor = new MfaFactorEntity();
        mfaFactor.setId(UUID.randomUUID());
        mfaFactor.setUserId(savedUser.getId());
        mfaFactor.setFactorType("TOTP");
        mfaFactor.setSecretReference(totpSecret);
        mfaFactor.setStatus("ACTIVE");
        mfaFactor.setVerifiedAt(now);
        mfaFactor.setCreatedAt(now);
        mfaFactor.setUpdatedAt(now);
        mfaFactorRepository.save(mfaFactor);

        invite.setStatus("ACCEPTED");
        invite.setAcceptedAt(now);
        userInvitationRepository.save(invite);

        auditLogService.record(
                savedUser.getId(),
                savedUser.getEmail(),
                List.of(invite.getRoleCode()),
                request,
                "INVITATION_ACCEPTED",
                "SUCCESS",
                "USER_INVITATION",
                invite.getId().toString(),
                corrId,
                "role=" + invite.getRoleCode() + ", orgId=" + invite.getOrganizationId());

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("userId", savedUser.getId());
        response.put("email", savedUser.getEmail());
        response.put("role", invite.getRoleCode());
        response.put("roleCode", invite.getRoleCode());
        response.put("organizationId", savedUser.getOrganizationId());
        response.put("otpauthUri", otpauthUri);
        response.put("totpSecret", totpSecret);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}