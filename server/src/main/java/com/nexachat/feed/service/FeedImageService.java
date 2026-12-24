package com.nexachat.feed.service;

import com.nexachat.attachment.support.ByteRanges;
import com.nexachat.attachment.support.MultipartTempDirectory;
import com.nexachat.attachment.support.PendingPresignStore;
import com.nexachat.attachment.service.PresignTokenService;
import com.nexachat.attachment.support.StorageContentPolicy;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.StorageTransactionCleanup;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.dto.FeedImageResponse;
import com.nexachat.feed.dto.FeedVideoResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.nexachat.feed.support.FeedImageMetadata;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FeedStore;
/**
 * Feed media upload and serving: still images and short MP4 videos.
 *
 * <p>Uploads are stored through the shared {@link StorageService} pipeline
 * (magic-byte sniffing, server-minted key, 25MB ceiling) under the
 * {@code feed/} prefix and recorded as unbound rows in {@code public_images}.
 * That table is the one-slot storage for either kind: a post binds one asset;
 * an unbound upload is swept after the retention window, and retention and
 * account deletion make no MIME distinction, so videos inherit both.
 *
 * <p><b>Videos.</b> {@code POST /videos} accepts at most
 * {@value #MAX_VIDEO_BYTES} bytes and only a file whose box tree proves a
 * video track ({@link MagicBytes#hasMp4VideoTrack(byte[])}) — the client
 * filename and declared MIME are never trusted. The check is structural: it
 * does not probe codecs and no transcoding or re-encoding happens here.
 *
 * <p><b>Read access</b> is feed-only: the bytes are served by
 * {@code GET /feed/images/{id}} or {@code GET /feed/videos/{id}} and by
 * nothing else. Each path refuses the other kind, so an image id never
 * serves video bytes and vice versa. The raw {@code /api/v1/files/**} path
 * refuses a feed key unless the same rule passes ({@link FeedImageAccess}),
 * so knowing the storage key is not a capability.
 */
@Service
public class FeedImageService {

    private static final Logger log = LoggerFactory.getLogger(FeedImageService.class);

    /** Logical storage subdirectory for feed media. */
    public static final String STORAGE_SUBDIR = "feed";

    /** The feed accepts these still-image types; the sniffed type decides, never the client. */
    public static final Set<String> ALLOWED_MIME_TYPES = StorageService.STILL_IMAGE_MIME_TYPES;

    /** The only video container the feed accepts. */
    public static final String VIDEO_MIME = "video/mp4";

    /** Videos share the 25 MiB storage ceiling so 60-90 second clips upload cleanly. */
    public static final int MAX_VIDEO_BYTES = (int) StorageService.MAX_FILE_SIZE_BYTES;

    public static final int MAX_SHORT_VIDEO_DURATION_MS = 90_000;

    public static final int IMAGES_PER_MINUTE = 10;
    public static final int IMAGES_PER_DAY = 100;
    public static final int MAX_UNBOUND_IMAGES = 20;
    /** Keep expired reservations briefly for an in-flight finalize, then reclaim inline. */
    private static final Duration PRESIGN_RECLAIM_GRACE = Duration.ofMinutes(1);
    private static final int PRESIGN_RECLAIM_BATCH = 50;
    public static final int MAX_IMAGE_DIMENSION = 16384;

    private final FeedStore store;
    private final FeedRateLimits rateLimits;
    private final StorageService storageService;
    private final UploadAdmission uploadAdmission;
    private final MultipartTempDirectory multipartTempDirectory;
    private final Clock clock;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    private final PresignTokenService presignTokenService;
    private final PendingPresignStore pendingPresignStore;

    public FeedImageService(FeedStore store,
                            FeedRateLimits rateLimits,
                            StorageService storageService,
                            UploadAdmission uploadAdmission,
                            MultipartTempDirectory multipartTempDirectory,
                            Clock clock,
                            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this(store, rateLimits, storageService, uploadAdmission, multipartTempDirectory, clock,
                transactionManagerProvider, (PresignTokenService) null, (PendingPresignStore) null);
    }

