package com.nexachat.feature.people;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Guards the People info dialog lifecycle: it is a view-owned AlertDialog, so it
 * must be tracked and dismissed in onDestroyView instead of leaking its window
 * across rotation.
 */
public final class PeopleInfoDialogContractTest {

    @Test
    public void infoDialogIsTrackedAndDismissedWithTheView() throws Exception {
        String source = read();
        int show = source.indexOf("private void showInfoDialog()");
        int afterShow = source.indexOf("private void openQrScanner()", show);
        assertTrue("showInfoDialog must exist", show >= 0 && afterShow > show);
        String method = source.substring(show, afterShow);
        assertTrue("info dialog must be registered with ViewDialogTracker",
                method.contains("dialogTracker.track(new MaterialAlertDialogBuilder("));
        assertTrue("PeopleFragment must own a ViewDialogTracker",
                source.contains("private final ViewDialogTracker dialogTracker = new ViewDialogTracker();"));
        int destroy = source.indexOf("public void onDestroyView()");
        int dismiss = source.indexOf("dialogTracker.dismissAll();", destroy);
        int clearBinding = source.indexOf("binding = null;", destroy);
        assertTrue("onDestroyView must dismiss tracked dialogs before dropping the binding",
                destroy >= 0 && dismiss > destroy && clearBinding > dismiss);
    }

    private static String read() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat/feature/people/ui/PeopleFragment.java"),
                Path.of("app/src/main/java/com/nexachat/feature/people/ui/PeopleFragment.java"),
                Path.of("android/app/src/main/java/com/nexachat/feature/people/ui/PeopleFragment.java")
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing PeopleFragment.java");
    }
}
