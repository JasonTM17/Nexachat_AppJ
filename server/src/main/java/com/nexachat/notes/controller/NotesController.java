package com.nexachat.notes.controller;

import com.nexachat.attachment.support.MediaResponseHelper;
import com.nexachat.attachment.support.SizedInputStreamResource;
import com.nexachat.common.util.MultipartRequests;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.notes.dto.NotesModels.CloseFriend;
import com.nexachat.notes.dto.NotesModels.Feed;
import com.nexachat.notes.dto.NotesModels.Note;
import com.nexachat.notes.dto.NotesModels.Reply;
import com.nexachat.notes.dto.NotesModels.ReplyRequest;
import com.nexachat.notes.dto.NotesModels.SaveRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.notes.service.NotesImageVariantService;
import com.nexachat.notes.service.NotesService;
@RestController
@RequestMapping({"/api/v1/notes", "/api/social/v1/notes"})
public class NotesController {
    private final NotesService service;
    private final NotesImageVariantService variantService;

    public NotesController(NotesService service) {
        this(service, new NotesImageVariantService());
    }

    @Autowired
    public NotesController(NotesService service, NotesImageVariantService variantService) {
        this.service = service;
        this.variantService = variantService == null ? new NotesImageVariantService() : variantService;
    }

    @GetMapping
    public ResponseEntity<Feed> list(@AuthenticationPrincipal JwtPrincipal principal) {
        return privateResponse(service.list(user(principal)));
    }

    @PutMapping("/me")
    public ResponseEntity<Note> save(@AuthenticationPrincipal JwtPrincipal principal,
                                     @Valid @RequestBody SaveRequest request) {
        return privateResponse(service.save(user(principal), request));
    }

    @DeleteMapping("/{noteId}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID noteId) {
        service.delete(user(principal), noteId);
        return noContent();
    }

    @GetMapping("/close-friends")
    public ResponseEntity<List<CloseFriend>> closeFriends(@AuthenticationPrincipal JwtPrincipal principal) {
        return privateResponse(service.closeFriends(user(principal)));
    }

    @PutMapping("/close-friends/{userId}")
    public ResponseEntity<Void> select(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID userId) {
        service.selectCloseFriend(user(principal), userId);
        return noContent();
    }

    @DeleteMapping("/close-friends/{userId}")
    public ResponseEntity<Void> deselect(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID userId) {
        service.deselectCloseFriend(user(principal), userId);
        return noContent();
    }

    @PostMapping("/{noteId}/reply")
    public ResponseEntity<Reply> reply(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID noteId,
                                       @Valid @RequestBody ReplyRequest request) {
        return privateResponse(service.reply(user(principal), noteId, request));
    }

    @PostMapping("/me/image")
    public ResponseEntity<Note> attachImage(@AuthenticationPrincipal JwtPrincipal principal,
                                            @RequestParam("file") List<MultipartFile> files) {
        // NotesService acquires the single UploadAdmission permit around the
        // bounded read and storage write, the same service-level pattern as
        // every other upload path.
        return privateResponse(service.attachImage(user(principal), MultipartRequests.requireSingleFile(files)));
    }

    @DeleteMapping("/me/image")
    public ResponseEntity<Note> clearImage(@AuthenticationPrincipal JwtPrincipal principal) {
        return privateResponse(service.clearImage(user(principal)));
    }

    @GetMapping("/{noteId}/image")
    public ResponseEntity<Resource> image(@AuthenticationPrincipal JwtPrincipal principal,
                                          @PathVariable UUID noteId,
                                          @RequestParam(name = "w", required = false) String widthParam,
                                          @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        UUID viewer = user(principal);
        Integer width = NotesImageVariantService.parseWidth(widthParam);
        if (width == null) {
            return fullSizeResponse(service.openImage(viewer, noteId));
        }
        // Visibility is resolved on every request, before any validator check,
        // cache lookup, storage read or render.
        NotesService.NoteImageReference reference = service.resolveImage(viewer, noteId);
        ResponseEntity<Resource> variant = variantResponse(reference, width, ifNoneMatch);
        if (variant != null) {
            return variant;
        }
        return fullSizeResponse(service.openImage(reference));
    }

    /**
     * Resized JPEG response for a visible note image. An explicit matching
     * variant validator (weak or strong) is answered 304 before storage is
     * opened; a wildcard {@code *} is only honored after the variant was
     * actually rendered or found in cache, so a non-renderable source (WebP,
     * corrupt, unsupported, narrow or failed render) falls through to the
     * existing full-size stream instead of receiving a fabricated variant
     * ETag.
     */
    private ResponseEntity<Resource> variantResponse(NotesService.NoteImageReference reference, int width,
                                                     String ifNoneMatch) {
        if (!NotesImageVariantService.supportsVariantKey(reference.storageKey())) {
            return null;
        }
        String etag = NotesImageVariantService.variantEtag(reference.storageKey(), width);
        if (MediaResponseHelper.ifNoneMatchExactMatches(ifNoneMatch, etag)) {
            return notModified(etag);
        }
        Optional<byte[]> variant = variantService.getOrRender(reference.storageKey(), width,
                () -> service.readImageBytes(reference, NotesService.MAX_NOTE_IMAGE_BYTES)
                        .flatMap(original -> variantService.encodeVariant(
                                original, reference.mimeType(), width)));
        if (variant.isEmpty()) {
            return null;
        }
        if (MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag)) {
            return notModified(etag);
        }
        byte[] bytes = variant.get();
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .eTag(etag)
                .cacheControl(CacheControl.noStore())
                .contentLength(bytes.length)
                .body(new SizedInputStreamResource(new ByteArrayInputStream(bytes), bytes.length));
    }

    private static ResponseEntity<Resource> fullSizeResponse(NotesService.NoteImageContent content) {
        return MediaResponseHelper.respondSafely(content, c -> ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(c.mimeType()))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .cacheControl(CacheControl.noStore())
                .contentLength(c.stream().sizeBytes())
                .body(new SizedInputStreamResource(c.stream().content(), c.stream().sizeBytes())));
    }

    /**
     * {@code 304 Not Modified} for a matching variant validator: the ETag and
     * the unchanged no-store privacy policy are repeated and no body is sent.
     */
    private static ResponseEntity<Resource> notModified(String etag) {
        return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                .eTag(etag)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .build();
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }

    private static ResponseEntity<Void> noContent() {
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    private static UUID user(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
