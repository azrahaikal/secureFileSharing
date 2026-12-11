package com.example.backend.documents;

import com.example.backend.storage.LocalStorageService;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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

@RestController
@RequestMapping("/api/v1/documents")
public class DocumentTransferController {

    private static final String CORRELATION_HEADER = "X-Correlation-ID";

    private final DocumentRepository documentRepository;
    private final DocumentVersionRepository versionRepository;
    private final LocalStorageService storageService;

    public DocumentTransferController(
            DocumentRepository documentRepository,
            DocumentVersionRepository versionRepository,
            LocalStorageService storageService) {
        this.documentRepository = documentRepository;
        this.versionRepository = versionRepository;
        this.storageService = storageService;
    }

    public record DocumentSummaryDto(
            UUID id,
            String title,
            String originalFilename,
            long sizeBytes,
            String mimeType,
            String status,
            OffsetDateTime createdAt) {}

    @GetMapping
    public ResponseEntity<List<DocumentSummaryDto>> listDocuments(
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);
        List<DocumentEntity> docs = documentRepository.findAllByOrderByCreatedAtDesc();

        List<DocumentSummaryDto> result = docs.stream()
                .map(doc -> {
                    DocumentVersionEntity latest = versionRepository
                            .findTopByDocumentIdOrderByVersionNoDesc(doc.getId())
                            .orElse(null);
                    return new DocumentSummaryDto(
                            doc.getId(),
                            doc.getTitle(),
                            doc.getOriginalFilename(),
                            latest != null ? latest.getSizeBytes() : 0L,
                            latest != null ? latest.getMimeType() : null,
                            doc.getStatus(),
                            doc.getCreatedAt());
                })
                .collect(Collectors.toList());

        return ResponseEntity.ok()
                .header(CORRELATION_HEADER, traceId)
                .body(result);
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
        String storageKey = docId + "/" + versionId;
        OffsetDateTime now = OffsetDateTime.now();

        try {
            storageService.save(storageKey, file.getInputStream());
        } catch (IOException ex) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header(CORRELATION_HEADER, traceId)
                    .body(Map.of("message", "Failed to store uploaded file"));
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
        version.setVersionNo(1);
        version.setStorageKey(storageKey);
        version.setSizeBytes(file.getSize());
        version.setMimeType(file.getContentType());
        version.setCreatedAt(now);
        versionRepository.save(version);

        DocumentSummaryDto body = new DocumentSummaryDto(
                doc.getId(),
                doc.getTitle(),
                doc.getOriginalFilename(),
                version.getSizeBytes(),
                version.getMimeType(),
                doc.getStatus(),
                doc.getCreatedAt());

        return ResponseEntity.status(HttpStatus.CREATED)
                .header(CORRELATION_HEADER, traceId)
                .body(body);
    }

    @GetMapping("/{id}/download")
    public ResponseEntity<Resource> downloadDocument(
            @PathVariable UUID id,
            @RequestHeader(value = CORRELATION_HEADER, required = false) String correlationId) {
        String traceId = resolveCorrelationId(correlationId);

        DocumentEntity doc = documentRepository.findById(id).orElse(null);
        if (doc == null) {
            return ResponseEntity.notFound()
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

        try {
            Resource resource = storageService.loadAsResource(version.getStorageKey());
            String contentType = StringUtils.hasText(version.getMimeType())
                    ? version.getMimeType()
                    : MediaType.APPLICATION_OCTET_STREAM_VALUE;

            String safeFilename = doc.getOriginalFilename().replace("\"", "_");

            return ResponseEntity.ok()
                    .header(CORRELATION_HEADER, traceId)
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + safeFilename + "\"")
                    .contentType(MediaType.parseMediaType(contentType))
                    .contentLength(version.getSizeBytes())
                    .body(resource);
        } catch (IOException ex) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .header(CORRELATION_HEADER, traceId)
                    .build();
        }
    }

    private String resolveCorrelationId(String incoming) {
        return StringUtils.hasText(incoming) ? incoming.trim() : UUID.randomUUID().toString();
    }
}