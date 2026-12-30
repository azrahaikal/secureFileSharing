package com.example.backend.documents;

import com.example.backend.accesscontrol.AccessScopeService;
import com.example.backend.accesscontrol.DocumentShareEntity;
import com.example.backend.accesscontrol.DocumentShareRepository;
import com.example.backend.accesscontrol.RoleEntity;
import com.example.backend.accesscontrol.RoleRepository;
import com.example.backend.accesscontrol.UserRoleEntity;
import com.example.backend.accesscontrol.UserRoleRepository;
import com.example.backend.audit.AuditLogService;
import com.example.backend.auth.OrganizationEntity;
import com.example.backend.auth.OrganizationRepository;
import com.example.backend.auth.SessionCookieFilter;
import com.example.backend.auth.SessionService;
import com.example.backend.projects.ProjectEntity;
import com.example.backend.projects.ProjectRepository;
import com.example.backend.storage.ChunkedAesGcmService;
import com.example.backend.storage.KeyManagementService;
import com.example.backend.storage.LocalStorageService;
import com.example.backend.auth.UserEntity;
import com.example.backend.auth.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Optional;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentTransferController {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";
    private static final long GCM_OVERHEAD_BUFFER_BYTES = 64L * 1024L;

    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository versionRepository;
    private final LocalStorageService storageService;
    private final KeyManagementService keyManagementService;
    private final ChunkedAesGcmService chunkedAesGcmService;
    private final ProjectRepository projectRepository;
    private final OrganizationRepository organizationRepository;
    private final SessionService sessionService;
    private final AccessScopeService accessScopeService;
    private final DocumentShareRepository documentShareRepository;
    private final UserRoleRepository userRoleRepository;
    private final RoleRepository roleRepository;
    private final AuditLogService auditLogService;
    private final UserRepository userRepository;
    private Optional<UUID> findSponsorOrganizationId(UUID userId) {
        if (userId == null) {
                return Optional.empty();
        }
        return userRepository.findById(userId)
                .map(UserEntity::getSponsorUserId)
                .flatMap(userRepository::findById)
                .map(UserEntity::getOrganizationId);
        }

    private UUID resolveQuotaOrganizationId(
                SessionService.AuthenticatedSession session,
                UUID projectOrgId) {
        if (session == null) {
                return projectOrgId;
        }
        if (!isExternalUser(session.userId())) {
                return projectOrgId != null ? projectOrgId : session.organizationId();
        }

        UUID sponsorOrgId = findSponsorOrganizationId(session.userId()).orElse(null);
        if (sponsorOrgId != null) {
                return sponsorOrgId;
        }

        return projectOrgId != null ? projectOrgId : session.organizationId();
        }

    public DocumentTransferController(
            DocumentRepository documentRepository,
            DocumentVersionRepository versionRepository,
            LocalStorageService storageService,
            KeyManagementService keyManagementService,
            ChunkedAesGcmService chunkedAesGcmService,
            ProjectRepository projectRepository,
            OrganizationRepository organizationRepository,
            SessionService sessionService,
            AccessScopeService accessScopeService,
            DocumentShareRepository documentShareRepository,
            UserRoleRepository userRoleRepository,
            RoleRepository roleRepository,
            AuditLogService auditLogService,
            UserRepository userRepository) {
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.storageService = storageService;
        this.keyManagementService = keyManagementService;
        this.chunkedAesGcmService = chunkedAesGcmService;
        this.projectRepository = projectRepository;
        this.organizationRepository = organizationRepository;
        this.sessionService = sessionService;
        this.accessScopeService = accessScopeService;
        this.documentShareRepository = documentShareRepository;
        this.userRoleRepository = userRoleRepository;
        this.roleRepository = roleRepository;
        this.auditLogService = auditLogService;
        this.userRepository = userRepository;
    }

    public record DocumentSummaryDto(
            UUID id,
            UUID projectId,
            String title,
            String originalFilename,
            String relativePath,
            String classification,
            long sizeBytes,
            String mimeType,
            String status,
            OffsetDateTime createdAt,
            boolean sharedWithCurrentUser,
            String permission) {}

    @GetMapping
    public ResponseEntity<?> listDocuments(
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String traceId = resolveCorrelationId(correlationId);

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Authentication required."));
        }

        Map<UUID, DocumentSummaryDto> merged = new LinkedHashMap<>();

        List<DocumentEntity> ownedDocs =
                documentRepository.findAllByOwnerUserIdOrderByCreatedAtDesc(session.userId());
        for (DocumentEntity doc : ownedDocs) {
            merged.put(doc.getId(), toSummaryDto(doc, false, "OWNER"));
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<DocumentShareEntity> activeShares =
                documentShareRepository.findActiveSharesForUser(session.userId(), now);

        if (!activeShares.isEmpty()) {
            List<DocumentEntity> allDocs = documentRepository.findAllByOrderByCreatedAtDesc();
            for (DocumentEntity doc : allDocs) {
                if (merged.containsKey(doc.getId())) {
                    continue;
                }
                if (!"AVAILABLE".equalsIgnoreCase(doc.getStatus())) {
                    continue;
                }
                String matchedPermission = findMatchingSharePermission(doc, activeShares);
                if (matchedPermission != null) {
                    merged.put(doc.getId(), toSummaryDto(doc, true, matchedPermission));
                }
            }
        }

        List<DocumentSummaryDto> result = merged.values().stream()
                .sorted(Comparator.comparing(DocumentSummaryDto::createdAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .body(result);
    }

    private String findMatchingSharePermission(DocumentEntity doc, List<DocumentShareEntity> shares) {
        String docPath = normalizePath(doc.getRelativePath());
        for (DocumentShareEntity share : shares) {
            String scope = share.getScopeType();
            if ("DOCUMENT".equals(scope) && doc.getId().equals(share.getDocumentId())) {
                return share.getPermission();
            }
            if ("PROJECT".equals(scope)
                    && doc.getProjectId() != null
                    && doc.getProjectId().equals(share.getProjectId())) {
                return share.getPermission();
            }
            if ("FOLDER".equals(scope)
                    && doc.getProjectId() != null
                    && doc.getProjectId().equals(share.getProjectId())
                    && StringUtils.hasText(share.getFolderPath())
                    && StringUtils.hasText(docPath)) {
                String folder = normalizePath(share.getFolderPath());
                if (docPath.equals(folder) || docPath.startsWith(folder + "/")) {
                    return share.getPermission();
                }
            }
        }
        return null;
    }

    private String normalizePath(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        return raw.trim().replace("\\", "/").replaceAll("^/+|/+$", "");
    }

    private DocumentSummaryDto toSummaryDto(
            DocumentEntity doc, boolean sharedWithCurrentUser, String permission) {
        DocumentVersionEntity latest = versionRepository
                .findTopByDocumentIdOrderByVersionNoDesc(doc.getId())
                .orElse(null);
        return new DocumentSummaryDto(
                doc.getId(),
                doc.getProjectId(),
                doc.getTitle(),
                doc.getOriginalFilename(),
                doc.getRelativePath(),
                doc.getClassification(),
                latest != null ? latest.getSizeBytes() : 0L,
                latest != null ? latest.getMimeType() : null,
                doc.getStatus(),
                doc.getCreatedAt(),
                sharedWithCurrentUser,
                permission);
    }

    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public ResponseEntity<?> uploadDocument(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String traceId = resolveCorrelationId(correlationId);

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Authentication required."));
        }

        List<String> actorRoles = rolesForUser(session.userId());

        if (file == null || file.isEmpty()) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "DOCUMENT_UPLOADED", "FAILED", "FILE", null, traceId,
                    "Uploaded file must not be empty");
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Uploaded file must not be empty"));
        }

        UUID tenantOrgId = resolveQuotaOrganizationId(session, null);
        long reservedBytes = estimateReservedBytes(file.getSize());
        ResponseEntity<?> quotaRejection = reserveQuotaOrReject(
                tenantOrgId, reservedBytes, session, actorRoles, request, traceId, file.getOriginalFilename(), null);
        if (quotaRejection != null) {
            return quotaRejection;
        }

        String rawName = file.getOriginalFilename();
        String cleanFilename = StringUtils.hasText(rawName)
                ? StringUtils.cleanPath(rawName)
                : "uploaded-file";
        String resolvedTitle = StringUtils.hasText(title) ? title.trim() : cleanFilename;

        UUID docId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        int versionNo = 1;
        String storageKey = docId + "/" + versionId;
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        String versionContextAad = buildVersionContextAad(docId, versionId, versionNo);
        byte[] aadBytes = versionContextAad.getBytes(StandardCharsets.UTF_8);
        byte[] baseIv = chunkedAesGcmService.generateBaseIv();
        int chunkSizeBytes = ChunkedAesGcmService.DEFAULT_CHUNK_SIZE_BYTES;

        byte[] dek = chunkedAesGcmService.generateDek();
        ChunkedAesGcmService.EncryptionResult encResult;
        KeyManagementService.WrappedDekResult wrapped;

        try {
            try (InputStream in = file.getInputStream();
                    OutputStream out = storageService.openOutputStream(storageKey)) {
                encResult = chunkedAesGcmService.encryptStream(
                        in, out, dek, baseIv, chunkSizeBytes, versionContextAad);
            }
            wrapped = keyManagementService.wrapDek(dek, aadBytes);
        } catch (IOException ex) {
            releaseReservedStorage(tenantOrgId, reservedBytes);
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "DOCUMENT_UPLOADED", "FAILED", "FILE", docId.toString(), traceId,
                    "Failed to encrypt and store file=" + cleanFilename);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Failed to encrypt and store uploaded file"));
        } finally {
            Arrays.fill(dek, (byte) 0);
        }

        reconcileReservedStorage(tenantOrgId, reservedBytes, encResult.ciphertextSizeBytes());

        boolean isExternalUploader = isExternalUser(session.userId());

        DocumentEntity doc = new DocumentEntity();
        doc.setId(docId);
        doc.setOwnerUserId(session.userId());
        doc.setOriginalFilename(cleanFilename);
        doc.setTitle(resolvedTitle);
        doc.setStatus(isExternalUploader ? "PENDING_APPROVAL" : "AVAILABLE");
        doc.setCurrentVersionId(versionId);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        documentRepository.save(doc);

        DocumentVersionEntity version = new DocumentVersionEntity();
        version.setId(versionId);
        version.setDocumentId(docId);
        version.setVersionNo(versionNo);
        version.setStorageKey(storageKey);
        version.setSizeBytes(encResult.plaintextSizeBytes());
        version.setMimeType(file.getContentType());
        version.setEncryptionAlg(ChunkedAesGcmService.ALGORITHM_ID);
        version.setWrappedDek(wrapped.wrappedDek());
        version.setKekKeyId(wrapped.kekKeyId());
        version.setDekWrapAlg(wrapped.wrapAlg());
        version.setDekWrapIv(wrapped.wrapIv());
        version.setBaseIv(baseIv);
        version.setChunkSizeBytes(chunkSizeBytes);
        version.setCiphertextSizeBytes(encResult.ciphertextSizeBytes());
        version.setPlaintextSha256(encResult.plaintextSha256());
        version.setAadContext(toAadJson(docId, versionId, versionNo));
        version.setEncryptionStatus("ACTIVE");
        version.setCreatedAt(now);
        versionRepository.save(version);

        if (isExternalUploader) {
            accessScopeService.createInboundUploadApproval(docId, session.userId(), doc.getClassification());
        }

        auditLogService.record(
                session.userId(), session.email(), actorRoles, request,
                "DOCUMENT_UPLOADED", "SUCCESS", "FILE", doc.getId().toString(), traceId,
                "fileName=" + cleanFilename + ", status=" + doc.getStatus()
                        + ", ciphertextBytes=" + version.getCiphertextSizeBytes());

        DocumentSummaryDto body = new DocumentSummaryDto(
                doc.getId(), doc.getProjectId(), doc.getTitle(), doc.getOriginalFilename(),
                doc.getRelativePath(), doc.getClassification(), version.getSizeBytes(),
                version.getMimeType(), doc.getStatus(), doc.getCreatedAt(), false, "OWNER");

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(CORRELATION_HEADER, traceId)
                .body(body);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<StreamingResponseBody> downloadDocument(
            @PathVariable UUID id,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String traceId = resolveCorrelationId(correlationId);

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .build();
        }

        List<String> actorRoles = rolesForUser(session.userId());

        DocumentEntity doc = documentRepository.findById(id).orElse(null);
        if (doc == null) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "FILE_DOWNLOADED", "FAILED", "FILE", id.toString(), traceId,
                    "Document not found");
            return ResponseEntity.notFound().header(CORRELATION_HEADER, traceId).build();
        }

        boolean isOwner = doc.getOwnerUserId() != null && doc.getOwnerUserId().equals(session.userId());
        boolean canAccess = accessScopeService.canAccessDocument(session.userId(), id);

        if (!canAccess) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "FILE_DOWNLOADED", "FAILED", "FILE", doc.getId().toString(), traceId,
                    "Forbidden download for fileName=" + doc.getOriginalFilename());
            return ResponseEntity.status(HttpStatus.FORBIDDEN).header(CORRELATION_HEADER, traceId).build();
        }

        if (!isOwner && !"AVAILABLE".equalsIgnoreCase(doc.getStatus())) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "FILE_DOWNLOADED", "FAILED", "FILE", doc.getId().toString(), traceId,
                    "Blocked download; status=" + doc.getStatus());
            return ResponseEntity.status(HttpStatus.FORBIDDEN).header(CORRELATION_HEADER, traceId).build();
        }

        DocumentVersionEntity version = versionRepository
                .findTopByDocumentIdOrderByVersionNoDesc(doc.getId())
                .orElse(null);
        if (version == null) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "FILE_DOWNLOADED", "FAILED", "FILE", doc.getId().toString(), traceId,
                    "No version found for fileName=" + doc.getOriginalFilename());
            return ResponseEntity.notFound().header(CORRELATION_HEADER, traceId).build();
        }

        auditLogService.record(
                session.userId(), session.email(), actorRoles, request,
                "FILE_DOWNLOADED", "SUCCESS", "FILE", doc.getId().toString(), traceId,
                "fileName=" + doc.getOriginalFilename() + ", versionNo=" + version.getVersionNo());

        String safeFilename = doc.getOriginalFilename().replace("\"", "_");
        MediaType mediaType = resolveSafeMediaType(version.getMimeType());

        if (version.getWrappedDek() == null) {
            StreamingResponseBody legacyBody = outputStream -> {
                Resource resource = storageService.loadAsResource(version.getStorageKey());
                try (InputStream in = resource.getInputStream()) {
                    in.transferTo(outputStream);
                    outputStream.flush();
                }
            };
            return ResponseEntity.ok()
                    .header(CORRELATION_HEADER, traceId)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFilename + "\"")
                    .contentType(mediaType)
                    .contentLength(version.getSizeBytes())
                    .body(legacyBody);
        }

        String versionContextAad = buildVersionContextAad(doc.getId(), version.getId(), version.getVersionNo());
        byte[] aadBytes = versionContextAad.getBytes(StandardCharsets.UTF_8);

        StreamingResponseBody streamBody = outputStream -> {
            byte[] dek = keyManagementService.unwrapDek(
                    version.getWrappedDek(), version.getKekKeyId(),
                    version.getDekWrapAlg(), version.getDekWrapIv(), aadBytes);
            try (InputStream cipherIn = storageService.loadAsResource(version.getStorageKey()).getInputStream()) {
                chunkedAesGcmService.decryptStream(
                        cipherIn, outputStream, dek, version.getBaseIv(), versionContextAad);
            } finally {
                Arrays.fill(dek, (byte) 0);
            }
        };

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFilename + "\"")
                .contentType(mediaType)
                .contentLength(version.getSizeBytes())
                .body(streamBody);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public ResponseEntity<?> uploadProjectDocument(
            @RequestParam("file") MultipartFile file,
            @RequestParam("projectId") UUID projectId,
            @RequestParam(value = "relativePath", required = false) String relativePath,
            @RequestParam(value = "classification", defaultValue = "GENERAL") String classification,
            @RequestParam(value = "requiredApprovals", required = false) Integer requiredApprovals,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String traceId = resolveCorrelationId(correlationId);

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Authentication required."));
        }

        List<String> actorRoles = rolesForUser(session.userId());

        if (file == null || file.isEmpty()) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "PROJECT_DOCUMENT_UPLOADED", "FAILED", "PROJECT", projectId.toString(), traceId,
                    "Uploaded file must not be empty");
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Uploaded file must not be empty."));
        }

        if (!accessScopeService.canAccessProject(session.userId(), projectId)) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "PROJECT_DOCUMENT_UPLOADED", "FAILED", "PROJECT", projectId.toString(), traceId,
                    "Project not found or access denied");
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Project not found or access denied."));
        }

        ProjectEntity project = projectRepository.findById(projectId).orElse(null);
        if (project == null) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "PROJECT_DOCUMENT_UPLOADED", "FAILED", "PROJECT", projectId.toString(), traceId,
                    "Project not found");
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Project not found."));
        }

        UUID tenantOrgId = resolveQuotaOrganizationId(session, project.getOrganizationId());
        long reservedBytes = estimateReservedBytes(file.getSize());
        ResponseEntity<?> quotaRejection = reserveQuotaOrReject(
                tenantOrgId, reservedBytes, session, actorRoles, request, traceId, file.getOriginalFilename(), projectId);
        if (quotaRejection != null) {
            return quotaRejection;
        }

        String normalizedClassification = "CONFIDENTIAL".equalsIgnoreCase(classification)
                ? "CONFIDENTIAL" : "GENERAL";
        int enforcedApprovals = "CONFIDENTIAL".equals(normalizedClassification) ? 2 : 1;
        if (requiredApprovals != null && requiredApprovals > enforcedApprovals) {
            enforcedApprovals = requiredApprovals;
        }

        String rawName = file.getOriginalFilename();
        String cleanFilename = StringUtils.hasText(rawName)
                ? StringUtils.cleanPath(rawName) : "uploaded-file";
        String normalizedRelativePath = StringUtils.hasText(relativePath)
                ? relativePath.trim().replace("\\", "/") : cleanFilename;

        UUID docId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        int versionNo = 1;
        String storageKey = docId + "/" + versionId;
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        String versionContextAad = buildVersionContextAad(docId, versionId, versionNo);
        byte[] aadBytes = versionContextAad.getBytes(StandardCharsets.UTF_8);
        byte[] baseIv = chunkedAesGcmService.generateBaseIv();
        int chunkSizeBytes = ChunkedAesGcmService.DEFAULT_CHUNK_SIZE_BYTES;

        byte[] dek = chunkedAesGcmService.generateDek();
        ChunkedAesGcmService.EncryptionResult encResult;
        KeyManagementService.WrappedDekResult wrapped;

        try {
            try (InputStream in = file.getInputStream();
                    OutputStream out = storageService.openOutputStream(storageKey)) {
                encResult = chunkedAesGcmService.encryptStream(
                        in, out, dek, baseIv, chunkSizeBytes, versionContextAad);
            }
            wrapped = keyManagementService.wrapDek(dek, aadBytes);
        } catch (IOException ex) {
            releaseReservedStorage(tenantOrgId, reservedBytes);
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "PROJECT_DOCUMENT_UPLOADED", "FAILED", "PROJECT", project.getId().toString(), traceId,
                    "Failed to encrypt and store file=" + cleanFilename);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Failed to encrypt and store uploaded file."));
        } finally {
            Arrays.fill(dek, (byte) 0);
        }

        reconcileReservedStorage(tenantOrgId, reservedBytes, encResult.ciphertextSizeBytes());

        boolean isExternalUploader = isExternalUser(session.userId());

        DocumentEntity doc = new DocumentEntity();
        doc.setId(docId);
        doc.setProjectId(project.getId());
        doc.setOwnerUserId(session.userId());
        doc.setOriginalFilename(cleanFilename);
        doc.setRelativePath(normalizedRelativePath);
        doc.setClassification(normalizedClassification);
        doc.setRequiredApprovals(enforcedApprovals);
        doc.setTitle(cleanFilename);
        doc.setStatus(isExternalUploader ? "PENDING_APPROVAL" : "AVAILABLE");
        doc.setCurrentVersionId(null);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        documentRepository.saveAndFlush(doc);

        DocumentVersionEntity version = new DocumentVersionEntity();
        version.setId(versionId);
        version.setDocumentId(docId);
        version.setVersionNo(versionNo);
        version.setStorageKey(storageKey);
        version.setSizeBytes(encResult.plaintextSizeBytes());
        version.setMimeType(file.getContentType());
        version.setEncryptionAlg(ChunkedAesGcmService.ALGORITHM_ID);
        version.setWrappedDek(wrapped.wrappedDek());
        version.setKekKeyId(wrapped.kekKeyId());
        version.setDekWrapAlg(wrapped.wrapAlg());
        version.setDekWrapIv(wrapped.wrapIv());
        version.setBaseIv(baseIv);
        version.setChunkSizeBytes(chunkSizeBytes);
        version.setCiphertextSizeBytes(encResult.ciphertextSizeBytes());
        version.setPlaintextSha256(encResult.plaintextSha256());
        version.setAadContext(toAadJson(docId, versionId, versionNo));
        version.setEncryptionStatus("ACTIVE");
        version.setCreatedAt(now);
        versionRepository.saveAndFlush(version);

        doc.setCurrentVersionId(versionId);
        doc.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        documentRepository.save(doc);

        if (isExternalUploader) {
            accessScopeService.createInboundUploadApproval(docId, session.userId(), normalizedClassification);
        }

        auditLogService.record(
                session.userId(), session.email(), actorRoles, request,
                "PROJECT_DOCUMENT_UPLOADED", "SUCCESS", "FILE", doc.getId().toString(), traceId,
                "projectId=" + project.getId() + ", fileName=" + cleanFilename
                        + ", classification=" + normalizedClassification + ", status=" + doc.getStatus());

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(CORRELATION_HEADER, traceId)
                .body(Map.of(
                        "id", doc.getId(), "projectId", doc.getProjectId(),
                        "projectName", project.getName(), "fileName", doc.getOriginalFilename(),
                        "relativePath", doc.getRelativePath(), "classification", doc.getClassification(),
                        "requiredApprovals", doc.getRequiredApprovals(), "status", doc.getStatus(),
                        "size", version.getSizeBytes(), "createdAt", doc.getCreatedAt()));
    }

    @DeleteMapping("/{id}")
    @Transactional
    public ResponseEntity<?> deleteDocument(
            @PathVariable UUID id,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        String traceId = resolveCorrelationId(correlationId);

        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Authentication required."));
        }

        List<String> actorRoles = rolesForUser(session.userId());

        DocumentEntity doc = documentRepository.findById(id).orElse(null);
        if (doc == null) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "FILE_DELETED", "FAILED", "FILE", id.toString(), traceId,
                    "Document not found");
            return ResponseEntity.notFound().header(CORRELATION_HEADER, traceId).build();
        }

        if (doc.getOwnerUserId() != null && !doc.getOwnerUserId().equals(session.userId())) {
            auditLogService.record(
                    session.userId(), session.email(), actorRoles, request,
                    "FILE_DELETED", "FAILED", "FILE", doc.getId().toString(), traceId,
                    "Forbidden delete for fileName=" + doc.getOriginalFilename());
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Only the document owner can delete this file."));
        }

        String deletedName = doc.getOriginalFilename();
        UUID deletedProjectId = doc.getProjectId();

        UUID projectOrgId = resolveDeleteTenantOrgId(deletedProjectId, null);
        UUID tenantOrgId = resolveQuotaOrganizationId(session, projectOrgId);

        // Edge cases when the sponsor changed.
        // UUID projectOrgId = resolveDeleteTenantOrgId(deletedProjectId, null);
        // UUID tenantOrgId = doc.getBillingOrganizationId() != null
        //         ? doc.getBillingOrganizationId()
        //         : resolveQuotaOrganizationId(session, projectOrgId);

        doc.setCurrentVersionId(null);
        documentRepository.saveAndFlush(doc);

        List<DocumentVersionEntity> versions = versionRepository.findAllByDocumentId(doc.getId());
        long releasedBytes = versions.stream()
                .mapToLong(v -> v.getCiphertextSizeBytes() > 0 ? v.getCiphertextSizeBytes() : v.getSizeBytes())
                .sum();

        versionRepository.deleteAll(versions);
        documentRepository.delete(doc);
        releaseReservedStorage(tenantOrgId, releasedBytes);

        auditLogService.record(
                session.userId(), session.email(), actorRoles, request,
                "FILE_DELETED", "SUCCESS", "FILE", id.toString(), traceId,
                "fileName=" + deletedName + ", projectId=" + deletedProjectId + ", releasedBytes=" + releasedBytes);

        return ResponseEntity.noContent().header(CORRELATION_HEADER, traceId).build();
    }

    private long estimateReservedBytes(long fileSize) {
        return Math.max(0L, fileSize) + GCM_OVERHEAD_BUFFER_BYTES;
    }

    private ResponseEntity<?> reserveQuotaOrReject(
            UUID orgId,
            long reservedBytes,
            SessionService.AuthenticatedSession session,
            List<String> actorRoles,
            HttpServletRequest request,
            String traceId,
            String filename,
            UUID projectId) {
        if (orgId == null) {
            return null;
        }
        int updated = organizationRepository.tryReserveStorage(orgId, reservedBytes);
        if (updated > 0) {
            return null;
        }

        OrganizationEntity org = organizationRepository.findById(orgId).orElse(null);
        Long quotaBytes = org != null ? org.getStorageQuotaBytes() : null;
        long usedBytes = org != null ? org.getStorageUsedBytes() : 0L;

        auditLogService.record(
                session.userId(), session.email(), actorRoles, request,
                "UPLOAD_QUOTA_EXCEEDED", "FAILED", "TENANT", orgId.toString(), traceId,
                "fileName=" + filename + ", projectId=" + projectId
                        + ", reservedBytes=" + reservedBytes
                        + ", usedBytes=" + usedBytes + ", quotaBytes=" + quotaBytes);

        return ResponseEntity.status(HttpStatus.CONFLICT)
                .header(CORRELATION_HEADER, traceId)
                .body(Map.of(
                        "message", "Upload blocked: unit storage quota exceeded.",
                        "organizationId", orgId,
                        "storageUsedBytes", usedBytes,
                        "storageQuotaBytes", quotaBytes));
    }

    private void reconcileReservedStorage(UUID orgId, long reservedBytes, long actualBytes) {
        if (orgId == null) {
            return;
        }
        long diff = actualBytes - reservedBytes;
        if (diff > 0) {
            organizationRepository.tryReserveStorage(orgId, diff);
        } else if (diff < 0) {
            organizationRepository.releaseStorage(orgId, -diff);
        }
    }

    private void releaseReservedStorage(UUID orgId, long bytes) {
        if (orgId != null && bytes > 0) {
            organizationRepository.releaseStorage(orgId, bytes);
        }
    }

    private UUID resolveDeleteTenantOrgId(UUID projectId, UUID fallbackOrgId) {
        if (projectId == null) {
            return fallbackOrgId;
        }
        return projectRepository.findById(projectId)
                .map(ProjectEntity::getOrganizationId)
                .orElse(fallbackOrgId);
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

    private boolean isExternalUser(UUID userId) {
        return userRoleRepository.userHasRole(userId, "CUSTOMER")
                || userRoleRepository.userHasRole(userId, "VENDOR");
    }

    private MediaType resolveSafeMediaType(String mimeType) {
        if (!StringUtils.hasText(mimeType)) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(mimeType.trim());
        } catch (InvalidMediaTypeException ex) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    private String buildVersionContextAad(UUID docId, UUID versionId, int versionNo) {
        return "doc:" + docId + "|ver:" + versionId + "|no:" + versionNo;
    }

    private String toAadJson(UUID docId, UUID versionId, int versionNo) {
        return "{\"documentId\":\"" + docId + "\",\"versionId\":\"" + versionId + "\",\"versionNo\":" + versionNo + "}";
    }

    private String resolveCorrelationId(String incoming) {
        return StringUtils.hasText(incoming) ? incoming.trim() : UUID.randomUUID().toString();
    }

    private SessionService.AuthenticatedSession resolveSession(
            HttpServletRequest request, String sessionCookie) {
        Object attr = request.getAttribute(SessionCookieFilter.SESSION_ATTR);
        if (attr instanceof SessionService.AuthenticatedSession session) {
            return session;
        }
        return sessionService.findValidSession(sessionCookie).orElse(null);
    }
}