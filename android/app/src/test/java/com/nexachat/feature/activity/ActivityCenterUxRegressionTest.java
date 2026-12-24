package com.nexachat.feature.activity;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/** Guards Activity Center tap navigation and unread row styling against regressions. */
public final class ActivityCenterUxRegressionTest {

    @Test
    public void rowNavigationAndToolbarBackIgnoreRepeatTapsOnceDestinationChanged() throws Exception {
        String source = readSource("feature/activity/ui/ActivityFragment.java");
        assertFalse("contacts tab navigation must not bypass SafeNavigation duplicate-push checks",
                source.contains("nav.navigate(R.id.contactsFragment)"));
        assertTrue(source.contains("SafeNavigation.navigateIfAt"));
        assertTrue("navigation actions must verify the controller is still on activityFragment",
                source.contains("nav.getCurrentDestination().getId() == R.id.activityFragment"));
        assertTrue("toolbar back must not pop two entries on rapid double tap",
                source.contains("nav.navigateUp()") || source.contains(".navigateUp()"));

        int start = source.indexOf("private void openTarget(");
        int end = source.indexOf("private void showFriendRequest", start);
        assertTrue(start > 0 && end > start);
        String openTarget = source.substring(start, end);
        assertTrue(openTarget.contains("nav.navigate(R.id.postDetailFragment, args)"));
        assertTrue(openTarget.contains("nav.navigate(R.id.chatFragment, args)"));
        assertTrue(openTarget.contains("R.id.activityFragment"));
    }

    @Test
    public void unreadRowsUseBoldTextAndReadRowsUseNormalWeight() throws Exception {
        String adapter = readSource("feature/activity/adapter/ActivityAdapter.java");
        assertTrue(adapter.contains("textStyleFor(item.read())"));
        assertTrue(adapter.contains("Typeface.BOLD"));
        assertTrue(adapter.contains("Typeface.NORMAL"));
        assertTrue(adapter.contains("holder.text.setTypeface("));
    }

    private static String readSource(String relativeUnderMainJava) throws Exception {
        File[] candidates = new File[] {
                new File("src/main/java/com/nexachat/" + relativeUnderMainJava),
                new File("app/src/main/java/com/nexachat/" + relativeUnderMainJava),
                new File("android/app/src/main/java/com/nexachat/" + relativeUnderMainJava)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Missing source file: " + relativeUnderMainJava);
    }
}
