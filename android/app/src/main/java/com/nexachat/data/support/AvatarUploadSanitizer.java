package com.nexachat.data.support;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.media.ExifMetadataScrubber;
import com.nexachat.core.media.ImageCompressor;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
/**
 * Shared bounded reader and EXIF/GPS sanitizer for user and group avatar uploads.
 */
public final class AvatarUploadSanitizer {

    private static final int READ_BUFFER_BYTES = 64 * 1024;

    public static final class Payload {
        public final byte[] bytes;
        public final String mimeType;
        public final String fileName;

        public Payload(byte[] bytes, String mimeType, String fileName) {
            this.bytes = bytes;
            this.mimeType = mimeType;
            this.fileName = fileName;
        }
    }

    private AvatarUploadSanitizer() { }

    @Nullable
    public static Payload prepare(
            @NonNull Context context,
            @Nullable ImageCompressor imageCompressor,
            @NonNull Uri uri,
            @NonNull String fallbackName,
            int maxBytes) {
        byte[] raw = readBounded(context, uri, maxBytes);
        if (raw == null) {
            return null;
        }
        String mime = resolveMime(context, uri);
        String name = uri.getLastPathSegment() != null ? uri.getLastPathSegment() : fallbackName;
        try {
            if (imageCompressor != null) {
                ImageCompressor.Result compressed = imageCompressor.compress(raw, mime, name);
                if (compressed != null) {
                    byte[] outBytes;
                    try {
                        outBytes = compressed.bytes() != null
                                ? compressed.bytes()
                                : readFileBytes(compressed.file());
                    } finally {
                        if (compressed.file() != null && compressed.file().exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            compressed.file().delete();
                        }
                    }
                    if (outBytes != null) {
                        return new Payload(outBytes, compressed.mimeType(), compressed.fileName());
                    }
                }
            }
            byte[] stripped = ExifMetadataScrubber.stripLocationMetadata(raw, mime);
            return new Payload(stripped, mime, name);
        } catch (IOException | RuntimeException failure) {
            return null;
        }
    }

    @NonNull
    private static String resolveMime(@NonNull Context context, @NonNull Uri uri) {
        try {
            String mime = context.getContentResolver().getType(uri);
            return mime != null ? mime.toLowerCase(Locale.ROOT) : "image/jpeg";
        } catch (RuntimeException ignored) {
            return "image/jpeg";
        }
    }

    @Nullable
    private static byte[] readFileBytes(@Nullable File file) throws IOException {
        if (file == null || !file.isFile()) {
            return null;
        }
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) {
                    out.write(buf, 0, n);
                }
            }
            return out.toByteArray();
        }
    }

    @Nullable
    private static byte[] readBounded(@NonNull Context context, @NonNull Uri uri, int maxBytes) {
        try (InputStream input = context.getContentResolver().openInputStream(uri)) {
            if (input == null) {
                return null;
            }
            byte[] buffer = new byte[READ_BUFFER_BYTES];
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            int total = 0;
            while (true) {
                int read = input.read(buffer);
                if (read < 0) {
                    return output.toByteArray();
                }
                if (read == 0) {
                    int single = input.read();
                    if (single < 0) {
                        return output.toByteArray();
                    }
                    if (total == maxBytes) {
                        return null;
                    }
                    output.write(single);
                    total++;
                    continue;
                }
                if (total + read > maxBytes) {
                    return null;
                }
                output.write(buffer, 0, read);
                total += read;
            }
        } catch (IOException ignored) {
            return null;
        }
    }
}
