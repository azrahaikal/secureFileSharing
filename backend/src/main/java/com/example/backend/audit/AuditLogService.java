package com.example.backend.audit;

import jakarta.persistence.criteria.Predicate;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
public class AuditLogService {

    public static final long MAX_EXPORT_DAYS = 90;
    public static final int MAX_EXPORT_ROWS = 10_000;

    private static final DateTimeFormatter DISPLAY_TS =
            DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm:ss 'UTC'", Locale.ENGLISH)
                    .withZone(ZoneOffset.UTC);

    private final AuditLogRepository auditLogRepository;

    public AuditLogService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @Transactional
    public void record(
            UUID actorId,
            String actorEmail,
            Collection<String> roles,
            HttpServletRequest request,
            String action,
            String status,
            String targetType,
            String targetId,
            String correlationId,
            String details) {
        AuditLogEntity entry = new AuditLogEntity();
        entry.setOccurredAt(OffsetDateTime.now(ZoneOffset.UTC));
        entry.setActorId(actorId);
        entry.setActorEmail(StringUtils.hasText(actorEmail) ? actorEmail.trim() : "system");
        entry.setRolesSnapshot(formatRoles(roles));
        entry.setSourceIp(extractClientIp(request));
        entry.setAction(action.trim().toUpperCase(Locale.ROOT));
        entry.setStatus(normalizeStatus(status));
        entry.setTargetType(targetType);
        entry.setTargetId(targetId);
        entry.setCorrelationId(correlationId);
        entry.setDetails(details);
        auditLogRepository.save(entry);
    }

