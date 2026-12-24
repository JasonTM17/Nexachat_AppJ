package com.nexachat.feature.inbox;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.Test;
public final class InboxLabelRefreshWiringTest {
    @Test
    public void pullToRefreshRequestsTheSelectedLabelOtherwiseTheRegularInbox() throws Exception {
        String path = "src/main/java/com/nexachat/feature/inbox/ui/InboxFragment.java";
        Path sourceFile = Stream.of(path, "app/" + path, "android/app/" + path)
                .map(Path::of)
                .filter(Files::isRegularFile)
                .findFirst()
                .orElseThrow();
        String source = new String(Files.readAllBytes(sourceFile), StandardCharsets.UTF_8);
        int start = source.indexOf("binding.swipeRefresh.setOnRefreshListener(");
        int end = source.indexOf("binding.inboxSearchPill.setOnClickListener(", start);
        assertTrue("Inbox must attach the pull-to-refresh listener", start >= 0 && end > start);
        String listener = source.substring(start, end);
        assertTrue("Pull-to-refresh must refresh the active label", listener.contains(
                "labelViewModel.retrySelectedFilter()"));
        assertTrue("Pull-to-refresh must still refresh the default inbox", listener.contains(
                "viewModel.refresh()"));
        assertTrue("Pull-to-refresh must still refresh Notes", listener.contains("notes.refresh()"));
    }
}