    @Autowired
    public FeedImageService(FeedStore store,
                            FeedRateLimits rateLimits,
                            StorageService storageService,
                            UploadAdmission uploadAdmission,
                            MultipartTempDirectory multipartTempDirectory,
                            Clock clock,
                            ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                            ObjectProvider<PresignTokenService> presignTokenServiceProvider,
                            ObjectProvider<PendingPresignStore> pendingPresignStoreProvider) {
        this(store, rateLimits, storageService, uploadAdmission, multipartTempDirectory, clock,
                transactionManagerProvider,
                presignTokenServiceProvider == null ? null : presignTokenServiceProvider.getIfAvailable(),
                pendingPresignStoreProvider == null ? null : pendingPresignStoreProvider.getIfAvailable());
    }

    public FeedImageService(FeedStore store,
                     FeedRateLimits rateLimits,
                     StorageService storageService,
                     UploadAdmission uploadAdmission,
                     MultipartTempDirectory multipartTempDirectory,
                     Clock clock,
                     ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                     PresignTokenService presignTokenService) {
        this(store, rateLimits, storageService, uploadAdmission, multipartTempDirectory, clock,
                transactionManagerProvider, presignTokenService, null);
    }

    public FeedImageService(FeedStore store,
                     FeedRateLimits rateLimits,
                     StorageService storageService,
                     UploadAdmission uploadAdmission,
                     MultipartTempDirectory multipartTempDirectory,
                     Clock clock,
                     ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                     PresignTokenService presignTokenService,
                     PendingPresignStore pendingPresignStore) {
        this.store = store;
        this.rateLimits = rateLimits;
        this.storageService = storageService;
        this.uploadAdmission = uploadAdmission;
        this.multipartTempDirectory = multipartTempDirectory;
        this.clock = clock;
        this.transactionManagerProvider = transactionManagerProvider;
        this.presignTokenService = presignTokenService;
        this.pendingPresignStore = pendingPresignStore;
    }

    private TransactionTemplate bindTransaction() {
        return new TransactionTemplate(transactionManagerProvider.getObject());
    }

    /** A stored asset plus an open stream over its bytes; the caller closes it. */
    public record ImageContent(FeedStore.ImageRow image, StorageService.StreamHandle content)
            implements AutoCloseable {

        @Override
        public void close() throws IOException {
            content.close();
        }
    }

