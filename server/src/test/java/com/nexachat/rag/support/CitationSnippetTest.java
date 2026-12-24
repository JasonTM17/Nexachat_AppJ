package com.nexachat.rag.support;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
public class CitationSnippetTest {
    @Test
    public void keepsRawEvidenceCenteredAfterFoldingAndDoesNotSplitEmoji() {
        String content = "    abcdefgh" + " ".repeat(32) + "🙂Xabcdefg";
        assertThat(CitationSnippet.around(content, content.indexOf('X'), 6)).isEqualTo("… 🙂Xabc…");
        assertThat(CitationSnippet.around(null, 9, 5)).isEmpty();
    }
}
