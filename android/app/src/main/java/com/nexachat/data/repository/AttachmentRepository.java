package com.nexachat.data.repository;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.config.HardeningFlags;
import com.nexachat.core.database.dao.OutboxDao;
import com.nexachat.core.media.AttachmentBlurHashRegistry;
import com.nexachat.core.media.EncryptedAttachmentStore;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.media.MediaCacheConfig;
import com.nexachat.core.media.VideoCompressor;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.api.AttachmentApi;
import com.nexachat.core.network.client.PresignDirectUploader;
import com.nexachat.core.network.client.ProgressRequestBody;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.FinalizeUploadRequest;
import com.nexachat.core.network.dto.PresignUploadRequest;
import com.nexachat.core.network.dto.PresignUploadResponse;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.BackpressureStrategy;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.FlowableEmitter;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import com.nexachat.data.model.AttachmentUploadEvent;
import com.nexachat.data.support.LocalAttachment;
import com.nexachat.data.support.SessionOperationTracker;
/**
 * Attachment transport boundary: multipart upload with live progress and
 * authenticated downloads into {@code cacheDir/attachments}.
 *
 * <p>Resolver access, file reads, and network operations run on RxJava's IO
 * scheduler. Each returned stream is cold and its subscriber owns disposal.
 */
@Singleton
public final class AttachmentRepository {

    public static final long MAX_UPLOAD_BYTES = 25L * 1024L * 1024L;
    /**
     * Downloads are capped at the same 25 MiB ceiling as uploads (audit F-06):
     * a server that streams an oversized body must not be able to fill the
     * device's storage.
     */
    public static final long MAX_DOWNLOAD_BYTES = MAX_UPLOAD_BYTES;
    public static final String ERROR_TOO_LARGE = "ATTACHMENT_TOO_LARGE";
    /** Server-side magic-byte whitelist ({@code MIME_NOT_ALLOWED} when missed). */
    public static final String ERROR_MIME_NOT_ALLOWED = "MIME_NOT_ALLOWED";
    /**
     * MIME types the server accepts (see {@code MagicBytes.ALLOWED_MIMES}).
     * Passed to the SAF document picker so disallowed files are greyed out
     * before upload. {@code application/octet-stream} stays in the list for
     * providers that cannot type a file; the server sniffs the bytes anyway.
     * The OLE and ISO-BMFF provider aliases are admitted because the server
     * sniffs them as an accepted type; a text alias such as
     * {@code text/comma-separated-values} stays out since the server's text
     * fallback only honors the exact declared {@code text/csv} type.
     */
    public static final String[] UPLOAD_ALLOWED_MIMES = {
            "image/jpeg", "image/png", "image/webp", "image/gif",
            "video/mp4",
            "audio/mpeg", "audio/mp4", "audio/ogg",
            "application/pdf",
            "text/plain", "text/csv", "text/markdown",
            "application/zip",
            "application/msword",
            // .xls/.ppt share the OLE signature the server sniffs as msword.
            "application/vnd.ms-excel",
            "application/vnd.ms-powerpoint",
            "application/CDFV2",
            "application/x-ole-storage",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            // Provider spellings for ISO-BMFF the server sniffs as audio/mp4, video/mp4.
            "audio/x-m4a",
            "video/quicktime",
            "application/octet-stream"
    };
    /** The picked content URI can no longer be read (grant revoked/gone). */
    public static final String ERROR_UNREADABLE = "ATTACHMENT_UNREADABLE";
    public static final String PART_FILE = "file";
    /** Encrypted at-rest store dir name (see {@link MediaCacheConfig#ATTACHMENTS_DIR_NAME}). */
    public static final String CACHE_DIR_NAME = MediaCacheConfig.ATTACHMENTS_DIR_NAME;

    private static final Logger LOGGER = Logger.getLogger("AttachmentRepository");
    private static final String DEFAULT_MIME = "application/octet-stream";
    private static final int READ_BUFFER = 64 * 1024;
    private static final String DEFAULT_FILENAME = "attachment";
    private static final int MAX_NAME_LENGTH = 80;
    private static final long MAX_CIPHERTEXT_BYTES = MAX_DOWNLOAD_BYTES
            + EncryptedAttachmentStore.IV_LENGTH + EncryptedAttachmentStore.GCM_TAG_BITS / Byte.SIZE;

    private final AttachmentApi attachmentApi;
    private final Context context;
    private final ImageCompressor imageCompressor;
    @Nullable private final VideoCompressor videoCompressor;
    @Nullable private final PresignDirectUploader presignDirectUploader;
    private final EncryptedAttachmentStore attachmentStore;
    private final SessionOperationTracker sessionOperations;
    private final Object workingCopiesLock = new Object();
    private final Object stagedUploadsLock = new Object();
    private final Set<File> activeUploadCopies = new HashSet<>();

