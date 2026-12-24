package com.nexachat.feature.feed;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** The feed must re-evaluate visible video autoplay on entry, return, and list commit. */
public final class FeedAutoplayLifecycleContractTest {

    @Test
    public void feedReevaluatesAutoplayOnResumeShowAndListCommit() throws Exception {
        String source = read("com/nexachat/feature/feed/ui/PublicFeedFragment.java");
        assertTrue("onResume must re-evaluate autoplay",
                containsInMethod(source, "public void onResume()", "autoplayMostVisibleVideo"));
        assertTrue("returning from hidden must re-evaluate autoplay",
                containsInMethod(source, "public void onHiddenChanged(boolean hidden)",
                        "autoplayMostVisibleVideo"));
        int render = source.indexOf("private void render(@NonNull FeedViewModel.UiState state)");
        int submit = source.indexOf("adapter.submitList(", render);
        int callbackEnd = source.indexOf("});", submit);
        assertTrue(render >= 0 && submit > render && callbackEnd > submit);
        assertTrue("list commit must re-evaluate autoplay",
                source.substring(submit, callbackEnd).contains("autoplayMostVisibleVideo"));
    }

    private static boolean containsInMethod(String source, String signature, String needle) {
        int start = source.indexOf(signature);
        if (start < 0) {
            return false;
        }
        int next = source.indexOf("\n    @Override", start + signature.length());
        int brace = source.indexOf("\n    }", start);
        int end = next >= 0 ? next : brace;
        if (end < 0) {
            end = source.length();
        }
        return source.substring(start, end).contains(needle);
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
