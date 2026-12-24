package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
public final class OverflowMenuLayoutTest {

    @Test
    public void snapsViewportToLastFullyVisibleRowWhenListOverflows() {
        // 1238px viewport with 84px rows: row 15 is cut (1260 > 1238); 14 full rows end at 1176.
        int[] bottoms = new int[16];
        for (int i = 0; i < bottoms.length; i++) bottoms[i] = (i + 1) * 84;
        assertEquals(1176, OverflowMenuLayout.snapHeightToWholeRows(1238, bottoms));
    }

    @Test
    public void snapsUsingVariableRowHeightsAtLargeFont() {
        int[] bottoms = { 100, 230, 360, 520, 680, 800 };
        assertEquals(520, OverflowMenuLayout.snapHeightToWholeRows(600, bottoms));
    }

    @Test
    public void leavesViewportUntouchedWhenNoRowIsClipped() {
        assertEquals(500, OverflowMenuLayout.snapHeightToWholeRows(500, new int[] { 84, 168, 252 }));
        assertEquals(1238, OverflowMenuLayout.snapHeightToWholeRows(1238, new int[] { 84, 168 }));
    }

    @Test
    public void fallsBackToOriginalHeightWhenNoFullRowFits() {
        assertEquals(40, OverflowMenuLayout.snapHeightToWholeRows(40, new int[] { 80, 160 }));
        assertEquals(0, OverflowMenuLayout.snapHeightToWholeRows(0, new int[] { 84 }));
        assertEquals(300, OverflowMenuLayout.snapHeightToWholeRows(300, new int[0]));
    }

    @Test
    public void overflowMenuLaunchesScrollableBottomSheetWithPolicyDispatch() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/chat/ui/ChatFragment.java");
        int start = source.indexOf("private void showMoreOptions()");
        assertTrue("the flat AlertDialog helper must be gone",
                source.indexOf("private void configureOverflowList") < 0);
        assertTrue(start >= 0);
        int end = source.indexOf("private void onChatMenuItemSelected", start);
        String body = source.substring(start, end);
        assertTrue("overflow labels must stay policy-backed in showMoreOptions",
                body.contains("ChatMenuPolicy.items("));
        assertTrue("the overflow menu must launch the options bottom sheet",
                body.contains("ChatOverflowSheet.newInstance(items, flags)")
                        && body.contains("sheet.show(getChildFragmentManager(), ChatOverflowSheet.TAG)"));
        assertTrue("sheet picks must route through the existing menu dispatch",
                body.contains("onChatMenuItemSelected(items.get(which).action(), flags)"));
        assertFalse("the flat AlertDialog item list must be gone", body.contains("setItems("));

        String sheet = read("src/main/java/com/nexachat/feature/chat/ui/ChatOverflowSheet.java");
        assertTrue("the sheet list must scroll with fading edge and scrollbar",
                sheet.contains("setVerticalFadingEdgeEnabled(true)")
                        && sheet.contains("setVerticalScrollBarEnabled(true)"));
        assertTrue("the sheet must cap its scroll area to the screen budget",
                sheet.contains("ChatOverflowMetrics.scrollHeightPx("));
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
