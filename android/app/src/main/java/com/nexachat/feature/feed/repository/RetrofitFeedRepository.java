package com.nexachat.feature.feed.repository;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.config.HardeningFlags;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.media.VideoCompressor;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.client.PresignDirectUploader;
import com.nexachat.core.network.client.ProgressRequestBody;
import com.nexachat.core.network.dto.FeedMediaFinalizeDto;
import com.nexachat.core.network.dto.FinalizeUploadRequest;
import com.nexachat.core.network.dto.PresignUploadRequest;
import com.nexachat.core.network.dto.PresignUploadResponse;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.feature.feed.dto.FeedAuthorDto;
import com.nexachat.feature.feed.dto.FeedCommentDto;
import com.nexachat.feature.feed.dto.FeedImageRefDto;
import com.nexachat.feature.feed.dto.FeedPostDto;
import com.nexachat.feature.feed.dto.FeedPostPageDto;
import com.nexachat.feature.feed.dto.FeedReactionDto;
import com.nexachat.feature.feed.dto.FeedReactionsDto;
import com.nexachat.feature.feed.dto.FeedVideoRefDto;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Call;
import com.nexachat.feature.feed.api.FeedApi;
import com.nexachat.feature.feed.dto.FeedCreateCommentRequest;
import com.nexachat.feature.feed.dto.FeedCreatePostRequest;
import com.nexachat.feature.feed.dto.FeedEditCommentRequest;
import com.nexachat.feature.feed.dto.FeedEditPostRequest;
import com.nexachat.feature.feed.model.FeedApiException;
import com.nexachat.feature.feed.model.FeedFriendRules;
import com.nexachat.feature.feed.model.FeedRules;
/** REST implementation of {@link FeedRepository}. */
@Singleton
public final class RetrofitFeedRepository implements FeedRepository {

    private static final String PART_FILE = "file";
    private static final long MAX_IMAGE_BYTES = 25L * 1024L * 1024L;
    private static final int READ_BUFFER = 64 * 1024;
    /** The server accepts these for a feed image; anything else is refused before the upload. */
    private static final Set<String> ALLOWED_IMAGE_MIME =
            Set.of("image/jpeg", "image/png", "image/webp");
    private static final String VIDEO_MIME = "video/mp4";

    private final FeedApi api;
    private final TokenRefresher sessions;
    private final Context context;
    private final ImageCompressor imageCompressor;
    private final SessionOperationTracker operationTracker;
    @Nullable private final VideoCompressor videoCompressor;
    @Nullable private final PresignDirectUploader directUploader;

    @Inject
    public RetrofitFeedRepository(
            @NonNull FeedApi api,
            @NonNull @ApplicationContext Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull VideoCompressor videoCompressor,
            @NonNull PresignDirectUploader directUploader,
            @NonNull SessionOperationTracker operationTracker, @NonNull TokenRefresher sessions) {
        this.sessions = sessions;
        this.api = api;
        this.context = context.getApplicationContext();
        this.imageCompressor = imageCompressor;
        this.operationTracker = operationTracker;
        this.videoCompressor = videoCompressor;
        this.directUploader = directUploader;
    }

    public RetrofitFeedRepository(
            @NonNull FeedApi api,
            @NonNull @ApplicationContext Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull SessionOperationTracker operationTracker, @NonNull TokenRefresher sessions) {
        this.sessions = sessions;
        this.api = api;
        this.context = context.getApplicationContext();
        this.imageCompressor = imageCompressor;
        this.operationTracker = operationTracker;
        this.videoCompressor = null;
        this.directUploader = null;
    }

    @Override
    public Single<PostPage> listPosts(
            int limit,
            @Nullable String cursor,
            @Nullable String authorId,
            @Nullable String q) {
        String normalizedQ = FeedRules.normalizeSearchQuery(q);
        return operationTracker.track(
                requiredBody(api.listPosts(limit, cursor, authorId, normalizedQ)).map(RetrofitFeedRepository::toPostPage));
    }

    @Override
    public Single<PostPage> listShortVideos(int limit, @Nullable String cursor) {
        return listShortVideos(limit, cursor, false);
    }

    @Override
    public Single<PostPage> listShortVideos(int limit, @Nullable String cursor, boolean followingOnly) {
        // The server treats a missing `following` param as false; omitting it keeps the For You
        // request byte-identical to the pre-tabs contract while Following sends `following=true`.
        return operationTracker.track(requiredBody(
                        api.listShortVideos(limit, cursor, followingOnly ? Boolean.TRUE : null))
                .map(RetrofitFeedRepository::toPostPage));
    }

