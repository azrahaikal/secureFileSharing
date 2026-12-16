package com.example.backend.documents;
import com.example.backend.storage.ChunkedAesGcmService;
import com.example.backend.storage.KeyManagementService;
import com.example.backend.storage.LocalStorageService;
import com.example.backend.auth.SessionCookieFilter;
import com.example.backend.auth.SessionService;
import com.example.backend.projects.ProjectEntity;
import com.example.backend.projects.ProjectRepository;
import com.example.backend.storage.LocalStorageService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.web.bind.annotation.DeleteMapping;

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentTransferController {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";

    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository versionRepository;
    private final LocalStorageService storageService;
    private final KeyManagementService keyManagementService;
    private final ChunkedAesGcmService chunkedAesGcmService;
    private final ProjectRepository projectRepository;
    private final SessionService sessionService;

    public DocumentTransferController(
            DocumentRepository documentRepository,
            DocumentVersionRepository versionRepository,
            LocalStorageService storageService,
            KeyManagementService keyManagementService,
            ChunkedAesGcmService chunkedAesGcmService,
            ProjectRepository projectRepository,
            SessionService sessionService) {
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.storageService = storageService;
        this.keyManagementService = keyManagementService;
        this.chunkedAesGcmService = chunkedAesGcmService;
        this.projectRepository = projectRepository;
        this.sessionService = sessionService;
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

        // 1. Documents owned by the currently authenticated user
        List<DocumentEntity> ownedDocs =
                documentRepository.findAllByOwnerUserIdOrderByCreatedAtDesc(session.userId());

        List<DocumentSummaryDto> result = ownedDocs.stream()
                .map(doc -> toSummaryDto(doc, false, "OWNER"))
                .collect(Collectors.toList());

        // NOTE: Once DocumentShareRepository is injected, also append active, approved,
        // non-expired shares where targetUserId == session.userId() (or targetOrgId == session.organizationId())
        // with sharedWithCurrentUser = true and the granted permission (e.g., "VIEW_DOWNLOAD").

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .body(result);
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
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);

        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Uploaded file must not be empty"));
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
        OffsetDateTime now = OffsetDateTime.now();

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
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Failed to encrypt and store uploaded file"));
        } finally {
            Arrays.fill(dek, (byte) 0);
        }

        DocumentEntity doc = new DocumentEntity();
        doc.setId(docId);
        doc.setOriginalFilename(cleanFilename);
        doc.setTitle(resolvedTitle);
        doc.setStatus("AVAILABLE");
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

        DocumentSummaryDto body = new DocumentSummaryDto(
                doc.getId(),
                doc.getProjectId(),
                doc.getTitle(),
                doc.getOriginalFilename(),
                doc.getRelativePath(),
                doc.getClassification(),
                version.getSizeBytes(),
                version.getMimeType(),
                doc.getStatus(),
                doc.getCreatedAt(),
                false,
                "OWNER");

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

        DocumentEntity doc = documentRepository.findById(id).orElse(null);
        if (doc == null) {
            return ResponseEntity.notFound()
                    .header(CORRELATION_HEADER, traceId)
                    .build();
        }

        boolean isOwner = doc.getOwnerUserId() != null
                && doc.getOwnerUserId().equals(session.userId());
        boolean hasActiveShare = false; // Replace with DocumentShareRepository check once sharing is wired

        if (!isOwner && !hasActiveShare) {
            // Deny-by-default: return 404 or 403 without leaking cross-user/tenant existence
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .build();
        }

        DocumentVersionEntity version = versionRepository
                .findTopByDocumentIdOrderByVersionNoDesc(doc.getId())
                .orElse(null);
        if (version == null) {
            return ResponseEntity.notFound()
                    .header(CORRELATION_HEADER, traceId)
                    .build();
        }

        String safeFilename = doc.getOriginalFilename().replace("\"", "_");
        MediaType mediaType = resolveSafeMediaType(version.getMimeType());

        // Backward-compatible path for any legacy V3 unencrypted rows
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
                    .header(
                            HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"" + safeFilename + "\"")
                    .contentType(mediaType)
                    .contentLength(version.getSizeBytes())
                    .body(legacyBody);
        }

        String versionContextAad = buildVersionContextAad(
                doc.getId(), version.getId(), version.getVersionNo());
        byte[] aadBytes = versionContextAad.getBytes(StandardCharsets.UTF_8);

        StreamingResponseBody streamBody = outputStream -> {
            byte[] dek = keyManagementService.unwrapDek(
                    version.getWrappedDek(),
                    version.getKekKeyId(),
                    version.getDekWrapAlg(),
                    version.getDekWrapIv(),
                    aadBytes);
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

        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest()
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Uploaded file must not be empty."));
        }

        ProjectEntity project = projectRepository
                .findByIdAndOrganizationId(projectId, session.organizationId())
                .orElse(null);
        if (project == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Project not found in your organization."));
        }

        String normalizedClassification = "CONFIDENTIAL".equalsIgnoreCase(classification)
                ? "CONFIDENTIAL"
                : "GENERAL";
        int enforcedApprovals = "CONFIDENTIAL".equals(normalizedClassification) ? 2 : 1;
        if (requiredApprovals != null && requiredApprovals > enforcedApprovals) {
            enforcedApprovals = requiredApprovals;
        }

        String rawName = file.getOriginalFilename();
        String cleanFilename = StringUtils.hasText(rawName)
                ? StringUtils.cleanPath(rawName)
                : "uploaded-file";
        String normalizedRelativePath = StringUtils.hasText(relativePath)
                ? relativePath.trim().replace("\\", "/")
                : cleanFilename;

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
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Failed to encrypt and store uploaded file."));
        } finally {
            Arrays.fill(dek, (byte) 0);
        }

        DocumentEntity doc = new DocumentEntity();
        doc.setId(docId);
        doc.setProjectId(project.getId());
        doc.setOwnerUserId(session.userId());
        doc.setOriginalFilename(cleanFilename);
        doc.setRelativePath(normalizedRelativePath);
        doc.setClassification(normalizedClassification);
        doc.setRequiredApprovals(enforcedApprovals);
        doc.setTitle(cleanFilename);
        doc.setStatus("AVAILABLE");
        doc.setCurrentVersionId(null); // Set after document_versions row is inserted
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

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(CORRELATION_HEADER, traceId)
                .body(Map.of(
                        "id", doc.getId(),
                        "projectId", doc.getProjectId(),
                        "projectName", project.getName(),
                        "fileName", doc.getOriginalFilename(),
                        "relativePath", doc.getRelativePath(),
                        "classification", doc.getClassification(),
                        "requiredApprovals", doc.getRequiredApprovals(),
                        "status", doc.getStatus(),
                        "size", version.getSizeBytes(),
                        "createdAt", doc.getCreatedAt()));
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

        DocumentEntity doc = documentRepository.findById(id).orElse(null);
        if (doc == null) {
            return ResponseEntity.notFound()
                    .header(CORRELATION_HEADER, traceId)
                    .build();
        }

        if (doc.getOwnerUserId() != null && !doc.getOwnerUserId().equals(session.userId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Only the document owner can delete this file."));
        }

        // Clear current_version_id first so FK fk_documents_current_version allows deleting versions
        doc.setCurrentVersionId(null);
        documentRepository.saveAndFlush(doc);

        List<DocumentVersionEntity> versions = versionRepository.findAllByDocumentId(doc.getId());
        versionRepository.deleteAll(versions);
        documentRepository.delete(doc);

        return ResponseEntity.noContent()
                .header(CORRELATION_HEADER, traceId)
                .build();
    }

}