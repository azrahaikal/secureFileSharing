package com.example.backend.auth;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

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

    public Optional<AuthenticatedSession> findValidSession(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        AuthenticatedSession session = activeSessions.get(token.trim());
        if (session == null) {
            return Optional.empty();
        }
        if (session.isExpired()) {
            activeSessions.remove(token.trim());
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