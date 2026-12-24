package com.nexachat.feature.feed;

import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Source guard for closing/discarding the composer while a post request is in flight. */
public final class PostComposeCloseGuardContractTest {

    @Test
    public void closingIsBlockedWhileARequestIsInFlight() throws Exception {
        String source = new String(Files.readAllBytes(
                Path.of("src/main/java/com/nexachat/feature/feed/ui/PostComposeFragment.java")),
                StandardCharsets.UTF_8);

        int method = source.indexOf("private void requestClose()");
        assertTrue("requestClose() must exist", method >= 0);
        int nextMethod = source.indexOf("private void showDiscardConfirm()", method);
        assertTrue("requestClose must be followed by showDiscardConfirm", nextMethod > method);
        String requestClose = source.substring(method, nextMethod);
        int busyGuard = requestClose.indexOf("state.isBusy()");
        int discard = requestClose.indexOf("showDiscardConfirm()");
        assertTrue("requestClose must check the busy state before offering discard",
                busyGuard >= 0 && discard > busyGuard);
        assertTrue("a busy close attempt must explain why it is blocked",
                requestClose.contains("R.string.feed_compose_busy_wait"));
        assertTrue("Back must still be intercepted while the submit is busy",
                source.contains("viewModel.hasDraft() || state.isBusy()"));
    }
}
