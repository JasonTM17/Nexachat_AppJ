package com.nexachat.feature.archive.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
public final class ArchiveGridRulesTest {

    @Test
    public void phoneWidthsStayTwoUpAndWideScreensAddColumns() {
        assertEquals(2, ArchiveGridRules.spanCount(320));
        assertEquals(2, ArchiveGridRules.spanCount(360));
        assertEquals(2, ArchiveGridRules.spanCount(400));
        assertEquals(3, ArchiveGridRules.spanCount(480));
        assertEquals(3, ArchiveGridRules.spanCount(600));
        assertEquals(4, ArchiveGridRules.spanCount(640));
        assertEquals(5, ArchiveGridRules.spanCount(840));
        assertEquals(5, ArchiveGridRules.spanCount(1600));
    }

    @Test
    public void spanCountIsClampedAndToleratesMissingWidth() {
        assertEquals(2, ArchiveGridRules.spanCount(0));
        assertEquals(2, ArchiveGridRules.spanCount(-10));
        assertEquals(2, ArchiveGridRules.spanCount(10));
        assertEquals(5, ArchiveGridRules.spanCountForWidthPx(4000, 2.0f));
        assertEquals(4, ArchiveGridRules.spanCountForWidthPx(2000, 3.0f));
        assertEquals(2, ArchiveGridRules.spanCountForWidthPx(0, 0f));
    }

    @Test
    public void archiveFragmentUsesWidthAwareGridInsteadOfHardCodedTwoColumns() throws IOException {
        String source = new String(Files.readAllBytes(
                Path.of("src/main/java/com/nexachat/feature/archive/ui/ArchiveFragment.java")),
                StandardCharsets.UTF_8);
        assertFalse("archive media grid must not hard-code 2 columns",
                source.contains("new GridLayoutManager(requireContext(), 2)"));
        assertTrue(source.contains("ArchiveGridRules.spanCountForWidthPx("));
        assertTrue(source.contains("ArchiveGridRules.spanCount("));
        assertTrue("rotation/split-screen config changes refresh the span count",
                source.contains("public void onConfigurationChanged("));
        assertTrue(source.contains("grid.setSpanCount(spans)"));
        assertTrue(source.contains("addOnLayoutChangeListener("));
    }
}
