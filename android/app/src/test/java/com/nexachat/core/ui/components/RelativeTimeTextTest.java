package com.nexachat.core.ui.components;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
public final class RelativeTimeTextTest {

    private static final long NOW = 1_771_997_600_000L;

    @Test
    public void underAMinuteUsesTheSharedJustNowLabel() {
        assertTrue(RelativeTimeText.isJustNow(NOW, NOW));
        assertTrue(RelativeTimeText.isJustNow(NOW - 59_999L, NOW));
        assertTrue("clock skew slightly ahead is still just now",
                RelativeTimeText.isJustNow(NOW + 5_000L, NOW));
        assertEquals("Just now", RelativeTimeText.justNowLabel(NOW - 10_000L, NOW, "Just now"));
        assertEquals("Vừa xong", RelativeTimeText.justNowLabel(NOW - 1L, NOW, "Vừa xong"));
    }

    @Test
    public void futureSkewIsBoundedSoLargerFutureOffsetsReachNextLabels() {
        assertTrue(RelativeTimeText.isJustNow(NOW + 30_000L, NOW));
        assertFalse(RelativeTimeText.isJustNow(NOW + 30_001L, NOW));
        assertFalse("minutes/hours ahead must not collapse to just now",
                RelativeTimeText.isJustNow(NOW + 3_600_000L, NOW));
        assertNull(RelativeTimeText.justNowLabel(NOW + 3_600_000L, NOW, "Just now"));
    }

    @Test
    public void atAMinuteOrInvalidFallsBack() {
        assertFalse(RelativeTimeText.isJustNow(NOW - 60_000L, NOW));
        assertFalse("missing/malformed instants never read just now",
                RelativeTimeText.isJustNow(0L, NOW));
        assertFalse(RelativeTimeText.isJustNow(-10L, NOW));
        assertNull(RelativeTimeText.justNowLabel(NOW - 60_000L, NOW, "Just now"));
        assertNull(RelativeTimeText.justNowLabel(0L, NOW, "Just now"));
    }

    @Test
    public void justNowWindowMatchesChatTimeRules() {
        assertEquals(ChatTimeRules.isJustNow(NOW - 59_999L, NOW),
                RelativeTimeText.isJustNow(NOW - 59_999L, NOW));
        assertEquals(ChatTimeRules.isJustNow(NOW - 60_000L, NOW),
                RelativeTimeText.isJustNow(NOW - 60_000L, NOW));
        assertTrue(ChatTimeRules.isJustNow(NOW - 59_999L, NOW));
        assertFalse(ChatTimeRules.isJustNow(NOW - 60_000L, NOW));
    }

    @Test
    public void everyRelativeListAdapterUsesTheSharedHelper() throws Exception {
        String[] adapters = {
                "src/main/java/com/nexachat/feature/activity/adapter/ActivityAdapter.java",
                "src/main/java/com/nexachat/feature/notices/adapter/NoticeAdapter.java",
                "src/main/java/com/nexachat/feature/feed/adapter/PostAdapter.java",
                "src/main/java/com/nexachat/feature/feed/adapter/CommentAdapter.java"
        };
        for (String adapter : adapters) {
            String source = read(adapter);
            assertTrue(adapter + " must format via RelativeTimeText",
                    source.contains("RelativeTimeText.format"));
            assertFalse(adapter + " must not call DateUtils relative time directly",
                    source.contains("DateUtils.getRelativeTimeSpanString"));
        }
        String helper = read("src/main/java/com/nexachat/core/ui/components/RelativeTimeText.java");
        assertTrue("older timestamps must format with the context locale via ICU",
                helper.contains("RelativeDateTimeFormatter.getInstance(locale)")
                        && helper.contains("getConfiguration().getLocales()"));
        assertTrue("future instants beyond clock skew must use ICU Direction.NEXT",
                helper.contains("Direction.NEXT") && helper.contains("FUTURE_SKEW_TOLERANCE_MS"));
        assertFalse("non-context DateUtils.getRelativeTimeSpanString mixes default locale",
                helper.contains("DateUtils.getRelativeTimeSpanString("));
        String en = read("src/main/res/values/strings.xml");
        String vi = read("src/main/res/values-vi/strings.xml");
        assertTrue(en.contains("name=\"time_just_now\">Just now<"));
        assertTrue(vi.contains("name=\"time_just_now\">Vừa xong<"));
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
