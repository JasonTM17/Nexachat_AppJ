package com.nexachat.feed.controller;

import com.nexachat.attachment.support.ByteRanges;
import com.nexachat.attachment.support.MediaResponseHelper;
import com.nexachat.attachment.support.SizedInputStreamResource;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.common.util.MultipartRequests;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.dto.AuthorProfileResponse;
import com.nexachat.feed.dto.CommentPageResponse;
import com.nexachat.feed.dto.CommentResponse;
import com.nexachat.feed.dto.CreateCommentRequest;
import com.nexachat.feed.dto.CreatePostRequest;
import com.nexachat.feed.dto.EditCommentRequest;
import com.nexachat.feed.dto.EditPostRequest;
import com.nexachat.feed.dto.FeedImageResponse;
import com.nexachat.feed.dto.FeedVideoResponse;
import com.nexachat.feed.dto.FollowListResponse;
import com.nexachat.feed.dto.FollowStatusResponse;
import com.nexachat.feed.dto.PostPageResponse;
import com.nexachat.feed.dto.PostResponse;
import com.nexachat.feed.dto.ReactionListResponse;
import com.nexachat.feed.dto.ReactionPeopleResponse;
import com.nexachat.social.service.SocialSettingsService;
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
import org.springframework.web.bind.annotation.PatchMapping;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.feed.service.FeedImageVariantService;
import com.nexachat.feed.service.FeedService;
import com.nexachat.feed.service.FollowService;
import com.nexachat.feed.support.FeedStore;
/**
 * Public-feed REST surface ({@code /api/v1/feed/**} and the canonical
 * social alias {@code /api/social/v1/**}), caller-scoped:
 *
 * <ul>
 *   <li>{@code GET /posts?limit=&cursor=} — newest-first keyset page;</li>
 *   <li>{@code POST /posts} — 201 on create, 200 with the stored row on a
 *       {@code clientPostId} replay;</li>
 *   <li>{@code GET/DELETE /posts/{id}} — one visible post, own-post delete;</li>
 *   <li>{@code PUT/DELETE /posts/{id}/reactions/{emoji}} — idempotent, returns
 *       the post's aggregate;</li>
 *   <li>{@code GET/POST /posts/{id}/comments} — oldest-first page, create;</li>
 *   <li>{@code DELETE /comments/{id}} — own-comment delete;</li>
 *   <li>{@code POST /images} — one unbound upload; {@code GET /images/{id}}
 *       serves it back to a caller who may see the post it belongs to.</li>
 * </ul>
 */
@RestController
@RequestMapping({"/api/v1/feed", "/api/social/v1"})
public class FeedController {

    public enum MediaFilter { SHORT_VIDEO }

    private final FeedService feedService;
    private final FeedImageService imageService;
    private final SocialSettingsService socialSettings;
    private final FollowService followService;
    private final FeedImageVariantService variantService;

    public FeedController(FeedService feedService, FeedImageService imageService,
                          SocialSettingsService socialSettings) {
        this(feedService, imageService, socialSettings, null, null);
    }

    public FeedController(FeedService feedService, FeedImageService imageService,
                          SocialSettingsService socialSettings, FollowService followService) {
        this(feedService, imageService, socialSettings, followService, null);
    }

    @Autowired
    public FeedController(FeedService feedService, FeedImageService imageService,
                          SocialSettingsService socialSettings, FollowService followService,
                          FeedImageVariantService variantService) {
        this.feedService = feedService;
        this.imageService = imageService;
        this.socialSettings = socialSettings;
        this.followService = followService;
        this.variantService = variantService == null ? new FeedImageVariantService() : variantService;
    }