    private static PostPage toPostPage(FeedPostPageDto page) {
        List<Post> items = new ArrayList<>(page.getItems().size());
        for (FeedPostDto row : page.getItems()) {
            if (row.getId() != null) {
                items.add(toPost(row));
            }
        }
        return new PostPage(List.copyOf(items), page.getNextCursor());
    }

    @Override
    public Single<AuthorProfile> getAuthorProfile(@NonNull String authorId) {
        return operationTracker.track(requiredBody(api.getAuthorProfile(authorId)).map(dto ->
                new AuthorProfile(
                        dto.getUserId() == null ? authorId : dto.getUserId(),
                        dto.getDisplayName(),
                        dto.getAvatarUrl(),
                        dto.getBio(),
                        dto.getCoverUrl(),
                        dto.resolvedPostCount(),
                        FeedFriendRules.friendshipFromWire(dto.getFriendshipStatus()))));
    }

    @Override
    public Single<Friendship> requestFriend(@NonNull String userId) {
        String target = userId.trim();
        if (target.isEmpty()) {
            return Single.error(new FeedApiException(400, "VALIDATION_FAILED"));
        }
        return operationTracker.track(requestFriendCall(api.requestFriend(target)));
    }

    /** 204 means the request is now outgoing; the two conflict codes report the real state. */
    private Single<Friendship> requestFriendCall(Call<Void> call) {
        return ApiResult.safeApiCall(call).flatMap(result -> {
            if (result instanceof ApiResult.Success<?>) {
                return Single.just(Friendship.OUTGOING_PENDING);
            }
            if (result instanceof ApiResult.HttpError<?> http) {
                if ("ALREADY_CONTACT".equals(http.getErrorCode())) {
                    return Single.just(Friendship.FRIENDS);
                }
                if ("FRIEND_REQUEST_PENDING".equals(http.getErrorCode())) {
                    return Single.just(Friendship.INCOMING_PENDING);
                }
                return Single.error(new FeedApiException(http.getStatus(), http.getErrorCode()));
            }
            return Single.error(((ApiResult.NetworkError<?>) result).getCause());
        });
    }

    @Override
    public Single<Post> getPost(@NonNull String postId) {
        return operationTracker.track(requiredBody(api.getPost(postId)).map(RetrofitFeedRepository::toPost));
    }

    @Override
    public Single<Post> createPost(
            @Nullable String body,
            @Nullable String imageId,
            @Nullable String videoId,
            @NonNull String clientPostId) {
        return createPost(body, imageId, null, videoId, clientPostId);
    }

    @Override
    public Single<Post> createPost(
            @Nullable String body,
            @Nullable String imageId,
            @Nullable List<String> imageIds,
            @Nullable String videoId,
            @NonNull String clientPostId) {
        return publishPost(body, imageId, imageIds, videoId, clientPostId, Audience.EVERYONE);
    }

    @Override
    public Single<Post> publishPost(
            @Nullable String body, @Nullable String imageId, @Nullable List<String> imageIds,
            @Nullable String videoId, @NonNull String clientPostId, @NonNull Audience audience) {
        String singleImage = imageId != null ? imageId
                : (imageIds != null && imageIds.size() == 1 ? imageIds.get(0) : null);
        List<String> multiImages = imageIds != null && imageIds.size() > 1 ? imageIds : null;
        FeedCreatePostRequest request = new FeedCreatePostRequest(
                body, singleImage, multiImages, videoId, clientPostId, audience);
        return operationTracker.track(requiredBody(audience == Audience.EVERYONE
                        ? api.createPost(request) : api.createRestrictedPost(request))
                .map(RetrofitFeedRepository::toPost));
    }

    @Override
    public Single<Post> editPost(@NonNull String postId, @NonNull String body) {
        return operationTracker.track(
                requiredBody(api.editPost(postId, new FeedEditPostRequest(body)))
                        .map(RetrofitFeedRepository::toPost));
    }

    @Override
    public Completable deletePost(@NonNull String postId) {
        return operationTracker.track(emptyBody(api.deletePost(postId)));
    }

