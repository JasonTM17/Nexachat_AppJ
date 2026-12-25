package com.nexachat.call.media;

import org.junit.Test;
import org.webrtc.PeerConnection;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
public class WebRtcPeerConfigurationTest {
    @Test
    public void gathersCandidatesWhenTheActiveNetworkChanges() {
        PeerConnection.RTCConfiguration configuration = WebRtcMediaEngine.peerConfiguration(null);

        assertEquals(PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY,
                configuration.continualGatheringPolicy);
    }

    @Test
    public void transportSecureConfigurationDoesNotRequireFrameEncryption() {
        PeerConnection.RTCConfiguration configuration = WebRtcMediaEngine.peerConfiguration(null);
        assertNull(configuration.cryptoOptions);

        PeerConnection.RTCConfiguration explicit =
                WebRtcMediaEngine.peerConfiguration(null, false);
        assertNull(explicit.cryptoOptions);
    }

    @Test
    public void e2eeConfigurationEnablesGcmWithoutLegacyFrameEncryptorRequirement() {
        PeerConnection.RTCConfiguration configuration =
                WebRtcMediaEngine.peerConfiguration(null, true);

        assertNotNull(configuration.cryptoOptions);
        assertTrue(configuration.cryptoOptions.getSrtp().getEnableGcmCryptoSuites());
        // stream-webrtc 1.3.10 FrameCryptor uses the FrameTransformer pipeline; the
        // legacy requireFrameEncryption flag would switch video receive to
        // BufferedFrameDecryptor and stall every frame. Fail-closed comes from the
        // mandatory FrameCryptor wiring instead (see FrameCryptorNativeInstrumentedTest).
        assertFalse(configuration.cryptoOptions.getSFrame().getRequireFrameEncryption());
        assertFalse(configuration.cryptoOptions.getSrtp().getEnableAes128Sha1_32CryptoCipher());
        assertEquals(PeerConnection.SdpSemantics.UNIFIED_PLAN, configuration.sdpSemantics);
        assertEquals(PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY,
                configuration.continualGatheringPolicy);
    }
}
