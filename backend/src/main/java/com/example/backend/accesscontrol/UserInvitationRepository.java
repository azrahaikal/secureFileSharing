package com.example.backend.accesscontrol;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserInvitationRepository extends JpaRepository<UserInvitationEntity, UUID> {
    Optional<UserInvitationEntity> findByTokenHash(String tokenHash);
}