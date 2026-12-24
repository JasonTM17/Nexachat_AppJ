package com.nexachat.feature.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/** Guards the feed toolbar bell badge from vanishing on transient network failures or view recreation. */
public final class FeedActivityBadgeErrorStateTest {

    @Test
    public void nonSuccessUnreadCountResultKeepsExistingBadgeInsteadOfClearingToZero() throws Exception {
        String source = readFile("src/main/java/com/nexachat/feature/feed/ui/PublicFeedFragment.java");
        int start = source.indexOf("private void refreshActivityUnreadBadge()");
        int end = source.indexOf("private void applyActivityUnreadCount(", start);
        assertTrue(start > 0 && end > start);
        String slice = source.substring(start, end);
        assertFalse("HTTP/network errors must not be mapped to zero unread",
                slice.contains("? ok.getBody().count : 0L"));
        assertTrue(slice.contains("!(result instanceof ApiResult.Success"));
        assertFalse("Network failures must not overwrite the cached unread count",
                slice.contains("ignored -> viewModel.setLastKnownActivityUnread"));
    }

    @Test
    public void cachedUnreadCountSurvivesFeedViewRecreationAndRestoresBadgeInOnViewCreated() throws Exception {
        String fragment = readFile("src/main/java/com/nexachat/feature/feed/ui/PublicFeedFragment.java");
        int viewCreatedStart = fragment.indexOf("public void onViewCreated(");
        int viewCreatedEnd = fragment.indexOf("binding.feedCompose.setOnClickListener", viewCreatedStart);
        assertTrue(viewCreatedStart > 0 && viewCreatedEnd > viewCreatedStart);
        String viewCreated = fragment.substring(viewCreatedStart, viewCreatedEnd);
        assertTrue("Recreated feed view must render the cached unread count before any network response",
                viewCreated.contains("viewModel.getLastKnownActivityUnread()"));
        assertTrue(viewCreated.contains("applyActivityUnreadCount(viewModel.getLastKnownActivityUnread())"));

        int badgeStart = fragment.indexOf("private void refreshActivityUnreadBadge()");
        int badgeEnd = fragment.indexOf("private void labelActivityBell()", badgeStart);
        assertTrue(badgeStart > 0 && badgeEnd > badgeStart);
        String badgeSlice = fragment.substring(badgeStart, badgeEnd);
        assertTrue("Server-success unread count must update the ViewModel cache that survives onDestroyView",
                badgeSlice.contains("viewModel.setLastKnownActivityUnread(count)"));

        String vm = readFile("src/main/java/com/nexachat/feature/feed/viewmodel/FeedViewModel.java");
        assertTrue(vm.contains("public long getLastKnownActivityUnread()"));
        assertTrue(vm.contains("public void setLastKnownActivityUnread(long count)"));
        assertTrue(vm.contains("Math.max(0L, count)"));
    }

    private static String readFile(String relative) throws Exception {
        String[] prefixes = {"", "app/", "android/"};
        for (String prefix : prefixes) {
            File candidate = new File(prefix + relative);
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Source file not found: " + relative);
    }
}
