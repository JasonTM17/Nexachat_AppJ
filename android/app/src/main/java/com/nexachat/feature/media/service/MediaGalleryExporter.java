package com.nexachat.feature.media.service;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
/**
 * One-tap Save-to-Gallery helper backing {@link MediaViewerFragment} on Android 10+ (API 29+)
 * via scoped {@link MediaStore} ({@code Pictures/NexaChat} and {@code Movies/NexaChat}).
 * Legacy API 26–28 devices and non-gallery attachments signal fallback to SAF {@code CreateDocument}.
 */
public final class MediaGalleryExporter {

    private static final String SUBFOLDER = "NexaChat";
    private static final int COPY_BUFFER_BYTES = 16 * 1024;

    private MediaGalleryExporter() {
    }

    public record Target(
            @NonNull Uri collectionUri,
            @NonNull String relativePath,
            @NonNull String fallbackExtension) {
    }

    /** Returns the MediaStore target for visual media, or {@code null} to fall back to SAF. */
    @Nullable
    public static Target resolveTarget(@Nullable String mimeType, int sdkInt) {
        if (sdkInt < Build.VERSION_CODES.Q || mimeType == null) {
            return null;
        }
        String normalized = mimeType.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("image/")) {
            return new Target(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_PICTURES + "/" + SUBFOLDER,
                    ".jpg");
        }
        if (normalized.startsWith("video/")) {
            return new Target(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_MOVIES + "/" + SUBFOLDER,
                    ".mp4");
        }
        return null;
    }

    @VisibleForTesting
    @NonNull
    public static String resolveDisplayName(
            @Nullable String displayName,
            @NonNull File sourceFile,
            @NonNull String fallbackExtension) {
        String candidate = displayName != null && !displayName.isBlank()
                ? displayName.trim()
                : sourceFile.getName();
        candidate = candidate.replaceAll("[/\\\\]+", "_");
        if (candidate.isBlank()) {
            candidate = "nexachat_media" + fallbackExtension;
        } else if (!candidate.contains(".")) {
            candidate = candidate + fallbackExtension;
        }
        return candidate;
    }

    /**
     * Copies {@code sourceFile} into the device's gallery via {@link MediaStore}.
     *
     * @return {@code true} if saved directly into MediaStore; {@code false} if the caller
     *         should launch the SAF document picker fallback (non-visual file or API &lt; 29).
     */
    public static boolean saveToGalleryOnIo(
            @NonNull Context context,
            @NonNull File sourceFile,
            @Nullable String mimeType,
            @Nullable String displayName) throws IOException {
        Target target = resolveTarget(mimeType, Build.VERSION.SDK_INT);
        if (target == null) {
            return false;
        }
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME,
                resolveDisplayName(displayName, sourceFile, target.fallbackExtension()));
        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, target.relativePath());
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri itemUri = resolver.insert(target.collectionUri(), values);
        if (itemUri == null) {
            throw new IOException("MediaStore failed to allocate destination entry");
        }
        boolean committed = false;
        try {
            try (InputStream in = new FileInputStream(sourceFile);
                 OutputStream out = resolver.openOutputStream(itemUri)) {
                if (out == null) {
                    throw new IOException("Unavailable MediaStore output stream");
                }
                byte[] buffer = new byte[COPY_BUFFER_BYTES];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
            ContentValues completed = new ContentValues();
            completed.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(itemUri, completed, null, null);
            committed = true;
            return true;
        } finally {
            if (!committed) {
                try {
                    resolver.delete(itemUri, null, null);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }
}