    @Inject
    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @ApplicationContext @NonNull Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull VideoCompressor videoCompressor,
            @NonNull PresignDirectUploader presignDirectUploader,
            @NonNull SessionOperationTracker sessionOperations) {
        this(attachmentApi, context, imageCompressor, new EncryptedAttachmentStore(),
                sessionOperations, videoCompressor, presignDirectUploader);
    }

    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @ApplicationContext @NonNull Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull SessionOperationTracker sessionOperations) {
        this(attachmentApi, context, imageCompressor, new EncryptedAttachmentStore(),
                sessionOperations, null, null);
    }

    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @NonNull Context context,
            @NonNull ImageCompressor imageCompressor) {
        this(attachmentApi, context, imageCompressor, new EncryptedAttachmentStore());
    }

    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @ApplicationContext @NonNull Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull EncryptedAttachmentStore attachmentStore) {
        this(attachmentApi, context, imageCompressor, attachmentStore, new SessionOperationTracker());
    }

    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @NonNull Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull EncryptedAttachmentStore attachmentStore,
            @NonNull SessionOperationTracker sessionOperations) {
        this(attachmentApi, context, imageCompressor, attachmentStore, sessionOperations, null, null);
    }

    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @NonNull Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull EncryptedAttachmentStore attachmentStore,
            @NonNull SessionOperationTracker sessionOperations,
            @Nullable VideoCompressor videoCompressor,
            @Nullable PresignDirectUploader presignDirectUploader) {
        this.attachmentApi = Objects.requireNonNull(attachmentApi, "attachmentApi");
        this.context = Objects.requireNonNull(context, "context");
        this.imageCompressor = Objects.requireNonNull(imageCompressor, "imageCompressor");
        this.attachmentStore = Objects.requireNonNull(attachmentStore, "attachmentStore");
        this.sessionOperations = Objects.requireNonNull(sessionOperations, "sessionOperations");
        this.videoCompressor = videoCompressor;
        this.presignDirectUploader = presignDirectUploader;
    }

    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @ApplicationContext @NonNull Context context) {
        this(attachmentApi, context, new ImageCompressor(context));
    }

    @NonNull
    public Single<LocalAttachment> describe(@NonNull Uri uri) {
        return Single.fromCallable(() -> describeOnIo(uri))
                .subscribeOn(Schedulers.io());
    }

    @NonNull
    public Flowable<AttachmentUploadEvent> upload(@NonNull Uri uri) {
        return upload(uri, null, null);
    }

    @NonNull
    public Flowable<AttachmentUploadEvent> upload(
            @NonNull Uri uri,
            @Nullable String mimeHint) {
        return upload(uri, mimeHint, null);
    }

    @NonNull
    public Flowable<AttachmentUploadEvent> upload(
            @NonNull Uri uri,
            @Nullable String mimeHint,
            @Nullable Long durationMs) {
        return upload(() -> {
            LocalAttachment metadata = describeOnIo(uri);
            String resolvedMime = resolveMime(metadata.getMimeType(), mimeHint);
            if (videoCompressor != null && resolvedMime.startsWith(AttachmentDto.MIME_PREFIX_VIDEO)) {
                try {
                    VideoCompressor.Result compressed = videoCompressor.compress(uri, MAX_UPLOAD_BYTES, null);
                    return UploadData.fromFile(
                            replaceMp4Extension(metadata.getDisplayName()),
                            "video/mp4",
                            compressed.file(),
                            true,
                            compressed.durationMs() != null ? compressed.durationMs() : durationMs);
                } catch (VideoCompressor.OversizeException tooLarge) {
                    throw new OversizeException();
                }
            }
            return UploadData.fromBytes(metadata.getDisplayName(), metadata.getMimeType(),
                    readBounded(uri, metadata.getSizeBytes()), durationMs);
        }, mimeHint, durationMs, null);
    }

    /** Server-side clones an existing attachment for media forwarding without client byte re-upload. */
    @NonNull
    public Single<Result<AttachmentDto>> copyAttachmentForForward(@NonNull String attachmentId) {
        return ApiResult.safeApiCall(attachmentApi.copyAttachment(attachmentId))
                .subscribeOn(Schedulers.io())
                .map(result -> {
                    if (result instanceof ApiResult.Success<?> success) {
                        return new Result.Success<>((AttachmentDto) success.getBody());
                    }
                    if (result instanceof ApiResult.HttpError<?> httpError) {
                        return Result.failure(ApiError.from(
                                httpError.getStatus(), httpError.getErrorCode()));
                    }
                    ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
                    return Result.failure(new ApiError.Network(networkError.getCause().getMessage()));
                });
    }

    /** Copies the selected bytes while the original picker or recording URI is readable. */
    public Completable stageUpload(Uri uri, String ownerUserId, String clientMessageId,
            Consumer<LocalAttachment> persistOutbox) {
        return stageUpload(uri, ownerUserId, clientMessageId, persistOutbox, null);
    }

    public Completable stageUpload(Uri uri, String ownerUserId, String clientMessageId,
            Consumer<LocalAttachment> persistOutbox, @Nullable Consumer<Float> onProgress) {
        return Completable.fromAction(() -> {
            LocalAttachment metadata = describeOnIo(uri);
            String resolvedMime = resolveMime(metadata.getMimeType(), null);
            boolean isVideo = videoCompressor != null
                    && resolvedMime.startsWith(AttachmentDto.MIME_PREFIX_VIDEO);
            File compressedVideo = null;
            LocalAttachment stagedMetadata = metadata;
            try {
                if (isVideo) {
                    VideoCompressor.Result compressed;
                    try {
                        compressed = videoCompressor.compress(uri, MAX_UPLOAD_BYTES,
                                p -> {
                                    if (onProgress != null) {
                                        onProgress.accept(Math.max(0f, Math.min(0.85f, p * 0.85f)));
                                    }
                                });
                    } catch (VideoCompressor.OversizeException tooLarge) {
                        throw new EncryptedAttachmentStore.OversizeException();
                    }
                    compressedVideo = compressed.file();
                    stagedMetadata = new LocalAttachment(
                            uri,
                            replaceMp4Extension(metadata.getDisplayName()),
                            "video/mp4",
                            compressed.sizeBytes(),
                            com.nexachat.core.network.dto.MessageDto.TYPE_VIDEO,
                            compressed.durationMs());
                } else if (metadata.getSizeBytes() > MAX_UPLOAD_BYTES) {
                    throw new EncryptedAttachmentStore.OversizeException();
                }

                File target = stagedFile(ownerUserId, clientMessageId);
                File partial;
                synchronized (stagedUploadsLock) {
                    Files.createDirectories(target.getParentFile().toPath());
                    partial = File.createTempFile("upload-", ".partial", target.getParentFile());
                    activeUploadCopies.add(partial);
                }
                try {
                    try (InputStream stream = compressedVideo != null
                            ? new FileInputStream(compressedVideo)
                            : context.getContentResolver().openInputStream(uri)) {
                        if (stream == null) throw new IOException("cannot open selected attachment");
                        attachmentStore.writeEncrypted(partial, stream, MAX_UPLOAD_BYTES);
                    }
                    try (FileOutputStream output = new FileOutputStream(partial, true)) {
                        output.getFD().sync();
                    }
                    synchronized (stagedUploadsLock) {
                        Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                        try {
                            persistOutbox.accept(stagedMetadata);
                        } catch (RuntimeException error) {
                            Files.deleteIfExists(target.toPath());
                            throw error;
                        }
                    }
                    if (onProgress != null) {
                        onProgress.accept(1f);
                    }
                } finally {
                    synchronized (stagedUploadsLock) {
                        activeUploadCopies.remove(partial);
                        Files.deleteIfExists(partial.toPath());
                    }
                    deleteTransientVoiceCopyIfOwned(uri);
                }
            } finally {
                deleteTemporaryAttachment(compressedVideo);
            }
        }).subscribeOn(Schedulers.io());
    }

    public Flowable<AttachmentUploadEvent> uploadStaged(String ownerUserId, String clientMessageId,
            @Nullable String displayName, @Nullable String mime, @Nullable Long durationMs,
            SessionBoundRequest session) {
        return upload(() -> {
            File encrypted = stagedFile(ownerUserId, clientMessageId);
            if (presignDirectUploader != null && HardeningFlags.presignedVideoUploadEnabled()) {
                File dir = MediaCacheConfig.transientAttachmentDirectory(cacheDir());
                Files.createDirectories(dir.toPath());
                File plaintext = File.createTempFile("staged-", ".bin", dir);
                try {
                    attachmentStore.decryptTo(encrypted, plaintext);
                    return UploadData.fromFile(displayName, mime, plaintext, true, durationMs);
                } catch (IOException | RuntimeException failure) {
                    deleteTemporaryAttachment(plaintext);
                    throw new UnreadableStagedUploadException(
                            failure instanceof IOException io ? io : new IOException(failure));
                }
            }
            try {
                return UploadData.fromBytes(displayName, mime,
                        attachmentStore.readEncrypted(encrypted, MAX_UPLOAD_BYTES), durationMs);
            } catch (IOException unreadable) {
                throw new UnreadableStagedUploadException(unreadable);
            }
        }, null, durationMs, session);
    }

    public void discardStagedUpload(String ownerUserId, String clientMessageId) throws IOException {
        Files.deleteIfExists(stagedFile(ownerUserId, clientMessageId).toPath());
    }

    /** Called after a Room deletion or from the worker. Staging locks file and row publication together. */
    public void pruneStagedUploads(OutboxDao outboxDao) {
        synchronized (stagedUploadsLock) {
            File[] owners = stagedRoot().listFiles(File::isDirectory);
            if (owners == null) return;
            Set<File> referenced = new HashSet<>();
            for (OutboxDao.StagedUploadRef ref : outboxDao.stagedUploadRefs()) {
                referenced.add(stagedFile(ref.ownerUserId(), ref.clientMessageId()));
            }
            for (File owner : owners) {
                File[] copies = owner.listFiles(file -> file.getName().endsWith(".partial")
                        || file.getName().endsWith(".encrypted"));
                if (copies == null) continue;
                for (File copy : copies) {
                    if (!referenced.contains(copy) && !activeUploadCopies.contains(copy)) {
                        try {
                            Files.deleteIfExists(copy.toPath());
                        } catch (IOException failure) {
                            LOGGER.warning("Could not delete unreferenced staged attachment");
                        }
                    }
                }
            }
        }
    }

    private void deleteTransientVoiceCopyIfOwned(@NonNull Uri uri) {
        String authority = context.getPackageName() + ".fileprovider";
        String scheme = uri.getScheme();
        if (!"content".equals(scheme) || !authority.equals(uri.getAuthority())) {
            return;
        }
        String name = uri.getLastPathSegment();
        if (name == null || !name.startsWith("voice_") || !name.endsWith(".m4a")
                || name.contains("/") || name.contains("\\") || name.contains("..")) {
            return;
        }
        File transientDir = MediaCacheConfig.transientAttachmentDirectory(cacheDir());
        File candidate = new File(transientDir, name);
        try {
            if (candidate.getCanonicalPath().startsWith(transientDir.getCanonicalPath() + File.separator)
                    && candidate.isFile()) {
                Files.deleteIfExists(candidate.toPath());
            }
        } catch (IOException ignored) {
            // Startup MediaCacheCleaner sweeps leftovers on next launch.
        }
    }

    private File stagedFile(String ownerUserId, String clientMessageId) {
        File owner = new File(stagedRoot(), UUID.fromString(ownerUserId).toString());
        return new File(owner, UUID.fromString(clientMessageId) + ".encrypted");
    }

    private File stagedRoot() {
        return new File(Objects.requireNonNull(context.getNoBackupFilesDir()), "pending-uploads");
    }

    private static final class UnreadableStagedUploadException extends IOException {
        public UnreadableStagedUploadException(IOException cause) {
            super(cause);
        }
    }

    @FunctionalInterface
    private interface UploadSource {
        UploadData read() throws IOException;
    }

    private record UploadData(
            @Nullable String displayName,
            @Nullable String mime,
            @Nullable byte[] bytes,
            @Nullable File file,
            boolean ownsFile,
            @Nullable Long durationOverride) {

        public static UploadData fromBytes(@Nullable String displayName, @Nullable String mime,
                byte[] bytes, @Nullable Long durationOverride) {
            return new UploadData(displayName, mime, bytes, null, false, durationOverride);
        }

        public static UploadData fromFile(@Nullable String displayName, @Nullable String mime,
                File file, boolean ownsFile, @Nullable Long durationOverride) {
            return new UploadData(displayName, mime, null, file, ownsFile, durationOverride);
        }
    }

    private Flowable<AttachmentUploadEvent> upload(UploadSource source, @Nullable String mimeHint,
            @Nullable Long durationMs, @Nullable SessionBoundRequest session) {
        return Flowable.<AttachmentUploadEvent>create(rawEmitter -> {
            FlowableEmitter<AttachmentUploadEvent> emitter = rawEmitter.serialize();
            emitter.onNext(new AttachmentUploadEvent.Progress(0f));

            final UploadData data;
            try {
                data = source.read();
            } catch (OversizeException | EncryptedAttachmentStore.OversizeException exception) {
                emitFailure(emitter, new ApiError.Unknown(ERROR_TOO_LARGE));
                return;
            } catch (UnreadableStagedUploadException exception) {
                emitFailure(emitter, new ApiError.Unknown(ERROR_UNREADABLE));
                return;
            } catch (IOException exception) {
                emitFailure(emitter, new ApiError.Network(exception.getMessage()));
                return;
            } catch (SecurityException exception) {
                // A picker grant may expire between selection and upload.
                emitFailure(emitter, new ApiError.Unknown(ERROR_UNREADABLE));
                return;
            }

            Long effectiveDuration = data.durationOverride() != null ? data.durationOverride() : durationMs;
            byte[] bytes = data.bytes();
            String mime = resolveMime(data.mime(), mimeHint);
            ImageCompressor.Result optimized = null;
            if (bytes != null) {
                try {
                    optimized = imageCompressor.compress(bytes, mime, data.displayName());
                } catch (ImageCompressor.PrivacyException exception) {
                    LOGGER.warning("Image location metadata could not be removed; upload stopped");
                    emitFailure(emitter, new ApiError.Unknown(ERROR_UNREADABLE));
                    return;
                } catch (IOException | RuntimeException exception) {
                    // Optimizations are best-effort; the original remains the send fallback.
                    LOGGER.warning("Image optimization failed; using the original without a hash");
                }
            }

            String uploadMime = optimized == null ? mime : optimized.mimeType();
            String uploadName = optimized == null
                    ? data.displayName()
                    : optimized.fileName();
            String localBlurHash = optimized == null ? null : optimized.blurHash();
            MediaType mediaType = MediaType.parse(uploadMime);
            File temporaryUpload = optimized != null
                    ? optimized.file()
                    : (data.ownsFile() ? data.file() : null);
            File backingFile = optimized != null
                    ? optimized.file()
                    : data.file();
            byte[] uploadBytes = optimized != null
                    ? (optimized.bytes() == null ? bytes : optimized.bytes())
                    : bytes;

            Integer boxedDuration = effectiveDuration != null
                    && effectiveDuration >= 0L
                    && effectiveDuration <= Integer.MAX_VALUE
                    ? effectiveDuration.intValue() : null;

            long payloadSize = backingFile != null
                    ? backingFile.length()
                    : (uploadBytes == null ? 0L : uploadBytes.length);

            if (backingFile != null
                    && presignDirectUploader != null
                    && HardeningFlags.presignedVideoUploadEnabled()) {
                Single<ApiResult<AttachmentDto>> directFlow = ApiResult.safeApiCall(
                        attachmentApi.presign(PresignUploadRequest.forAttachment(
                                uploadName, uploadMime, payloadSize, null, null,
                                boxedDuration, localBlurHash)))
                        .subscribeOn(Schedulers.io())
                        .flatMap(presignResult -> {
                            if (presignResult instanceof ApiResult.Success<?> presignOk) {
                                PresignUploadResponse presign = (PresignUploadResponse) presignOk.getBody();
                                if (presign.isDirectUploadSupported()
                                        && presign.getUploadId() != null
                                        && presign.getUploadUrl() != null
                                        && presign.getUploadToken() != null) {
                                    return Single.fromCallable(() -> {
                                                presignDirectUploader.putFile(
                                                        presign.getUploadUrl(),
                                                        presign.getRequiredHeaders(),
                                                        backingFile,
                                                        uploadMime,
                                                        (written, total) -> {
                                                            if (total > 0L) {
                                                                float fraction = Math.max(0f, Math.min(0.98f,
                                                                        (float) written / (float) total));
                                                                emitter.onNext(new AttachmentUploadEvent.Progress(fraction));
                                                            }
                                                        });
                                                return presign;
                                            })
                                            .subscribeOn(Schedulers.io())
                                            .flatMap(p -> ApiResult.safeApiCall(
                                                    attachmentApi.finalizeUpload(
                                                            p.getUploadId(),
                                                            new FinalizeUploadRequest(p.getUploadToken()))))
                                            .onErrorResumeNext(error -> {
                                                if (error instanceof PresignDirectUploader.DirectPutHttpException putErr) {
                                                    return Single.just(new ApiResult.HttpError<AttachmentDto>(
                                                            putErr.getHttpStatus(), null));
                                                }
                                                return Single.just(new ApiResult.NetworkError<AttachmentDto>(
                                                        error instanceof IOException io ? io : new IOException(error)));
                                            });
                                }
                            } else if (presignResult instanceof ApiResult.HttpError<?> httpErr) {
                                return Single.just(new ApiResult.HttpError<AttachmentDto>(
                                        httpErr.getStatus(), httpErr.getErrorCode()));
                            }
                            return uploadViaMultipartSingle(
                                    emitter, backingFile, uploadBytes, mediaType, uploadName,
                                    effectiveDuration, localBlurHash, session);
                        });
                DisposableCall.subscribe(directFlow, emitter, temporaryUpload, localBlurHash);
                return;
            }

            Single<ApiResult<AttachmentDto>> call = uploadViaMultipartSingle(
                    emitter, backingFile, uploadBytes, mediaType, uploadName,
                    effectiveDuration, localBlurHash, session);
            DisposableCall.subscribe(call, emitter, temporaryUpload, localBlurHash);
        }, BackpressureStrategy.BUFFER).subscribeOn(Schedulers.io());
    }

    private Single<ApiResult<AttachmentDto>> uploadViaMultipartSingle(
            @NonNull FlowableEmitter<AttachmentUploadEvent> emitter,
            @Nullable File backingFile,
            @Nullable byte[] uploadBytes,
            @Nullable MediaType mediaType,
            @Nullable String uploadName,
            @Nullable Long durationMs,
            @Nullable String blurHash,
            @Nullable SessionBoundRequest session) {
        RequestBody byteBody = backingFile != null
                ? RequestBody.create(backingFile, mediaType)
                : RequestBody.create(uploadBytes == null ? new byte[0] : uploadBytes, mediaType);
        RequestBody blurHashPart = blurHash == null
                ? null
                : RequestBody.create(
                        blurHash.getBytes(StandardCharsets.UTF_8),
                        MediaType.parse("text/plain"));
        RequestBody durationPart = durationMs == null
                || durationMs < 0L
                || durationMs > Integer.MAX_VALUE
                ? null
                : RequestBody.create(
                        String.valueOf(durationMs), MediaType.parse("text/plain"));
        ProgressRequestBody requestBody = new ProgressRequestBody(
                byteBody,
                (written, total) -> {
                    if (total > 0L) {
                        float fraction = Math.max(0f, Math.min(1f,
                                (float) written / (float) total));
                        emitter.onNext(new AttachmentUploadEvent.Progress(fraction));
                    }
                });
        MultipartBody.Part part = MultipartBody.Part.createFormData(
                PART_FILE,
                uploadName == null ? DEFAULT_FILENAME : uploadName,
                requestBody);
        return ApiResult.safeApiCall(session == null
                ? attachmentApi.upload(part, durationPart, blurHashPart)
                : attachmentApi.upload(part, durationPart, blurHashPart, session))
                .subscribeOn(Schedulers.io());
    }

    @Nullable
    private static String replaceMp4Extension(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return "video.mp4";
        }
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) + ".mp4" : name + ".mp4";
    }

    @NonNull
    public Single<Result<File>> downloadToCache(
            @NonNull String attachmentId,
            @Nullable String displayName) {
        long generation = sessionOperations.currentGeneration();
        return Single.defer(() -> {
            if (!sessionOperations.isCurrent(generation)) {
                return Single.just(changedSession());
            }
            File encrypted = new File(MediaCacheConfig.attachmentDirectory(cacheDir()),
                    cacheFileName(attachmentId, displayName));
            if (HardeningFlags.cacheFirstAttachmentDownloadEnabled()
                    && encrypted.isFile() && encrypted.length() > 0L) {
                Result<File> cached = decryptWorkingCopy(encrypted, generation);
                if (cached instanceof Result.Success<?>) {
                    return Single.just(cached);
                }
            }
            return ApiResult.safeApiCall(attachmentApi.content(attachmentId)).<Result<File>>map(result -> {
                if (result instanceof ApiResult.Success<?> success) {
                    return success.getBody() instanceof ResponseBody body
                            ? saveBodyToCache(body, encrypted, generation)
                            : Result.failure(new ApiError.Network());
                }
                if (!sessionOperations.isCurrent(generation)) {
                    return changedSession();
                }
                if (result instanceof ApiResult.NetworkError<?> && encrypted.isFile()) {
                    // Re-view the locally encrypted copy when the network is unavailable.
                    return decryptWorkingCopy(encrypted, generation);
                }
                return attachmentFailure(result);
            });
        }).subscribeOn(Schedulers.io());
    }

    private void emitFailure(
            FlowableEmitter<AttachmentUploadEvent> emitter,
            ApiError error) {
        emitter.onNext(new AttachmentUploadEvent.Failed(error));
        emitter.onComplete();
    }

    /**
     * Persists the response body as an AES/GCM-encrypted file under
     * {@code cacheDir/attachments} (keystore key, {@link EncryptedAttachmentStore})
     * and returns a decrypted working copy under {@code cacheDir/attachments-open}
     * for viewers and share intents. The working copy is cleared at account boundaries
     * and startup. The ciphertext remains available for offline viewing.
     *
     * <p>The download is capped at {@link #MAX_DOWNLOAD_BYTES}: a body that exceeds
     * it (declared up front or observed mid-stream) aborts, deletes the partial
     * file, and fails with {@link #ERROR_TOO_LARGE}. Network and ciphertext writes
     * stay outside the lock used to publish and clear working copies.
     */
    @NonNull
    private Result<File> saveBodyToCache(
            @NonNull ResponseBody body, @NonNull File encrypted, long generation) {
        File partial = null;
        try (body) {
            if (!sessionOperations.isCurrent(generation)) {
                return changedSession();
            }
            if (body.contentLength() > MAX_DOWNLOAD_BYTES) {
                return Result.failure(new ApiError.Unknown(ERROR_TOO_LARGE));
            }
            File storeDir = MediaCacheConfig.attachmentDirectory(cacheDir());
            storeDir.mkdirs();
            partial = File.createTempFile("download-", ".part", storeDir);
            attachmentStore.writeEncrypted(partial, body.byteStream(), MAX_DOWNLOAD_BYTES);
            if (!sessionOperations.isCurrent(generation)) {
                return changedSession();
            }
            Files.move(partial.toPath(), encrypted.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (EncryptedAttachmentStore.OversizeException exception) {
            return Result.failure(new ApiError.Unknown(ERROR_TOO_LARGE));
        } catch (IOException | RuntimeException exception) {
            return Result.failure(new ApiError.Network());
        } finally {
            deleteTemporaryAttachment(partial);
        }
        return decryptWorkingCopy(encrypted, generation);
    }

    @NonNull
    private Result<File> decryptWorkingCopy(@NonNull File encrypted, long generation) {
        synchronized (workingCopiesLock) {
            if (!sessionOperations.isCurrent(generation)) {
                return changedSession();
            }
            File partial = null;
            try {
                // The only bulk I/O under this lock is one local decrypt of at most 25 MiB.
                if (Files.size(encrypted.toPath()) > MAX_CIPHERTEXT_BYTES) {
                    return Result.failure(new ApiError.Unknown(ERROR_TOO_LARGE));
                }
                File transientDir = MediaCacheConfig.transientAttachmentDirectory(cacheDir());
                transientDir.mkdirs();
                partial = File.createTempFile("open-", ".part", transientDir);
                attachmentStore.decryptTo(encrypted, partial);
                if (!sessionOperations.isCurrent(generation)) {
                    return changedSession();
                }
                File working = new File(transientDir, encrypted.getName());
                Files.move(partial.toPath(), working.toPath(),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return sessionOperations.isCurrent(generation)
                        ? new Result.Success<>(working) : changedSession();
            } catch (IOException | RuntimeException exception) {
                return Result.failure(new ApiError.Network());
            } finally {
                deleteTemporaryAttachment(partial);
            }
        }
    }

    /** Called after the old session is invalidated and before the next one can publish. */
    public void clearWorkingCopies() {
        synchronized (workingCopiesLock) {
            File transientDir = MediaCacheConfig.transientAttachmentDirectory(cacheDir());
            File[] copies = transientDir.listFiles();
            if (copies != null) {
                for (File copy : copies) {
                    try {
                        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", copy);
                        context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (RuntimeException exception) {
                        LOGGER.fine("Could not revoke a working attachment grant");
                    }
                    deleteTemporaryAttachment(copy);
                }
            }
            deleteTemporaryAttachment(transientDir);
        }
    }

    private static void deleteTemporaryAttachment(@Nullable File file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file.toPath());
        } catch (IOException | SecurityException exception) {
            LOGGER.warning("Could not remove a temporary attachment");
        }
    }

    @NonNull
    private static Result<File> changedSession() {
        return Result.failure(new ApiError.Unknown("ATTACHMENT_SESSION_CHANGED"));
    }

    @NonNull
    private static String cacheFileName(
            @NonNull String attachmentId,
            @Nullable String displayName) {
        // Both parts are sanitized: the id is server-supplied and must not be able
        // to escape the cache directory with a "../" payload.
        return sanitize(attachmentId) + "-" + sanitize(displayName);
    }

    /** Java-side resolver work; called from an Rx IO subscription. */
    @NonNull
    public LocalAttachment describeOnIo(@NonNull Uri uri) {
        String name = null;
        long size = -1L;

        try (Cursor cursor = context.getContentResolver()
                .query(uri, null, null, null, null)) {
            if (cursor != null) {
                int nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (cursor.moveToFirst()) {
                    if (nameIndex >= 0) {
                        name = cursor.getString(nameIndex);
                    }
                    if (sizeIndex >= 0) {
                        size = cursor.getLong(sizeIndex);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Picker providers vary in which metadata calls they support.
        }

        if (size < 0L) {
            try (ParcelFileDescriptor descriptor =
                    context.getContentResolver().openFileDescriptor(uri, "r")) {
                if (descriptor != null) {
                    size = descriptor.getStatSize();
                }
            } catch (Throwable ignored) {
                // Best-effort fallback; the bounded stream read is authoritative.
            }
        }

        String mime = null;
        try {
            mime = context.getContentResolver().getType(uri);
        } catch (Throwable ignored) {
            // Some document providers cannot report a MIME type.
        }
        if (isGenericMime(mime)) {
            String inferred = AttachmentDto.inferMimeFromNameOrUri(name, uri.toString());
            if (inferred != null) {
                mime = inferred;
            }
        }

        return new LocalAttachment(
                uri,
                name != null ? name : uri.getLastPathSegment(),
                mime,
                size,
                AttachmentDto.messageTypeForMime(mime));
    }

    /**
     * Reads the picker stream with a hard ceiling, counting bytes as they
     * arrive instead of trusting provider-reported size.
     */
    @NonNull
    public byte[] readBounded(@NonNull Uri uri, long declaredSize) throws IOException {
        if (declaredSize > MAX_UPLOAD_BYTES) {
            throw new OversizeException();
        }

        try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
            if (stream == null) {
                throw new IOException("cannot open selected attachment");
            }
            int initialCapacity = declaredSize >= 1L && declaredSize <= MAX_UPLOAD_BYTES
                    ? (int) declaredSize
                    : READ_BUFFER;
            ByteArrayOutputStream buffer = new ByteArrayOutputStream(initialCapacity);
            byte[] chunk = new byte[READ_BUFFER];
            while (true) {
                int read = stream.read(chunk);
                if (read < 0) {
                    break;
                }
                if ((long) buffer.size() + read > MAX_UPLOAD_BYTES) {
                    throw new OversizeException();
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    @NonNull
    public String resolveMime(@Nullable String resolverType, @Nullable String hint) {
        if (!isGenericMime(resolverType)) {
            return resolverType;
        }
        if (!isGenericMime(hint)) {
            return hint;
        }
        return DEFAULT_MIME;
    }

    private boolean isGenericMime(@Nullable String type) {
        return type == null
                || isBlank(type)
                || "*/*".equals(type)
                || DEFAULT_MIME.equalsIgnoreCase(type);
    }

    private static boolean isBlank(@NonNull String value) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (!Character.isWhitespace(character) && !Character.isSpaceChar(character)) {
                return false;
            }
        }
        return true;
    }

    @NonNull
    private File cacheDir() {
        return context.getCacheDir();
    }

    private static String sanitize(@Nullable String name) {
        if (name == null) {
            return DEFAULT_FILENAME;
        }
        StringBuilder sanitized = new StringBuilder();
        for (int index = 0; index < name.length() && sanitized.length() < MAX_NAME_LENGTH; index++) {
            char character = name.charAt(index);
            boolean safe = (character >= 'A' && character <= 'Z')
                    || (character >= 'a' && character <= 'z')
                    || (character >= '0' && character <= '9')
                    || character == '.' || character == '_' || character == '-';
            sanitized.append(safe ? character : '_');
        }
        String result = sanitized.toString();
        return isBlank(result) ? DEFAULT_FILENAME : result;
    }

    @NonNull
    private static Result<File> attachmentFailure(@NonNull ApiResult<?> result) {
        if (result instanceof ApiResult.HttpError<?> httpError) {
            return Result.failure(ApiError.from(
                    httpError.getStatus(), httpError.getErrorCode()));
        }
        ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
        return Result.failure(new ApiError.Network(networkError.getCause().getMessage()));
    }

    private static final class DisposableCall {
        private DisposableCall() {}

        private static void subscribe(
                @NonNull Single<ApiResult<AttachmentDto>> call,
                @NonNull FlowableEmitter<AttachmentUploadEvent> emitter,
                @Nullable File temporaryUpload,
                @Nullable String localBlurHash) {
            Single<ApiResult<AttachmentDto>> upload = call;
            if (temporaryUpload != null) {
                upload = upload.doOnTerminate(() -> deleteTemporaryUpload(temporaryUpload))
                        .doFinally(() -> deleteTemporaryUpload(temporaryUpload));
            }
            emitter.setDisposable(upload.subscribe(
                    result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            emitter.onNext(new AttachmentUploadEvent.Progress(1f));
                            AttachmentDto attachment = (AttachmentDto) success.getBody();
                            if (attachment.getBlurHash() == null && localBlurHash != null) {
                                attachment = attachment.withBlurHash(localBlurHash);
                            }
                            AttachmentBlurHashRegistry.remember(attachment);
                            emitter.onNext(new AttachmentUploadEvent.Uploaded(
                                    attachment));
                        } else {
                            emitter.onNext(new AttachmentUploadEvent.Failed(
                                    apiFailure(result)));
                        }
                        emitter.onComplete();
                    },
                    error -> {
                        emitter.onNext(new AttachmentUploadEvent.Failed(
                                new ApiError.Network(error.getMessage())));
                        emitter.onComplete();
                    }));
        }

        private static void deleteTemporaryUpload(File temporaryUpload) {
            //noinspection ResultOfMethodCallIgnored
            temporaryUpload.delete();
        }

        @NonNull
        private static ApiError apiFailure(@NonNull ApiResult<?> result) {
            if (result instanceof ApiResult.HttpError<?> httpError) {
                return ApiError.from(httpError.getStatus(), httpError.getErrorCode());
            }
            ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
            return new ApiError.Network(networkError.getCause().getMessage());
        }
    }

    public static final class OversizeException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
