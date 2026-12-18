package com.example.backend.accesscontrol;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApprovalRequestRepository extends JpaRepository<ApprovalRequestEntity, UUID> {

    List<ApprovalRequestEntity> findByStatusOrderByCreatedAtDesc(String status);

    Optional<ApprovalRequestEntity> findByShareId(UUID shareId);

    Optional<ApprovalRequestEntity> findByDocumentIdAndRequestType(UUID documentId, String requestType);
}