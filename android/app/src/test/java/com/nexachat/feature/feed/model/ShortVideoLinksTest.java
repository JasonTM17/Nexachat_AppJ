package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import com.nexachat.feature.feed.repository.FeedRepository;
public final class ShortVideoLinksTest {
    private static final String POST = "c1b21033-0942-4509-aded-231123db8adb";
    private static final String URL = "https://nexachat.io.vn/social/clip/" + POST;
    private static final String MEDIA = "/api/v1/feed/videos/5b5317e1-d3e3-4c08-8c01-18aa369a813a";

    @Test
    public void onlyTheOwnedClipLinkCanOpenChatMedia() {
        assertEquals(URL, ShortVideoLinks.shareUrl(POST.toUpperCase(Locale.ROOT)));
        assertEquals(POST, ShortVideoLinks.postId(URL + "/"));
        assertNull(ShortVideoLinks.postId(URL + "?token=invalid"));
        assertNull(ShortVideoLinks.postId(URL + "/extra"));
        assertNull(ShortVideoLinks.postId(URL.replace("nexachat.io.vn", "nexachat.io.vn.example.test")));
        assertNull(ShortVideoLinks.postId(URL.replace("https", "http")));
        assertNull(ShortVideoLinks.shareUrl("../" + POST));
    }

    @Test
    public void discoveryRequiresKnownMp4DurationWithinTheLimit() {
        assertTrue(ShortVideoLinks.eligible(post(MEDIA, 90_000)));
        assertFalse(ShortVideoLinks.eligible(post(MEDIA, null)));
        assertFalse(ShortVideoLinks.eligible(post(MEDIA, 0)));
        assertFalse(ShortVideoLinks.eligible(post(MEDIA, 90_001)));
        assertFalse(ShortVideoLinks.eligible(post("https://other.test" + MEDIA, 1_000)));
    }

    private static FeedRepository.Post post(String media, Integer duration) {
        return new FeedRepository.Post(POST, new FeedRepository.Author(null, "QA", null),
                "A caption", null, new FeedRepository.Video(media, "video/mp4", duration),
                null, null, 0, List.of(), false);
    }
}
