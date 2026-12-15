package com.nexachat.call.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class CallMediaTypeTest {
    @Test
    public void parsesWireValuesWithoutCaseOrPaddingSensitivity() {
        assertEquals(CallMediaType.AUDIO, CallMediaType.parse("AUDIO"));
        assertEquals(CallMediaType.VIDEO, CallMediaType.parse("VIDEO"));
        assertEquals(CallMediaType.VIDEO, CallMediaType.parse(" video "));
    }

    @Test
    public void absentBlankOrUnknownWireValuesDefaultToAudio() {
        assertEquals(CallMediaType.AUDIO, CallMediaType.parse(null));
        assertEquals(CallMediaType.AUDIO, CallMediaType.parse(""));
        assertEquals(CallMediaType.AUDIO, CallMediaType.parse("   "));
        assertEquals(CallMediaType.AUDIO, CallMediaType.parse("HOLOGRAM"));
    }

    @Test
    public void orAudioNormalizesOnlyNull() {
        assertEquals(CallMediaType.AUDIO, CallMediaType.orAudio(null));
        assertEquals(CallMediaType.VIDEO, CallMediaType.orAudio(CallMediaType.VIDEO));
    }
}
