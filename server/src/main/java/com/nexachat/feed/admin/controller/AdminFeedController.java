package com.nexachat.feed.admin.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.attachment.support.MediaResponseHelper;
import com.nexachat.attachment.support.SizedInputStreamResource;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.report.admin.dto.AdminReportPage;
import com.nexachat.report.admin.dto.ReportBulkResult;
import com.nexachat.report.admin.dto.ReportTimelineResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.UUID;
import com.nexachat.feed.admin.dto.AdminFeedReportResponse;
import com.nexachat.feed.admin.service.AdminFeedService;
/**
 * Staff moderation of the public feed ({@code /api/v1/admin/feed/**}). The
 * {@code ADMIN|MODERATOR} gate is applied by the security filter chain; every
 * action is audited through {@link AdminAuditService}.
 */
@RestController
@RequestMapping("/api/v1/admin/feed")
public class AdminFeedController {

    private final AdminFeedService service;
    private final AdminStepUpService stepUpService;
    private final ClientIpResolver clientIpResolver;
    private final StorageService storageService;

    public AdminFeedController(AdminFeedService service, AdminStepUpService stepUpService,
                               ClientIpResolver clientIpResolver,
                               StorageService storageService) {
        this.service = service;
        this.stepUpService = stepUpService;
        this.clientIpResolver = clientIpResolver;
        this.storageService = storageService;
    }

    public record ReasonRequest(@Size(max = 500) String reason) {
    }

    public record ResolveRequest(@NotBlank String status, @Size(max = 500) String reason,
                                 @PositiveOrZero Long expectedRevision, String expectedStatus) {
    }

    public record AssignmentRequest(@JsonProperty(required = true) UUID assigneeId,
                                    @NotNull @PositiveOrZero Long expectedRevision) {
    }

    public record NoteRequest(@NotBlank @Size(max = 2000) String body) {
    }

    public record BulkAssignRequest(@NotEmpty @Size(max = 50) List<@NotNull UUID> reportIds,
                                    UUID assigneeId, boolean release,
                                    @PositiveOrZero Long expectedRevision) {
    }

    public record BulkResolveRequest(@NotEmpty @Size(max = 50) List<@NotNull UUID> reportIds,
                                     @NotBlank String status, @Size(max = 500) String reason,
                                     @PositiveOrZero Long expectedRevision, String expectedStatus) {
    }