    @Transactional(readOnly = true)
    public Page<AuditLogEntity> search(
            String user,
            String action,
            String status,
            OffsetDateTime from,
            OffsetDateTime to,
            int page,
            int size) {
        validateOptionalRange(from, to);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 200);
        Pageable pageable = PageRequest.of(
                safePage, safeSize, Sort.by(Sort.Direction.DESC, "occurredAt"));
        return auditLogRepository.findAll(buildSpecification(user, action, status, from, to), pageable);
    }

    @Transactional(readOnly = true)
    public List<String> listActions() {
        return auditLogRepository.findDistinctActions();
    }

    @Transactional(readOnly = true)
    public List<AuditLogEntity> queryForExport(
            String user,
            String action,
            String status,
            OffsetDateTime from,
            OffsetDateTime to) {
        validateRequiredExportRange(from, to);
        Pageable limit = PageRequest.of(
                0, MAX_EXPORT_ROWS, Sort.by(Sort.Direction.DESC, "occurredAt"));
        return auditLogRepository
                .findAll(buildSpecification(user, action, status, from, to), limit)
                .getContent();
    }

    public byte[] exportCsv(List<AuditLogEntity> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append('\uFEFF'); // UTF-8 BOM for Excel compatibility
        sb.append("Timestamp (UTC),User Email,Roles,IP Address,Action,Status,Target Type,Target ID,Correlation ID,Details\r\n");

        for (AuditLogEntity row : rows) {
            List<String> fields = List.of(
                    formatTimestamp(row.getOccurredAt()),
                    nullToEmpty(row.getActorEmail()),
                    nullToEmpty(row.getRolesSnapshot()),
                    nullToEmpty(row.getSourceIp()),
                    nullToEmpty(row.getAction()),
                    nullToEmpty(row.getStatus()),
                    nullToEmpty(row.getTargetType()),
                    nullToEmpty(row.getTargetId()),
                    nullToEmpty(row.getCorrelationId()),
                    nullToEmpty(row.getDetails()));
            sb.append(fields.stream().map(this::escapeCsvCell).reduce((a, b) -> a + "," + b).orElse(""));
            sb.append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public byte[] exportXlsx(List<AuditLogEntity> rows) {
        List<List<String>> matrix = new ArrayList<>();
        matrix.add(List.of(
                "Timestamp (UTC)", "User Email", "Roles", "IP Address",
                "Action", "Status", "Target Type", "Target ID", "Correlation ID", "Details"));

        for (AuditLogEntity row : rows) {
            matrix.add(List.of(
                    formatTimestamp(row.getOccurredAt()),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getActorEmail())),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getRolesSnapshot())),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getSourceIp())),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getAction())),
                    nullToEmpty(row.getStatus()),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getTargetType())),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getTargetId())),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getCorrelationId())),
                    sanitizeSpreadsheetCell(nullToEmpty(row.getDetails()))));
        }

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            writeZipEntry(zos, "[Content_Types].xml", contentTypesXml());
            writeZipEntry(zos, "_rels/.rels", rootRelsXml());
            writeZipEntry(zos, "xl/workbook.xml", workbookXml());
            writeZipEntry(zos, "xl/_rels/workbook.xml.rels", workbookRelsXml());
            writeZipEntry(zos, "xl/worksheets/sheet1.xml", worksheetXml(matrix));
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to generate XLSX export.", ex);
        }
        return baos.toByteArray();
    }

    public void validateRequiredExportRange(OffsetDateTime from, OffsetDateTime to) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("Both 'from' and 'to' timestamps are required for export.");
        }
        validateOptionalRange(from, to);
        long days = Duration.between(from, to).toDays();
        if (days > MAX_EXPORT_DAYS) {
            throw new IllegalArgumentException(
                    "Export time range cannot exceed " + MAX_EXPORT_DAYS + " days.");
        }
    }

    private void validateOptionalRange(OffsetDateTime from, OffsetDateTime to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("'from' timestamp must be before or equal to 'to'.");
        }
    }

    private Specification<AuditLogEntity> buildSpecification(
            String user,
            String action,
            String status,
            OffsetDateTime from,
            OffsetDateTime to) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (StringUtils.hasText(user)) {
                String pattern = "%" + user.trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.like(cb.lower(root.get("actorEmail")), pattern));
            }
            if (StringUtils.hasText(action) && !"ALL".equalsIgnoreCase(action.trim())) {
                predicates.add(cb.equal(
                        cb.upper(root.get("action")),
                        action.trim().toUpperCase(Locale.ROOT)));
            }
            if (StringUtils.hasText(status) && !"ALL".equalsIgnoreCase(status.trim())) {
                String normalized = normalizeStatus(status);
                predicates.add(cb.equal(root.get("status"), normalized));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("occurredAt"), from));
            }
            if (to != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("occurredAt"), to));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private String normalizeStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return "SUCCESS";
        }
        String upper = status.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("SUCCESS", "FAILED").contains(upper)) {
            throw new IllegalArgumentException("Invalid status filter: " + status);
        }
        return upper;
    }

    private String formatRoles(Collection<String> roles) {
        if (roles == null || roles.isEmpty()) {
            return "";
        }
        return roles.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .sorted()
                .reduce((a, b) -> a + ", " + b)
                .orElse("");
    }

    private String formatTimestamp(OffsetDateTime ts) {
        return ts == null ? "" : DISPLAY_TS.format(ts);
    }

    private String extractClientIp(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        for (String header : List.of("X-Forwarded-For", "X-Real-IP")) {
            String value = request.getHeader(header);
            if (StringUtils.hasText(value)) {
                return value.split(",")[0].trim();
            }
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "";
    }

    private String sanitizeSpreadsheetCell(String value) {
        if (!StringUtils.hasText(value)) {
            return "";
        }
        char first = value.charAt(0);
        if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
            return "'" + value;
        }
        return value;
    }

    private String escapeCsvCell(String raw) {
        String safe = sanitizeSpreadsheetCell(raw);
        String escaped = safe.replace("\"", "\"\"");
        return "\"" + escaped + "\"";
    }

    private void writeZipEntry(ZipOutputStream zos, String name, String xml) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(xml.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private String contentTypesXml() {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                </Types>
                """;
    }

    private String rootRelsXml() {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>
                """;
    }

    private String workbookXml() {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets>
                    <sheet name="Activity Logs" sheetId="1" r:id="rId1"/>
                  </sheets>
                </workbook>
                """;
    }

    private String workbookRelsXml() {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                </Relationships>
                """;
    }

    private String worksheetXml(List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>");
        for (int r = 0; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            sb.append("<row r=\"").append(r + 1).append("\">");
            for (int c = 0; c < row.size(); c++) {
                String ref = columnName(c) + (r + 1);
                String val = escapeXml(row.get(c));
                sb.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t>")
                        .append(val)
                        .append("</t></is></c>");
            }
            sb.append("</row>");
        }
        sb.append("</sheetData></worksheet>");
        return sb.toString();
    }

    private String columnName(int index) {
        StringBuilder col = new StringBuilder();
        int i = index;
        while (i >= 0) {
            col.insert(0, (char) ('A' + (i % 26)));
            i = (i / 26) - 1;
        }
        return col.toString();
    }

    private String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}