package com.example.backend.accesscontrol;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApprovalDecisionRepository extends JpaRepository<ApprovalDecisionEntity, UUID> {

    List<ApprovalDecisionEntity> findByApprovalRequestIdOrderByDecidedAtAsc(UUID approvalRequestId);

    boolean existsByApprovalRequestIdAndApproverId(UUID approvalRequestId, UUID approverId);

    long countByApprovalRequestIdAndDecision(UUID approvalRequestId, String decision);
}