package com.example.backend.auth;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SessionService {

    public static final String SESSION_COOKIE_NAME = "SFS_SESSION";
    public static final Duration SESSION_TTL = Duration.ofHours(8);

    public record AuthenticatedSession(
            UUID userId,
            String email,
            UUID organizationId,
            Instant expiresAt) {
        public boolean isExpired() {
            return expiresAt.isBefore(Instant.now());
        }
    }

    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, AuthenticatedSession> activeSessions = new ConcurrentHashMap<>();
    private final UserRepository userRepository;
    private final OrganizationRepository organizationRepository;

    public SessionService(
            UserRepository userRepository,
            OrganizationRepository organizationRepository) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
    }

    public String createSession(UUID userId, String email, UUID organizationId) {
        String token = generateToken(32);
        activeSessions.put(
                token,
                new AuthenticatedSession(
                        userId,
                        email,
                        organizationId,
                        Instant.now().plus(SESSION_TTL)));
        return token;
    }

    @Transactional
    public Optional<AuthenticatedSession> findValidSession(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String normalizedToken = token.trim();
        AuthenticatedSession session = activeSessions.get(normalizedToken);
        if (session == null) {
            return Optional.empty();
        }
        if (session.isExpired()) {
            activeSessions.remove(normalizedToken);
            return Optional.empty();
        }

        UserEntity user = userRepository.findById(session.userId()).orElse(null);
        if (user == null) {
            activeSessions.remove(normalizedToken);
            return Optional.empty();
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        // Enforce external account access expiration even during an active session
        if (user.getAccessExpiresAt() != null && !user.getAccessExpiresAt().isAfter(now)) {
            if ("ACTIVE".equals(user.getStatus())) {
                user.setStatus("DISABLED");
                user.setUpdatedAt(now);
                userRepository.save(user);
            }
            activeSessions.remove(normalizedToken);
            return Optional.empty();
        }

        if (!"ACTIVE".equals(user.getStatus())) {
            activeSessions.remove(normalizedToken);
            return Optional.empty();
        }

        OrganizationEntity org = organizationRepository.findById(user.getOrganizationId()).orElse(null);
        if (org == null || !"ACTIVE".equals(org.getStatus())) {
            activeSessions.remove(normalizedToken);
            return Optional.empty();
        }

        return Optional.of(session);
    }

    public void invalidateSession(String token) {
        if (token != null && !token.isBlank()) {
            activeSessions.remove(token.trim());
        }
    }

    private String generateToken(int byteLength) {
        byte[] buf = new byte[byteLength];
        secureRandom.nextBytes(buf);
        return HexFormat.of().formatHex(buf)
                + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[4]);
    }
}