    @Override
    public Single<List<Reaction>> setReaction(
            @NonNull String postId, @NonNull String emoji, boolean active) {
        Call<FeedReactionsDto> call = active
                ? api.addReaction(postId, emoji)
                : api.removeReaction(postId, emoji);
        return operationTracker.track(requiredBody(call).map(
                body -> toReactions(body.getReactions())));
    }

    @Override
    public Single<ReactionPeople> reactionPeople(
            @NonNull String postId, @NonNull String emoji, @Nullable String cursor) {
        return operationTracker.track(requiredBody(api.reactionPeople(postId, emoji, 20, cursor))
                .map(page -> {
                    List<Author> people = new ArrayList<>();
                    for (FeedAuthorDto row : page.getItems()) {
                        if (row != null && row.getId() != null && !row.getId().isBlank()) {
                            people.add(toAuthor(row));
                        }
                    }
                    return new ReactionPeople(List.copyOf(people), page.getNextCursor());
                }));
    }

    @Override
    public Single<CommentPage> listComments(
            @NonNull String postId, int limit, @Nullable String cursor) {
        return operationTracker.track(
                requiredBody(api.listComments(postId, limit, cursor)).map(page -> {
                    List<Comment> items = new ArrayList<>(page.getItems().size());
                    for (FeedCommentDto row : page.getItems()) {
                        if (row.getId() != null) {
                            items.add(toComment(row, postId));
                        }
                    }
                    return new CommentPage(List.copyOf(items), page.getNextCursor());
                }));
    }

    @Override
    public Single<List<Reaction>> setCommentReaction(String id, String emoji, boolean active) {
        var tag = new SessionBoundRequest(sessions.sessionEpoch());
        var call = active ? api.addCommentReaction(tag, id, emoji) : api.removeCommentReaction(tag, id, emoji);
        return commentWrite(tag, call).map(body -> toReactions(body.getReactions()));
    }

    @Override
    public Single<Comment> addComment(
            @NonNull String postId, @NonNull String body, @NonNull String clientCommentId, @Nullable String parent) {
        var tag = new SessionBoundRequest(sessions.sessionEpoch());
        return commentWrite(tag, api.createComment(tag, postId,
                new FeedCreateCommentRequest(body, clientCommentId, parent))).map(row -> toComment(row, postId));
    }

    private <T> Single<T> commentWrite(SessionBoundRequest tag, Call<T> call) {
        return operationTracker.track(Single.defer(() -> sessions.isSessionCurrent(tag.epoch())
                ? requiredBody(call) : Single.<T>error(new IOException("Session changed"))))
                .map(result -> {
                    if (!sessions.isSessionCurrent(tag.epoch())) throw new IOException("Session changed");
                    return result;
                });
    }

    @Override
    public Single<Comment> editComment(@NonNull String commentId, @NonNull String body) {
        return operationTracker.track(
                requiredBody(api.editComment(commentId, new FeedEditCommentRequest(body)))
                        .map(row -> toComment(row, row.getPostId() == null ? "" : row.getPostId())));
    }

    @Override
    public Completable deleteComment(@NonNull String commentId) {
        return operationTracker.track(emptyBody(api.deleteComment(commentId)));
    }

    /**
     * Reads the picked image, strips its location metadata and uploads the compressed bytes.
     * A public post must never carry the author's location, so any preparation failure aborts
     * the upload instead of falling back to the original bytes.
     */
    @Override
    public Single<UploadedImage> uploadImage(@NonNull Uri uri) {
        return uploadImage(uri, null);
    }

    @Override
    public Single<UploadedImage> uploadImage(
            @NonNull Uri uri, @Nullable Consumer<Float> onProgress) {
        return Single.using(
                        () -> prepare(uri, onProgress),
                        prepared -> operationTracker.track(requiredBody(api.uploadImage(prepared.part))),
                        prepared -> deleteQuietly(prepared.temporaryFile))
                .subscribeOn(Schedulers.io())
                .map(dto -> {
                    if (dto.getImageId() == null) {
                        throw new FeedApiException(200, "EMPTY_RESPONSE");
                    }
                    if (onProgress != null) {
                        onProgress.accept(1f);
                    }
                    return new UploadedImage(
                            dto.getImageId(),
                            dto.getUrl(),
                            dto.resolvedWidth(),
                            dto.resolvedHeight(),
                            dto.getMimeType());
                });
    }

    @Override
    public Single<UploadedVideo> uploadVideo(@NonNull Uri uri) {
        return uploadVideo(uri, null);
    }