    @GetMapping("/reports")
    public ResponseEntity<AdminReportPage<AdminFeedReportResponse>> reports(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) AdminFeedService.ContentFilter content,
            @RequestParam(required = false) String assignee,
            @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(required = false) Integer slaHours,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        JwtPrincipal actor = AdminGuard.requireStaff();
        boolean unassigned = "UNASSIGNED".equals(assignee);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.reports(status, content, assigneeId(assignee, actor.userId()),
                        unassigned, overdue, slaHours, page, size));
    }

    @GetMapping("/assignees")
    public List<AdminFeedService.Assignee> assignees() {
        AdminGuard.requireStaff();
        return service.assignees();
    }

    @PatchMapping("/reports/{reportId}/assignment")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void assign(@PathVariable UUID reportId, @Valid @RequestBody AssignmentRequest body,
                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.assign(actor.userId(), AdminGuard.role(), reportId, body.assigneeId(),
                body.expectedRevision(), clientIp(request));
    }

    @PostMapping("/reports/{reportId}/note/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void hideNote(@PathVariable UUID reportId, @Valid @RequestBody ReasonRequest body,
                         HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.setNoteHidden(actor.userId(), AdminGuard.role(), reportId, true, body.reason(), clientIp(request));
    }

    @PostMapping("/reports/{reportId}/note/unhide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unhideNote(@PathVariable UUID reportId, @Valid @RequestBody ReasonRequest body,
                           HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.setNoteHidden(actor.userId(), AdminGuard.role(), reportId, false, body.reason(), clientIp(request));
    }

    @PostMapping("/posts/{postId}/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void hidePost(@PathVariable UUID postId,
                         @Valid @RequestBody ReasonRequest body,
                         HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.hidePost(actor.userId(), AdminGuard.role(), postId, body.reason(),
                clientIp(request));
    }

    @PostMapping("/posts/{postId}/unhide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unhidePost(@PathVariable UUID postId,
                           @Valid @RequestBody(required = false) ReasonRequest body,
                           HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.unhidePost(actor.userId(), AdminGuard.role(), postId,
                body == null ? null : body.reason(), clientIp(request));
    }

    @PostMapping("/comments/{commentId}/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void hideComment(@PathVariable UUID commentId,
                            @Valid @RequestBody ReasonRequest body,
                            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.hideComment(actor.userId(), AdminGuard.role(), commentId, body.reason(),
                clientIp(request));
    }

    @PostMapping("/comments/{commentId}/unhide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unhideComment(@PathVariable UUID commentId,
                              @Valid @RequestBody(required = false) ReasonRequest body,
                              HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.unhideComment(actor.userId(), AdminGuard.role(), commentId,
                body == null ? null : body.reason(), clientIp(request));
    }

    @PostMapping("/reports/{reportId}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resolveReport(@PathVariable UUID reportId,
                              @Valid @RequestBody ResolveRequest body,
                              HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        service.resolveReport(actor.userId(), AdminGuard.role(), reportId, body.status(),
                body.reason(), body.expectedRevision(), body.expectedStatus(), clientIp(request));
    }

    @GetMapping("/reports/{reportId}/timeline")
    public ResponseEntity<ReportTimelineResponse> timeline(@PathVariable UUID reportId) {
        AdminGuard.requireStaff();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(service.timeline(reportId));
    }

    @PostMapping("/reports/{reportId}/notes")
    public ResponseEntity<ReportTimelineResponse.Note> addNote(@PathVariable UUID reportId,
                                                               @Valid @RequestBody NoteRequest body,
                                                               HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        ReportTimelineResponse.Note note = service.addNote(actor.userId(), AdminGuard.role(),
                reportId, body.body(), clientIp(request));
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(note);
    }

    @PostMapping("/reports/bulk/assign")
    public ResponseEntity<ReportBulkResult> bulkAssign(@Valid @RequestBody BulkAssignRequest body,
                                                       HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        if (body.release() && body.assigneeId() != null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "release cannot be combined with assigneeId");
        }
        UUID targetAssignee = body.release()
                ? null
                : (body.assigneeId() == null ? actor.userId() : body.assigneeId());
        ReportBulkResult result = service.bulkAssign(actor.userId(), AdminGuard.role(),
                body.reportIds(), targetAssignee, body.expectedRevision(), clientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @PostMapping("/reports/bulk/resolve")
    public ResponseEntity<ReportBulkResult> bulkResolve(@Valid @RequestBody BulkResolveRequest body,
                                                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        ReportBulkResult result = service.bulkResolve(actor.userId(), AdminGuard.role(),
                body.reportIds(), body.status(), body.reason(), body.expectedRevision(),
                body.expectedStatus(), clientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    /**
     * Audited staff-only preview of the video attached to a reported post.
     * The video stream is opened lazily only after authorization and audit
     * commit inside the service; the storage key never leaves the server.
     */
    @PostMapping("/reports/{reportId}/video")
    public ResponseEntity<Resource> previewReportVideo(@PathVariable UUID reportId, HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireOperator();
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_CONTENT_REVEAL);
        String key = service.authorizeVideoPreview(actor.userId(), AdminGuard.role(), reportId, clientIp(request));
        StorageService.StreamHandle video = storageService.open(key);
        return MediaResponseHelper.respondSafely(video, handle -> {
            if (handle.sizeBytes() < 1 || handle.sizeBytes() > FeedImageService.MAX_VIDEO_BYTES) {
                throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
            }
            return ResponseEntity.ok().contentType(MediaType.parseMediaType(FeedImageService.VIDEO_MIME))
                    .header("X-Content-Type-Options", "nosniff")
                    .cacheControl(CacheControl.noStore().cachePrivate())
                    .contentLength(handle.sizeBytes())
                    .body(new SizedInputStreamResource(handle.content(), handle.sizeBytes()));
        });
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.rateLimitClientIp(request);
    }

    private static UUID assigneeId(String filter, UUID actorId) {
        if (filter == null || filter.isBlank() || "UNASSIGNED".equals(filter)) {
            return null;
        }
        if ("ME".equals(filter)) {
            return actorId;
        }
        try {
            UUID id = UUID.fromString(filter);
            if (id.toString().equalsIgnoreCase(filter)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Return the same validation envelope for malformed and non-canonical IDs.
        }
        throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown assignee filter");
    }
}
