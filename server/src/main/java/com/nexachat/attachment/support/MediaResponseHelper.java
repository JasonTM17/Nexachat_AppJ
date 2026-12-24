package com.nexachat.attachment.support;

import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import java.net.URLConnection;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
/**
 * Shared media HTTP helpers closing {@link StorageService.StreamHandle} deterministically
 * if response assembly fails, resolving modern image/audio/video MIME types (including
 * {@code .webp}), and matching immutable ETag validators.
 */
public final class MediaResponseHelper {

    private static final Map<String, String> EXTENSION_MIME_OVERRIDES = Map.ofEntries(
            Map.entry("webp", "image/webp"),
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("bmp", "image/bmp"),
            Map.entry("mp4", "video/mp4"),
            Map.entry("m4a", "audio/mp4"),
            Map.entry("webm", "video/webm"),
            Map.entry("aac", "audio/aac"),
            Map.entry("ogg", "audio/ogg"),
            Map.entry("mp3", "audio/mpeg"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("txt", "text/plain")
    );

    private MediaResponseHelper() {
    }

    @FunctionalInterface
    public interface ResponseBuilder<T> {
        ResponseEntity<Resource> build(T handle);
    }

    /** Builds a streaming response and closes {@code handle} if header formatting throws. */
    public static <T extends AutoCloseable> ResponseEntity<Resource> respondSafely(
            T handle, ResponseBuilder<T> builder) {
        try {
            return builder.build(handle);
        } catch (Throwable failure) {
            closeSafely(handle, failure);
            throw failure;
        }
    }

    public static String resolveMimeType(String preferredMime, String storageKey) {
        if (preferredMime != null && !preferredMime.isBlank()) {
            return preferredMime;
        }
        return guessMimeTypeFromKey(storageKey);
    }

    public static String guessMimeTypeFromKey(String storageKey) {
        if (storageKey != null) {
            int dot = storageKey.lastIndexOf('.');
            if (dot >= 0 && dot < storageKey.length() - 1) {
                String ext = storageKey.substring(dot + 1).toLowerCase(Locale.ROOT);
                String mapped = EXTENSION_MIME_OVERRIDES.get(ext);
                if (mapped != null) {
                    return mapped;
                }
            }
            String guessed = URLConnection.guessContentTypeFromName(storageKey);
            if (guessed != null) {
                return guessed;
            }
        }
        return MediaType.APPLICATION_OCTET_STREAM_VALUE;
    }

    public static String strongEtag(UUID id, Instant createdAt) {
        if (createdAt == null) {
            return "\"" + id + "\"";
        }
        return "\"" + id + "-" + createdAt.toEpochMilli() + "\"";
    }

    /**
     * Strong entity tag for an immutable storage key whose bytes never change
     * (for example a server-generated {@code avatars/<uuid>.<ext>} key, where a
     * replacement upload writes a new key). The key already contains only
     * ETag-safe characters.
     */
    public static String strongEtagForStorageKey(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            throw new IllegalArgumentException("storageKey is required");
        }
        return "\"" + storageKey + "\"";
    }

    /** RFC 9110 If-None-Match weak/strong tag matcher. */
    public static boolean ifNoneMatchMatches(String ifNoneMatch, String strongEtag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank() || strongEtag == null) {
            return false;
        }
        for (String rawCandidate : ifNoneMatch.split(",")) {
            String candidate = rawCandidate.trim();
            if ("*".equals(candidate)) {
                return true;
            }
            if (candidate.startsWith("W/")) {
                candidate = candidate.substring(2).trim();
            }
            if (strongEtag.equals(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * RFC 9110 If-None-Match matcher restricted to explicit weak/strong
     * entity tags; a wildcard {@code *} never matches.
     *
     * <p>Use this before a derived representation (such as a resized image
     * variant) has been produced. An exact tag can only have come from a
     * prior successful response for that representation, so it may be
     * answered 304 without rendering; {@code *} only asserts that some
     * representation exists and must be evaluated against the representation
     * actually selected. Once the variant was rendered or found in cache,
     * callers may use {@link #ifNoneMatchMatches(String, String)} so a
     * renderable variant honors {@code *} with its real ETag.</p>
     */
    public static boolean ifNoneMatchExactMatches(String ifNoneMatch, String strongEtag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank() || strongEtag == null) {
            return false;
        }
        for (String rawCandidate : ifNoneMatch.split(",")) {
            String candidate = rawCandidate.trim();
            if ("*".equals(candidate)) {
                continue;
            }
            if (candidate.startsWith("W/")) {
                candidate = candidate.substring(2).trim();
            }
            if (strongEtag.equals(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static void closeSafely(AutoCloseable handle, Throwable failure) {
        if (handle == null) {
            return;
        }
        try {
            handle.close();
        } catch (Exception suppressed) {
            failure.addSuppressed(suppressed);
        }
    }
}