    @GetMapping("/posts")
    public PostPageResponse list(@AuthenticationPrincipal JwtPrincipal principal,
                                 @RequestParam(name = "limit", required = false) Integer limit,
                                 @RequestParam(name = "cursor", required = false) String cursor,
                                 @RequestParam(name = "authorId", required = false) UUID authorId,
                                 @RequestParam(name = "q", required = false) String q,
                                 @RequestParam(name = "media", required = false) MediaFilter media,
                                 @RequestParam(name = "following", required = false) Boolean following) {
        return feedService.list(requireUserId(principal), limit, cursor, authorId, q,
                media == MediaFilter.SHORT_VIDEO, Boolean.TRUE.equals(following));
    }

    @GetMapping("/authors/{authorId}")
    public AuthorProfileResponse authorProfile(@AuthenticationPrincipal JwtPrincipal principal,
                                               @PathVariable UUID authorId) {
        return feedService.getAuthorProfile(requireUserId(principal), authorId);
    }

    @PutMapping("/authors/{authorId}/follow")
    public FollowStatusResponse followAuthor(@AuthenticationPrincipal JwtPrincipal principal,
                                             @PathVariable UUID authorId) {
        return requireFollowService().follow(requireUserId(principal), authorId);
    }

    @DeleteMapping("/authors/{authorId}/follow")
    public FollowStatusResponse unfollowAuthor(@AuthenticationPrincipal JwtPrincipal principal,
                                               @PathVariable UUID authorId) {
        return requireFollowService().unfollow(requireUserId(principal), authorId);
    }

    @GetMapping("/authors/{authorId}/followers")
    public FollowListResponse authorFollowers(@AuthenticationPrincipal JwtPrincipal principal,
                                              @PathVariable UUID authorId,
                                              @RequestParam(name = "limit", required = false) Integer limit,
                                              @RequestParam(name = "cursor", required = false) String cursor) {
        return requireFollowService().followers(requireUserId(principal), authorId, limit, cursor);
    }

    @GetMapping("/authors/{authorId}/following")
    public FollowListResponse authorFollowing(@AuthenticationPrincipal JwtPrincipal principal,
                                              @PathVariable UUID authorId,
                                              @RequestParam(name = "limit", required = false) Integer limit,
                                              @RequestParam(name = "cursor", required = false) String cursor) {
        return requireFollowService().following(requireUserId(principal), authorId, limit, cursor);
    }

    private FollowService requireFollowService() {
        if (followService == null) {
            throw new IllegalStateException("FollowService is not configured");
        }
        return followService;
    }

    // Enable only after every reader enforces V80. This also guards mixed-version rollouts.
    @org.springframework.beans.factory.annotation.Value("${nexachat.feed.restricted-writes-enabled:false}")
    private boolean restrictedWritesEnabled;

    // Older servers may ignore unknown JSON properties. Use a distinct route so that
    // a private submission to an older API can never create a public post.
    @PostMapping("/posts/restricted")
    public ResponseEntity<PostResponse> createRestricted(@AuthenticationPrincipal JwtPrincipal principal,
                                                        @Valid @RequestBody CreatePostRequest request) {
        if (!"FRIENDS".equals(request.audience()) && !"ONLY_ME".equals(request.audience())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Restricted audience required");
        }
        if (!restrictedWritesEnabled) {
            throw ApiException.of(ApiErrorCode.SOCIAL_FEATURE_DISABLED, "Restricted posting unavailable");
        }
        return publish(principal, request);
    }

    @PostMapping("/posts")
    public ResponseEntity<PostResponse> create(@AuthenticationPrincipal JwtPrincipal principal,
                                               @Valid @RequestBody CreatePostRequest request) {
        if (request.audience() != null && !"EVERYONE".equals(request.audience())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Use the restricted posting route");
        }
        return publish(principal, request);
    }

    private ResponseEntity<PostResponse> publish(JwtPrincipal principal, CreatePostRequest request) {
        if (request.videoId() != null) {
            requireVideoUploadsEnabled();
        }
        FeedService.Result result = feedService.create(requireUserId(principal), request);
        return ResponseEntity
                .status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(result.post());
    }

