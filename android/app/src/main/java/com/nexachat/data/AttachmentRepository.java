package com.nexachat.data;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.OutboxDao;
import com.nexachat.core.media.AttachmentBlurHashRegistry;
import com.nexachat.core.media.EncryptedAttachmentStore;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.media.MediaCacheConfig;
import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.AttachmentApi;
import com.nexachat.core.network.ProgressRequestBody;
import com.nexachat.core.network.SessionBoundRequest;
import com.nexachat.core.network.dto.AttachmentDto;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.BackpressureStrategy;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.FlowableEmitter;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.ByteArrayOutputStream;
import java.io.File;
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

    private final AttachmentApi attachmentApi;
    private final Context context;
    private final ImageCompressor imageCompressor;
    private final EncryptedAttachmentStore attachmentStore;
    private final Object stagedUploadsLock = new Object();
    private final Set<File> activeUploadCopies = new HashSet<>();

    @Inject
    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @ApplicationContext @NonNull Context context,
            @NonNull ImageCompressor imageCompressor) {
        this(attachmentApi, context, imageCompressor, new EncryptedAttachmentStore());
    }

    public AttachmentRepository(
            @NonNull AttachmentApi attachmentApi,
            @ApplicationContext @NonNull Context context,
            @NonNull ImageCompressor imageCompressor,
            @NonNull EncryptedAttachmentStore attachmentStore) {
        this.attachmentApi = Objects.requireNonNull(attachmentApi, "attachmentApi");
        this.context = Objects.requireNonNull(context, "context");
        this.imageCompressor = Objects.requireNonNull(imageCompressor, "imageCompressor");
        this.attachmentStore = Objects.requireNonNull(attachmentStore, "attachmentStore");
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
            return new UploadData(metadata.getDisplayName(), metadata.getMimeType(),
                    readBounded(uri, metadata.getSizeBytes()));
        }, mimeHint, durationMs, null);
    }

    /** Copies the selected bytes while the original picker or recording URI is readable. */
    Completable stageUpload(Uri uri, String ownerUserId, String clientMessageId,
            Consumer<LocalAttachment> persistOutbox) {
        return Completable.fromAction(() -> {
            LocalAttachment metadata = describeOnIo(uri);
            if (metadata.getSizeBytes() > MAX_UPLOAD_BYTES) throw new EncryptedAttachmentStore.OversizeException();
            File target = stagedFile(ownerUserId, clientMessageId);
            File partial;
            synchronized (stagedUploadsLock) {
                Files.createDirectories(target.getParentFile().toPath());
                partial = File.createTempFile("upload-", ".partial", target.getParentFile());
                activeUploadCopies.add(partial);
            }
            try {
                try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
                    if (stream == null) throw new IOException("cannot open selected attachment");
                    attachmentStore.writeEncrypted(partial, stream, MAX_UPLOAD_BYTES);
                }
                try (FileOutputStream output = new FileOutputStream(partial, true)) {
                    output.getFD().sync();
                }
                synchronized (stagedUploadsLock) {
                    Files.move(partial.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                    try {
                        persistOutbox.accept(metadata);
                    } catch (RuntimeException error) {
                        Files.deleteIfExists(target.toPath());
                        throw error;
                    }
                }
            } finally {
                synchronized (stagedUploadsLock) {
                    activeUploadCopies.remove(partial);
                    Files.deleteIfExists(partial.toPath());
                }
            }
        }).subscribeOn(Schedulers.io());
    }

    Flowable<AttachmentUploadEvent> uploadStaged(String ownerUserId, String clientMessageId,
            @Nullable String displayName, @Nullable String mime, @Nullable Long durationMs,
            SessionBoundRequest session) {
        return upload(() -> {
            try {
                return new UploadData(displayName, mime,
                        attachmentStore.readEncrypted(stagedFile(ownerUserId, clientMessageId),
                                MAX_UPLOAD_BYTES));
            } catch (IOException unreadable) {
                throw new UnreadableStagedUploadException(unreadable);
            }
        }, null, durationMs, session);
    }

    void discardStagedUpload(String ownerUserId, String clientMessageId) throws IOException {
        Files.deleteIfExists(stagedFile(ownerUserId, clientMessageId).toPath());
    }

    /** Called after a Room deletion or from the worker. Staging locks file and row publication together. */
    void pruneStagedUploads(OutboxDao outboxDao) {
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

    private File stagedFile(String ownerUserId, String clientMessageId) {
        File owner = new File(stagedRoot(), UUID.fromString(ownerUserId).toString());
        return new File(owner, UUID.fromString(clientMessageId) + ".encrypted");
    }

    private File stagedRoot() {
        return new File(Objects.requireNonNull(context.getNoBackupFilesDir()), "pending-uploads");
    }

    private static final class UnreadableStagedUploadException extends IOException {
        UnreadableStagedUploadException(IOException cause) {
            super(cause);
        }
    }

    @FunctionalInterface
    private interface UploadSource {
        UploadData read() throws IOException;
    }

    private record UploadData(@Nullable String displayName, @Nullable String mime, byte[] bytes) {}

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

            byte[] bytes = data.bytes();
            String mime = resolveMime(data.mime(), mimeHint);
            ImageCompressor.Result optimized = null;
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

            String uploadMime = optimized == null ? mime : optimized.mimeType();
            String uploadName = optimized == null
                    ? data.displayName()
                    : optimized.fileName();
            MediaType mediaType = MediaType.parse(uploadMime);
            File temporaryUpload = optimized == null ? null : optimized.file();
            byte[] uploadBytes = optimized == null
                    ? bytes
                    : optimized.bytes() == null ? bytes : optimized.bytes();
            RequestBody byteBody = temporaryUpload == null
                    ? RequestBody.create(uploadBytes, mediaType)
                    : RequestBody.create(temporaryUpload, mediaType);
            RequestBody blurHashPart = optimized == null || optimized.blurHash() == null
                    ? null
                    : RequestBody.create(
                            optimized.blurHash().getBytes(StandardCharsets.UTF_8),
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
                    uploadName == null
                            ? DEFAULT_FILENAME
                            : uploadName,
                    requestBody);

            DisposableCall.subscribe(
                    ApiResult.safeApiCall(session == null
                            ? attachmentApi.upload(part, durationPart, blurHashPart)
                            : attachmentApi.upload(part, durationPart, blurHashPart, session))
                            .subscribeOn(Schedulers.io()),
                    emitter,
                    temporaryUpload,
                    optimized == null ? null : optimized.blurHash());
        }, BackpressureStrategy.BUFFER).subscribeOn(Schedulers.io());
    }

    @NonNull
    public Single<Result<File>> downloadToCache(
            @NonNull String attachmentId,
            @Nullable String displayName) {
        return Single.defer(() -> ApiResult.safeApiCall(attachmentApi.content(attachmentId))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            return saveBodyToCache((okhttp3.ResponseBody) success.getBody(),
                                    attachmentId, displayName);
                        }
                        if (result instanceof ApiResult.NetworkError<?>) {
                            // Offline or server unreachable: fall back to the local
                            // encrypted store so re-viewing an attachment still works.
                            Result<File> local = readLocalCopy(attachmentId, displayName);
                            if (local != null) {
                                return local;
                            }
                        }
                        return attachmentFailure(result);
                    }))
                .subscribeOn(Schedulers.io());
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
     * for viewers and share intents. The working copy is transient — wiped on app
     * start and on account deletion — so cold at-rest storage holds ciphertext only.
     *
     * <p>The download is capped at {@link #MAX_DOWNLOAD_BYTES}: a body that exceeds
     * it (declared up front or observed mid-stream) aborts, deletes the partial
     * file, and fails with {@link #ERROR_TOO_LARGE}.
     */
    @NonNull
    private Result<File> saveBodyToCache(
            @NonNull okhttp3.ResponseBody body,
            @NonNull String attachmentId,
            @Nullable String displayName) {
        if (body.contentLength() > MAX_DOWNLOAD_BYTES) {
            return Result.failure(new ApiError.Unknown(ERROR_TOO_LARGE));
        }
        File storeDir = MediaCacheConfig.attachmentDirectory(cacheDir());
        storeDir.mkdirs();
        File encrypted = new File(storeDir, cacheFileName(attachmentId, displayName));
        try (InputStream input = body.byteStream()) {
            attachmentStore.writeEncrypted(encrypted, input, MAX_DOWNLOAD_BYTES);
        } catch (EncryptedAttachmentStore.OversizeException exception) {
            //noinspection ResultOfMethodCallIgnored
            encrypted.delete();
            return Result.failure(new ApiError.Unknown(ERROR_TOO_LARGE));
        } catch (IOException | RuntimeException exception) {
            // Never leave a truncated file that media viewers could open.
            //noinspection ResultOfMethodCallIgnored
            encrypted.delete();
            return Result.failure(new ApiError.Network(exception.getMessage()));
        }
        return decryptWorkingCopy(encrypted, attachmentId, displayName);
    }

    /** Decrypts the local encrypted copy, or {@code null} when none exists. */
    @Nullable
    private Result<File> readLocalCopy(
            @NonNull String attachmentId,
            @Nullable String displayName) {
        File encrypted = new File(MediaCacheConfig.attachmentDirectory(cacheDir()),
                cacheFileName(attachmentId, displayName));
        if (!encrypted.isFile()) {
            return null;
        }
        return decryptWorkingCopy(encrypted, attachmentId, displayName);
    }

    @NonNull
    private Result<File> decryptWorkingCopy(
            @NonNull File encrypted,
            @NonNull String attachmentId,
            @Nullable String displayName) {
        File transientDir = MediaCacheConfig.transientAttachmentDirectory(cacheDir());
        transientDir.mkdirs();
        File working = new File(transientDir, cacheFileName(attachmentId, displayName));
        try {
            attachmentStore.decryptTo(encrypted, working);
            return new Result.Success<>(working);
        } catch (IOException | RuntimeException exception) {
            //noinspection ResultOfMethodCallIgnored
            working.delete();
            return Result.failure(new ApiError.Network(exception.getMessage()));
        }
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
    LocalAttachment describeOnIo(@NonNull Uri uri) {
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
    byte[] readBounded(@NonNull Uri uri, long declaredSize) throws IOException {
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
    String resolveMime(@Nullable String resolverType, @Nullable String hint) {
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

    static final class OversizeException extends IOException {
        private static final long serialVersionUID = 1L;
    }
}
