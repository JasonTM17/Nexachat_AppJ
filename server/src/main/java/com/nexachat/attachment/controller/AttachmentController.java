package com.nexachat.attachment.controller;

import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.common.util.MultipartRequests;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.dto.AttachmentResponse;
import jakarta.validation.Valid;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.support.MediaResponseHelper;
/**
 * Attachment REST endpoints (phase-09 multimedia, plan §10.2):
 *
 * <ul>
 *   <li>{@code POST /api/v1/attachments} — multipart upload (part
 *       {@code file} plus optional {@code width}, {@code height},
 *       {@code duration} form fields). Requires a Bearer token; the row is
 *       owned by the caller and stays unbound until a send claims it via
 *       {@code attachmentIds}. 201 on success; 413 {@code FILE_TOO_LARGE},
 *       415 {@code MIME_NOT_ALLOWED} on rejection.</li>
 *   <li>{@code GET /api/v1/attachments/{id}/content} — streams the bytes
 *       inline with the sniffed MIME as Content-Type and a sanitized
 *       {@code Content-Disposition} filename. Member-checked authZ (owner or
 *       member of the bound conversation; unbound → owner only):
 *       404 {@code ATTACHMENT_NOT_FOUND}, 403 {@code NOT_MEMBER}.</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/attachments")
public class AttachmentController {

    private final AttachmentService attachmentService;

    public AttachmentController(AttachmentService attachmentService) {
        this.attachmentService = attachmentService;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<AttachmentResponse> upload(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam("file") List<MultipartFile> files,
            @RequestParam(required = false) Integer width,
            @RequestParam(required = false) Integer height,
            @RequestParam(required = false) Integer duration,
            @RequestParam(required = false) String blurHash) {
        AttachmentResponse response = attachmentService.upload(
                requireUserId(principal), MultipartRequests.requireSingleFile(files),
                width, height, duration, blurHash);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/presign")
    public PresignUploadDto.PresignUploadResponse presign(
            @AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody PresignUploadDto.PresignAttachmentRequest request) {
        return attachmentService.presignUpload(requireUserId(principal), request);
    }

    @PostMapping("/{id}/finalize")
    public AttachmentResponse finalizeUpload(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") UUID uploadId,
            @Valid @RequestBody PresignUploadDto.FinalizeUploadRequest request) {
        return attachmentService.finalizeUpload(requireUserId(principal), uploadId, request);
    }

    @PostMapping("/{id}/copy")
    public ResponseEntity<AttachmentResponse> copy(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") UUID attachmentId) {
        AttachmentResponse response = attachmentService.copyForForward(
                attachmentId, requireUserId(principal));
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}/content")
    public ResponseEntity<?> content(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable("id") UUID attachmentId,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        UUID userId = requireUserId(principal);
        AttachmentService.LoadedAttachment meta = attachmentService.loadAttachmentMetadata(attachmentId, userId);
        if (ifNoneMatch != null && !ifNoneMatch.isBlank()) {
            MessageAttachment metaRow = meta.attachment();
            if (!meta.disappearing() && metaRow.getId() != null && metaRow.getCreatedAt() != null) {
                String etag = MediaResponseHelper.strongEtag(metaRow.getId(), metaRow.getCreatedAt());
                if (MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag)) {
                    return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                            .eTag(etag)
                            .cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS).cachePrivate().immutable())
                            .build();
                }
            }
        }
        AttachmentService.AttachmentContent content = attachmentService.openContent(meta);
        return MediaResponseHelper.respondSafely(content, c -> {
            MessageAttachment attachment = c.attachment();
            Resource resource = new InputStreamResource(c.content().content()) {
                @Override
                public long contentLength() {
                    return attachment.getSizeBytes();
                }

                @Override
                public String getFilename() {
                    return attachment.getOriginalName();
                }
            };
            ResponseEntity.BodyBuilder builder = ResponseEntity.ok()
                    .contentType(MediaType.parseMediaType(attachment.getMimeType()))
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                            .filename(AttachmentService.sanitizeOriginalName(
                                    attachment.getOriginalName()), StandardCharsets.UTF_8)
                            .build()
                            .toString());
            if (c.disappearing()) {
                builder.cacheControl(CacheControl.noStore().cachePrivate());
            } else {
                builder.cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS).cachePrivate().immutable());
                if (attachment.getId() != null && attachment.getCreatedAt() != null) {
                    builder.eTag(MediaResponseHelper.strongEtag(attachment.getId(), attachment.getCreatedAt()));
                }
            }
            return builder.contentLength(attachment.getSizeBytes()).body(resource);
        });
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
