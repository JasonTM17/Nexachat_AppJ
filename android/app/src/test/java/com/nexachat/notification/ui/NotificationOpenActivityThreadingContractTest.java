package com.nexachat.notification.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Guards notification-link admission: the session/Room fence may only snapshot
 * conversation membership on the IO thread; Activity launches happen on the main
 * thread after the fence releases its locks.
 */
public final class NotificationOpenActivityThreadingContractTest {

    @Test
    public void activityLaunchesRunOnMainThreadAfterAdmissionLocksAreReleased() throws Exception {
        String source = read();

        int admit = source.indexOf("private AdmittedConversation admitConversation(");
        int record = source.indexOf("private record AdmittedConversation", admit);
        assertTrue("admitConversation snapshot helper must exist", admit >= 0 && record > admit);
        String admitMethod = source.substring(admit, record);
        assertTrue("admission must stay inside the session+transaction fence",
                admitMethod.contains("admission.runIfCurrent(")
                        && admitMethod.contains("conversation.getType()"));
        for (String forbidden : new String[]{"startActivity", "open(", "GroupCallActivity.start",
                "cancelIncoming", "prepareNotification", "prepareActivity"}) {
            assertFalse("admission snapshot must not run side effect: " + forbidden,
                    admitMethod.contains(forbidden));
        }

        String onCreate = between(source, "protected void onCreate(",
                "private void openMainOnStaleShortcut(");
        assertValidationSplit(onCreate, "open(request, admitted.group());", "onCreate");
        String join = between(source, "private void handleJoinGroupCall(",
                "private Single<Boolean> revalidate(");
        assertValidationSplit(join, "GroupCallActivity.start(", "handleJoinGroupCall");
        String joinMain = join.substring(join.indexOf(".observeOn(AndroidSchedulers.mainThread())"));
        assertTrue("joining must still cancel the incoming notification on the main thread",
                joinMain.contains("cancelIncoming(this, conversationId)"));
    }

    private static void assertValidationSplit(String body, String launchCall, String name) {
        int validation = body.indexOf("validation = revalidate(");
        int subscribeOn = body.indexOf(".subscribeOn(Schedulers.io())", validation);
        int observeOn = body.indexOf(".observeOn(AndroidSchedulers.mainThread())", subscribeOn);
        int subscribe = body.indexOf(".subscribe(", observeOn);
        assertTrue(name + " must keep the io -> main validation chain",
                validation >= 0 && subscribeOn > validation && observeOn > subscribeOn
                        && subscribe > observeOn);
        String ioBlock = body.substring(validation, subscribeOn);
        for (String forbidden : new String[]{"startActivity", "open(", "GroupCallActivity.start",
                "cancelIncoming", "prepareNotification"}) {
            assertFalse(name + " must not run " + forbidden + " inside the admission callable",
                    ioBlock.contains(forbidden));
        }
        String mainBlock = body.substring(observeOn);
        assertTrue(name + " must launch from the main-thread subscriber",
                mainBlock.contains(launchCall) && mainBlock.contains("finish()"));
    }

    private static String between(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        int end = source.indexOf(endMarker, start);
        if (start < 0 || end <= start) {
            throw new AssertionError("Missing method markers: " + startMarker + " .. " + endMarker);
        }
        return source.substring(start, end);
    }

    private static String read() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat/notification/ui/NotificationOpenActivity.java"),
                Path.of("app/src/main/java/com/nexachat/notification/ui/NotificationOpenActivity.java"),
                Path.of("android/app/src/main/java/com/nexachat/notification/ui/NotificationOpenActivity.java")
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing NotificationOpenActivity.java");
    }
}
