package com.nexachat.core.network.client;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
/**
 * Streams a local cache {@link File} directly to a presigned S3 PUT URL using the
 * clean {@link UploadOkHttpClient} (high write/read timeouts, zero Nexa auth headers),
 * reporting live wire byte progress through {@link ProgressRequestBody}.
 */
@Singleton
public final class PresignDirectUploader {

    private final OkHttpClient uploadClient;

    @Inject
    public PresignDirectUploader(@UploadOkHttpClient @NonNull OkHttpClient uploadClient) {
        this.uploadClient = Objects.requireNonNull(uploadClient, "uploadClient");
    }

    public static final class DirectPutHttpException extends IOException {
        private final int httpStatus;

        public DirectPutHttpException(int httpStatus) {
            super("Presigned PUT failed with HTTP " + httpStatus);
            this.httpStatus = httpStatus;
        }

        public int getHttpStatus() {
            return httpStatus;
        }
    }

    public void putFile(
            @NonNull String uploadUrl,
            @Nullable Map<String, String> requiredHeaders,
            @NonNull File file,
            @NonNull String mimeType,
            @Nullable ProgressRequestBody.ProgressListener onProgress) throws IOException {
        MediaType mediaType = MediaType.parse(mimeType);
        RequestBody fileBody = RequestBody.create(file, mediaType);
        RequestBody body = onProgress == null
                ? fileBody
                : new ProgressRequestBody(fileBody, onProgress);

        Request.Builder request = new Request.Builder()
                .url(uploadUrl)
                .put(body);
        if (requiredHeaders != null) {
            for (Map.Entry<String, String> entry : requiredHeaders.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    request.header(entry.getKey(), entry.getValue());
                }
            }
        }
        try (Response response = uploadClient.newCall(request.build()).execute()) {
            if (!response.isSuccessful()) {
                throw new DirectPutHttpException(response.code());
            }
        }
    }
}
