package com.nexachat.feature.notes.repository;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.feature.safety.model.ReportReason;
import com.nexachat.feature.safety.model.SafetyApiException;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import javax.inject.Inject;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Call;
import retrofit2.Retrofit;
import com.nexachat.feature.notes.api.NotesApi;
public final class NotesRepository {
    private static final long MAX_NOTE_IMAGE_UPLOAD_BYTES = 5L * 1024L * 1024L;
    private static final long MAX_RAW_PICKED_IMAGE_BYTES = 20L * 1024L * 1024L;
    private static final Set<String> ALLOWED_NOTE_IMAGE_MIME = Set.of(
            "image/jpeg", "image/png", "image/webp");

    public final NotesApi api;
    private final TokenStore tokens;
    @Nullable private final Context context;
    @Nullable private final ImageCompressor imageCompressor;

    @Inject
    public NotesRepository(
            Retrofit retrofit,
            TokenStore tokens,
            @ApplicationContext Context context,
            ImageCompressor imageCompressor) {
        this.api = retrofit.create(NotesApi.class);
        this.tokens = tokens;
        this.context = context;
        this.imageCompressor = imageCompressor;
    }

    public NotesRepository(Retrofit retrofit, TokenStore tokens) {
        this.api = retrofit.create(NotesApi.class);
        this.tokens = tokens;
        this.context = null;
        this.imageCompressor = null;
    }

    public Single<SessionSnapshot> session() {
        return tokens.readSessionSnapshot();
    }

    public Completable report(long epoch, String noteId, String version, ReportReason reason, String details) {
        String context = details == null || details.isBlank() ? null : details.strip();
        NotesApi.Report body = new NotesApi.Report(noteId, version, reason.name(), context);
        return request(epoch, tag -> api.report(body, tag)).flatMapCompletable(result -> {
            if (result instanceof ApiResult.HttpError<?> failure) {
                return Completable.error(new SafetyApiException(failure.getStatus(), failure.getErrorCode()));
            }
            if (result instanceof ApiResult.NetworkError<?> failure) {
                return Completable.error(failure.getCause());
            }
            return Completable.complete();
        });
    }

    /** Compresses and uploads a picked photo to attach to the caller's currently active Note. */
    @NonNull
    public Single<ApiResult<NotesApi.Note>> uploadImage(long epoch, @NonNull Uri uri) {
        if (context == null || imageCompressor == null) {
            return Single.just(new ApiResult.NetworkError<>(
                    new IOException("NotesRepository image upload dependencies unavailable")));
        }
        return Single.fromCallable(() -> prepareImage(uri))
                .subscribeOn(Schedulers.io())
                .flatMap(prepared -> request(epoch, session -> api.attachImage(prepared.part, session))
                        .doFinally(() -> {
                            if (prepared.temporaryFile != null) {
                                // Best-effort cleanup of temp scratch file.
                                prepared.temporaryFile.delete();
                            }
                        }))
                .onErrorReturn(error -> {
                    if (error instanceof NotePhotoTooLargeException) {
                        return new ApiResult.HttpError<>(413, "FILE_TOO_LARGE");
                    }
                    IOException io = error instanceof IOException ioEx
                            ? ioEx
                            : new IOException(error);
                    return new ApiResult.NetworkError<>(io);
                });
    }

    private PreparedImage prepareImage(@NonNull Uri uri) throws IOException {
        byte[] original = readBounded(uri, MAX_RAW_PICKED_IMAGE_BYTES);
        String declared = context.getContentResolver().getType(uri);
        String mime = declared == null ? "image/jpeg" : declared.toLowerCase(Locale.ROOT);
        ImageCompressor.Result optimized = imageCompressor.compress(original, mime, "note.jpg");
        if (optimized == null || !ALLOWED_NOTE_IMAGE_MIME.contains(optimized.mimeType())) {
            throw new IOException("Unsupported note photo format");
        }
        MediaType mediaType = MediaType.parse(optimized.mimeType());
        File temp = optimized.file();
        byte[] bytes = optimized.bytes();
        long size = bytes != null ? bytes.length : (temp != null ? temp.length() : 0L);
        if (size <= 0L || size > MAX_NOTE_IMAGE_UPLOAD_BYTES) {
            if (temp != null) {
                temp.delete();
            }
            throw new NotePhotoTooLargeException();
        }
        RequestBody body = bytes != null
                ? RequestBody.create(bytes, mediaType)
                : RequestBody.create(temp, mediaType);
        MultipartBody.Part part = MultipartBody.Part.createFormData("file", optimized.fileName(), body);
        return new PreparedImage(part, temp);
    }

    private byte[] readBounded(@NonNull Uri uri, long maxBytes) throws IOException {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) {
                throw new IOException("Note image is unreadable");
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            long total = 0L;
            int read;
            while ((read = input.read(chunk)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new NotePhotoTooLargeException();
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    private record PreparedImage(MultipartBody.Part part, @Nullable File temporaryFile) { }

    private static final class NotePhotoTooLargeException extends IOException { }

    // A refresh of credentials keeps the epoch. Sign-out or another account
    // changes it and invalidates both outstanding reads and pending replies.
    public <T> Single<ApiResult<T>> request(long epoch, Function<SessionBoundRequest, Call<T>> call) {
        return session().flatMap(before -> {
            if (!isSession(before, epoch)) {
                return Single.just(sessionEnded());
            }
            return ApiResult.safeApiCall(call.apply(new SessionBoundRequest(epoch))).flatMap(result -> session()
                    .map(after -> isSession(after, epoch) ? result : sessionEnded()));
        });
    }

    private static boolean isSession(SessionSnapshot snapshot, long epoch) {
        return snapshot.getEpoch() == epoch && snapshot.admitsRefresh();
    }

    private static <T> ApiResult<T> sessionEnded() {
        return new ApiResult.HttpError<>(401, "UNAUTHORIZED");
    }
}