    @Override
    public Single<UploadedVideo> uploadVideo(
            @NonNull Uri uri, @Nullable Consumer<Float> onProgress) {
        if (videoCompressor == null) {
            return operationTracker.track(Single.fromCallable(() -> prepareVideo(uri, onProgress))
                            .flatMap(part -> requiredBody(api.uploadVideo(part))))
                    .subscribeOn(Schedulers.io())
                    .map(dto -> {
                        if (dto.getVideoId() == null) {
                            throw new FeedApiException(200, "EMPTY_RESPONSE");
                        }
                        if (onProgress != null) {
                            onProgress.accept(1f);
                        }
                        return new UploadedVideo(dto.getVideoId(), dto.getUrl(), dto.getMimeType());
                    });
        }
        return Single.using(
                        () -> prepareCompressedVideo(uri, onProgress),
                        compressedFile -> operationTracker.track(
                                uploadPreparedVideoFile(compressedFile, onProgress)),
                        RetrofitFeedRepository::deleteQuietly)
                .subscribeOn(Schedulers.io());
    }

    private File prepareCompressedVideo(@NonNull Uri uri, @Nullable Consumer<Float> onProgress)
            throws IOException {
        String declared = context.getContentResolver().getType(uri);
        if (declared != null && !FeedRules.isMp4Mime(declared)) {
            throw new FeedApiException(415, "MIME_NOT_ALLOWED");
        }
        final VideoCompressor.Result compressed;
        try {
            compressed = videoCompressor.compress(uri, FeedRules.MAX_VIDEO_BYTES, fraction -> {
                if (onProgress != null) {
                    onProgress.accept(Math.max(0f, Math.min(0.45f, fraction * 0.45f)));
                }
            });
        } catch (VideoCompressor.OversizeException tooLarge) {
            throw new FeedApiException(413, "FILE_TOO_LARGE");
        }
        File file = compressed.file();
        byte[] header = new byte[12];
        int read;
        try (FileInputStream in = new FileInputStream(file)) {
            read = in.read(header);
        }
        byte[] prefix = read <= 0 ? new byte[0]
                : (read < header.length ? java.util.Arrays.copyOf(header, read) : header);
        if (!FeedRules.hasIsoBmffFtypBox(prefix)) {
            deleteQuietly(file);
            throw new FeedApiException(415, "MIME_NOT_ALLOWED");
        }
        return file;
    }

    private Single<UploadedVideo> uploadPreparedVideoFile(
            @NonNull File compressedFile, @Nullable Consumer<Float> onProgress) {
        if (directUploader != null && HardeningFlags.presignedVideoUploadEnabled()) {
            return requiredBody(api.presignMedia(
                    PresignUploadRequest.forFeedMedia(VIDEO_MIME, compressedFile.length(), null, null)))
                    .flatMap(presign -> {
                        if (presign.isDirectUploadSupported()
                                && presign.getUploadId() != null
                                && presign.getUploadUrl() != null
                                && presign.getUploadToken() != null) {
                            return Single.fromCallable(() -> {
                                directUploader.putFile(
                                        presign.getUploadUrl(),
                                        presign.getRequiredHeaders(),
                                        compressedFile,
                                        VIDEO_MIME,
                                        (written, total) -> {
                                            if (onProgress != null && total > 0L) {
                                                float wire = Math.max(0f, Math.min(1f,
                                                        (float) written / (float) total));
                                                onProgress.accept(0.45f + wire * 0.50f);
                                            }
                                        });
                                return presign;
                            }).flatMap(p -> requiredBody(api.finalizeMedia(
                                    p.getUploadId(),
                                    new FinalizeUploadRequest(p.getUploadToken()))))
                            .map(fin -> {
                                String id = fin.getVideoId() != null
                                        ? fin.getVideoId() : fin.getMediaId();
                                if (id == null) {
                                    throw new FeedApiException(200, "EMPTY_RESPONSE");
                                }
                                if (onProgress != null) {
                                    onProgress.accept(1f);
                                }
                                return new UploadedVideo(id, fin.getUrl(), fin.getMimeType());
                            });
                        }
                        return uploadPreparedVideoMultipart(compressedFile, onProgress);
                    });
        }
        return uploadPreparedVideoMultipart(compressedFile, onProgress);
    }

