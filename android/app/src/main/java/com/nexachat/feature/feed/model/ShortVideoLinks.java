package com.nexachat.feature.feed.model;

import androidx.annotation.Nullable;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.feature.feed.repository.FeedRepository;
public final class ShortVideoLinks {
    public static final String ARG_POST_ID = "clipPostId";
    public static final String ARG_SHARE_LINK = "shareClipUrl";
    public static final String ARG_RETURN_POST_ID = "returnClipId";
    private static final String ID = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
    private static final String PREFIX = "https://nexachat.io.vn/social/clip/";
    private static final Pattern POST_ID = Pattern.compile(ID, Pattern.CASE_INSENSITIVE);
    private static final Pattern SHARED_LINK = Pattern.compile(Pattern.quote(PREFIX) + "(" + ID + ")/?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern VIDEO_PATH = Pattern.compile("/api/v1/feed/videos/" + ID, Pattern.CASE_INSENSITIVE);

    private ShortVideoLinks() { }

    @Nullable public static String postId(@Nullable String link) {
        if (link == null) return null;
        Matcher match = SHARED_LINK.matcher(link);
        return match.matches() ? match.group(1).toLowerCase(Locale.ROOT) : null;
    }

    @Nullable public static String shareUrl(@Nullable String id) {
        String canonical = normalizePostId(id);
        return canonical == null ? null : PREFIX + canonical;
    }

    @Nullable public static String normalizePostId(@Nullable String id) {
        return id != null && POST_ID.matcher(id).matches() ? id.toLowerCase(Locale.ROOT) : null;
    }

    @Nullable public static String messagePostId(@Nullable ChatMessage message) {
        if (message == null || !"TEXT".equals(message.getType()) || message.isDeleted()
                || message.isDecryptFailed() || message.getStatus() == DeliveryStatus.SENDING
                || message.getStatus() == DeliveryStatus.FAILED) return null;
        String content = message.getContent();
        return postId(content == null ? null : content.strip());
    }

    public static boolean eligible(FeedRepository.Post post) {
        FeedRepository.Video video = post.video();
        return normalizePostId(post.id()) != null && video != null && "video/mp4".equals(video.mimeType())
                && video.durationMs() != null && video.durationMs() > 0 && video.durationMs() <= 90_000
                && video.url() != null && VIDEO_PATH.matcher(video.url()).matches();
    }
}
