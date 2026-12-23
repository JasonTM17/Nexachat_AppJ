package com.nexachat.feature.chat.link;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import okhttp3.HttpUrl;

/**
 * Privacy policy for images in chat link-preview cards (audit M-07).
 *
 * <p>OpenGraph image URLs come from third-party pages. Loading them automatically
 * would reveal the viewer's IP address, viewing time and user agent to a host the
 * viewer never visited. Only images served by the configured API origin load
 * automatically; every other external image waits for an explicit tap.
 */
public final class LinkPreviewImagePolicy {

    public enum Mode {
        /** Not a safe http(s) image URL; show no image and issue no request. */
        NONE,
        /** Same origin as the API: safe to load with the card. */
        AUTO,
        /** External host: show a placeholder and fetch only after an explicit tap. */
        TAP_TO_LOAD
    }

    private LinkPreviewImagePolicy() {
    }

    @NonNull
    public static Mode modeFor(@Nullable String rawImageUrl) {
        if (LinkPreviewRepository.isTrustedPreviewImageUrl(rawImageUrl)) {
            return Mode.AUTO;
        }
        String normalized = LinkPreviewRepository.normalizeExternalHttpUrl(rawImageUrl);
        if (normalized == null) {
            return Mode.NONE;
        }
        return Mode.TAP_TO_LOAD;
    }

    @NonNull
    public static String hostLabel(@Nullable String rawImageUrl) {
        HttpUrl parsed = rawImageUrl == null ? null : HttpUrl.parse(rawImageUrl.trim());
        if (parsed == null || parsed.host().isEmpty() || !parsed.username().isEmpty()) {
            String normalized = LinkPreviewRepository.normalizeExternalHttpUrl(rawImageUrl);
            parsed = normalized == null ? null : HttpUrl.parse(normalized);
        }
        return parsed == null ? "" : parsed.host();
    }
}
