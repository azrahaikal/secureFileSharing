package com.example.backend.projects;

import com.example.backend.accesscontrol.AccessScopeService;
import com.example.backend.auth.SessionService;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

    private final ProjectRepository projectRepository;
    private final SessionService sessionService;
    private final AccessScopeService accessScopeService;

    public ProjectController(
            ProjectRepository projectRepository,
            SessionService sessionService,
            AccessScopeService accessScopeService) {
        this.projectRepository = projectRepository;
        this.sessionService = sessionService;
        this.accessScopeService = accessScopeService;
    }

    public record CreateProjectRequest(String name) {}

    public record ProjectResponse(
            UUID id,
            String name,
            String status,
            UUID organizationId,
            UUID createdBy,
            OffsetDateTime createdAt) {

        static ProjectResponse fromEntity(ProjectEntity entity) {
            return new ProjectResponse(
                    entity.getId(),
                    entity.getName(),
                    entity.getStatus(),
                    entity.getOrganizationId(),
                    entity.getCreatedBy(),
                    entity.getCreatedAt());
        }
    }

    @GetMapping
    public ResponseEntity<?> listProjects(
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {
        Optional<SessionService.AuthenticatedSession> sessionOpt =
                sessionService.findValidSession(sessionCookie);
        if (sessionOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }

        SessionService.AuthenticatedSession session = sessionOpt.get();
        List<UUID> accessibleIds = accessScopeService.listAccessibleProjectIds(session.userId());

        List<ProjectResponse> projects = projectRepository.findAllById(accessibleIds).stream()
                .sorted(Comparator.comparing(ProjectEntity::getCreatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(ProjectResponse::fromEntity)
                .toList();

        return ResponseEntity.ok(projects);
    }

    @GetMapping("/{projectId}")
    public ResponseEntity<?> getProject(
            @PathVariable UUID projectId,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {
        Optional<SessionService.AuthenticatedSession> sessionOpt =
                sessionService.findValidSession(sessionCookie);
        if (sessionOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }

        SessionService.AuthenticatedSession session = sessionOpt.get();
        if (!accessScopeService.canAccessProject(session.userId(), projectId)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Project not found or access denied."));
        }

        return projectRepository.findById(projectId)
                .<ResponseEntity<?>>map(entity -> ResponseEntity.ok(ProjectResponse.fromEntity(entity)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("message", "Project not found.")));
    }

    @PostMapping
    public ResponseEntity<?> createProject(
            @RequestBody CreateProjectRequest body,
            @CookieValue(name = SessionService.SESSION_COOKIE_NAME, required = false) String sessionCookie) {
        Optional<SessionService.AuthenticatedSession> sessionOpt =
                sessionService.findValidSession(sessionCookie);
        if (sessionOpt.isEmpty()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Authentication required."));
        }

        String name = body != null && body.name() != null ? body.name().trim() : "";
        if (name.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Project name is required."));
        }
        if (name.length() > 255) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "Project name must be 255 characters or fewer."));
        }

        SessionService.AuthenticatedSession session = sessionOpt.get();
        if (projectRepository.existsByOrganizationIdAndNameIgnoreCase(session.organizationId(), name)) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("message", "A project with this name already exists in your organization."));
        }

        ProjectEntity entity = new ProjectEntity();
        entity.setId(UUID.randomUUID());
        entity.setOrganizationId(session.organizationId());
        entity.setName(name);
        entity.setStatus("ACTIVE");
        entity.setCreatedBy(session.userId());
        entity.setCreatedAt(OffsetDateTime.now(ZoneOffset.UTC));

        ProjectEntity saved = projectRepository.save(entity);
        return ResponseEntity.status(HttpStatus.CREATED).body(ProjectResponse.fromEntity(saved));
    }
}