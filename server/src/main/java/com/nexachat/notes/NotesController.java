package com.nexachat.notes;

import com.nexachat.attachment.MediaResponseHelper;
import com.nexachat.attachment.SizedInputStreamResource;
import com.nexachat.attachment.UploadAdmission;
import com.nexachat.common.MultipartRequests;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.notes.NotesModels.CloseFriend;
import com.nexachat.notes.NotesModels.Feed;
import com.nexachat.notes.NotesModels.Note;
import com.nexachat.notes.NotesModels.Reply;
import com.nexachat.notes.NotesModels.ReplyRequest;
import com.nexachat.notes.NotesModels.SaveRequest;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping({"/api/v1/notes", "/api/social/v1/notes"})
public class NotesController {
    private final NotesService service;
    private final ObjectProvider<UploadAdmission> uploadAdmission;

    public NotesController(NotesService service, ObjectProvider<UploadAdmission> uploadAdmission) {
        this.service = service;
        this.uploadAdmission = uploadAdmission;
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
        UploadAdmission admission = uploadAdmission.getIfAvailable();
        try (UploadAdmission.Permit ignored = admission != null ? admission.acquire() : null) {
            return privateResponse(service.attachImage(user(principal), MultipartRequests.requireSingleFile(files)));
        }
    }

    @DeleteMapping("/me/image")
    public ResponseEntity<Note> clearImage(@AuthenticationPrincipal JwtPrincipal principal) {
        return privateResponse(service.clearImage(user(principal)));
    }

    @GetMapping("/{noteId}/image")
    public ResponseEntity<Resource> image(@AuthenticationPrincipal JwtPrincipal principal,
                                          @PathVariable UUID noteId) {
        NotesService.NoteImageContent content = service.openImage(user(principal), noteId);
        return MediaResponseHelper.respondSafely(content, c -> ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(c.mimeType()))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .cacheControl(CacheControl.noStore())
                .contentLength(c.stream().sizeBytes())
                .body(new SizedInputStreamResource(c.stream().content(), c.stream().sizeBytes())));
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
