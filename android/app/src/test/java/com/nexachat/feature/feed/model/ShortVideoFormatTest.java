package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
public final class ShortVideoFormatTest {

    @Test
    public void exactCountsStayUnformattedBelowOneThousand() {
        assertEquals("0", ShortVideoFormat.compactCount(0));
        assertEquals("1", ShortVideoFormat.compactCount(1));
        assertEquals("999", ShortVideoFormat.compactCount(999));
        assertEquals("0", ShortVideoFormat.compactCount(-3));
    }

    @Test
    public void thousandsUseOneDecimalThenWholeK() {
        assertEquals("1K", ShortVideoFormat.compactCount(1_000));
        assertEquals("1.2K", ShortVideoFormat.compactCount(1_234));
        assertEquals("9.9K", ShortVideoFormat.compactCount(9_949));
        assertEquals("10K", ShortVideoFormat.compactCount(9_950));
        assertEquals("12K", ShortVideoFormat.compactCount(12_345));
        assertEquals("999K", ShortVideoFormat.compactCount(999_499));
        assertEquals("1M", ShortVideoFormat.compactCount(999_500));
    }

    @Test
    public void millionsUseOneDecimalThenWholeM() {
        assertEquals("1M", ShortVideoFormat.compactCount(1_000_000));
        assertEquals("1.2M", ShortVideoFormat.compactCount(1_234_567));
        assertEquals("9.9M", ShortVideoFormat.compactCount(9_949_999));
        assertEquals("10M", ShortVideoFormat.compactCount(9_950_000));
        assertEquals("12M", ShortVideoFormat.compactCount(12_345_678));
    }
}
