package com.example.backend.auth;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MfaFactorRepository extends JpaRepository<MfaFactorEntity, UUID> {
    Optional<MfaFactorEntity> findTopByUserIdAndFactorTypeAndStatusOrderByCreatedAtDesc(
            UUID userId, String factorType, String status);
}