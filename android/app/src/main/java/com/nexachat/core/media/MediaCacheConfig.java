package com.nexachat.core.media;

import androidx.annotation.NonNull;
import java.io.File;

/**
 * Internal media cache path and fetch policy.
 *
 * <p>The OkHttp disk cache is gone on purpose: it persisted decrypted attachment
 * bytes unencrypted (audit F-02), and OkHttp's cache format cannot be encrypted.
 * {@link MediaCacheRequestInterceptor} still forces {@code no-store} on every
 * request that is not a media read, so nothing but Glide's own bounded cache below
 * ever touches disk. {@link #OKHTTP_DIRECTORY_NAME} is kept only so app start and
 * account deletion still wipe the directory left behind by pre-hardening installs.
 */
public final class MediaCacheConfig {

    public static final long MAX_TOTAL_DISK_CACHE_BYTES = 2L * 1024L * 1024L * 1024L;
    /** Glide image disk cache ceiling: 1 GiB, half of the media budget. */
    public static final long GLIDE_DISK_CACHE_BYTES = MAX_TOTAL_DISK_CACHE_BYTES / 2L;
    /**
     * Ceiling for one inline media download (Glide image, video thumbnail range
     * fetch). Mirrors the server-side upload cap ({@code AttachmentRepository
     * .MAX_UPLOAD_BYTES} = 25 MiB): legitimate attachments never exceed it, so a
     * larger body — declared up front or observed mid-stream — is hostile.
     */
    public static final long MAX_MEDIA_FETCH_BYTES = 25L * 1024L * 1024L;
    public static final String GLIDE_DIRECTORY_NAME = "media-glide-cache";
    /**
     * Extracted video first frames, nested inside the Glide cache directory so the
     * existing session-boundary and account-deletion sweeps wipe them with the rest of
     * the media cache.
     */
    public static final String GLIDE_VIDEO_FRAME_DIR_NAME = "video-frames";
    public static final long GLIDE_VIDEO_FRAME_CACHE_BYTES = 128L * 1024L * 1024L;
    /** Legacy OkHttp media cache dir; wiped on app start and account deletion, never written. */
    public static final String OKHTTP_DIRECTORY_NAME = "media-okhttp-cache";
    /** Encrypted at-rest store for downloaded attachments (AES/GCM, keystore key). */
    public static final String ATTACHMENTS_DIR_NAME = "attachments";
    /** Transient decrypted working copies handed to viewers; wiped on app start. */
    public static final String ATTACHMENTS_TRANSIENT_DIR_NAME = "attachments-open";
    /** osmdroid tile cache; wiped at session boundaries since tiles reveal viewed areas. */
    public static final String OSM_TILE_DIRECTORY_NAME = "osm-tiles";

    private MediaCacheConfig() { }

    @NonNull
    public static File glideDirectory(@NonNull File cacheDirectory) {
        return new File(cacheDirectory, GLIDE_DIRECTORY_NAME);
    }

    @NonNull
    public static File okHttpDirectory(@NonNull File cacheDirectory) {
        return new File(cacheDirectory, OKHTTP_DIRECTORY_NAME);
    }

    @NonNull
    public static File videoFrameCacheDirectory(@NonNull File cacheDirectory) {
        return new File(glideDirectory(cacheDirectory), GLIDE_VIDEO_FRAME_DIR_NAME);
    }

    @NonNull
    public static File attachmentDirectory(@NonNull File cacheDirectory) {
        return new File(cacheDirectory, ATTACHMENTS_DIR_NAME);
    }

    @NonNull
    public static File transientAttachmentDirectory(@NonNull File cacheDirectory) {
        return new File(cacheDirectory, ATTACHMENTS_TRANSIENT_DIR_NAME);
    }
}
