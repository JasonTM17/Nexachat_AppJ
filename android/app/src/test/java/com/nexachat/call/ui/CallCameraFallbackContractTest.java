package com.nexachat.call.ui;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Source guard for the camera-less video-call fallback on both call paths. */
public final class CallCameraFallbackContractTest {

    @Test
    public void outgoingVideoRequestsOfferVoiceWhenNoCameraIsUsable() throws Exception {
        String source = read("CallActivity.java");
        assertTrue("outgoing requests must resolve camera availability from devices",
                source.contains("deviceHasCamera = detectCameraHardware();"));
        assertTrue("a video request without a camera must offer voice",
                source.contains("CallCameraPolicy.shouldOfferVoiceOnly(videoRequest, deviceHasCamera)"));
        assertTrue("the no-camera fallback must be an explicit dialog",
                source.contains("showNoCameraFallbackDialog();"));
        assertTrue("the fallback must switch the requested media type to audio",
                source.contains("requestedMediaType = CallMediaType.AUDIO;"));
    }

    @Test
    public void incomingVideoOffersOfferVoiceWhenNoCameraIsUsable() throws Exception {
        String source = read("IncomingCallActivity.java");
        assertTrue("incoming offers must resolve camera availability from devices",
                source.contains("boolean hasCamera = detectCameraHardware();"));
        assertTrue("a video offer without a camera must offer voice",
                source.contains("CallCameraPolicy.shouldOfferVoiceOnly(videoOffer, hasCamera)"));
        assertTrue("the no-camera fallback must be an explicit dialog",
                source.contains("showNoCameraFallbackDialog();"));
        assertTrue("declining the no-camera fallback must decline the call without a mic error",
                source.contains("declineNoCameraAnswer()"));
        assertTrue("answering as voice must mark the accept as voice-only",
                source.contains("acceptAsVoiceOnly = true;"));
    }

    private static String read(String file) throws IOException {
        return new String(Files.readAllBytes(
                Path.of("src/main/java/com/nexachat/call/ui", file)),
                StandardCharsets.UTF_8);
    }
}