    /** A stored video slice plus its exact byte range; the caller closes it. */
    public record VideoRangeContent(FeedStore.ImageRow image,
                                    StorageService.StreamHandle content,
                                    long start,
                                    long end,
                                    long count,
                                    long totalSize) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            content.close();
        }
    }

    /**
     * Stores {@code file} as an unbound feed image owned by {@code ownerId}.
     *
     * @throws ApiException {@code VALIDATION_FAILED} (missing/empty file or bad
     *                      dimensions), {@code FILE_TOO_LARGE} (413),
     *                      {@code MIME_NOT_ALLOWED} (415 — anything that is not
     *                      a sniffed JPEG/PNG/WebP), {@code RATE_LIMITED} (429)
     */
    public FeedImageResponse upload(UUID ownerId, MultipartFile file, Integer width,
                                    Integer height) {
        return uploadAsset(ownerId, file, width, height, false);
    }

    /**
     * Stores {@code file} as an unbound feed video owned by {@code ownerId}.
     *
     * @throws ApiException {@code VALIDATION_FAILED} (missing/empty file),
     *                      {@code FILE_TOO_LARGE} (413 — over 25 MiB),
     *                      {@code MIME_NOT_ALLOWED} (415 — anything whose box
     *                      tree does not prove an MP4 video track),
     *                      {@code RATE_LIMITED} (429)
     */
    public FeedVideoResponse uploadVideo(UUID ownerId, MultipartFile file) {
        FeedImageResponse stored = uploadAsset(ownerId, file, null, null, true);
        return new FeedVideoResponse(stored.imageId(), stored.url(), stored.mimeType());
    }

    private FeedImageResponse uploadAsset(UUID ownerId, MultipartFile file, Integer width,
                                          Integer height, boolean video) {
        long maxBytes = video ? MAX_VIDEO_BYTES : StorageService.MAX_FILE_SIZE_BYTES;
        reclaimExpiredReservations(ownerId);
        if (unboundFeedUsage(ownerId, null) >= MAX_UNBOUND_IMAGES) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Too many unattached feed images; bind or let them expire first");
        }
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    video ? "Video file is required" : "Image file is required");
        }
        if (file.getSize() > maxBytes) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        validateDimension("width", width);
        validateDimension("height", height);

        try (UploadAdmission.Permit permit = uploadAdmission.acquire();
             MediaSpool spooled = spoolMedia(file, maxBytes, video)) {
            Integer videoDuration = video
                    ? StorageContentPolicy.inspectMp4File(spooled.path(), maxBytes).durationMs()
                    : null;
            // Quota is consumed only once the file passed validation, matching
            // the post/comment ordering: a rejected upload must not burn a token.
            // Images and videos share the same minute/day/unbound buckets, so
            // picking another type is never a bypass.
            rateLimits.consume("feed:image:minute:" + ownerId, IMAGES_PER_MINUTE,
                    Duration.ofMinutes(1), "Too many image uploads");
            rateLimits.consume("feed:image:day:" + ownerId, IMAGES_PER_DAY,
                    Duration.ofDays(1), "Daily image upload limit reached");

            // Storage I/O runs outside any caller transaction; the row insert
            // below runs in its own short transaction through
            // StorageTransactionCleanup.bind, which deletes the stored object
            // again when that transaction rolls back — no orphaned bytes.
            StorageService.StoredFile stored = StorageTransactionCleanup.outsideCallerTransaction(
                    transactionManagerProvider.getObject(), () -> video
                            ? storageService.storeMp4Video(STORAGE_SUBDIR, spooled.path())
                            : storageService.storeStillImage(STORAGE_SUBDIR, spooled.path()));
            boolean storedTypeMatches = video
                    ? VIDEO_MIME.equals(stored.mimeType())
                    : ALLOWED_MIME_TYPES.contains(stored.mimeType());
            if (!storedTypeMatches) {
                storageService.deleteIfExists(stored.storageKey());
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                        "Stored media type does not match the validated upload");
            }
            return StorageTransactionCleanup.bind(storageService, stored.storageKey(),
                    bindTransaction(), () -> {
                        store.lockUnboundImageQuota(ownerId);
                        if (unboundFeedUsage(ownerId, null) >= MAX_UNBOUND_IMAGES) {
                            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                                    "Too many unattached feed images; bind or let them expire first");
                        }
                        UUID imageId = UUID.randomUUID();
                        store.insertImage(imageId, ownerId, stored.storageKey(), stored.mimeType(),
                                stored.sizeBytes(), width, height, videoDuration, clock.instant());
                        log.info("Feed {} {} stored for {}", video ? "video" : "image",
                                imageId, ownerId);
                        return new FeedImageResponse(imageId,
                                (video ? FeedService.VIDEO_PATH : FeedService.IMAGE_PATH) + imageId,
                                width, height, stored.mimeType());
                    });
        }
    }

    /** Issues a direct-to-S3 presigned PUT URL for feed images and short MP4 videos. */
    public PresignUploadDto.PresignUploadResponse presignMedia(
            UUID ownerId, PresignUploadDto.PresignFeedMediaRequest request, boolean videoUploadsEnabled) {
        if (request == null || request.mimeType() == null || request.mimeType().isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "mimeType is required");
        }
        String normalizedMime = request.mimeType().trim().toLowerCase(Locale.ROOT);
        boolean video = VIDEO_MIME.equals(normalizedMime);
        if (!video && !ALLOWED_MIME_TYPES.contains(normalizedMime)) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        if (video && !videoUploadsEnabled) {
            throw ApiException.of(ApiErrorCode.SOCIAL_FEATURE_DISABLED,
                    "Video uploads are currently disabled");
        }
        long maxBytes = video ? MAX_VIDEO_BYTES : StorageService.MAX_FILE_SIZE_BYTES;
        if (request.sizeBytes() <= 0L || request.sizeBytes() > maxBytes) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        validateDimension("width", request.width());
        validateDimension("height", request.height());
        reclaimExpiredReservations(ownerId);
        if (unboundFeedUsage(ownerId, null) >= MAX_UNBOUND_IMAGES) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Too many unattached feed images; bind or let them expire first");
        }
        if (!storageService.supportsDirectPresignedPut() || presignTokenService == null) {
            return PresignUploadDto.PresignUploadResponse.unsupported();
        }
        StorageService.PresignedPutUrl putUrl = storageService.createPresignedPutUrl(
                STORAGE_SUBDIR, normalizedMime, request.sizeBytes(), Duration.ofMinutes(5));
        UUID uploadId = UUID.randomUUID();
        // Reserve a pending row under the per-owner quota lock BEFORE the URL is
        // used: an unfinalized presigned media upload counts against the unbound
        // feed quota immediately and its S3 object is tracked for orphan cleanup.
        reservePendingPresign(ownerId, uploadId, putUrl);
        PresignTokenService.UploadClaims claims = new PresignTokenService.UploadClaims(
                uploadId,
                ownerId,
                PresignTokenService.SCOPE_FEED,
                putUrl.storageKey(),
                normalizedMime,
                request.sizeBytes(),
                null,
                video ? null : request.width(),
                video ? null : request.height(),
                null,
                null,
                putUrl.expiresAt().getEpochSecond());
        return PresignUploadDto.PresignUploadResponse.direct(
                uploadId, putUrl.uploadUrl(), putUrl.requiredHeaders(),
                presignTokenService.issue(claims), putUrl.expiresAt());
    }

    /** Verifies the immutable copy, including a full metadata walk for stills, before binding. */
    public PresignUploadDto.FeedMediaFinalizeResponse finalizePresignedMedia(
            UUID ownerId,
            UUID uploadId,
            PresignUploadDto.FinalizeUploadRequest request,
            boolean videoUploadsEnabled) {
        if (presignTokenService == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Direct upload is unavailable");
        }
        reclaimExpiredReservations(ownerId);
        PresignTokenService.UploadClaims claims = presignTokenService.verify(
                request == null ? null : request.uploadToken(),
                ownerId,
                uploadId,
                PresignTokenService.SCOPE_FEED);
        boolean video = VIDEO_MIME.equals(claims.mimeType());
        // A timed-out object-store operation may finish after the DB lock is
        // released. Never reuse its destination, even for the same upload.
        String finalKey = StorageContentPolicy.newStorageKey(STORAGE_SUBDIR, claims.mimeType());
        long maxBytes = video ? MAX_VIDEO_BYTES : StorageService.MAX_FILE_SIZE_BYTES;
        Set<String> allowed = video ? Set.of(VIDEO_MIME) : ALLOWED_MIME_TYPES;
        var response = StorageTransactionCleanup.bindIfUnreferenced(
                storageService,
                finalKey,
                bindTransaction(),
                () -> {
                    store.lockUnboundImageQuota(ownerId);
                    return store.findImageByStorageKey(finalKey).isPresent();
                },
                () -> {
                    store.lockUnboundImageQuota(ownerId);
                    // Older servers persisted the writable key itself. Never
                    // delete that object, including when uploads are disabled.
                    var replay = store.findImageByStorageKey(claims.storageKey())
                            .or(() -> store.findImageByPresignUploadId(uploadId));
                    if (replay.isPresent()) {
                        var row = replay.get();
                        if (!ownerId.equals(row.ownerId())) {
                            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Upload is owned by another user");
                        }
                        deletePendingPresign(uploadId);
                        if (!claims.storageKey().equals(row.storageKey())) {
                            StorageTransactionCleanup.deleteAfterCommit(storageService, claims.storageKey());
                        }
                        return toFinalizeResponse(row);
                    }
                    if (video && !videoUploadsEnabled) {
                        deletePendingPresign(uploadId);
                        StorageTransactionCleanup.deleteAfterCommit(storageService, claims.storageKey());
                        return null;
                    }
                    // The finalizing upload's own reservation is excluded from the count
                    // (it is about to become a public_images row) and deleted in this
                    // same transaction, inside StorageTransactionCleanup.bindIfUnreferenced.
                    if (unboundFeedUsage(ownerId, uploadId) >= MAX_UNBOUND_IMAGES) {
                        throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                                "Too many unattached feed images; bind or let them expire first");
                    }
                    if (pendingPresignStore != null) {
                        pendingPresignStore.deleteByUploadId(uploadId);
                    }
                    // Copy before verifying so an overwrite of the staging key
                    // cannot change the bytes this transaction binds; the owner
                    // lock serializes concurrent finalizes.
                    StorageService.StoredFile copied = storageService.copyStoredObjectTo(
                            claims.storageKey(), finalKey, claims.mimeType());
                    StorageContentPolicy.VerifiedStoredUpload verified = StorageContentPolicy.verifyPresignedUpload(
                            storageService, copied.storageKey(), claims.mimeType(), maxBytes, video, allowed);
                    if (!video) {
                        // Never scan the writable staging key or an already-bound replay.
                        try (var object = storageService.open(copied.storageKey())) {
                            if (object.sizeBytes() != verified.sizeBytes()) {
                                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Incomplete image");
                            }
                            FeedImageMetadata.check(object.content(), object.sizeBytes(), verified.sniffedMimeType());
                        } catch (IOException | UncheckedIOException failure) {
                            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Could not verify the uploaded image");
                        }
                    }
                    rateLimits.consume("feed:image:minute:" + ownerId, IMAGES_PER_MINUTE,
                            Duration.ofMinutes(1), "Too many image uploads");
                    rateLimits.consume("feed:image:day:" + ownerId, IMAGES_PER_DAY,
                            Duration.ofDays(1), "Daily image upload limit reached");
                    Integer width = video ? null : claims.width();
                    Integer height = video ? null : claims.height();
                    Integer videoDuration = video ? verified.videoDurationMs() : null;
                    UUID mediaId = UUID.randomUUID();
                    store.insertImage(mediaId, ownerId, copied.storageKey(), verified.sniffedMimeType(),
                            verified.sizeBytes(), width, height, videoDuration, clock.instant(), uploadId);
                    StorageTransactionCleanup.deleteAfterCommit(storageService, claims.storageKey());
                    log.info("Presigned feed {} {} stored for {}", video ? "video" : "image", mediaId, ownerId);
                    return video
                            ? PresignUploadDto.FeedMediaFinalizeResponse.forVideo(
                                    mediaId, FeedService.VIDEO_PATH + mediaId, verified.sniffedMimeType())
                            : PresignUploadDto.FeedMediaFinalizeResponse.forImage(
                                    mediaId, FeedService.IMAGE_PATH + mediaId, width, height,
                                    verified.sniffedMimeType());
                });
        if (response == null) {
            throw ApiException.of(ApiErrorCode.SOCIAL_FEATURE_DISABLED,
                    "Video uploads are currently disabled");
        }
        return response;
    }

    private long unboundFeedUsage(UUID ownerId, UUID excludedUploadId) {
        long images = store.countUnboundImages(ownerId);
        long pending = pendingPresignStore == null ? 0L
                : excludedUploadId == null
                        ? pendingPresignStore.countOutstanding(ownerId, PresignTokenService.SCOPE_FEED)
                        : pendingPresignStore.countOutstandingExcluding(ownerId,
                                PresignTokenService.SCOPE_FEED, excludedUploadId);
        return images + pending;
    }

    /**
     * M-04: reclaim expired feed reservations inline (oldest first) so waiting
     * out the presign TTL cannot free unbound quota while objects linger.
     * Objects are deleted before rows; a failure leaves the row counting.
     */
    private void reclaimExpiredReservations(UUID ownerId) {
        if (pendingPresignStore == null) {
            return;
        }
        OffsetDateTime cutoff = OffsetDateTime.ofInstant(
                clock.instant().minus(PRESIGN_RECLAIM_GRACE), ZoneOffset.UTC);
        List<PendingPresignStore.ExpiredReservation> expired =
                pendingPresignStore.findExpiredByOwner(ownerId, PresignTokenService.SCOPE_FEED,
                        cutoff, PRESIGN_RECLAIM_BATCH);
        if (expired == null || expired.isEmpty()) {
            return;
        }
        for (PendingPresignStore.ExpiredReservation row : expired) {
            try {
                if (!pendingPresignStore.isStorageKeyReferenced(row.storageKey())) {
                    storageService.deleteIfExists(row.storageKey());
                }
                pendingPresignStore.deleteByUploadId(row.uploadId());
            } catch (RuntimeException failure) {
                log.warn("Could not reclaim expired feed presign reservation {} ({})",
                        row.uploadId(), failure.getClass().getSimpleName());
            }
        }
    }

    /**
     * Reserves one pending presigned upload under the per-owner quota lock:
     * the unbound feed quota is unbound {@code public_images} rows PLUS active
     * pending presigns, and the reservation row is inserted before the URL is used.
     */
    private void reservePendingPresign(UUID ownerId, UUID uploadId, StorageService.PresignedPutUrl putUrl) {
        if (pendingPresignStore == null) {
            return;
        }
        bindTransaction().executeWithoutResult(status -> {
            store.lockUnboundImageQuota(ownerId);
            if (unboundFeedUsage(ownerId, null) >= MAX_UNBOUND_IMAGES) {
                throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                        "Too many unattached feed images; bind or let them expire first");
            }
            pendingPresignStore.insert(uploadId, ownerId, PresignTokenService.SCOPE_FEED,
                    putUrl.storageKey(), putUrl.expiresAt());
        });
    }

    /** Drops the reservation of a finalized or replayed upload. */
    private void deletePendingPresign(UUID uploadId) {
        if (pendingPresignStore == null || uploadId == null) {
            return;
        }
        pendingPresignStore.deleteByUploadId(uploadId);
    }

    /**
     * Whether the storage key is a known feed asset row. The raw
     * {@code /api/v1/files/**} path fails closed on {@code feed/} keys unless
     * this returns true (and the feed access rule passed).
     */
    public boolean hasFeedImageRow(String storageKey) {
        return store.findImageByStorageKey(storageKey).isPresent();
    }

    private static PresignUploadDto.FeedMediaFinalizeResponse toFinalizeResponse(FeedStore.ImageRow row) {
        boolean isVideo = VIDEO_MIME.equals(row.mimeType());
        return isVideo
                ? PresignUploadDto.FeedMediaFinalizeResponse.forVideo(
                        row.id(), FeedService.VIDEO_PATH + row.id(), row.mimeType())
                : PresignUploadDto.FeedMediaFinalizeResponse.forImage(
                        row.id(), FeedService.IMAGE_PATH + row.id(), row.width(), row.height(),
                        row.mimeType());
    }

    public static byte[] readVideoBytes(MultipartFile file, long maxBytes) {
        final byte[] bytes;
        try (InputStream in = file.getInputStream();
             var out = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[16 * 1024];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
                }
                out.write(buffer, 0, read);
            }
            bytes = out.toByteArray();
        } catch (IOException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not read the uploaded video");
        }
        if (!MagicBytes.hasMp4VideoTrack(bytes)) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        return bytes;
    }

    /**
     * Stage one immutable, request-owned media upload on disk while holding admission.
     * Count actual bytes (not the multipart metadata), never write beyond the
     * ceiling, and validate magic bytes before consuming quota.
     */
    private MediaSpool spoolMedia(MultipartFile file, long maxBytes, boolean video) {
        String label = video ? "video" : "image";
        Path path = null;
        boolean complete = false;
        try {
            try {
                path = multipartTempDirectory.createUploadSpool();
            } catch (IOException | RuntimeException failure) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Could not buffer the uploaded " + label);
            }
            try (InputStream input = openUploadStream(file, label);
                 OutputStream output = openSpoolOutput(path, label)) {
                byte[] buffer = new byte[16 * 1024];
                long total = 0;
                while (true) {
                    int count;
                    try {
                        count = input.read(buffer, 0,
                                (int) Math.min(buffer.length, maxBytes - total + 1));
                    } catch (IOException | UncheckedIOException failure) {
                        throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not read the uploaded " + label);
                    }
                    if (count == -1) {
                        break;
                    }
                    if (count == 0) {
                        throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not read the uploaded " + label);
                    }
                    total += count;
                    if (total > maxBytes) {
                        throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
                    }
                    try {
                        output.write(buffer, 0, count);
                    } catch (IOException failure) {
                        throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Could not buffer the uploaded " + label);
                    }
                }
            } catch (IOException | UncheckedIOException failure) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not read the uploaded " + label);
            }
            if (!video) {
                try (InputStream image = Files.newInputStream(path)) {
                    FeedImageMetadata.check(image, Files.size(path), null);
                } catch (IOException | UncheckedIOException failure) {
                    throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Could not verify the uploaded image");
                }
            }
            complete = true;
            return new MediaSpool(path);
        } finally {
            if (!complete && path != null) {
                deleteSpool(path);
            }
        }
    }

    private static InputStream openUploadStream(MultipartFile file, String label) {
        try {
            return file.getInputStream();
        } catch (IOException | UncheckedIOException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not read the uploaded " + label);
        }
    }

    private static OutputStream openSpoolOutput(Path path, String label) {
        try {
            return Files.newOutputStream(path);
        } catch (IOException failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Could not buffer the uploaded " + label);
        }
    }

    private static void deleteSpool(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException | SecurityException failure) {
            // Do not turn a committed upload into an ambiguous failed response.
            log.warn("Could not remove feed media upload spool");
        }
    }

    private record MediaSpool(Path path) implements AutoCloseable {
        @Override
        public void close() {
            deleteSpool(path);
        }
    }

    /**
     * Opens one image for the caller: its owner always may, everyone else only
     * while it is attached to a post they can see.
     *
     * @throws ApiException {@code FILE_NOT_FOUND} when the image is missing,
     *                      not readable by the caller, or not a still image
     */
    public ImageContent open(UUID viewerId, UUID imageId) {
        return openAuthorized(loadImageMetadata(viewerId, imageId));
    }

    public FeedStore.ImageRow loadImageMetadata(UUID viewerId, UUID imageId) {
        return requireReadableAssetInReadOnlyTx(viewerId, imageId, false);
    }

    /**
     * Opens one video for the caller under the same visibility rule as images.
     *
     * @throws ApiException {@code FILE_NOT_FOUND} when the video is missing,
     *                      not readable by the caller, or not an MP4 video
     */
    public ImageContent openVideo(UUID viewerId, UUID videoId) {
        return openAuthorized(loadVideoMetadata(viewerId, videoId));
    }

    public FeedStore.ImageRow loadVideoMetadata(UUID viewerId, UUID videoId) {
        return requireReadableAssetInReadOnlyTx(viewerId, videoId, true);
    }

    /**
     * Opens a single byte range of one video for the caller under the same
     * visibility rule as {@link #openVideo}.
     *
     * @throws ApiException {@code FILE_NOT_FOUND} when missing/unreadable, or
     *                      {@code RANGE_NOT_SATISFIABLE} when the header is
     *                      malformed or unsatisfiable
     */
    public VideoRangeContent openVideoRange(UUID viewerId, UUID videoId, String rangeHeader) {
        return openAuthorizedVideoRange(loadVideoMetadata(viewerId, videoId), rangeHeader);
    }

    public VideoRangeContent openAuthorizedVideoRange(FeedStore.ImageRow image, String rangeHeader) {
        long size = image.sizeBytes();
        ByteRanges.ByteRange range = ByteRanges.parse(rangeHeader, size);
        long count = range.count();
        StorageService.StreamHandle handle =
                storageService.openRange(image.storageKey(), range.start(), count);
        return new VideoRangeContent(image, handle, range.start(), range.end(), count, size);
    }

    private FeedStore.ImageRow requireReadableAssetInReadOnlyTx(UUID viewerId, UUID imageId, boolean video) {
        PlatformTransactionManager txManager = transactionManagerProvider.getIfAvailable();
        if (txManager == null) {
            return requireReadableAsset(viewerId, imageId, video);
        }
        TransactionTemplate template = new TransactionTemplate(txManager);
        template.setReadOnly(true);
        return template.execute(status -> requireReadableAsset(viewerId, imageId, video));
    }

    private FeedStore.ImageRow requireReadableAsset(UUID viewerId, UUID imageId, boolean video) {
        return store.findImage(imageId)
                .filter(row -> video
                        ? VIDEO_MIME.equals(row.mimeType())
                        : ALLOWED_MIME_TYPES.contains(row.mimeType()))
                .flatMap(row -> row.boundAt() == null
                        ? java.util.Optional.of(row).filter(item -> item.ownerId().equals(viewerId))
                        : store.visibleImageAudience(row.id(), viewerId).map(row::withAudience))
                .orElseThrow(() -> ApiException.of(ApiErrorCode.FILE_NOT_FOUND));
    }

    public ImageContent openAuthorized(FeedStore.ImageRow image) {
        return new ImageContent(image, storageService.open(image.storageKey()));
    }

    private static void validateDimension(String field, Integer value) {
        if (value != null && (value < 0 || value > MAX_IMAGE_DIMENSION)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    field + " must be between 0 and " + MAX_IMAGE_DIMENSION);
        }
    }
}
