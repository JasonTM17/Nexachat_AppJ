package com.nexachat.core.media;

import android.content.Context;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.OpenableColumns;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;
import dagger.hilt.android.qualifiers.ApplicationContext;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import javax.inject.Inject;
import javax.inject.Singleton;

/**
 * Compresses picked or recorded videos to 720p H.264 (~1.25 Mbps) + AAC on-device using Media3
 * {@link Transformer} into an app cache {@link File} with zero full-file {@code byte[]} heap buffers.
 * Already compact clips ({@code <= 2 MiB} and {@code <= 720p}) take a fast-path streaming copy.
 * Every output, including fast-path and fallback copies, is passed through
 * {@link Mp4MetadataScrubber} so location/metadata boxes never reach the upload.
 */
@Singleton
public final class VideoCompressor {

    private static final Logger LOGGER = Logger.getLogger("VideoCompressor");

    public static final int TARGET_SHORT_SIDE_PX = 720;
    public static final int TARGET_VIDEO_BITRATE_BPS = 1_250_000;
    public static final long FAST_PATH_MAX_BYTES = 2L * 1024L * 1024L;
    private static final int BUFFER_BYTES = 64 * 1024;
    private static final long PROGRESS_POLL_MS = 120L;

    @FunctionalInterface
    public interface ProgressCallback {
        void onProgress(float fraction);
    }

    public record VideoProbe(
            int width,
            int height,
            long sizeBytes,
            @Nullable String mimeType,
            long durationMs) {
    }

    public record Result(
            @NonNull File file,
            long sizeBytes,
            @Nullable Long durationMs,
            boolean compressed) {
    }

    public interface Backend {
        @Nullable
        VideoProbe probe(@NonNull Uri sourceUri);

        void transcode(
                @NonNull Uri sourceUri,
                @NonNull File destinationFile,
                @Nullable ProgressCallback onProgress) throws IOException;

        void copyStream(
                @NonNull Uri sourceUri,
                @NonNull File destinationFile,
                long maxBytes,
                @Nullable ProgressCallback onProgress) throws IOException;
    }

    public static final class OversizeException extends IOException {
        private static final long serialVersionUID = 1L;

        public OversizeException(String message) {
            super(message);
        }
    }

    private final Backend backend;
    private final File temporaryDirectory;

    @Inject
    public VideoCompressor(@ApplicationContext @NonNull Context context) {
        this(new Media3Backend(context), new File(context.getCacheDir(), "media-uploads"));
    }

