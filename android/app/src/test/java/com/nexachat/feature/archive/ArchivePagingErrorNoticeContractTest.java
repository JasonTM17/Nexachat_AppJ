package com.nexachat.feature.archive;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/**
 * Paging failures are tracked per tab: a failure on one archive tab must not
 * silence the retry snackbar of another tab that failed with the same kind.
 */
public final class ArchivePagingErrorNoticeContractTest {

    @Test
    public void pagingErrorNoticeIsKeyedByTabAndFailureKind() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/archive/ui/ArchiveFragment.java");
        assertTrue("the last reported paging error remembers which tab reported it",
                source.contains("private ArchiveType lastPagingErrorType;"));
        String render = source.substring(source.indexOf("private void render("));
        int condition = render.indexOf("page.getError() != lastPagingError");
        assertTrue(condition >= 0);
        String around = render.substring(condition, condition + 260);
        assertTrue("switching to a tab with the same failure kind reports its own error once",
                around.contains("|| nextState.getSelectedType() != lastPagingErrorType"));
        assertTrue("the reported error is stored together with the tab",
                render.contains("lastPagingErrorType = page.getError() == null ? null : nextState.getSelectedType();"));
        int onDestroy = source.indexOf("public void onDestroyView()");
        assertTrue(onDestroy >= 0);
        String teardown = source.substring(onDestroy);
        assertTrue("view teardown clears the remembered error so a rebuilt view can report it",
                teardown.contains("lastPagingError = null;")
                        && teardown.contains("lastPagingErrorType = null;"));
        assertFalse("the old failure-kind-only comparison must be gone",
                source.contains("page.getError() != null && page.getError() != lastPagingError)"));
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
