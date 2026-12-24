package com.nexachat.feature.feed.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
/**
 * Pure policy for the fullscreen profile photo viewer: which photos exist,
 * which page opens for the tapped photo, caption/pager bounds and the
 * per-page load/error/retry state machine. No Android dependencies so the
 * rules stay JVM-testable.
 */
public final class ProfilePhotoViewerRules {

    private ProfilePhotoViewerRules() {
    }

    /** The two public photos on an author profile sheet. */
    public enum PhotoKind {
        COVER,
        AVATAR
    }

    /** A resolvable photo in viewing order. */
    public static final class GalleryPhoto {
        private final PhotoKind kind;
        private final String url;

        public GalleryPhoto(@NonNull PhotoKind kind, @NonNull String url) {
            this.kind = Objects.requireNonNull(kind, "kind");
            this.url = Objects.requireNonNull(url, "url");
        }

        @NonNull public PhotoKind getKind() {
            return kind;
        }

        @NonNull public String getUrl() {
            return url;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof GalleryPhoto that)) {
                return false;
            }
            return kind == that.kind && url.equals(that.url);
        }

        @Override
        public int hashCode() {
            return Objects.hash(kind, url);
        }

        @NonNull
        @Override
        public String toString() {
            return kind + "=" + url;
        }
    }

    /**
     * Resolves the raw cover/avatar paths through the media URL policy (for
     * example {@code AppConfig::absoluteMediaUrl}) and keeps only photos that
     * produce a non-blank URL. Viewing order is cover then avatar.
     */
    @NonNull
    public static List<GalleryPhoto> buildGallery(
            @Nullable String coverPath,
            @Nullable String avatarPath,
            @NonNull Function<String, String> resolver) {
        List<GalleryPhoto> photos = new ArrayList<>(2);
        String cover = resolve(coverPath, resolver);
        if (cover != null) {
            photos.add(new GalleryPhoto(PhotoKind.COVER, cover));
        }
        String avatar = resolve(avatarPath, resolver);
        if (avatar != null) {
            photos.add(new GalleryPhoto(PhotoKind.AVATAR, avatar));
        }
        return photos;
    }

    /** True when tapping this photo can open the viewer. */
    public static boolean canOpen(@Nullable String path, @NonNull Function<String, String> resolver) {
        return resolve(path, resolver) != null;
    }

    /** Index of the tapped kind in the gallery, or -1 when that photo is not shown. */
    public static int startIndex(@NonNull List<GalleryPhoto> gallery, @Nullable PhotoKind tapped) {
        if (tapped == null) {
            return -1;
        }
        for (int index = 0; index < gallery.size(); index++) {
            if (gallery.get(index).getKind() == tapped) {
                return index;
            }
        }
        return -1;
    }

    /** Clamps a pager position into {@code 0..count-1}; returns 0 for an empty gallery. */
    public static int clampPage(int position, int count) {
        if (count <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(count - 1, position));
    }

    /** GONE caption title when the display name is blank. */
    @NonNull
    public static String captionTitle(@Nullable String displayName) {
        return displayName == null ? "" : displayName.trim();
    }

    /**
     * Page counter copy ("1 / 2"). Blank when only one photo exists so the
     * chrome stays quiet; built in code because digits and slash are
     * locale-neutral.
     */
    @NonNull
    public static String counterLabel(int page, int count) {
        if (count <= 1) {
            return "";
        }
        return (clampPage(page, count) + 1) + " / " + count;
    }

    @Nullable
    private static String resolve(@Nullable String path, @NonNull Function<String, String> resolver) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String resolved = resolver.apply(path);
        return resolved == null || resolved.isBlank() ? null : resolved;
    }

    /** Per-page image request phase. */
    public enum LoadPhase {
        LOADING,
        LOADED,
        ERROR
    }

    /**
     * Per-page request state with a generation token so a slow callback from a
     * superseded request (page rebound or retried) can never flip the visible
     * loading/error state.
     */
    public static final class LoadState {
        private LoadPhase phase = LoadPhase.LOADING;
        private long generation;

        /** Starts a new load and returns its token. */
        public long beginLoad() {
            generation++;
            phase = LoadPhase.LOADING;
            return generation;
        }

        /** Marks the request loaded; stale tokens are ignored. */
        public boolean succeed(long requestGeneration) {
            if (requestGeneration != generation) {
                return false;
            }
            phase = LoadPhase.LOADED;
            return true;
        }

        /** Marks the request failed; stale tokens are ignored. */
        public boolean fail(long requestGeneration) {
            if (requestGeneration != generation) {
                return false;
            }
            phase = LoadPhase.ERROR;
            return true;
        }

        /** Retry is only offered after the current request failed. */
        public boolean canRetry() {
            return phase == LoadPhase.ERROR;
        }

        public boolean isCurrent(long requestGeneration) {
            return requestGeneration == generation;
        }

        public LoadPhase phase() {
            return phase;
        }

        public void reset() {
            generation++;
            phase = LoadPhase.LOADING;
        }
    }
}
