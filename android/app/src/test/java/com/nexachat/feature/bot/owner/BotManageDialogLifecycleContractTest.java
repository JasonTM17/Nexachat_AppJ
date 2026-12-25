package com.nexachat.feature.bot.owner;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Guards the bot-manage confirmation dialogs: they are view-owned AlertDialogs
 * and must be tracked and dismissed when the fragment stops or its view is
 * destroyed instead of leaking a window and stale controller callbacks.
 */
public final class BotManageDialogLifecycleContractTest {

    @Test
    public void confirmationDialogsAreTrackedAndDismissedWithTheView() throws Exception {
        String source = read();
        assertTrue("BotManageFragment must own a ViewDialogTracker",
                source.contains("private final ViewDialogTracker dialogTracker = new ViewDialogTracker();"));

        int show = source.indexOf("private void showConfirmation(");
        int confirm = source.indexOf("private void confirmAction(", show);
        assertTrue("showConfirmation must exist before confirmAction", show >= 0 && confirm > show);
        String method = source.substring(show, confirm);
        assertTrue("every confirmation dialog must be registered with ViewDialogTracker",
                !method.contains(".show();") && occurrences(method, ".show()") == 6
                        && occurrences(method, "dialogTracker.track(") == 6);
        assertFalse("confirmation buttons must not call the controller field without the null guard",
                method.contains("controller.confirm"));

        int back = source.indexOf("private void handleBack()");
        int fieldError = source.indexOf("private void showFieldError(", back);
        assertTrue("handleBack must exist before showFieldError", back >= 0 && fieldError > back);
        String backMethod = source.substring(back, fieldError);
        assertTrue("the discard-changes dialog must be tracked too",
                backMethod.contains("dialogTracker.track(") && !backMethod.contains(".show();"));

        int stop = source.indexOf("public void onStop()");
        int destroy = source.indexOf("public void onDestroyView()", stop);
        assertTrue("onStop and onDestroyView must exist", stop >= 0 && destroy > stop);
        String stopMethod = source.substring(stop, destroy);
        assertTrue("onStop must dismiss one-shot confirmations reset by controller.onBackground()",
                stopMethod.contains("dialogTracker.dismissAll();")
                        && stopMethod.indexOf("dialogTracker.dismissAll();")
                                < stopMethod.indexOf("super.onStop();"));

        int controllerNull = source.indexOf("controller = null;", destroy);
        int rootNull = source.indexOf("root = null;", destroy);
        int dismiss = source.indexOf("dialogTracker.dismissAll();", destroy);
        assertTrue("onDestroyView must dismiss tracked dialogs before dropping controller/root state",
                dismiss > destroy && controllerNull > dismiss && rootNull > dismiss);
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int index = text.indexOf(needle); index >= 0; index = text.indexOf(needle, index + 1)) {
            count++;
        }
        return count;
    }

    private static String read() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat/feature/bot/owner/ui/BotManageFragment.java"),
                Path.of("app/src/main/java/com/nexachat/feature/bot/owner/ui/BotManageFragment.java"),
                Path.of("android/app/src/main/java/com/nexachat/feature/bot/owner/ui/BotManageFragment.java")
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing BotManageFragment.java");
    }
}
