package com.nexachat.call.model;

import com.squareup.moshi.Moshi;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.call.core.CallSignal;
public final class CallFrameCodecTest {
    private static final String PUB_A =
            "BEIPIBV2RVmt3FsxtRUUygi2TeOiDCMDCADeQt37grTfah5yzyCT1MwxfJqmh0PAEb-TZLTzCOpGNV7cUtD-TPw";
    private static final String PUB_B =
            "BLGmWxlK4dMHiEx07KMjJPaukTit_nAIfF8VeBibVYl4u8Rv4bGZ5amN-2sYeojS8Ye1pTLXzAeGXmYBCIEQLz8";
    private final CallFrameCodec codec = new CallFrameCodec(new Moshi.Builder().build());

    @Test
    public void outgoingSdpUsesTheContractShapeAndRoundTripsFromServerEvent() {
        CallSignal outgoing = new CallSignal(
                CallSignal.Type.SDP,
                "call-1",
                new CallSignal.Sdp("offer", "v=0"),
                null);

        String encoded = codec.encodeSignal(outgoing);
        assertEquals(
                "{\"type\":\"SDP\",\"callId\":\"call-1\","
                        + "\"sdp\":{\"type\":\"offer\",\"description\":\"v=0\"},"
                        + "\"candidate\":null}",
                encoded);

        CallEvent event = codec.decodeEvent(
                "{\"eventType\":\"CALL_SDP\",\"callId\":\"call-1\","
                        + "\"conversationId\":\"conversation-1\","
                        + "\"fromUserId\":\"peer-1\","
                        + "\"serverTs\":\"2026-11-05T00:00:00Z\","
                        + "\"payload\":{\"type\":\"SDP\",\"callId\":\"call-1\","
                        + "\"sdp\":{\"type\":\"answer\",\"description\":\"v=1\"},"
                        + "\"candidate\":null}}");
        assertNotNull(event);
        assertEquals(CallEvent.Type.CALL_SDP, event.getType());
        assertEquals("call-1", event.getCallId());
        assertEquals("conversation-1", event.getConversationId());
        assertEquals("peer-1", event.getFromUserId());
        assertEquals("answer", event.getSignal().getSdp().getType());
        assertEquals("v=1", event.getSignal().getSdp().getDescription());
    }

    @Test
    public void outgoingIceUsesTheContractCandidateShape() {
        CallSignal outgoing = new CallSignal(
                CallSignal.Type.ICE,
                "call-2",
                null,
                new CallSignal.IceCandidate("audio", 0, "candidate:1"));

        assertEquals(
                "{\"type\":\"ICE\",\"callId\":\"call-2\",\"sdp\":null,"
                        + "\"candidate\":{\"sdpMid\":\"audio\",\"sdpMLineIndex\":0,"
                        + "\"candidate\":\"candidate:1\"}}",
                codec.encodeSignal(outgoing));

        CallEvent event = codec.decodeEvent(
                "{\"eventType\":\"CALL_ICE\",\"callId\":\"call-2\","
                        + "\"conversationId\":\"conversation-1\",\"fromUserId\":\"peer-1\","
                        + "\"serverTs\":\"2026-11-05T00:00:00Z\","
                        + "\"payload\":{\"type\":\"ICE\",\"callId\":\"call-2\","
                        + "\"sdp\":null,\"candidate\":{\"sdpMid\":\"audio\","
                        + "\"sdpMLineIndex\":0,\"candidate\":\"candidate:1\"}}}");
        assertNotNull(event);
        assertEquals(Integer.valueOf(0), event.getSignal().getCandidate().getSdpMLineIndex());
        assertEquals("candidate:1", event.getSignal().getCandidate().getCandidate());
    }

    @Test
    public void controlFrameKeepsNullPayloadFields() {
        assertEquals(
                "{\"type\":\"INVITE\",\"callId\":\"call-3\",\"sdp\":null,\"candidate\":null}",
                codec.encodeSignal(CallSignal.control(CallSignal.Type.INVITE, "call-3")));
    }

