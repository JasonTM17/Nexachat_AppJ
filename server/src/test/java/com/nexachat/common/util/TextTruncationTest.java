package com.nexachat.common.util;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
public class TextTruncationTest {

    @Test
    public void handlesNullAndNonPositiveLimits() {
        assertThat(TextTruncation.truncateUtf16Safe(null, 10)).isNull();
        assertThat(TextTruncation.truncateUtf16Safe("hello", 0)).isEmpty();
        assertThat(TextTruncation.truncateUtf16Safe("hello", -3)).isEmpty();
    }

    @Test
    public void returnsInputUnchangedWithinLimitAndTruncatesAsciiCleanly() {
        assertThat(TextTruncation.truncateUtf16Safe("abc", 3)).isEqualTo("abc");
        assertThat(TextTruncation.truncateUtf16Safe("abcdef", 3)).isEqualTo("abc");
    }

    @Test
    public void backsOffBeforeDanglingHighSurrogatePair() {
        String withEmoji = "ab\uD83D\uDE00cd";
        assertThat(TextTruncation.truncateUtf16Safe(withEmoji, 3)).isEqualTo("ab");
        assertThat(TextTruncation.truncateUtf16Safe(withEmoji, 4)).isEqualTo("ab\uD83D\uDE00");
        assertThat(TextTruncation.truncateUtf16Safe("\uD83D\uDE00", 1)).isEmpty();
    }
}
