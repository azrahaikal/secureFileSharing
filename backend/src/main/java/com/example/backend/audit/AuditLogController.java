package com.example.backend.audit;

import com.example.backend.accesscontrol.UserRoleRepository;
import com.example.backend.auth.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.example.backend.auth.SessionCookieFilter;

@RestController
@RequestMapping("/api/v1/audit-logs")
public class AuditLogController {

    private static final MediaType XLSX_MEDIA_TYPE = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final AuditLogService auditLogService;
    private final SessionService sessionService;
    private final UserRoleRepository userRoleRepository;

    public AuditLogController(
            AuditLogService auditLogService,
            SessionService sessionService,
            UserRoleRepository userRoleRepository) {
        this.auditLogService = auditLogService;
        this.sessionService = sessionService;
        this.userRoleRepository = userRoleRepository;
    }

    @GetMapping
    public ResponseEntity<?> listLogs(
            @RequestParam(required = false) String user,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        ResponseEntity<?> authError = authorizeAdmin(request, sessionCookie);
        if (authError != null) {
            return authError;
        }

        try {
            Page<AuditLogEntity> result = auditLogService.search(user, action, status, from, to, page, size);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("items", result.getContent());
            payload.put("page", result.getNumber());
            payload.put("size", result.getSize());
            payload.put("totalElements", result.getTotalElements());
            payload.put("totalPages", result.getTotalPages());
            payload.put("actions", auditLogService.listActions());
            return ResponseEntity.ok(payload);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
        }
    }

    @GetMapping("/export")
    public ResponseEntity<?> exportLogs(
            @RequestParam(defaultValue = "csv") String format,
            @RequestParam(required = false) String user,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie,
            HttpServletRequest request) {
        ResponseEntity<?> authError = authorizeAdmin(request, sessionCookie);
        if (authError != null) {
            return authError;
        }

        try {
            List<AuditLogEntity> rows = auditLogService.queryForExport(user, action, status, from, to);
            String normalizedFormat = format.trim().toLowerCase(Locale.ROOT);

            if ("xlsx".equals(normalizedFormat) || "excel".equals(normalizedFormat)) {
                byte[] bytes = auditLogService.exportXlsx(rows);
                return ResponseEntity.ok()
                        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"activity-logs.xlsx\"")
                        .contentType(XLSX_MEDIA_TYPE)
                        .body(bytes);
            }

            if (!"csv".equals(normalizedFormat)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("message", "Unsupported export format: " + format));
            }

            byte[] bytes = auditLogService.exportCsv(rows);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"activity-logs.csv\"")
                    .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
                    .body(bytes);
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
        }
    }

    private ResponseEntity<?> authorizeAdmin(HttpServletRequest request, String sessionCookie) {
        SessionService.AuthenticatedSession session = resolveSession(request, sessionCookie);
        if (session == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }
        if (!userRoleRepository.userHasRole(session.userId(), "INTERNAL_ADMIN")) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("message", "Only INTERNAL_ADMIN can view or export activity logs."));
        }
        return null;
    }

    private SessionService.AuthenticatedSession resolveSession(
            HttpServletRequest request, String sessionCookie) {
        Object attr = request.getAttribute(SessionCookieFilter.SESSION_ATTR);
        if (attr instanceof SessionService.AuthenticatedSession authenticated) {
            return authenticated;
        }
        return sessionService.findValidSession(sessionCookie).orElse(null);
    }
}