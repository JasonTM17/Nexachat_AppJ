package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
public final class ShortVideoCaptionRulesTest {

    @Test
    public void plainTruncatedPrefixGetsTheEllipsisAndSpacer() {
        assertEquals("\u2026\u00a0", ShortVideoCaptionRules.previewSuffix("Gom đồ bẩn"));
        assertEquals("\u2026\u00a0", ShortVideoCaptionRules.previewSuffix(""));
    }

    @Test
    public void prefixEndingInPunctuationGetsOnlyTheSpacer() {
        assertEquals("\u00a0", ShortVideoCaptionRules.previewSuffix("Gom đồ bẩn."));
        assertEquals("\u00a0", ShortVideoCaptionRules.previewSuffix("Gom đồ bẩn..."));
        assertEquals("\u00a0", ShortVideoCaptionRules.previewSuffix("Xong rồi…"));
        assertEquals("\u00a0", ShortVideoCaptionRules.previewSuffix("Thật không!"));
        assertEquals("\u00a0", ShortVideoCaptionRules.previewSuffix("Đi đâu?"));
    }

    @Test
    public void captionViewUsesTheSharedSuffixRule() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoCaptionView.java");
        assertTrue(source.contains("ShortVideoCaptionRules.previewSuffix(prefix)"));
        assertTrue("the view must not hardcode an unconditional ellipsis suffix",
                !source.contains("String suffix = \"…\\u00a0\""));
        assertTrue(source.contains("return ShortVideoCaptionRules.ELLIPSIS_SUFFIX;"));
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
