package com.example.backend.auth;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import com.example.backend.accesscontrol.RoleEntity;
import com.example.backend.accesscontrol.RoleRepository;
import com.example.backend.accesscontrol.UserRoleRepository;
import java.util.List;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";
    private static final String SESSION_COOKIE_NAME = "SFS_SESSION";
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

        public AuthController(
                OrganizationRepository organizationRepository,
                UserRepository userRepository,
                MfaFactorRepository mfaFactorRepository,
                UserRoleRepository userRoleRepository,
                RoleRepository roleRepository,
                PasswordEncoder passwordEncoder,
                TotpService totpService,
                SessionService sessionService) {
                this.organizationRepository = organizationRepository;
                this.userRepository = userRepository;
                this.mfaFactorRepository = mfaFactorRepository;
                this.userRoleRepository = userRoleRepository;
                this.roleRepository = roleRepository;
                this.passwordEncoder = passwordEncoder;
                this.totpService = totpService;
                this.sessionService = sessionService;
        }

    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, PendingMfaChallenge> pendingChallenges = new ConcurrentHashMap<>();
    //private final Map<String, AuthenticatedSession> activeSessions = new ConcurrentHashMap<>();

    public record RegisterRequest(String name, String email, String password, String inviteToken) {}

    public record LoginRequest(String email, String password) {}

    public record MfaVerifyRequest(String mfaChallengeToken, String code) {}

    private record PendingMfaChallenge(UUID userId, String email, Instant expiresAt) {}

    private record AuthenticatedSession(UUID userId, String email, UUID organizationId, Instant expiresAt) {}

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
//     public ResponseEntity<?> register(
//             @RequestBody RegisterRequest request,
//             @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
//         String traceId = resolveCorrelationId(correlationId);

//         if (request == null
//                 || !StringUtils.hasText(request.email())
//                 || !StringUtils.hasText(request.password())) {
//             return ResponseEntity.badRequest()
//                     .header(CORRELATION_HEADER, traceId)
//                     .body(Map.of("message", "Email and password are required."));
//         }

//         if (request.password().length() < 12) {
//             return ResponseEntity.badRequest()
//                     .header(CORRELATION_HEADER, traceId)
//                     .body(Map.of("message", "Password must be at least 12 characters long."));
//         }

//         String normalizedEmail = request.email().trim().toLowerCase();
//         if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
//             return ResponseEntity.status(HttpStatus.CONFLICT)
//                     .header(CORRELATION_HEADER, traceId)
//                     .body(Map.of("message", "An account with this email already exists."));
//         }

//         OrganizationEntity org = resolveDefaultOrganization();
//         OffsetDateTime now = OffsetDateTime.now();
//         UUID userId = UUID.randomUUID();

//         UserEntity user = new UserEntity();
//         user.setId(userId);
//         user.setOrganizationId(org.getId());
//         user.setEmail(normalizedEmail);
//         user.setFullName(StringUtils.hasText(request.name()) ? request.name().trim() : null);
//         user.setPasswordHash(passwordEncoder.encode(request.password()));
//         user.setStatus("ACTIVE");
//         user.setMfaEnabled(true);
//         user.setFailedLoginAttempts(0);
//         user.setCreatedAt(now);
//         user.setUpdatedAt(now);
//         userRepository.save(user);

//         // Provision initial TOTP factor (ACTIVE for local dev convenience; in strict prod flow, verify enrollment first)
//         String totpSecret = totpService.generateBase32Secret();
//         MfaFactorEntity factor = new MfaFactorEntity();
//         factor.setId(UUID.randomUUID());
//         factor.setUserId(userId);
//         factor.setFactorType("TOTP");
//         factor.setSecretReference(totpSecret);
//         factor.setStatus("ACTIVE");
//         factor.setVerifiedAt(now);
//         factor.setCreatedAt(now);
//         factor.setUpdatedAt(now);
//         mfaFactorRepository.save(factor);

//         String otpAuthUri = totpService.buildOtpAuthUri(
//                 "SecureFileSharingPortal", normalizedEmail, totpSecret);

//         return ResponseEntity.status(HttpStatus.CREATED)
//                 .header(CORRELATION_HEADER, traceId)
//                 .body(Map.of(
//                         "id", userId,
//                         "email", normalizedEmail,
//                         "mfaEnabled", true,
//                         "totpSecret", totpSecret,
//                         "otpauthUri", otpAuthUri,
//                         "message", "Account created."));
//     }

    @PostMapping("/login")
    @Transactional
    public ResponseEntity<?> login(
            @RequestBody LoginRequest request,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);

        if (request == null
                || !StringUtils.hasText(request.email())
                || !StringUtils.hasText(request.password())) {
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Email and password are required."));
        }

        String normalizedEmail = request.email().trim().toLowerCase();
        UserEntity user = userRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        OffsetDateTime now = OffsetDateTime.now();

        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Invalid email or password."));
        }

        if ("LOCKED".equals(user.getStatus())
                && user.getLockedUntil() != null
                && user.getLockedUntil().isAfter(now)) {
            return ResponseEntity.status(HttpStatus.LOCKED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Account is temporarily locked due to failed login attempts."));
        }

        if (!"ACTIVE".equals(user.getStatus()) && !"LOCKED".equals(user.getStatus())) {
                if (user.getAccessExpiresAt() != null && !user.getAccessExpiresAt().isAfter(now)) {
                        user.setStatus("DISABLED");
                        user.setUpdatedAt(now);
                        userRepository.save(user);
                        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                                .header(CORRELATION_HEADER, traceId)
                                .body(Map.of("message", "External account access has expired. Contact your internal sponsor or administrator."));
                }
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Account is not active."));
        }

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            int attempts = user.getFailedLoginAttempts() + 1;
            user.setFailedLoginAttempts(attempts);
            user.setUpdatedAt(now);
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                user.setStatus("LOCKED");
                user.setLockedUntil(now.plus(LOCKOUT_DURATION));
            }
            userRepository.save(user);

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

            return ResponseEntity.ok()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of(
                            "mfaRequired", true,
                            "mfaChallengeToken", challengeToken));
        }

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
        // activeSessions.put(
        //         sessionToken,
        //         new AuthenticatedSession(
        //                 user.getId(),
        //                 user.getEmail(),
        //                 user.getOrganizationId(),
        //                 Instant.now().plus(SESSION_TTL)));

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

    private OrganizationEntity resolveDefaultOrganization() {
        return organizationRepository
                .findFirstByTypeAndStatusOrderByCreatedAtAsc("INTERNAL", "ACTIVE")
                .orElseGet(() -> {
                    OffsetDateTime now = OffsetDateTime.now();
                    OrganizationEntity org = new OrganizationEntity();
                    org.setId(UUID.randomUUID());
                    org.setName("Default Internal Organization");
                    org.setType("INTERNAL");
                    org.setStatus("ACTIVE");
                    org.setCreatedAt(now);
                    org.setUpdatedAt(now);
                    return organizationRepository.save(org);
                });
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

                                // Inside AuthController.me(...)
                        List<String> roles = userRoleRepository.findByUserId(session.userId()).stream()
                                .map(ur -> roleRepository.findById(ur.getRoleId())
                                        .map(r -> r.getCode())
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

}