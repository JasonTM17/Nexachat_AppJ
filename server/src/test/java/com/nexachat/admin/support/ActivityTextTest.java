package com.nexachat.admin.support;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
public class ActivityTextTest {

    @Test
    public void collapsesWhitespaceAndTrims() {
        assertThat(ActivityText.snippet("  hello \n\t world   again  "))
                .isEqualTo("hello world again");
        assertThat(ActivityText.snippet("   \n\t ")).isNull();
        assertThat(ActivityText.snippet(null)).isNull();
    }

    @Test
    public void boundsTo140CharsWithoutSplittingSurrogatePairs() {
        String longText = "a".repeat(200);
        assertThat(ActivityText.snippet(longText)).hasSize(140);

        String emojiBoundary = "a".repeat(139) + "😀" + "tail";
        String snippet = ActivityText.snippet(emojiBoundary);
        assertThat(snippet).isEqualTo("a".repeat(139));
    }

    @Test
    public void keepsShortUnicodeTextIntact() {
        assertThat(ActivityText.snippet("  Chuyển   khoản ✨  "))
                .isEqualTo("Chuyển khoản ✨");
    }
}