    @GetMapping("/posts/{postId}")
    public PostResponse get(@AuthenticationPrincipal JwtPrincipal principal,
                            @PathVariable UUID postId) {
        return feedService.get(requireUserId(principal), postId);
    }

    @PatchMapping("/posts/{postId}")
    public PostResponse editPost(@AuthenticationPrincipal JwtPrincipal principal,
                                 @PathVariable UUID postId,
                                 @Valid @RequestBody EditPostRequest request) {
        return feedService.editPost(requireUserId(principal), postId, request);
    }

    @DeleteMapping("/posts/{postId}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID postId) {
        feedService.deletePost(requireUserId(principal), postId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/posts/{postId}/reactions/{emoji}")
    public ReactionPeopleResponse reactionPeople(@AuthenticationPrincipal JwtPrincipal principal,
                                                 @PathVariable UUID postId,
                                                 @PathVariable String emoji,
                                                 @RequestParam(required = false) Integer limit,
                                                 @RequestParam(required = false) UUID cursor) {
        return feedService.reactionPeople(requireUserId(principal), postId, emoji, limit, cursor);
    }

    @PutMapping("/posts/{postId}/reactions/{emoji}")
    public ReactionListResponse addReaction(@AuthenticationPrincipal JwtPrincipal principal,
                                            @PathVariable UUID postId,
                                            @PathVariable String emoji) {
        return feedService.react(requireUserId(principal), postId, emoji, true);
    }

    @DeleteMapping("/posts/{postId}/reactions/{emoji}")
    public ReactionListResponse removeReaction(@AuthenticationPrincipal JwtPrincipal principal,
                                               @PathVariable UUID postId,
                                               @PathVariable String emoji) {
        return feedService.react(requireUserId(principal), postId, emoji, false);
    }

    @GetMapping("/posts/{postId}/comments")
    public CommentPageResponse comments(@AuthenticationPrincipal JwtPrincipal principal,
                                        @PathVariable UUID postId,
                                        @RequestParam(name = "limit", required = false) Integer limit,
                                        @RequestParam(name = "cursor", required = false) String cursor) {
        return feedService.comments(requireUserId(principal), postId, limit, cursor);
    }

    @PostMapping("/posts/{postId}/comments")
    public ResponseEntity<CommentResponse> createComment(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID postId,
            @Valid @RequestBody CreateCommentRequest request) {
        FeedService.CommentResult result =
                feedService.createComment(requireUserId(principal), postId, request);
        return ResponseEntity
                .status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(result.comment());
    }

    @PutMapping("/comments/{commentId}/reactions/{emoji}")
    public ReactionListResponse reactToComment(@AuthenticationPrincipal JwtPrincipal principal,
                                                @PathVariable UUID commentId, @PathVariable String emoji) {
        return feedService.reactToComment(requireUserId(principal), commentId, emoji, true);
    }

    @DeleteMapping("/comments/{commentId}/reactions/{emoji}")
    public ReactionListResponse removeCommentReaction(@AuthenticationPrincipal JwtPrincipal principal,
                                                       @PathVariable UUID commentId, @PathVariable String emoji) {
        return feedService.reactToComment(requireUserId(principal), commentId, emoji, false);
    }

    @PatchMapping("/comments/{commentId}")
    public CommentResponse editComment(@AuthenticationPrincipal JwtPrincipal principal,
                                       @PathVariable UUID commentId,
                                       @Valid @RequestBody EditCommentRequest request) {
        return feedService.editComment(requireUserId(principal), commentId, request);
    }

    @DeleteMapping("/comments/{commentId}")
    public ResponseEntity<Void> deleteComment(@AuthenticationPrincipal JwtPrincipal principal,
                                              @PathVariable UUID commentId) {
        feedService.deleteComment(requireUserId(principal), commentId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/images")
    public ResponseEntity<FeedImageResponse> uploadImage(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam("file") List<MultipartFile> files,
            @RequestParam(name = "width", required = false) Integer width,
            @RequestParam(name = "height", required = false) Integer height) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(imageService.upload(requireUserId(principal),
                        MultipartRequests.requireSingleFile(files), width, height));
    }

    @GetMapping("/images/{imageId}")
    public ResponseEntity<Resource> image(@AuthenticationPrincipal JwtPrincipal principal,
                                          @PathVariable UUID imageId,
                                          @RequestParam(name = "w", required = false) String widthParam,
                                          @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        UUID viewerId = requireUserId(principal);
        Integer width = FeedImageVariantService.parseWidth(widthParam);
        FeedStore.ImageRow metadata = imageService.loadImageMetadata(viewerId, imageId);
        if (width != null && FeedImageVariantService.supportsVariant(metadata, width)) {
            ResponseEntity<Resource> variant = variantResponse(metadata, width, ifNoneMatch);
            if (variant != null) {
                return variant;
            }
        }
        return originalImageResponse(metadata, ifNoneMatch);
    }

    public ResponseEntity<Resource> image(JwtPrincipal principal, UUID imageId, String ifNoneMatch) {
        return image(principal, imageId, null, ifNoneMatch);
    }

    private ResponseEntity<Resource> variantResponse(FeedStore.ImageRow metadata, int width,
                                                     String ifNoneMatch) {
        String etag = FeedImageVariantService.variantEtag(metadata.id(), width);
        // Explicit validators may short-circuit before rendering; a wildcard
        // `*` must only match a variant that was actually rendered or cached.
        if (MediaResponseHelper.ifNoneMatchExactMatches(ifNoneMatch, etag)) {
            return mediaNotModified(etag, metadata);
        }
        Optional<byte[]> variant = variantService.getOrRender(metadata.id(), width,
                () -> renderVariant(metadata, width));
        if (variant.isEmpty()) {
            return null;
        }
        if (MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag)) {
            return mediaNotModified(etag, metadata);
        }
        byte[] bytes = variant.get();
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .eTag(etag)
                .cacheControl(mediaCacheControl(metadata))
                .contentLength(bytes.length)
                .body(new SizedInputStreamResource(new ByteArrayInputStream(bytes), bytes.length));
    }

    private Optional<byte[]> renderVariant(FeedStore.ImageRow metadata, int width) {
        byte[] original;
        try (FeedImageService.ImageContent content = imageService.openAuthorized(metadata)) {
            original = readBoundedBytes(content.content().content());
            if (original == null) {
                return Optional.empty();
            }
        } catch (IOException failure) {
            return Optional.empty();
        }
        return variantService.encodeVariant(original, metadata.mimeType(), width);
    }

    private static byte[] readBoundedBytes(InputStream input) throws IOException {
        if (input == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > StorageService.MAX_FILE_SIZE_BYTES) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private ResponseEntity<Resource> originalImageResponse(FeedStore.ImageRow metadata, String ifNoneMatch) {
        String etag = MediaResponseHelper.strongEtag(metadata.id(), null);
        if (MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag)) {
            return mediaNotModified(etag, metadata);
        }
        FeedImageService.ImageContent content = imageService.openAuthorized(metadata);
        return MediaResponseHelper.respondSafely(content, c -> ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(c.image().mimeType()))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .eTag(etag)
                .cacheControl(mediaCacheControl(metadata))
                .contentLength(c.content().sizeBytes())
                .body(new SizedInputStreamResource(
                        c.content().content(), c.content().sizeBytes())));
    }

    @PostMapping("/videos")
    public ResponseEntity<FeedVideoResponse> uploadVideo(
            @AuthenticationPrincipal JwtPrincipal principal,
            @RequestParam("file") List<MultipartFile> files) {
        requireVideoUploadsEnabled();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(imageService.uploadVideo(requireUserId(principal),
                        MultipartRequests.requireSingleFile(files)));
    }

    @PostMapping("/media/presign")
    public PresignUploadDto.PresignUploadResponse presignMedia(
            @AuthenticationPrincipal JwtPrincipal principal,
            @Valid @RequestBody PresignUploadDto.PresignFeedMediaRequest request) {
        return imageService.presignMedia(
                requireUserId(principal), request, socialSettings.isVideoUploadsEnabled());
    }

    @PostMapping("/media/{mediaId}/finalize")
    public PresignUploadDto.FeedMediaFinalizeResponse finalizeMedia(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID mediaId,
            @Valid @RequestBody PresignUploadDto.FinalizeUploadRequest request) {
        return imageService.finalizePresignedMedia(
                requireUserId(principal), mediaId, request, socialSettings.isVideoUploadsEnabled());
    }

    @GetMapping("/videos/{videoId}")
    public ResponseEntity<Resource> video(
            @AuthenticationPrincipal JwtPrincipal principal,
            @PathVariable UUID videoId,
            @RequestHeader(name = HttpHeaders.RANGE, required = false) String rangeHeader,
            @RequestHeader(value = HttpHeaders.IF_NONE_MATCH, required = false) String ifNoneMatch) {
        UUID viewerId = requireUserId(principal);
        FeedStore.ImageRow metadata = imageService.loadVideoMetadata(viewerId, videoId);
        String etag = MediaResponseHelper.strongEtag(metadata.id(), null);
        if (rangeHeader != null && !rangeHeader.isBlank()) {
            FeedImageService.VideoRangeContent slice =
                    imageService.openAuthorizedVideoRange(metadata, rangeHeader);
            return MediaResponseHelper.respondSafely(slice, s -> ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
                    .contentType(MediaType.parseMediaType(s.image().mimeType()))
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.ACCEPT_RANGES, ByteRanges.BYTES_UNIT)
                    .header(HttpHeaders.CONTENT_RANGE,
                            "bytes " + s.start() + "-" + s.end() + "/" + s.totalSize())
                    .eTag(etag)
                    .cacheControl(mediaCacheControl(metadata))
                    .contentLength(s.count())
                    .body(new SizedInputStreamResource(s.content().content(), s.count())));
        }
        if (MediaResponseHelper.ifNoneMatchMatches(ifNoneMatch, etag)) {
            return mediaNotModified(etag, metadata);
        }
        FeedImageService.ImageContent content = imageService.openAuthorized(metadata);
        return MediaResponseHelper.respondSafely(content, c -> ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(c.image().mimeType()))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.ACCEPT_RANGES, ByteRanges.BYTES_UNIT)
                .eTag(etag)
                .cacheControl(mediaCacheControl(metadata))
                .contentLength(c.content().sizeBytes())
                .body(new SizedInputStreamResource(
                        c.content().content(), c.content().sizeBytes())));
    }

    /** Audience-based cache policy: public feed media is immutable for 7 days, restricted stays no-store. */
    private static CacheControl mediaCacheControl(FeedStore.ImageRow metadata) {
        if (!"EVERYONE".equals(metadata.audience())) return CacheControl.noStore().cachePrivate();
        return CacheControl.maxAge(Duration.ofDays(7)).cachePrivate().immutable();
    }

    private static ResponseEntity<Resource> mediaNotModified(String etag, FeedStore.ImageRow metadata) {
        return ResponseEntity.status(HttpStatus.NOT_MODIFIED)
                .eTag(etag)
                .cacheControl(mediaCacheControl(metadata))
                .body(null);
    }

    /**
     * New video uploads and new video binds are the two mutation entry points
     * the runtime switch gates. Both aliases route through this controller, so
     * one check covers each; existing videos stay readable regardless.
     */
    private void requireVideoUploadsEnabled() {
        if (!socialSettings.isVideoUploadsEnabled()) {
            throw ApiException.of(ApiErrorCode.SOCIAL_FEATURE_DISABLED,
                    "Video uploads are currently disabled");
        }
    }

    private static UUID requireUserId(JwtPrincipal principal) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return principal.userId();
    }
}