    private Single<UploadedVideo> uploadPreparedVideoMultipart(
            @NonNull File compressedFile, @Nullable Consumer<Float> onProgress) {
        RequestBody fileBody = RequestBody.create(compressedFile, MediaType.parse(VIDEO_MIME));
        RequestBody tracked = onProgress == null
                ? fileBody
                : new ProgressRequestBody(fileBody, (written, total) -> {
                    if (total > 0L) {
                        float wire = Math.max(0f, Math.min(1f, (float) written / (float) total));
                        onProgress.accept(0.45f + wire * 0.50f);
                    }
                });
        MultipartBody.Part part = MultipartBody.Part.createFormData(PART_FILE, "clip.mp4", tracked);
        return requiredBody(api.uploadVideo(part)).map(dto -> {
            if (dto.getVideoId() == null) {
                throw new FeedApiException(200, "EMPTY_RESPONSE");
            }
            if (onProgress != null) {
                onProgress.accept(1f);
            }
            return new UploadedVideo(dto.getVideoId(), dto.getUrl(), dto.getMimeType());
        });
    }

    @Override
    public Single<SocialConfig> getSocialConfig() {
        return operationTracker.track(requiredBody(api.getSocialConfig()).map(dto ->
                new SocialConfig(dto.isWebEnabled(), dto.isVideoUploadsEnabled(),
                        dto.isMapsEnabled())));
    }

    private PreparedImage prepare(@NonNull Uri uri, @Nullable Consumer<Float> onProgress) throws IOException {
        byte[] original = readBounded(uri, MAX_IMAGE_BYTES, "picked image");
        String declared = context.getContentResolver().getType(uri);
        if (declared == null) {
            declared = com.nexachat.core.network.dto.AttachmentDto.inferMimeFromNameOrUri(null, uri.toString());
        }
        String mime = declared == null ? "image/jpeg" : declared.toLowerCase(Locale.ROOT);
        ImageCompressor.Result optimized;
        try {
            optimized = imageCompressor.compress(original, mime, null);
        } catch (IOException | RuntimeException failure) {
            throw new IOException("image could not be prepared for a public post", failure);
        }
        if (optimized == null || !ALLOWED_IMAGE_MIME.contains(optimized.mimeType())) {
            throw new IOException("unsupported image type");
        }
        MediaType mediaType = MediaType.parse(optimized.mimeType());
        File temporary = optimized.file();
        byte[] bytes = optimized.bytes();
        RequestBody body = bytes != null
                ? RequestBody.create(bytes, mediaType)
                : RequestBody.create(temporary, mediaType);
        RequestBody tracked = onProgress == null
                ? body
                : new ProgressRequestBody(body, (written, total) -> {
                    if (total > 0L) {
                        onProgress.accept(Math.max(0f, Math.min(0.95f, (float) written / (float) total)));
                    }
                });
        return new PreparedImage(
                MultipartBody.Part.createFormData(PART_FILE, optimized.fileName(), tracked),
                temporary);
    }

    private MultipartBody.Part prepareVideo(@NonNull Uri uri, @Nullable Consumer<Float> onProgress)
            throws IOException {
        String declared = context.getContentResolver().getType(uri);
        if (declared == null) {
            declared = com.nexachat.core.network.dto.AttachmentDto.inferMimeFromNameOrUri(null, uri.toString());
        }
        if (declared != null && !FeedRules.isMp4Mime(declared)) {
            throw new FeedApiException(415, "MIME_NOT_ALLOWED");
        }
        byte[] bytes;
        try {
            bytes = readBounded(uri, FeedRules.MAX_VIDEO_BYTES, "picked video");
        } catch (FileTooLargeException tooLarge) {
            throw new FeedApiException(413, "FILE_TOO_LARGE");
        }
        if (!FeedRules.hasIsoBmffFtypBox(bytes)) {
            throw new FeedApiException(415, "MIME_NOT_ALLOWED");
        }
        RequestBody raw = RequestBody.create(bytes, MediaType.parse(VIDEO_MIME));
        RequestBody tracked = onProgress == null
                ? raw
                : new ProgressRequestBody(raw, (written, total) -> {
                    if (total > 0L) {
                        onProgress.accept(Math.max(0f, Math.min(0.95f, (float) written / (float) total)));
                    }
                });
        return MultipartBody.Part.createFormData(PART_FILE, "clip.mp4", tracked);
    }

