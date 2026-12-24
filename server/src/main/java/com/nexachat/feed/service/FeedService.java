package com.nexachat.feed.service;

import com.nexachat.activity.dto.ActivityModels;
import com.nexachat.activity.service.ActivityService;
import com.nexachat.common.util.ReactionEmoji;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.dto.AuthorProfileResponse;
import com.nexachat.feed.dto.AuthorResponse;
import com.nexachat.feed.dto.CommentPageResponse;
import com.nexachat.feed.dto.CommentResponse;
import com.nexachat.feed.dto.CreateCommentRequest;
import com.nexachat.feed.dto.CreatePostRequest;
import com.nexachat.feed.dto.EditCommentRequest;
import com.nexachat.feed.dto.EditPostRequest;
import com.nexachat.feed.dto.ImageResponse;
import com.nexachat.feed.dto.PostPageResponse;
import com.nexachat.feed.dto.PostResponse;
import com.nexachat.feed.dto.ReactionListResponse;
import com.nexachat.feed.dto.ReactionPeopleResponse;
import com.nexachat.feed.dto.ReactionSummary;
import com.nexachat.feed.dto.VideoResponse;
import com.nexachat.streak.service.StreakService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.feed.event.ContentSafetyEvent;
import com.nexachat.feed.support.FeedCursor;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FeedStore;
/**
 * Public-feed use cases: posts, flat comments and post reactions.
 *
 * <p><b>Visibility.</b> Every read and every mutation resolves the target
 * through the same predicate (not deleted, not hidden, author alive, no block
 * in either direction), so a post the caller may not see is reported as
 * {@code POST_NOT_FOUND} rather than as a forbidden action.
 *
 * <p><b>Idempotency.</b> Creates carry a client id and rely on the
 * {@code (author, client id)} unique constraint: a replay returns the stored
 * row with {@code created=false}, so an offline outbox retry can never
 * duplicate a post or a comment.
 *
 * <p><b>Rate limits.</b> Posts 3/min and 30/day, comments 10/min and 200/day,
 * reactions 60/min, all per user through {@link FeedRateLimits}; a denial is
 * {@code RATE_LIMITED} with {@code retryAfterSeconds}. A bucket is consumed
 * only after the request passed validation, so a rejected attempt does not
 * burn quota (an idempotent replay still counts).
 */
@Service
public class FeedService {

    private static final Logger log = LoggerFactory.getLogger(FeedService.class);

    public static final int MAX_BODY = 1000;
    public static final int MAX_COMMENT = 500;
    public static final int MAX_SEARCH_QUERY = 64;
    public static final int SEARCH_PER_MINUTE = 30;
    public static final int DEFAULT_PAGE = 20;
    public static final int MAX_PAGE = 50;
    public static final int DEFAULT_COMMENT_PAGE = 30;
    public static final int MAX_COMMENT_PAGE = 50;

    public static final int POSTS_PER_MINUTE = 3;
    public static final int POSTS_PER_DAY = 30;
    public static final int COMMENTS_PER_MINUTE = 10;
    public static final int COMMENTS_PER_DAY = 200;
    public static final int REACTIONS_PER_MINUTE = 60;
    public static final int EDITS_PER_MINUTE = 30;
    /** Feed images are served only through this path, never through {@code /files/**}. */
    public static final String IMAGE_PATH = "/api/v1/feed/images/";

    /**
     * Feed videos are served only through this path, never through {@code /files/**}.
     * Like images, the advertised URL uses the legacy alias: it is never behind the
     * web kill switch, so existing videos stay readable for every client in every
     * flag state. The canonical {@code /api/social/v1/videos} mapping still answers
     * the same bytes for the web client, which normalizes either alias.
     */
    public static final String VIDEO_PATH = "/api/v1/feed/videos/";

    /** Outcome of a create: the row plus whether this call stored it. */
    public record Result(PostResponse post, boolean created) {
    }

    /** Outcome of a comment create. */
    public record CommentResult(CommentResponse comment, boolean created) {
    }

    public static final int MAX_IMAGES_PER_POST = 10;

    private final FeedStore store;
    private final FeedRateLimits rateLimits;
    private final ObjectProvider<StreakService> streakService;
    private final ObjectProvider<ActivityService> activityService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public FeedService(FeedStore store,
                       FeedRateLimits rateLimits,
                       ObjectProvider<StreakService> streakService,
                       Clock clock) {
        this(store, rateLimits, streakService, null, null, clock);
    }

