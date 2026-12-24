package com.nexachat.feature.group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import com.nexachat.feature.group.service.GroupInfoActions;
/** Architecture audit A1 low defect: group-info helper must not show dialogs/sheets after state save. */
public final class GroupInfoActionsStateSavedTest {

    @Test
    public void dialogGateRequiresAddedFragmentWithUnsavedState() {
        assertTrue(GroupInfoActions.canShowDialogs(true, false));
        assertFalse(GroupInfoActions.canShowDialogs(true, true));
        assertFalse(GroupInfoActions.canShowDialogs(false, false));
        assertFalse(GroupInfoActions.canShowDialogs(false, true));
    }

    @Test
    public void helperGuardsFragmentStateAndEveryDialogEntryPoint() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/group/service/GroupInfoActions.java");
        assertTrue(source.contains("canShowDialogs(fragment.isAdded(), fragment.isStateSaved())"));
        int guards = 0;
        int from = 0;
        while ((from = source.indexOf("if (!canShowDialogs()) return;", from)) >= 0) {
            guards++;
            from += 1;
        }
        assertEquals("scheduled sheet + description/photos/confirmation/pins/theme/timer", 7, guards);
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            File candidate = new File(prefix + relative);
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