    @Test
    public void oversizedSdpAndCandidateAreRejectedBeforeSend() {
        String sdp = repeat('s', 16 * 1024 + 1);
        String candidate = repeat('c', 1025);
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.SDP, "call-1", new CallSignal.Sdp("offer", sdp), null)));
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.ICE, "call-1", null,
                new CallSignal.IceCandidate("audio", 0, candidate))));
    }

    @Test
    public void signalTypesRequireTheirMatchingPayloadOnly() {
        assertNull(codec.encodeSignal(new CallSignal(CallSignal.Type.SDP, "call-1", null, null)));
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.INVITE,
                "call-1",
                new CallSignal.Sdp("offer", "v=0"),
                null)));
    }

    @Test
    public void uncorrelatedSharedQueueErrorIsNotTreatedAsCallFailure() {
        assertNull(codec.decodeError("{\"code\":\"VALIDATION_FAILED\"}"));
        CallEvent error = codec.decodeError("{\"code\":\"CALL_STATE_INVALID\",\"callId\":\"call-1\"}");
        assertNotNull(error);
        assertEquals("CALL_STATE_INVALID", error.getErrorCode());
    }


    @Test
    public void videoInviteCarriesMediaTypeAndRoundTrips() {
        CallSignal invite = CallSignal.control(
                CallSignal.Type.INVITE, "call-9", CallMediaType.VIDEO);

        String encoded = codec.encodeSignal(invite);
        assertEquals(
                "{\"type\":\"INVITE\",\"callId\":\"call-9\",\"sdp\":null,"
                        + "\"candidate\":null,\"mediaType\":\"VIDEO\"}",
                encoded);

        CallEvent event = codec.decodeEvent(
                "{\"eventType\":\"CALL_INVITE\",\"callId\":\"call-9\","
                        + "\"conversationId\":\"conversation-1\",\"fromUserId\":\"peer-1\","
                        + "\"serverTs\":\"2026-11-15T00:00:00Z\","
                        + "\"payload\":{\"type\":\"INVITE\",\"callId\":\"call-9\","
                        + "\"sdp\":null,\"candidate\":null,\"mediaType\":\"VIDEO\"}}");
        assertNotNull(event);
        assertEquals(CallMediaType.VIDEO, event.getSignal().getMediaType());
    }

    @Test
    public void absentOrUnknownMediaTypeLeavesSignalAudioCompatible() {
        CallEvent absent = codec.decodeEvent(
                "{\"eventType\":\"CALL_INVITE\",\"callId\":\"call-10\","
                        + "\"payload\":{\"type\":\"INVITE\",\"callId\":\"call-10\","
                        + "\"sdp\":null,\"candidate\":null}}");
        assertNotNull(absent);
        assertNull(absent.getSignal().getMediaType());

        CallEvent unknown = codec.decodeEvent(
                "{\"eventType\":\"CALL_INVITE\",\"callId\":\"call-11\","
                        + "\"payload\":{\"type\":\"INVITE\",\"callId\":\"call-11\","
                        + "\"sdp\":null,\"candidate\":null,\"mediaType\":\"HOLOGRAM\"}}");
        assertNotNull(unknown);
        assertEquals(CallMediaType.AUDIO, unknown.getSignal().getMediaType());
    }

    @Test
    public void mediaTypeIsRejectedOnNonInviteFrames() {
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.END, "call-1", null, null, CallMediaType.VIDEO)));
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.ACCEPT, "call-1", null, null, CallMediaType.VIDEO)));
    }

    @Test
    public void inviteIgnoresAdditiveCallerIdentityAndE2eeFields() {
        CallEvent event = codec.decodeEvent(
                "{\"eventType\":\"CALL_INVITE\",\"callId\":\"call-12\","
                        + "\"conversationId\":\"conversation-1\",\"fromUserId\":\"peer-1\","
                        + "\"serverTs\":\"2026-12-15T00:00:00Z\","
                        + "\"e2eeEnabled\":true,"
                        + "\"callerDisplayName\":\"Quyen Ngoc\","
                        + "\"callerAvatarUrl\":\"https://cdn.example/q.png\","
                        + "\"payload\":{\"type\":\"INVITE\",\"callId\":\"call-12\","
                        + "\"sdp\":null,\"candidate\":null,\"mediaType\":\"VIDEO\","
                        + "\"callerDisplayName\":\"ignored\"}}");
        assertNotNull(event);
        assertEquals(CallEvent.Type.CALL_INVITE, event.getType());
        assertEquals("call-12", event.getCallId());
        assertEquals("conversation-1", event.getConversationId());
        assertEquals("peer-1", event.getFromUserId());
        assertEquals(CallMediaType.VIDEO, event.getSignal().getMediaType());
        assertTrue("conversation E2EE flag must be decoded from CALL_INVITE",
                event.isE2eeEnabled());
    }

    @Test
    public void inviteWithE2eeEmitsContractShapeAndRoundTripsFromServerEvent() {
        CallSignal invite = CallSignal.control(
                CallSignal.Type.INVITE,
                "call-e2ee",
                CallMediaType.VIDEO,
                CallSignal.E2ee.invite(1, List.of("android-v1"), PUB_A, false));
        String encoded = codec.encodeSignal(invite);
        assertEquals(
                "{\"type\":\"INVITE\",\"callId\":\"call-e2ee\",\"sdp\":null,"
                        + "\"candidate\":null,\"mediaType\":\"VIDEO\",\"e2ee\":{\"v\":1,"
                        + "\"modes\":[\"android-v1\"],\"pub\":\"" + PUB_A + "\","
                        + "\"required\":false}}",
                encoded);

        CallEvent event = codec.decodeEvent(
                "{\"eventType\":\"CALL_INVITE\",\"callId\":\"call-e2ee\","
                        + "\"conversationId\":\"conversation-1\",\"fromUserId\":\"peer-1\","
                        + "\"serverTs\":\"2026-12-25T00:00:00Z\","
                        + "\"payload\":{\"type\":\"INVITE\",\"callId\":\"call-e2ee\","
                        + "\"sdp\":null,\"candidate\":null,\"mediaType\":\"VIDEO\","
                        + "\"e2ee\":{\"v\":1,\"modes\":[\"web-v1\",\"android-v1\"],"
                        + "\"pub\":\"" + PUB_A + "\",\"required\":true}}}");
        assertNotNull(event);
        CallSignal signal = event.getSignal();
        assertNotNull(signal);
        CallSignal.E2ee e2ee = signal.getE2ee();
        assertNotNull(e2ee);
        assertEquals(Integer.valueOf(1), e2ee.getV());
        assertEquals(List.of("web-v1", "android-v1"), e2ee.getModes());
        assertEquals(PUB_A, e2ee.getPub());
        assertTrue(e2ee.isRequired());
        assertNull(e2ee.getMode());
        assertEquals(CallMediaType.VIDEO, signal.getMediaType());
    }

    @Test
    public void acceptWithE2eeEmitsContractShapeAndRoundTripsFromServerEvent() {
        CallSignal accept = CallSignal.control(
                CallSignal.Type.ACCEPT, "call-e2ee",
                CallSignal.E2ee.accept(1, "android-v1", PUB_B));
        assertEquals(
                "{\"type\":\"ACCEPT\",\"callId\":\"call-e2ee\",\"sdp\":null,"
                        + "\"candidate\":null,\"e2ee\":{\"v\":1,\"mode\":\"android-v1\","
                        + "\"pub\":\"" + PUB_B + "\"}}",
                codec.encodeSignal(accept));

        CallEvent event = codec.decodeEvent(
                "{\"eventType\":\"CALL_ACCEPTED\",\"callId\":\"call-e2ee\","
                        + "\"conversationId\":\"conversation-1\",\"fromUserId\":\"peer-1\","
                        + "\"serverTs\":\"2026-12-25T00:00:00Z\","
                        + "\"payload\":{\"type\":\"ACCEPT\",\"callId\":\"call-e2ee\","
                        + "\"sdp\":null,\"candidate\":null,"
                        + "\"e2ee\":{\"v\":1,\"mode\":\"android-v1\",\"pub\":\"" + PUB_B + "\"}}}");
        assertNotNull(event);
        CallSignal.E2ee e2ee = event.getSignal().getE2ee();
        assertNotNull(e2ee);
        assertEquals(Integer.valueOf(1), e2ee.getV());
        assertEquals("android-v1", e2ee.getMode());
        assertEquals(PUB_B, e2ee.getPub());
        assertNull(e2ee.getModes());
        assertNull(e2ee.getRequired());
        assertFalse(e2ee.isRequired());
    }

    @Test
    public void controlFramesWithoutE2eeStayByteIdentical() {
        assertEquals(
                "{\"type\":\"ACCEPT\",\"callId\":\"call-4\",\"sdp\":null,\"candidate\":null}",
                codec.encodeSignal(CallSignal.control(CallSignal.Type.ACCEPT, "call-4")));
        assertEquals(
                "{\"type\":\"END\",\"callId\":\"call-4\",\"sdp\":null,\"candidate\":null}",
                codec.encodeSignal(CallSignal.control(CallSignal.Type.END, "call-4")));
    }

    @Test
    public void invalidE2eeFramesAreRejectedBeforeSend() {
        List<String> tooManyModes = Arrays.asList(
                "web-v1", "android-v1", "web-v1", "android-v1", "web-v1");
        CallSignal.E2ee[] invalidOffers = new CallSignal.E2ee[] {
                CallSignal.E2ee.invite(2, List.of("android-v1"), PUB_A, false),
                CallSignal.E2ee.invite(0, List.of("android-v1"), PUB_A, false),
                new CallSignal.E2ee(null, List.of("android-v1"), null, PUB_A, false),
                CallSignal.E2ee.invite(1, List.of(), PUB_A, false),
                CallSignal.E2ee.invite(1, null, PUB_A, false),
                CallSignal.E2ee.invite(1, tooManyModes, PUB_A, false),
                CallSignal.E2ee.invite(1, List.of("android-v1", "android-v1"), PUB_A, false),
                CallSignal.E2ee.invite(1, List.of("hologram-v1"), PUB_A, false),
                CallSignal.E2ee.invite(1, Arrays.asList("android-v1", null), PUB_A, false),
                CallSignal.E2ee.invite(1, List.of("android-v1"), null, false),
                CallSignal.E2ee.invite(1, List.of("android-v1"), "short", false),
                CallSignal.E2ee.invite(1, List.of("android-v1"), PUB_A + "A", false),
                CallSignal.E2ee.invite(1, List.of("android-v1"), flipLastChar(PUB_A), false),
                new CallSignal.E2ee(1, List.of("android-v1"), "android-v1", PUB_A, false)
        };
        for (CallSignal.E2ee offer : invalidOffers) {
            assertNull("offer must be rejected: " + offer.getV(),
                    codec.encodeSignal(CallSignal.control(CallSignal.Type.INVITE, "call-1", offer)));
        }

        CallSignal.E2ee[] invalidAnswers = new CallSignal.E2ee[] {
                CallSignal.E2ee.accept(2, "android-v1", PUB_B),
                CallSignal.E2ee.accept(1, null, PUB_B),
                CallSignal.E2ee.accept(1, "hologram-v1", PUB_B),
                CallSignal.E2ee.accept(1, "android-v1", null),
                CallSignal.E2ee.accept(1, "android-v1", PUB_B.substring(0, 86)),
                CallSignal.E2ee.accept(1, "android-v1", flipLastChar(PUB_B)),
                new CallSignal.E2ee(1, List.of("android-v1"), "android-v1", PUB_B, null),
                new CallSignal.E2ee(1, null, "android-v1", PUB_B, true)
        };
        for (CallSignal.E2ee answer : invalidAnswers) {
            assertNull(codec.encodeSignal(CallSignal.control(CallSignal.Type.ACCEPT, "call-1", answer)));
        }
    }

    @Test
    public void e2eeIsRejectedOnEveryFrameTypeExceptInviteAndAccept() {
        CallSignal.E2ee offer = CallSignal.E2ee.invite(1, List.of("android-v1"), PUB_A, false);
        CallSignal.E2ee answer = CallSignal.E2ee.accept(1, "android-v1", PUB_B);
        for (CallSignal.Type type : new CallSignal.Type[] {
                CallSignal.Type.REJECT, CallSignal.Type.CANCEL, CallSignal.Type.END}) {
            assertNull(codec.encodeSignal(CallSignal.control(type, "call-1", offer)));
            assertNull(codec.encodeSignal(CallSignal.control(type, "call-1", answer)));
        }
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.SDP, "call-1", new CallSignal.Sdp("offer", "v=0"), null,
                null, offer)));
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.ICE, "call-1", null,
                new CallSignal.IceCandidate("audio", 0, "candidate:1"), null, answer)));
        // ACCEPT cannot carry mediaType or INVITE-only fields.
        assertNull(codec.encodeSignal(new CallSignal(
                CallSignal.Type.ACCEPT, "call-1", null, null, CallMediaType.AUDIO, answer)));
    }

    @Test
    public void decodedMalformedE2eeIsKeptSoTheManagerCanFailClosed() {
        CallEvent event = codec.decodeEvent(
                "{\"eventType\":\"CALL_ACCEPTED\",\"callId\":\"call-bad\","
                        + "\"payload\":{\"type\":\"ACCEPT\",\"callId\":\"call-bad\","
                        + "\"sdp\":null,\"candidate\":null,"
                        + "\"e2ee\":{\"v\":2,\"mode\":\"hologram-v1\",\"pub\":\"x\"}}}");
        assertNotNull(event);
        CallSignal.E2ee e2ee = event.getSignal().getE2ee();
        assertNotNull(e2ee);
        assertEquals(Integer.valueOf(2), e2ee.getV());
        assertEquals("hologram-v1", e2ee.getMode());
        assertEquals("x", e2ee.getPub());
        assertNull(e2ee.getModes());
        assertNull(e2ee.getRequired());
    }

    private static String flipLastChar(String pub) {
        char last = pub.charAt(pub.length() - 1);
        return pub.substring(0, pub.length() - 1) + (last == 'A' ? 'B' : 'A');
    }

    private static String repeat(char value, int count) {
        StringBuilder result = new StringBuilder(count);
        for (int index = 0; index < count; index++) result.append(value);
        return result.toString();
    }
}
