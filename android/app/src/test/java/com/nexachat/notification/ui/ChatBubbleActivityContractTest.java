package com.nexachat.notification.ui;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Guards the chat bubble fix: the embedded conversation fragment must be
 * mounted on the main thread outside the admission locks, and the bubble
 * activity must apply the stored app locale like every other entry point.
 */
public final class ChatBubbleActivityContractTest {

    @Test
    public void bubbleAppliesTheStoredAppLocaleToItsBaseContext() throws Exception {
        String src = read();
        assertTrue("ChatBubbleActivity must override attachBaseContext",
                src.contains("protected void attachBaseContext("));
        assertTrue("attachBaseContext must wrap the base with AppLocaleManager",
                src.contains("AppLocaleManager.wrapContext(newBase)"));
    }

    @Test
    public void fragmentTransactionHappensOnTheMainThreadOutsideTheAdmissionLock() throws Exception {
        String src = read();
        int admission = src.indexOf("admission.runIfCurrent(");
        assertTrue("runIfCurrent must still gate the mount", admission >= 0);
        int subscribeOn = src.indexOf(".subscribeOn(", admission);
        assertTrue(subscribeOn > admission);
        String admissionBlock = src.substring(admission, subscribeOn);
        assertTrue("no FragmentTransaction may run inside the admission lock",
                !admissionBlock.contains("mountChat("));

        int observeOn = src.indexOf(".observeOn(AndroidSchedulers.mainThread())");
        assertTrue(observeOn > subscribeOn);
        int subscribe = src.indexOf(".subscribe(", observeOn);
        assertTrue(subscribe > observeOn);
        String mainBlock = src.substring(subscribe);
        assertTrue("mountChat must be called from the main-thread subscribe callback",
                mainBlock.contains("mountChat(request.getConversationId())"));
        assertTrue("a denied admission still finishes the bubble",
                mainBlock.contains("finish()"));
    }

    @Test
    public void stateSavedAdmissionDefersMountAndRetriesOnStart() throws Exception {
        String src = read();
        assertTrue("ChatBubbleActivity must remember the admitted conversation while state is saved",
                src.contains("pendingConversationId"));
        assertTrue("mountChat must report whether the transaction was deferred",
                src.contains("private boolean mountChat("));
        int callback = src.indexOf(".subscribe(admitted ->");
        int mount = src.indexOf("private boolean mountChat(", callback);
        assertTrue("admitted callback must precede mountChat helper", callback >= 0 && mount > callback);
        String mainBlock = src.substring(callback, mount);
        assertTrue("a deferred admitted mount must be stored for retry",
                mainBlock.contains("pendingConversationId = request.getConversationId();"));
        assertTrue("ChatBubbleActivity must retry a deferred mount on start",
                src.contains("protected void onStart()")
                        && src.contains("retryPendingMount();"));
        int retry = src.indexOf("private void retryPendingMount()");
        int destroy = src.indexOf("protected void onDestroy()", retry);
        assertTrue("retry helper must exist before onDestroy", retry >= 0 && destroy > retry);
        String retryBlock = src.substring(retry, destroy);
        assertTrue("retry must re-check state-saved before committing",
                retryBlock.contains("getSupportFragmentManager().isStateSaved()"));
        assertTrue("retry must mount the remembered conversation",
                retryBlock.contains("mountChat(pending)"));
    }

    private static String read() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat/notification/ui/ChatBubbleActivity.java"),
                Path.of("app/src/main/java/com/nexachat/notification/ui/ChatBubbleActivity.java"),
                Path.of("android/app/src/main/java/com/nexachat/notification/ui/ChatBubbleActivity.java")
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing ChatBubbleActivity.java");
    }
}