    public FeedService(FeedStore store,
                       FeedRateLimits rateLimits,
                       ObjectProvider<StreakService> streakService,
                       ObjectProvider<ActivityService> activityService,
                       Clock clock) {
        this(store, rateLimits, streakService, activityService, null, clock);
    }

    @Autowired
    public FeedService(FeedStore store,
                       FeedRateLimits rateLimits,
                       ObjectProvider<StreakService> streakService,
                       ObjectProvider<ActivityService> activityService,
                       ApplicationEventPublisher eventPublisher,
                       Clock clock) {
        this.store = store;
        this.rateLimits = rateLimits;
        this.streakService = streakService;
        this.activityService = activityService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    // ------------------------------------------------------------------- posts

    /** Newest-first keyset page of the public feed. */
    @Transactional(readOnly = true)
    public PostPageResponse list(UUID viewerId, Integer limit, String cursorToken) {
        return list(viewerId, limit, cursorToken, null, null);
    }

    /** Newest-first keyset page of the public feed, optionally filtered by author and query. */
    @Transactional(readOnly = true)
    public PostPageResponse list(UUID viewerId, Integer limit, String cursorToken,
                                 UUID authorId, String rawQuery) {
        return list(viewerId, limit, cursorToken, authorId, rawQuery, false);
    }

    /** Uses the same visibility and keyset rules for the short-video surface. */
    @Transactional(readOnly = true)
    public PostPageResponse list(UUID viewerId, Integer limit, String cursorToken,
                                 UUID authorId, String rawQuery, boolean shortVideosOnly) {
        return list(viewerId, limit, cursorToken, authorId, rawQuery, shortVideosOnly, false);
    }

    /** Optionally restricts posts or short videos to authors followed by the caller. */
    @Transactional(readOnly = true)
    public PostPageResponse list(UUID viewerId, Integer limit, String cursorToken,
                                 UUID authorId, String rawQuery,
                                 boolean shortVideosOnly, boolean followingOnly) {
        int pageSize = normalizeLimit(limit, DEFAULT_PAGE, MAX_PAGE);
        String query = normalizeSearchQuery(rawQuery);
        if (query != null) {
            consume("feed:search:minute:" + viewerId, SEARCH_PER_MINUTE, Duration.ofMinutes(1),
                    "Too many feed searches");
        }
        FeedCursor.Position cursor = cursorToken == null ? null : FeedCursor.decode(cursorToken);
        String likePattern = query == null ? null : "%" + escapeLike(query) + "%";
        List<FeedStore.PostRow> rows;
        if (shortVideosOnly) {
            rows = followingOnly
                    ? store.listShortVideos(viewerId, authorId, likePattern, cursor, pageSize + 1, true)
                    : store.listShortVideos(viewerId, authorId, likePattern, cursor, pageSize + 1);
        } else {
            rows = followingOnly
                    ? store.listPosts(viewerId, authorId, likePattern, cursor, pageSize + 1, true)
                    : store.listPosts(viewerId, authorId, likePattern, cursor, pageSize + 1);
        }
        boolean hasMore = rows.size() > pageSize;
        List<FeedStore.PostRow> page = hasMore ? rows.subList(0, pageSize) : rows;
        List<UUID> postIds = page.stream().map(FeedStore.PostRow::id).toList();
        Map<UUID, List<FeedStore.ReactionRow>> reactions = store.reactionsFor(postIds, viewerId);
        Map<UUID, List<FeedStore.PostImageRow>> extraImages = shortVideosOnly
                ? Map.of()
                : safeImagesFor(postIds);
        String nextCursor = hasMore && !page.isEmpty()
                ? FeedCursor.encode(new FeedCursor.Position(
                        page.get(page.size() - 1).createdAt(), page.get(page.size() - 1).id()))
                : null;
        return new PostPageResponse(
                page.stream().map(row -> toResponse(row, viewerId,
                        reactions.getOrDefault(row.id(), List.of()),
                        extraImages.getOrDefault(row.id(), List.of()))).toList(),
                nextCursor);
    }

    /** Public profile for a visible author; missing, deleted, or blocked yields 404. */
    @Transactional(readOnly = true)
    public AuthorProfileResponse getAuthorProfile(UUID viewerId, UUID authorId) {
        FeedStore.AuthorProfileRow row = store.findVisibleAuthorProfile(viewerId, authorId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        return new AuthorProfileResponse(row.userId(), row.displayName(),
                row.avatarUrl(), row.bio(), row.postCount(),
                row.followerCount(), row.followingCount(),
                row.following(), row.followedBy(), row.friendshipStatus(), row.coverUrl());
    }

    /** One visible post. */
    @Transactional(readOnly = true)
    public PostResponse get(UUID viewerId, UUID postId) {
        FeedStore.PostRow row = requireVisiblePost(viewerId, postId);
        return toResponse(row, viewerId, store.reactionsFor(postId, viewerId),
                safeImagesFor(List.of(postId)).getOrDefault(postId, List.of()));
    }

    /**
     * Creates a post, or returns the row an earlier attempt with the same
     * {@code clientPostId} stored. Supports both legacy single {@code imageId}
     * and multi-photo {@code imageIds} (up to {@value #MAX_IMAGES_PER_POST}).
     */
    @Transactional
    public Result create(UUID authorId, CreatePostRequest request) {
        String audience = request.audience() == null ? "EVERYONE" : request.audience();
        if (!java.util.Set.of("EVERYONE", "FRIENDS", "ONLY_ME").contains(audience)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid post audience");
        }
        String body = normalizeBody(request.body(), MAX_BODY, "body");
        boolean video = request.videoId() != null;
        List<UUID> resolvedImageIds = resolveImageIds(request);
        if (video && (!resolvedImageIds.isEmpty() || body == null)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A video post needs text and cannot also have an image");
        }
        UUID coverAssetId = video
                ? request.videoId()
                : (resolvedImageIds.isEmpty() ? null : resolvedImageIds.get(0));
        if (body == null && coverAssetId == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A post needs text or an image");
        }
        String alreadyAttachedError = video
                ? "videoId is already attached to a post"
                : "imageId is already attached to a post";
        List<UUID> assetsToValidate = video ? List.of(request.videoId()) : resolvedImageIds;
        if (!assetsToValidate.isEmpty()) {
            // One nondisclosing message per kind: missing rows, wrong owner,
            // and image/video type confusion must not reveal which one failed.
            String assetError = video ? "videoId is not an uploaded feed video"
                    : "imageId is not an uploaded feed image";
            boolean replayPossible = !store.existsDeadPostByClientId(authorId, request.clientPostId())
                    && store.findOwnPostByClientId(authorId, request.clientPostId()).isPresent();
            if (store.existsDeadPostByClientId(authorId, request.clientPostId())) {
                throw ApiException.of(ApiErrorCode.POST_NOT_FOUND, "Post not found");
            }
            List<UUID> lockOrder = assetsToValidate.size() <= 1
                    ? assetsToValidate
                    : assetsToValidate.stream().sorted(java.util.Comparator.comparing(UUID::toString)).toList();
            for (UUID assetId : lockOrder) {
                FeedStore.ImageRow image = store.findImageForUpdate(assetId)
                        .orElseThrow(() -> ApiException.of(ApiErrorCode.VALIDATION_FAILED, assetError));
                if (!image.ownerId().equals(authorId)) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, assetError);
                }
                // One slot holds either kind: the image slot never binds a video
                // and the video slot never binds a still image.
                boolean assetIsVideo = FeedImageService.VIDEO_MIME.equals(image.mimeType());
                if (assetIsVideo != video) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, assetError);
                }
                if (image.boundAt() != null && !replayPossible) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, alreadyAttachedError);
                }
            }
        } else if (store.existsDeadPostByClientId(authorId, request.clientPostId())) {
            throw ApiException.of(ApiErrorCode.POST_NOT_FOUND, "Post not found");
        }
        // Quota is consumed only once the request passed validation; a replay
        // of an already-stored clientPostId still counts.
        consume("feed:post:minute:" + authorId, POSTS_PER_MINUTE, Duration.ofMinutes(1),
                "Too many posts");
        consume("feed:post:day:" + authorId, POSTS_PER_DAY, Duration.ofDays(1),
                "Daily post limit reached");

        Instant now = clock.instant();
        UUID postId = UUID.randomUUID();
        int inserted = store.insertPost(postId, authorId, request.clientPostId(),
                body, coverAssetId, now, audience);
        if (inserted == 0) {
            FeedStore.PostRow existing = store.findOwnPostByClientId(authorId, request.clientPostId())
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.POST_NOT_FOUND,
                            "Post not found"));
            if (!audience.equals(existing.audience())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Post audience differs from original request");
            }
            return new Result(toResponse(existing, authorId,
                    store.reactionsFor(existing.id(), authorId),
                    safeImagesFor(List.of(existing.id())).getOrDefault(existing.id(), List.of())), false);
        }
        for (UUID assetId : assetsToValidate) {
            if (store.bindImage(assetId, authorId) == 0) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, alreadyAttachedError);
            }
        }
        if (resolvedImageIds.size() > 1) {
            store.insertPostImages(postId, resolvedImageIds);
        }
        FeedStore.PostRow created = store.findOwnPostByClientId(authorId, request.clientPostId())
                .orElseThrow(() -> ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                        "Post insert/read-back inconsistency"));
        recordSent(authorId, now);
        log.info("Feed post {} created by {}", created.id(), authorId);
        publishContentEvent(ContentSafetyEvent.SourceType.POST, created.id(), authorId, body);
        return new Result(toResponse(created, authorId, List.of(),
                resolvedImageIds.size() > 1
                        ? safeImagesFor(List.of(created.id())).getOrDefault(created.id(), List.of())
                        : List.of()), true);
    }

    private static List<UUID> resolveImageIds(CreatePostRequest request) {
        LinkedHashSet<UUID> ordered = new LinkedHashSet<>();
        if (request.imageIds() != null && !request.imageIds().isEmpty()) {
            for (UUID id : request.imageIds()) {
                if (id == null) {
                    throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "imageIds must not contain null");
                }
                ordered.add(id);
            }
            if (request.imageId() != null && !ordered.iterator().next().equals(request.imageId())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "imageId conflicts with imageIds");
            }
        } else if (request.imageId() != null) {
            ordered.add(request.imageId());
        }
        if (ordered.size() > MAX_IMAGES_PER_POST) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "At most " + MAX_IMAGES_PER_POST + " images allowed per post");
        }
        return List.copyOf(ordered);
    }

    /** Edits the caller's own visible post body and stamps {@code editedAt}. */
    @Transactional
    public PostResponse editPost(UUID editorId, UUID postId, EditPostRequest request) {
        String body = normalizeBody(request.body(), MAX_BODY, "body");
        if (body == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "body is required");
        }
        FeedStore.PostRow existing = requireVisiblePost(editorId, postId);
        if (!existing.authorId().equals(editorId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Not the author of this post");
        }
        consume("feed:edit:minute:" + editorId, EDITS_PER_MINUTE, Duration.ofMinutes(1),
                "Too many edits");
        Instant now = clock.instant();
        if (store.updatePostBody(postId, editorId, body, now) == 0) {
            throw ApiException.of(ApiErrorCode.POST_NOT_FOUND, "Post not found");
        }
        FeedStore.PostRow updated = requireVisiblePost(editorId, postId);
        log.info("Feed post {} edited by its author", postId);
        publishContentEvent(ContentSafetyEvent.SourceType.POST, postId, editorId, body);
        return toResponse(updated, editorId, store.reactionsFor(postId, editorId),
                safeImagesFor(List.of(postId)).getOrDefault(postId, List.of()));
    }

    /** Soft-deletes the caller's own post; a post they cannot see is a 404. */
    @Transactional
    public void deletePost(UUID authorId, UUID postId) {
        if (store.softDeletePost(postId, authorId, clock.instant()) == 1) {
            removePostActivity(postId);
            log.info("Feed post {} deleted by its author", postId);
            return;
        }
        store.findVisiblePostAuthor(authorId, postId)
                .filter(author -> !author.equals(authorId))
                .ifPresent(author -> {
                    throw ApiException.of(ApiErrorCode.FORBIDDEN, "Not the author of this post");
                });
        throw ApiException.of(ApiErrorCode.POST_NOT_FOUND, "Post not found");
    }

    // ---------------------------------------------------------------- comments

    /** Oldest-first keyset page of one post's comments. */
    @Transactional(readOnly = true)
    public CommentPageResponse comments(UUID viewerId, UUID postId, Integer limit,
                                        String cursorToken) {
        requireVisiblePost(viewerId, postId);
        int pageSize = normalizeLimit(limit, DEFAULT_COMMENT_PAGE, MAX_COMMENT_PAGE);
        FeedCursor.Position cursor = cursorToken == null ? null : FeedCursor.decode(cursorToken);
        List<FeedStore.CommentRow> rows = cursor == null
                ? store.listCommentsFirst(viewerId, postId, pageSize + 1)
                : store.listCommentsAfter(viewerId, postId, cursor, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        List<FeedStore.CommentRow> page = hasMore ? rows.subList(0, pageSize) : rows;
        String nextCursor = hasMore && !page.isEmpty()
                ? FeedCursor.encode(new FeedCursor.Position(
                        page.get(page.size() - 1).createdAt(), page.get(page.size() - 1).id()))
                : null;
        var reactions = store.commentReactions(page.stream().map(FeedStore.CommentRow::id).toList(), viewerId);
        return new CommentPageResponse(page.stream().map(row ->
                commentResponse(row, viewerId, reactions.getOrDefault(row.id(), List.of()))).toList(), nextCursor);
    }

    /** Adds a comment, or returns the row an earlier attempt stored. */
    @Transactional
    public CommentResult createComment(UUID authorId, UUID postId, CreateCommentRequest request) {
        FeedStore.PostRow postRow = requireVisiblePost(authorId, postId);
        String body = normalizeBody(request.body(), MAX_COMMENT, "body");
        if (body == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "body is required");
        }
        store.lockCommentParticipants(authorId, postRow.authorId());
        if (store.existsDeadOrCrossPostCommentByClientId(
                authorId, postId, request.clientCommentId())) {
            throw ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND, "Comment not found");
        }
        if (request.parentCommentId() != null) {
            var replay = store.findOwnCommentByClientId(authorId, postId, request.clientCommentId());
            if (replay.isPresent()) {
                // A live reply replay returns before parent validation but still counts.
                consumeCommentQuota(authorId);
                return new CommentResult(toResponse(replay.get(), authorId), false);
            }
            store.lockComment(authorId, request.parentCommentId()).filter(row -> row.postId().equals(postId))
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND));
        }
        // Quota is consumed only once the target and body passed validation.
        consumeCommentQuota(authorId);

        Instant now = clock.instant();
        int inserted = store.insertComment(UUID.randomUUID(), postId, authorId,
                request.clientCommentId(), body, now, request.parentCommentId());
        if (inserted == 0) {
            FeedStore.CommentRow existing = store.findOwnCommentByClientId(
                            authorId, postId, request.clientCommentId())
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND,
                            "Comment not found"));
            return new CommentResult(toResponse(existing, authorId), false);
        }
        store.incrementCommentCount(postId);
        recordSent(authorId, now);
        FeedStore.CommentRow created = store.findOwnCommentByClientId(
                        authorId, postId, request.clientCommentId())
                .orElseThrow(() -> ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                        "Comment insert/read-back inconsistency"));
        if (request.parentCommentId() != null && !request.parentCommentId().equals(created.parentId())) {
            throw ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND);
        }
        recordActivity(postRow.authorId(), authorId,
                ActivityModels.ActivityKind.POST_COMMENT, postId, created.id(), body);
        log.info("Feed comment {} created on post {} by {}", created.id(), postId, authorId);
        publishContentEvent(ContentSafetyEvent.SourceType.COMMENT, created.id(), authorId, body);
        return new CommentResult(toResponse(created, authorId), true);
    }

    /**
     * Edits the caller's own live comment body. Ownership stays actionable
     * after the parent post leaves the caller's audience; non-owners keep the
     * existing 403 (visible) / 404 (not visible) responses.
     */
    @Transactional
    public CommentResponse editComment(UUID editorId, UUID commentId, EditCommentRequest request) {
        String body = normalizeBody(request.body(), MAX_COMMENT, "body");
        if (body == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "body is required");
        }
        FeedStore.CommentRow existing = store.findVisibleComment(editorId, commentId)
                .or(() -> store.findOwnLiveComment(editorId, commentId))
                .orElseThrow(() -> ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND,
                        "Comment not found"));
        if (!existing.authorId().equals(editorId)) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Not the author of this comment");
        }
        consume("feed:edit:minute:" + editorId, EDITS_PER_MINUTE, Duration.ofMinutes(1),
                "Too many edits");
        Instant now = clock.instant();
        if (store.updateCommentBody(commentId, editorId, body, now) == 0) {
            throw ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND, "Comment not found");
        }
        Optional<FeedStore.CommentRow> visible = store.findVisibleComment(editorId, commentId);
        FeedStore.CommentRow updated = visible.or(() -> store.findOwnLiveComment(editorId, commentId))
                .orElseThrow(() -> ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND,
                        "Comment not found"));
        log.info("Feed comment {} edited by its author", commentId);
        publishContentEvent(ContentSafetyEvent.SourceType.COMMENT, commentId, editorId, body);
        if (visible.isPresent()) {
            return toResponse(updated, editorId);
        }
        // Editing one's own reply does not grant access to the thread or its reactions.
        return new CommentResponse(updated.id(), null,
                new AuthorResponse(updated.authorId(), updated.authorName(), updated.avatarUrl()),
                updated.body(), updated.createdAt(), updated.editedAt(), true, null, null, List.of());
    }

    /** Soft-deletes the caller's own live comment, even after the post leaves their audience. */
    @Transactional
    public void deleteComment(UUID authorId, UUID commentId) {
        UUID postId = store.findCommentPostId(commentId).orElse(null);
        if (store.softDeleteComment(commentId, authorId, clock.instant()) == 1) {
            if (postId != null) {
                store.decrementCommentCount(postId);
            }
            removeCommentActivity(commentId);
            log.info("Feed comment {} deleted by its author", commentId);
            return;
        }
        store.findVisibleCommentAuthor(authorId, commentId)
                .filter(author -> !author.equals(authorId))
                .ifPresent(author -> {
                    throw ApiException.of(ApiErrorCode.FORBIDDEN,
                            "Not the author of this comment");
                });
        throw ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND, "Comment not found");
    }

    // --------------------------------------------------------------- reactions

    @Transactional(readOnly = true)
    public ReactionPeopleResponse reactionPeople(UUID viewerId, UUID postId, String rawEmoji,
                                                Integer limit, UUID cursor) {
        requireVisiblePost(viewerId, postId);
        int size = normalizeLimit(limit, DEFAULT_PAGE, MAX_PAGE);
        List<AuthorResponse> rows = store.reactionPeople(viewerId, postId,
                ReactionEmoji.normalize(rawEmoji), cursor, size + 1);
        return rows.size() > size
                ? new ReactionPeopleResponse(rows.subList(0, size), rows.get(size - 1).id())
                : new ReactionPeopleResponse(rows, null);
    }

    /**
     * Sets or clears the caller's single reaction; returns the post's aggregate.
     *
     * <p>A user holds at most one emoji per post: {@code add} with a different
     * emoji replaces the previous reaction (and decrements its count), while a
     * repeat of the current emoji is an idempotent no-op. {@code remove} only
     * deletes the matching current emoji, so replays stay idempotent. Adding
     * requires a visible post; removing an existing own reaction also works
     * after the post leaves the caller's audience (and then returns no
     * aggregate so hidden post activity is not disclosed).
     */
    @Transactional
    public ReactionListResponse react(UUID userId, UUID postId, String rawEmoji, boolean add) {
        Optional<FeedStore.PostRow> visiblePost = store.findVisiblePost(userId, postId);
        if (add || visiblePost.isPresent()) {
            FeedStore.PostRow postRow = visiblePost.orElseThrow(() ->
                    ApiException.of(ApiErrorCode.POST_NOT_FOUND, "Post not found"));
            String emoji = ReactionEmoji.normalize(rawEmoji);
            consume("feed:reaction:minute:" + userId, REACTIONS_PER_MINUTE, Duration.ofMinutes(1),
                    "Too many reactions");
            if (add) {
                int changed = store.setReaction(postId, userId, emoji);
                if (changed == 1) {
                    recordActivity(postRow.authorId(), userId,
                            ActivityModels.ActivityKind.POST_REACTION, postId, null, emoji);
                }
            } else {
                int removed = store.removeReaction(postId, userId, emoji);
                if (removed > 0) {
                    ActivityService activity = activity();
                    if (activity != null) {
                        activity.removeReactionActivity(postRow.authorId(), userId, postId);
                    }
                }
                if (store.findVisiblePost(userId, postId).isEmpty()) {
                    return new ReactionListResponse(List.of());
                }
            }
            return new ReactionListResponse(store.reactionsFor(postId, userId).stream()
                    .map(row -> new ReactionSummary(row.emoji(), row.count(), row.mine()))
                    .toList());
        }
        // Retract an existing own reaction by ownership, not by current read visibility.
        if (!store.hasReaction(postId, userId)) {
            throw ApiException.of(ApiErrorCode.POST_NOT_FOUND, "Post not found");
        }
        String emoji = ReactionEmoji.normalize(rawEmoji);
        consume("feed:reaction:minute:" + userId, REACTIONS_PER_MINUTE, Duration.ofMinutes(1),
                "Too many reactions");
        if (store.removeReaction(postId, userId, emoji) > 0) {
            ActivityService activity = activity();
            if (activity != null) {
                store.findPostAuthorId(postId).ifPresent(authorId ->
                        activity.removeReactionActivity(authorId, userId, postId));
            }
        }
        return new ReactionListResponse(List.of());
    }

    // ---------------------------------------------------------------- helpers

    private FeedStore.PostRow requireVisiblePost(UUID viewerId, UUID postId) {
        return store.findVisiblePost(viewerId, postId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.POST_NOT_FOUND, "Post not found"));
    }

    /** Feed activity counts toward the app-wide check-in streak. */
    private void recordSent(UUID userId, Instant at) {
        StreakService streaks = streakService.getIfAvailable();
        if (streaks != null) {
            streaks.recordUserSent(userId, at);
        }
    }

    private void consume(String bucket, long capacity, Duration period, String message) {
        rateLimits.consume(bucket, capacity, period, message);
    }

    /** Charges both comment buckets; an idempotent replay counts toward them too. */
    private void consumeCommentQuota(UUID authorId) {
        consume("feed:comment:minute:" + authorId, COMMENTS_PER_MINUTE, Duration.ofMinutes(1),
                "Too many comments");
        consume("feed:comment:day:" + authorId, COMMENTS_PER_DAY, Duration.ofDays(1),
                "Daily comment limit reached");
    }

    private static int normalizeLimit(Integer limit, int fallback, int maximum) {
        if (limit == null) {
            return fallback;
        }
        return limit < 1 ? 1 : Math.min(limit, maximum);
    }

    private static String normalizeBody(String raw, int max, String field) {
        if (raw == null) {
            return null;
        }
        String body = raw.strip();
        if (body.isEmpty()) {
            return null;
        }
        if (body.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must not contain NUL bytes");
        }
        if (body.length() > max) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must be at most " + max + " characters");
        }
        return body;
    }

    private static String normalizeSearchQuery(String rawQuery) {
        if (rawQuery == null) {
            return null;
        }
        String trimmed = rawQuery.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must not contain NUL bytes");
        }
        if (trimmed.length() > MAX_SEARCH_QUERY) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must be at most " + MAX_SEARCH_QUERY + " characters");
        }
        return trimmed;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private void recordActivity(UUID recipientId, UUID actorId,
                                ActivityModels.ActivityKind kind, UUID targetId,
                                UUID secondaryId, String snippet) {
        ActivityService service = activity();
        if (service != null) {
            service.record(recipientId, actorId, kind, targetId, secondaryId, snippet);
        }
    }

    private ActivityService activity() {
        return activityService == null ? null : activityService.getIfAvailable();
    }

    private void removePostActivity(UUID postId) {
        ActivityService service = activity();
        if (service != null) {
            service.removePostActivity(postId);
        }
    }

    private void removeCommentActivity(UUID commentId) {
        ActivityService service = activity();
        if (service != null) {
            service.removeCommentActivity(commentId);
        }
    }

    private void publishContentEvent(ContentSafetyEvent.SourceType type, UUID sourceId,
                                     UUID authorId, String content) {
        if (eventPublisher != null && content != null && !content.isBlank()) {
            eventPublisher.publishEvent(new ContentSafetyEvent(type, sourceId, authorId, content));
        }
    }

    private Map<UUID, List<FeedStore.PostImageRow>> safeImagesFor(List<UUID> postIds) {
        if (postIds == null || postIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<FeedStore.PostImageRow>> result = store.imagesFor(postIds);
        return result == null ? Map.of() : result;
    }

    private static PostResponse toResponse(FeedStore.PostRow row, UUID viewerId,
                                           List<FeedStore.ReactionRow> reactions,
                                           List<FeedStore.PostImageRow> carouselRows) {
        boolean video = row.imageId() != null
                && FeedImageService.VIDEO_MIME.equals(row.imageMime());
        // A video occupies the same slot but is never sent as the legacy image:
        // older clients see only the required caption, newer ones the video.
        ImageResponse image = row.imageId() == null || video ? null
                : new ImageResponse(IMAGE_PATH + row.imageId(), row.imageWidth(),
                        row.imageHeight(), row.imageMime());
        VideoResponse videoDto = !video ? null
                : new VideoResponse(VIDEO_PATH + row.imageId(), FeedImageService.VIDEO_MIME, row.videoDurationMs());
        List<ImageResponse> images = null;
        if (!video && carouselRows != null && carouselRows.size() > 1) {
            List<ImageResponse> mapped = new ArrayList<>(carouselRows.size());
            for (FeedStore.PostImageRow img : carouselRows) {
                mapped.add(new ImageResponse(IMAGE_PATH + img.imageId(), img.width(), img.height(), img.imageMime()));
            }
            images = mapped;
        }
        List<ReactionSummary> summaries = new ArrayList<>(reactions.size());
        for (FeedStore.ReactionRow reaction : reactions) {
            summaries.add(new ReactionSummary(reaction.emoji(), reaction.count(), reaction.mine()));
        }
        return new PostResponse(row.id(),
                new AuthorResponse(row.authorId(), row.authorName(), row.avatarUrl()),
                row.body(), image, row.createdAt(), row.editedAt(), row.commentCount(), summaries,
                row.authorId().equals(viewerId), videoDto, images, row.audience());
    }

    @Transactional
    public ReactionListResponse reactToComment(UUID viewer, UUID id, String raw, boolean add) {
        String emoji = ReactionEmoji.normalize(raw);
        store.lockCommentParticipants(viewer, viewer);
        if (add) {
            store.lockComment(viewer, id).orElseThrow(() -> ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND));
            consume("feed:reaction:minute:" + viewer, REACTIONS_PER_MINUTE, Duration.ofMinutes(1),
                    "Too many reactions");
            store.reactToComment(id, viewer, emoji, true);
            var totals = store.commentReactions(List.of(id), viewer).getOrDefault(id, List.of());
            store.findVisibleComment(viewer, id).orElseThrow(() -> ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND));
            return new ReactionListResponse(totals);
        }
        // Removal keeps the user-before-comment lock order but locks the row by id alone,
        // then re-evaluates visibility and own-reaction ownership under READ COMMITTED.
        store.lockCommentRow(id).orElseThrow(() -> ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND));
        boolean visible = store.findVisibleComment(viewer, id).isPresent();
        if (!visible && !store.hasCommentReaction(id, viewer)) {
            throw ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND);
        }
        consume("feed:reaction:minute:" + viewer, REACTIONS_PER_MINUTE, Duration.ofMinutes(1),
                "Too many reactions");
        store.reactToComment(id, viewer, emoji, false);
        if (store.findVisibleComment(viewer, id).isEmpty()) {
            return new ReactionListResponse(List.of());
        }
        var totals = store.commentReactions(List.of(id), viewer).getOrDefault(id, List.of());
        return new ReactionListResponse(totals);
    }

    private CommentResponse toResponse(FeedStore.CommentRow row, UUID viewerId) {
        return commentResponse(row, viewerId,
                store.commentReactions(List.of(row.id()), viewerId).getOrDefault(row.id(), List.of()));
    }

    private static CommentResponse commentResponse(FeedStore.CommentRow row, UUID viewerId,
                                                   List<ReactionSummary> reactions) {
        return new CommentResponse(row.id(), row.postId(),
                new AuthorResponse(row.authorId(), row.authorName(), row.avatarUrl()),
                row.body(), row.createdAt(), row.editedAt(), row.authorId().equals(viewerId),
                row.parentId(), row.parentName(), reactions);
    }
}