    @VisibleForTesting
    public VideoCompressor(@NonNull Backend backend, @NonNull File temporaryDirectory) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.temporaryDirectory = Objects.requireNonNull(temporaryDirectory, "temporaryDirectory");
    }

    /**
     * Compresses (or fast-path copies) {@code sourceUri} into a temporary MP4 file under cacheDir.
     * The caller owns deletion of the returned {@link Result#file()}.
     */
    @NonNull
    public Result compress(
            @NonNull Uri sourceUri,
            long maxOutputBytes,
            @Nullable ProgressCallback onProgress) throws IOException {
        Objects.requireNonNull(sourceUri, "sourceUri");
        if (maxOutputBytes <= 0L) {
            throw new IllegalArgumentException("maxOutputBytes must be positive");
        }
        Files.createDirectories(temporaryDirectory.toPath());
        File output = new File(temporaryDirectory, "vid-" + UUID.randomUUID() + ".mp4");
        boolean keepFile = false;
        try {
            VideoProbe probe = backend.probe(sourceUri);
            Long duration = probe != null && probe.durationMs() > 0L ? probe.durationMs() : null;
            if (shouldFastPath(probe)) {
                copySanitized(sourceUri, output, maxOutputBytes, onProgress);
                keepFile = true;
                return new Result(output, output.length(), duration, false);
            }
            try {
                backend.transcode(sourceUri, output, onProgress);
                Mp4MetadataScrubber.scrubInPlace(output);
                long encodedSize = output.length();
                if (encodedSize > 0L && encodedSize <= maxOutputBytes) {
                    if (onProgress != null) {
                        onProgress.onProgress(1f);
                    }
                    keepFile = true;
                    return new Result(output, encodedSize, duration, true);
                }
                if (encodedSize > maxOutputBytes) {
                    throw new OversizeException("Compressed video still exceeds limit: " + encodedSize);
                }
            } catch (OversizeException tooLarge) {
                throw tooLarge;
            } catch (IOException | RuntimeException transcodeFailure) {
                LOGGER.warning("Media3 transcode failed; checking bounded fallback copy");
                deleteQuietly(output);
                if (probe != null && probe.sizeBytes() > 0L && probe.sizeBytes() <= maxOutputBytes) {
                    copySanitized(sourceUri, output, maxOutputBytes, onProgress);
                    keepFile = true;
                    return new Result(output, output.length(), duration, false);
                }
                if (probe != null && probe.sizeBytes() > maxOutputBytes) {
                    throw new OversizeException("Source video exceeds ceiling after failed transcode");
                }
                if (transcodeFailure instanceof IOException io) {
                    throw io;
                }
                throw new IOException("Video compression failed", transcodeFailure);
            }
            throw new IOException("Video transcode produced empty output");
        } finally {
            if (!keepFile) {
                deleteQuietly(output);
            }
        }
    }

    /** Already 720p-or-smaller MP4 up to 2 MiB does not need a slow device re-encode. */
    @VisibleForTesting
    public static boolean shouldFastPath(@Nullable VideoProbe probe) {
        if (probe == null || probe.sizeBytes() <= 0L || probe.sizeBytes() > FAST_PATH_MAX_BYTES) {
            return false;
        }
        if (probe.width() <= 0 || probe.height() <= 0) {
            return false;
        }
        int shortSide = Math.min(probe.width(), probe.height());
        if (shortSide > TARGET_SHORT_SIDE_PX) {
            return false;
        }
        String mime = probe.mimeType();
        return mime == null || "video/mp4".equals(mime.toLowerCase(Locale.ROOT));
    }

    /**
     * Copies through the backend and scrubs ISO BMFF metadata boxes in place. Any malformed
     * container or failed rewrite throws, so unsanitized bytes are never returned for upload.
     */
    private void copySanitized(
            @NonNull Uri sourceUri,
            @NonNull File destinationFile,
            long maxBytes,
            @Nullable ProgressCallback onProgress) throws IOException {
        backend.copyStream(sourceUri, destinationFile, maxBytes, onProgress);
        Mp4MetadataScrubber.scrubInPlace(destinationFile);
    }

    /**
     * Resolves Media3 {@link Presentation#createForHeight(int)} target height so the short side is
     * scaled to {@link #TARGET_SHORT_SIDE_PX} (rounded even) without upscaling already small clips.
     * Returns {@code -1} when no scaling is needed.
     */
    @VisibleForTesting
    public static int resolveTargetHeightPx(int codedWidth, int codedHeight, int rotationDegrees) {
        if (codedWidth <= 0 || codedHeight <= 0) {
            return TARGET_SHORT_SIDE_PX;
        }
        int normalizedRotation = ((rotationDegrees % 360) + 360) % 360;
        boolean swapped = normalizedRotation == 90 || normalizedRotation == 270;
        int displayWidth = swapped ? codedHeight : codedWidth;
        int displayHeight = swapped ? codedWidth : codedHeight;
        int shortSide = Math.min(displayWidth, displayHeight);
        if (shortSide <= TARGET_SHORT_SIDE_PX) {
            return -1;
        }
        if (displayHeight <= displayWidth) {
            return TARGET_SHORT_SIDE_PX;
        }
        int scaledHeight = (int) Math.round((double) TARGET_SHORT_SIDE_PX * displayHeight / displayWidth);
        int evenHeight = (scaledHeight / 2) * 2;
        return Math.max(TARGET_SHORT_SIDE_PX, evenHeight);
    }

    private static void deleteQuietly(@Nullable File file) {
        if (file != null) {
            try {
                Files.deleteIfExists(file.toPath());
            } catch (IOException | SecurityException ignored) {
                file.deleteOnExit();
            }
        }
    }

    @OptIn(markerClass = UnstableApi.class)
    private static final class Media3Backend implements Backend {
        private final Context context;

        Media3Backend(@NonNull Context context) {
            this.context = context.getApplicationContext();
        }

        @Nullable
        @Override
        public VideoProbe probe(@NonNull Uri sourceUri) {
            long size = resolveSize(sourceUri);
            String mime = null;
            try {
                mime = context.getContentResolver().getType(sourceUri);
            } catch (Throwable ignored) {
            }
            int width = 0;
            int height = 0;
            long durationMs = 0L;
            try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
                retriever.setDataSource(context, sourceUri);
                width = parseIntOrZero(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                height = parseIntOrZero(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                durationMs = parseLongOrZero(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            } catch (Throwable ignored) {
            }
            return new VideoProbe(width, height, size, mime, durationMs);
        }

        @Override
        public void transcode(
                @NonNull Uri sourceUri,
                @NonNull File destinationFile,
                @Nullable ProgressCallback onProgress) throws IOException {
            HandlerThread thread = new HandlerThread("nexachat-video-transcode");
            thread.start();
            Looper looper = thread.getLooper();
            Handler handler = new Handler(looper);
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicReference<Transformer> transformerRef = new AtomicReference<>();

            int targetHeight = resolveDisplayTargetHeight(sourceUri);
            handler.post(() -> {
                try {
                    DefaultEncoderFactory encoderFactory = new DefaultEncoderFactory.Builder(context)
                            .setEnableFallback(true)
                            .setRequestedVideoEncoderSettings(new VideoEncoderSettings.Builder()
                                    .setBitrate(TARGET_VIDEO_BITRATE_BPS)
                                    .build())
                            .build();
                    Transformer transformer = new Transformer.Builder(context)
                            .setLooper(looper)
                            .setVideoMimeType(MimeTypes.VIDEO_H264)
                            .setAudioMimeType(MimeTypes.AUDIO_AAC)
                            .setEncoderFactory(encoderFactory)
                            .addListener(new Transformer.Listener() {
                                @Override
                                public void onCompleted(
                                        @NonNull androidx.media3.transformer.Composition composition,
                                        @NonNull ExportResult exportResult) {
                                    done.countDown();
                                }

                                @Override
                                public void onError(
                                        @NonNull androidx.media3.transformer.Composition composition,
                                        @NonNull ExportResult exportResult,
                                        @NonNull ExportException exportException) {
                                    failure.compareAndSet(null, exportException);
                                    done.countDown();
                                }
                            })
                            .build();
                    transformerRef.set(transformer);
                    EditedMediaItem edited = new EditedMediaItem.Builder(MediaItem.fromUri(sourceUri))
                            .setEffects(targetHeight > 0
                                    ? new Effects(List.of(), List.of(Presentation.createForHeight(targetHeight)))
                                    : Effects.EMPTY)
                            .build();
                    transformer.start(edited, destinationFile.getAbsolutePath());
                } catch (Throwable error) {
                    failure.compareAndSet(null, error);
                    done.countDown();
                }
            });

            ProgressHolder holder = new ProgressHolder();
            try {
                while (done.getCount() > 0) {
                    done.await(PROGRESS_POLL_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
                    if (done.getCount() > 0 && onProgress != null) {
                        handler.post(() -> {
                            Transformer active = transformerRef.get();
                            if (active != null
                                    && active.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                                float clamped = Math.max(0f, Math.min(1f, holder.progress / 100f));
                                onProgress.onProgress(clamped);
                            }
                        });
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                handler.post(() -> {
                    Transformer active = transformerRef.get();
                    if (active != null) {
                        active.cancel();
                    }
                });
                throw new IOException("Video transcode cancelled", interrupted);
            } finally {
                looper.quitSafely();
            }

            Throwable err = failure.get();
            if (err != null) {
                throw new IOException("Media3 export failed", err);
            }
        }

        @Override
        public void copyStream(
                @NonNull Uri sourceUri,
                @NonNull File destinationFile,
                long maxBytes,
                @Nullable ProgressCallback onProgress) throws IOException {
            try (InputStream in = context.getContentResolver().openInputStream(sourceUri)) {
                if (in == null) {
                    throw new IOException("Cannot open picked video");
                }
                long expectedTotal = Math.max(resolveSize(sourceUri), 0L);
                try (FileOutputStream out = new FileOutputStream(destinationFile)) {
                    byte[] buffer = new byte[BUFFER_BYTES];
                    long total = 0L;
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        total += read;
                        if (total > maxBytes) {
                            throw new OversizeException("Video exceeds limit of " + maxBytes + " bytes");
                        }
                        out.write(buffer, 0, read);
                        if (onProgress != null && expectedTotal > 0L) {
                            onProgress.onProgress(Math.min(1f, (float) total / (float) expectedTotal));
                        }
                    }
                    if (onProgress != null) {
                        onProgress.onProgress(1f);
                    }
                }
            }
        }

        private int resolveDisplayTargetHeight(@NonNull Uri uri) {
            int width = 0;
            int height = 0;
            int rotation = 0;
            try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
                retriever.setDataSource(context, uri);
                width = parseIntOrZero(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
                height = parseIntOrZero(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
                rotation = parseIntOrZero(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
            } catch (Throwable ignored) {
            }
            return resolveTargetHeightPx(width, height, rotation);
        }

        private long resolveSize(@NonNull Uri uri) {
            try (Cursor cursor = context.getContentResolver().query(uri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        return cursor.getLong(sizeIndex);
                    }
                }
            } catch (Throwable ignored) {
            }
            return -1L;
        }

        private static int parseIntOrZero(@Nullable String raw) {
            if (raw == null) return 0;
            try { return Integer.parseInt(raw.trim()); } catch (NumberFormatException ignored) { return 0; }
        }

        private static long parseLongOrZero(@Nullable String raw) {
            if (raw == null) return 0L;
            try { return Long.parseLong(raw.trim()); } catch (NumberFormatException ignored) { return 0L; }
        }
    }
}