    private byte[] readBounded(@NonNull Uri uri, long maxBytes, @NonNull String label)
            throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException(label + " is unreadable");
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[READ_BUFFER];
            long total = 0L;
            int read;
            while ((read = input.read(chunk)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new FileTooLargeException(label + " is too large");
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    private static void deleteQuietly(@Nullable File file) {
        if (file != null && file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    private static Post toPost(FeedPostDto dto) {
        Image primary = toImage(dto.getImage());
        List<FeedImageRefDto> rawImages = dto.getImages();
        List<Image> carousel;
        if (!rawImages.isEmpty()) {
            List<Image> mapped = new ArrayList<>(rawImages.size());
            for (FeedImageRefDto ref : rawImages) {
                Image img = toImage(ref);
                if (img != null) {
                    mapped.add(img);
                }
            }
            carousel = List.copyOf(mapped);
            if (primary == null && !carousel.isEmpty()) {
                primary = carousel.get(0);
            }
        } else {
            carousel = primary == null ? List.of() : List.of(primary);
        }
        return new Post(
                dto.getId() == null ? "" : dto.getId(),
                toAuthor(dto.getAuthor()),
                dto.getBody(),
                primary,
                carousel,
                toVideo(dto.getVideo()),
                dto.getCreatedAt(),
                dto.getEditedAt(),
                dto.resolvedCommentCount(),
                toReactions(dto.getReactions()),
                dto.isMine(),
                dto.getAudience());
    }

    private static Comment toComment(FeedCommentDto dto, String fallbackPostId) {
        return new Comment(
                dto.getId() == null ? "" : dto.getId(),
                dto.getPostId() == null ? fallbackPostId : dto.getPostId(),
                toAuthor(dto.getAuthor()),
                dto.getBody(),
                dto.getCreatedAt(),
                dto.getEditedAt(),
                dto.isMine(), dto.getParentCommentId(), dto.getParentAuthorName(), toReactions(dto.getReactions()));
    }

    private static Author toAuthor(@Nullable FeedAuthorDto dto) {
        return dto == null
                ? new Author(null, null, null)
                : new Author(dto.getId(), dto.getDisplayName(), dto.getAvatarUrl());
    }

    @Nullable
    private static Image toImage(@Nullable FeedImageRefDto dto) {
        if (dto == null || dto.getUrl() == null) {
            return null;
        }
        return new Image(dto.getUrl(), dto.resolvedWidth(), dto.resolvedHeight(), dto.getMimeType());
    }

    @Nullable
    private static Video toVideo(@Nullable FeedVideoRefDto dto) {
        if (dto == null || dto.getUrl() == null) {
            return null;
        }
        return new Video(dto.getUrl(), dto.getMimeType(), dto.getDurationMs());
    }

    private static List<Reaction> toReactions(List<FeedReactionDto> rows) {
        List<Reaction> reactions = new ArrayList<>(rows.size());
        for (FeedReactionDto row : rows) {
            if (row.getEmoji() != null && row.resolvedCount() > 0) {
                reactions.add(new Reaction(row.getEmoji(), row.resolvedCount(), row.isMine()));
            }
        }
        return List.copyOf(reactions);
    }

    private <T> Single<T> requiredBody(@NonNull Call<T> call) {
        return ApiResult.safeApiCall(call).flatMap(result -> {
            if (result instanceof ApiResult.Success<?> success) {
                Object body = success.getBody();
                if (body == null) {
                    return Single.error(new FeedApiException(200, "EMPTY_RESPONSE"));
                }
                @SuppressWarnings("unchecked")
                T value = (T) body;
                return Single.just(value);
            }
            if (result instanceof ApiResult.HttpError<?> http) {
                return Single.error(new FeedApiException(http.getStatus(), http.getErrorCode()));
            }
            return Single.error(((ApiResult.NetworkError<?>) result).getCause());
        });
    }

    private Completable emptyBody(@NonNull Call<?> call) {
        return ApiResult.safeApiCall(call).flatMapCompletable(result -> {
            if (result instanceof ApiResult.Success<?>) {
                return Completable.complete();
            }
            if (result instanceof ApiResult.HttpError<?> http) {
                return Completable.error(new FeedApiException(http.getStatus(), http.getErrorCode()));
            }
            return Completable.error(((ApiResult.NetworkError<?>) result).getCause());
        });
    }

    private static final class FileTooLargeException extends IOException {
        public FileTooLargeException(String message) {
            super(message);
        }
    }

    /** One prepared multipart upload plus the cache file that must be removed afterwards. */
    private record PreparedImage(MultipartBody.Part part, @Nullable File temporaryFile) { }
}
