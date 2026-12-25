package com.nexachat.call.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.nexachat.call.core.CallE2ee;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.webrtc.CapturerObserver;
import org.webrtc.CryptoOptions;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.FrameCryptor;
import org.webrtc.FrameCryptorAlgorithm;
import org.webrtc.FrameCryptorFactory;
import org.webrtc.FrameCryptorKeyProvider;
import org.webrtc.IceCandidate;
import org.webrtc.JavaI420Buffer;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

/**
 * Proves the stream-webrtc 1.3.10 native FrameCryptor path on a real device/emulator.
 * Two local PeerConnections exchange synthetic video using the exact configuration of
 * {@link WebRtcMediaEngine}: CryptoOptions GCM enabled, FrameCryptors attached to every
 * RTP sender/receiver ("local"/"remote" per-participant directional keys), and
 * discardFrameWhenCryptorNotReady=true. Positive keys decode frames both ways; wrong or
 * missing keys drop every frame.
 *
 * Note: this dependency wires FrameCryptor through the FrameTransformer pipeline. With
 * CryptoOptions.setRequireFrameEncryption(true) the video receive path uses the legacy
 * BufferedFrameDecryptor instead, which has no decryptor and stashes every frame — so
 * that flag is intentionally not enabled by WebRtcMediaEngine.
 */
@RunWith(AndroidJUnit4.class)
public final class FrameCryptorNativeInstrumentedTest {
    private static final String LOCAL_PARTICIPANT = "local";
    private static final String REMOTE_PARTICIPANT = "remote";
    private static final byte[] SALT = "nexachat-e2ee-v1".getBytes(StandardCharsets.UTF_8);
    private static final int RATCHET_WINDOW_SIZE = 0; // mirrors WebRtcMediaEngine
    private static final int FAILURE_TOLERANCE = 10;  // mirrors WebRtcMediaEngine
    private static final int KEY_RING_SIZE = 16;      // mirrors WebRtcMediaEngine
    // Small synthetic frames keep two-way software VP8 loopback deterministic on
    // CPU-bound emulators; the cryptor path is resolution-independent.
    private static final int WIDTH = 160;
    private static final int HEIGHT = 120;
    private static final int FPS = 10;
    private static final long CONNECT_TIMEOUT_SECONDS = 20L;
    private static final long DECODE_TIMEOUT_MS = 15_000L;
    private static final long NO_FRAME_WINDOW_MS = 5_000L;

    private static Context appContext;
    private static EglBase eglBase;
    private static PeerConnectionFactory factory;

    @BeforeClass
    public static void setUpFactory() {
        appContext = ApplicationProvider.getApplicationContext();
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                .builder(appContext)
                .createInitializationOptions());
        eglBase = EglBase.create();
        factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(
                        eglBase.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(null))
                .createPeerConnectionFactory();
        assertNotNull("PeerConnectionFactory must initialize", factory);
    }

    @AfterClass
    public static void tearDownFactory() {
        if (factory != null) {
            factory.dispose();
            factory = null;
        }
        if (eglBase != null) {
            eglBase.release();
            eglBase = null;
        }
    }

    @Test
    public void keyProviderStoresAndExportsDirectionalKeys() {
        for (int ratchetWindow : new int[] {RATCHET_WINDOW_SIZE, 16}) {
            FrameCryptorKeyProvider provider = FrameCryptorFactory.createFrameCryptorKeyProvider(
                    false, SALT.clone(), ratchetWindow, new byte[0], FAILURE_TOLERANCE,
                    KEY_RING_SIZE, true);
            assertNotNull("key provider window=" + ratchetWindow, provider);
            try {
                byte[] sendKey = new byte[32];
                byte[] receiveKey = new byte[32];
                Arrays.fill(sendKey, (byte) 0x11);
                Arrays.fill(receiveKey, (byte) 0x22);
                assertTrue(provider.setKey(LOCAL_PARTICIPANT, 0, sendKey));
                assertTrue(provider.setKey(REMOTE_PARTICIPANT, 0, receiveKey));
                assertArrayEquals(sendKey, provider.exportKey(LOCAL_PARTICIPANT, 0));
                assertArrayEquals(receiveKey, provider.exportKey(REMOTE_PARTICIPANT, 0));
            } finally {
                provider.dispose();
            }
        }
    }

    @Test
    public void staticNoRatchetConfigRecoversAfterTransientWrongSenderKey() throws Exception {
        assertRecoversAfterTransientWrongSendKey(RATCHET_WINDOW_SIZE, 100, DECODE_TIMEOUT_MS);
    }

    @Test
    public void ratchetWindow16DoesNotDesyncStaticKeysAfterFailedFrames() throws Exception {
        // Each failed frame with window=16 can attempt 16 PBKDF2 ratchet steps, so
        // recovery after the burst is slower than the static no-ratchet config.
        assertRecoversAfterTransientWrongSendKey(16, 100, DECODE_TIMEOUT_MS * 2);
    }

    /**
     * Flips the sender's key to a wrong value for a short burst while the receiver keeps
     * its original directional key, then restores the sender key. If the receiver ratcheted
     * and replaced its stored key on failure, decoding could never resume and exportKey
     * would differ. A high failure tolerance isolates the ratchet behavior from permanent
     * failure so both window=0 and window=16 can be compared directly.
     */
    private static void assertRecoversAfterTransientWrongSendKey(int ratchetWindowSize,
                                                                  int failureTolerance,
                                                                  long recoveryTimeoutMs)
            throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        CallE2ee.Material caller = materials[0];
        CallE2ee.Material callee = materials[1];
        PeerFixture a = new PeerFixture("caller", true);
        PeerFixture b = new PeerFixture("callee", true);
        try {
            a.installKeys(caller.getSendKey(), caller.getReceiveKey(),
                    ratchetWindowSize, failureTolerance);
            b.installKeys(callee.getSendKey(), callee.getReceiveKey(),
                    ratchetWindowSize, failureTolerance);
            a.addVideoSender();
            establishCall(a, b);
            assertConnected(a);
            assertConnected(b);
            assertTrue("initial frames must decode with window=" + ratchetWindowSize
                            + " (" + describe(a, b) + ")",
                    awaitFrames(b, DECODE_TIMEOUT_MS));

            byte[] wrongSend = caller.getSendKey();
            wrongSend[0] ^= 0xFF;
            assertTrue(a.keyProvider.setKey(LOCAL_PARTICIPANT, 0, wrongSend));
            Thread.sleep(600L);
            int afterBadFrames = b.framesReceived.get();
            assertTrue("restoring sender key",
                    a.keyProvider.setKey(LOCAL_PARTICIPANT, 0, caller.getSendKey()));

            long deadline = System.currentTimeMillis() + recoveryTimeoutMs;
            boolean recovered = false;
            while (System.currentTimeMillis() < deadline) {
                if (b.framesReceived.get() >= afterBadFrames + 5) {
                    recovered = true;
                    break;
                }
                Thread.sleep(100L);
            }
            assertTrue("decoding must resume after transient wrong-key frames with window="
                            + ratchetWindowSize + " (" + describe(a, b) + " decodesBeforeRestore="
                            + afterBadFrames + " decodesAfter=" + b.framesReceived.get() + ")",
                    recovered);
            assertArrayEquals("window=" + ratchetWindowSize
                            + " receiver stored key must remain the original receive key",
                    callee.getReceiveKey(), b.keyProvider.exportKey(REMOTE_PARTICIPANT, 0));
            assertArrayEquals("window=" + ratchetWindowSize + " sender key restored",
                    caller.getSendKey(), a.keyProvider.exportKey(LOCAL_PARTICIPANT, 0));
        } finally {
            close(a);
            close(b);
        }
    }

    @Test
    public void ratchetWindow16WrongKeyKeepsDroppingAndRestoresStoredKey() throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        byte[] wrongReceive = materials[0].getSendKey();
        wrongReceive[0] ^= 0x01;
        PeerFixture a = new PeerFixture("caller", true);
        PeerFixture b = new PeerFixture("callee", true);
        try {
            a.installKeys(materials[0].getSendKey(), materials[0].getReceiveKey(),
                    16, FAILURE_TOLERANCE);
            b.installKeys(materials[1].getSendKey(), wrongReceive, 16, FAILURE_TOLERANCE);
            a.addVideoSender();
            establishCall(a, b);
            assertConnected(a);
            assertConnected(b);
            Thread.sleep(NO_FRAME_WINDOW_MS);
            assertEquals("window=16 wrong key must never decode a frame (" + describe(a, b) + ")",
                    0, b.framesReceived.get());
            assertArrayEquals("ratchet attempts must restore the stored receive key",
                    wrongReceive, b.keyProvider.exportKey(REMOTE_PARTICIPANT, 0));
            assertTrue("Callee attached its decryptor", b.cryptorCount() >= 1);
        } finally {
            close(a);
            close(b);
        }
    }

    @Test
    public void twoWayLoopbackWithDirectionalKeysDecodesFramesBothWays() throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        CallE2ee.Material caller = materials[0];
        CallE2ee.Material callee = materials[1];
        PeerFixture a = new PeerFixture("caller", true);
        PeerFixture b = new PeerFixture("callee", true);
        try {
            a.installKeys(caller.getSendKey(), caller.getReceiveKey());
            b.installKeys(callee.getSendKey(), callee.getReceiveKey());
            a.addVideoSender();
            b.addVideoSender();
            establishCall(a, b);

            assertConnected(a);
            assertConnected(b);
            // Two simultaneous synthetic video encoders on a software-rendered
            // emulator can take noticeably longer than a one-way leg under load.
            long twoWayTimeoutMs = DECODE_TIMEOUT_MS * 2;
            assertTrue("Callee must decode frames encrypted with keyAtoB (" + describe(a, b) + ")",
                    awaitFrames(b, twoWayTimeoutMs));
            assertTrue("Caller must decode frames encrypted with keyBtoA (" + describe(a, b) + ")",
                    awaitFrames(a, twoWayTimeoutMs));
            assertTrue("Both peers installed sender and receiver cryptors",
                    a.cryptorCount() >= 2 && b.cryptorCount() >= 2);
            assertEquals("Caller saw a cryptor failure (" + describe(a, b) + ")",
                    0, a.failedCryptorStates.get());
            assertEquals("Callee saw a cryptor failure (" + describe(a, b) + ")",
                    0, b.failedCryptorStates.get());
            assertTrue("Caller cryptor reported OK (" + describe(a, b) + ")",
                    a.okCryptorStates.get() > 0);
            assertTrue("Callee cryptor reported OK (" + describe(a, b) + ")",
                    b.okCryptorStates.get() > 0);
        } finally {
            close(a);
            close(b);
        }
    }

    @Test
    public void oneWayCallerToCalleeDecodesWithStaticNoRatchetConfig() throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        PeerFixture a = new PeerFixture("caller", true);
        PeerFixture b = new PeerFixture("callee", true);
        try {
            a.installKeys(materials[0].getSendKey(), materials[0].getReceiveKey());
            b.installKeys(materials[1].getSendKey(), materials[1].getReceiveKey());
            a.addVideoSender();
            establishCall(a, b);
            assertConnected(a);
            assertConnected(b);
            assertTrue("One-way callee must decode frames (" + describe(a, b) + ")",
                    awaitFrames(b, DECODE_TIMEOUT_MS));
            assertTrue("Callee attached its decryptor", b.cryptorCount() >= 1);
        } finally {
            close(a);
            close(b);
        }
    }

    @Test
    public void plainLoopbackWithoutE2eeDeliversFrames() throws Exception {
        PeerFixture a = new PeerFixture("plain-a", false);
        PeerFixture b = new PeerFixture("plain-b", false);
        try {
            a.addVideoSender();
            b.addVideoSender();
            establishCall(a, b);

            assertConnected(a);
            assertConnected(b);
            assertTrue("Plain callee must decode frames (" + describe(a, b) + ")",
                    awaitFrames(b, DECODE_TIMEOUT_MS));
            assertTrue("Plain caller must decode frames (" + describe(a, b) + ")",
                    awaitFrames(a, DECODE_TIMEOUT_MS));
        } finally {
            close(a);
            close(b);
        }
    }

    @Test
    public void wrongReceiveKeyDropsEveryFrame() throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        byte[] wrongReceive = materials[0].getSendKey();
        wrongReceive[0] ^= 0x01;
        assertNoFramesDecodedWithReceiverKey(materials[1].getSendKey(), wrongReceive);
    }

    @Test
    public void missingReceiveKeyDropsEveryFrame() throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        // Callee installs only its own send key; the receiver cryptor has no key for "remote".
        assertNoFramesDecodedWithReceiverKey(materials[1].getSendKey(), null);
    }

    private static void assertNoFramesDecodedWithReceiverKey(byte[] receiverLocalKey,
                                                             byte[] receiverRemoteKey) throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        PeerFixture a = new PeerFixture("caller", true);
        PeerFixture b = new PeerFixture("callee", true);
        try {
            a.installKeys(materials[0].getSendKey(), materials[0].getReceiveKey());
            b.installKeys(receiverLocalKey, receiverRemoteKey);
            a.addVideoSender();
            establishCall(a, b);

            assertConnected(a);
            assertConnected(b);
            Thread.sleep(NO_FRAME_WINDOW_MS);
            assertEquals("Frames must never decode without the matching receive key ("
                            + describe(a, b) + ")",
                    0, b.framesReceived.get());
            assertTrue("Callee attached its decryptor", b.cryptorCount() >= 1);
            assertTrue("Caller attached its encryptor", a.cryptorCount() >= 1);
        } finally {
            close(a);
            close(b);
        }
    }

    @Test
    public void missingSendKeyDropsEveryFrame() throws Exception {
        CallE2ee.Material[] materials = createMaterials();
        PeerFixture a = new PeerFixture("caller", true);
        PeerFixture b = new PeerFixture("callee", true);
        try {
            // Caller installs only its receive key; its sender cryptor has no "local" key.
            a.installKeys(null, materials[0].getReceiveKey());
            b.installKeys(materials[1].getSendKey(), materials[1].getReceiveKey());
            a.addVideoSender();
            establishCall(a, b);

            assertConnected(a);
            assertConnected(b);
            Thread.sleep(NO_FRAME_WINDOW_MS);
            assertEquals("Frames must never leave a sender cryptor without its send key ("
                            + describe(a, b) + ")",
                    0, b.framesReceived.get());
            assertTrue("Caller attached its encryptor", a.cryptorCount() >= 1);
            assertTrue("Callee attached its decryptor", b.cryptorCount() >= 1);
        } finally {
            close(a);
            close(b);
        }
    }

    /** Derives one caller/callee material pair through the production CallE2ee flow. */
    private static CallE2ee.Material[] createMaterials() throws Exception {
        CallE2ee.CallerInvite invite =
                CallE2ee.prepareCallerInvite("conversation-e2ee-it", "call-e2ee-it");
        CallE2ee.Accepter accepter =
                CallE2ee.prepareAccepter("conversation-e2ee-it", "call-e2ee-it", invite.getOffer());
        CallE2ee.Material caller = CallE2ee.completeCaller(
                invite, "conversation-e2ee-it", "call-e2ee-it", accepter.getAnswer());
        CallE2ee.Material callee = accepter.getMaterial();
        assertArrayEquals("Caller send key must equal callee receive key",
                caller.getSendKey(), callee.getReceiveKey());
        assertArrayEquals("Caller receive key must equal callee send key",
                caller.getReceiveKey(), callee.getSendKey());
        assertEquals(caller.getCode(), callee.getCode());
        return new CallE2ee.Material[] {caller, callee};
    }

    private static void establishCall(PeerFixture caller, PeerFixture callee) throws Exception {
        caller.connectTo(callee);
        SessionDescription offer = createLocalDescription(caller, true);
        setRemoteDescription(callee, offer);
        SessionDescription answer = createLocalDescription(callee, false);
        setRemoteDescription(caller, answer);
    }

    private static SessionDescription createLocalDescription(PeerFixture peer, boolean offer)
            throws Exception {
        CountDownLatch created = new CountDownLatch(1);
        AtomicReference<String> failure = new AtomicReference<>();
        SdpObserver createObserver = new SdpObserver() {
            @Override public void onCreateSuccess(SessionDescription description) {
                peer.pc.setLocalDescription(new SdpObserver() {
                    @Override public void onCreateSuccess(SessionDescription ignored) { }
                    @Override public void onSetSuccess() { created.countDown(); }
                    @Override public void onCreateFailure(String error) { fail(error); }
                    @Override public void onSetFailure(String error) { fail(error); }
                    private void fail(String error) {
                        failure.set(error);
                        created.countDown();
                    }
                }, description);
            }

            @Override public void onSetSuccess() { }
            @Override public void onCreateFailure(String error) {
                failure.set(error);
                created.countDown();
            }
            @Override public void onSetFailure(String error) {
                failure.set(error);
                created.countDown();
            }
        };
        MediaConstraints constraints = new MediaConstraints();
        if (offer) peer.pc.createOffer(createObserver, constraints);
        else peer.pc.createAnswer(createObserver, constraints);
        assertTrue(peer.name + " local description timed out", created.await(10, TimeUnit.SECONDS));
        assertNull(peer.name + " local description failed: " + failure.get(), failure.get());
        SessionDescription local = peer.pc.getLocalDescription();
        assertNotNull(peer.name + " local description missing", local);
        return local;
    }

    private static void setRemoteDescription(PeerFixture peer, SessionDescription description)
            throws Exception {
        CountDownLatch applied = new CountDownLatch(1);
        AtomicReference<String> failure = new AtomicReference<>();
        peer.pc.setRemoteDescription(new SdpObserver() {
            @Override public void onCreateSuccess(SessionDescription ignored) { }
            @Override public void onSetSuccess() {
                peer.markRemoteDescriptionSet();
                applied.countDown();
            }
            @Override public void onCreateFailure(String error) {
                failure.set(error);
                applied.countDown();
            }
            @Override public void onSetFailure(String error) {
                failure.set(error);
                applied.countDown();
            }
        }, description);
        assertTrue(peer.name + " remote description timed out",
                applied.await(10, TimeUnit.SECONDS));
        assertNull(peer.name + " remote description failed: " + failure.get(), failure.get());
    }

    private static void assertConnected(PeerFixture peer) throws InterruptedException {
        assertTrue(peer.name + " ICE never connected; state=" + peer.pc.iceConnectionState(),
                peer.connected.await(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }

    private static boolean awaitFrames(PeerFixture peer, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (peer.framesReceived.get() > 0) return true;
            Thread.sleep(100L);
        }
        return peer.framesReceived.get() > 0;
    }

    private static String describe(PeerFixture a, PeerFixture b) {
        return "A[" + a.describe() + "] B[" + b.describe() + "]";
    }

    private static void close(PeerFixture peer) {
        if (peer == null) return;
        if (peer.capturer != null) {
            try {
                peer.capturer.stopCapture();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        for (FrameCryptor cryptor : peer.cryptors) {
            try {
                cryptor.dispose();
            } catch (RuntimeException ignored) { }
        }
        peer.cryptors.clear();
        if (peer.pc != null) {
            try {
                peer.pc.close();
                peer.pc.dispose();
            } catch (RuntimeException ignored) { }
        }
        if (peer.localTrack != null) peer.localTrack.dispose();
        if (peer.source != null) peer.source.dispose();
        if (peer.capturer != null) peer.capturer.dispose();
        if (peer.keyProvider != null) {
            try {
                peer.keyProvider.dispose();
            } catch (RuntimeException ignored) { }
        }
    }

    /** One local PeerConnection with the same cryptor wiring as WebRtcMediaEngine. */
    private static final class PeerFixture implements PeerConnection.Observer {
        final String name;
        final PeerConnection pc;
        final boolean e2ee;
        final CountDownLatch connected = new CountDownLatch(1);
        final Object iceLock = new Object();
        final List<IceCandidate> pendingRemoteIce = new ArrayList<>();
        final AtomicInteger localCandidates = new AtomicInteger();
        final AtomicInteger framesReceived = new AtomicInteger();
        final AtomicInteger failedCryptorStates = new AtomicInteger();
        final AtomicInteger okCryptorStates = new AtomicInteger();
        final AtomicReference<String> lastCryptorState = new AtomicReference<>("none");
        final List<FrameCryptor> cryptors = new ArrayList<>();
        final Set<String> receiverCryptorIds = new HashSet<>();
        final VideoSink sink = frame -> framesReceived.incrementAndGet();
        FrameCryptorKeyProvider keyProvider;
        SyntheticVideoCapturer capturer;
        VideoSource source;
        VideoTrack localTrack;
        volatile boolean sawRemoteTrack;
        volatile boolean remoteDescriptionSet;
        volatile PeerFixture remotePeer;

        PeerFixture(String name, boolean e2ee) {
            this.name = name;
            this.e2ee = e2ee;
            PeerConnection.RTCConfiguration configuration =
                    new PeerConnection.RTCConfiguration(Collections.emptyList());
            configuration.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            configuration.continualGatheringPolicy =
                    PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY;
            if (e2ee) {
                // Mirrors WebRtcMediaEngine.peerConfiguration(iceConfig, true).
                configuration.cryptoOptions = CryptoOptions.builder()
                        .setEnableGcmCryptoSuites(true)
                        .setRequireFrameEncryption(false)
                        .createCryptoOptions();
            }
            pc = factory.createPeerConnection(configuration, this);
            assertNotNull(name + " PeerConnection", pc);
        }

        void connectTo(PeerFixture other) {
            remotePeer = other;
            other.remotePeer = this;
        }

        void markRemoteDescriptionSet() {
            synchronized (iceLock) {
                remoteDescriptionSet = true;
                List<IceCandidate> buffered = new ArrayList<>(pendingRemoteIce);
                pendingRemoteIce.clear();
                for (IceCandidate candidate : buffered) pc.addIceCandidate(candidate);
            }
        }

        void addRemoteIce(IceCandidate candidate) {
            if (candidate == null) return;
            synchronized (iceLock) {
                if (!remoteDescriptionSet) {
                    pendingRemoteIce.add(candidate);
                    return;
                }
            }
            pc.addIceCandidate(candidate);
        }

        /** Installs a provider with production parameters (window 0, tolerance 10). */
        void installKeys(byte[] localKey, byte[] remoteKey) {
            installKeys(localKey, remoteKey, RATCHET_WINDOW_SIZE, FAILURE_TOLERANCE);
        }

        /** Installs a key provider with the given directional keys; null leaves that slot empty. */
        void installKeys(byte[] localKey, byte[] remoteKey,
                         int ratchetWindowSize, int failureTolerance) {
            keyProvider = FrameCryptorFactory.createFrameCryptorKeyProvider(
                    false, SALT.clone(), ratchetWindowSize, new byte[0], failureTolerance,
                    KEY_RING_SIZE, true);
            assertNotNull(name + " key provider (window=" + ratchetWindowSize + ")", keyProvider);
            if (localKey != null) {
                assertTrue(name + " local key", keyProvider.setKey(LOCAL_PARTICIPANT, 0, localKey));
            }
            if (remoteKey != null) {
                assertTrue(name + " remote key", keyProvider.setKey(REMOTE_PARTICIPANT, 0, remoteKey));
            }
        }

        void addVideoSender() {
            capturer = new SyntheticVideoCapturer();
            source = factory.createVideoSource(false);
            capturer.initialize(null, appContext, source.getCapturerObserver());
            localTrack = factory.createVideoTrack("video-" + name, source);
            RtpSender sender = pc.addTrack(localTrack, Collections.singletonList("stream-" + name));
            assertNotNull(name + " video sender", sender);
            if (e2ee) {
                FrameCryptor cryptor = FrameCryptorFactory.createFrameCryptorForRtpSender(
                        factory, sender, LOCAL_PARTICIPANT, FrameCryptorAlgorithm.AES_GCM, keyProvider);
                assertNotNull(name + " sender cryptor", cryptor);
                configure(cryptor);
                cryptors.add(cryptor);
            }
            try {
                capturer.startCapture(WIDTH, HEIGHT, FPS);
            } catch (RuntimeException failure) {
                throw new AssertionError(name + " synthetic capture failed", failure);
            }
        }

        private void configure(FrameCryptor cryptor) {
            cryptor.setObserver((participantId, state) -> {
                lastCryptorState.set(participantId + ":" + state);
                if (state == FrameCryptor.FrameCryptionState.ENCRYPTIONFAILED
                        || state == FrameCryptor.FrameCryptionState.DECRYPTIONFAILED
                        || state == FrameCryptor.FrameCryptionState.MISSINGKEY
                        || state == FrameCryptor.FrameCryptionState.INTERNALERROR) {
                    failedCryptorStates.incrementAndGet();
                } else if (state == FrameCryptor.FrameCryptionState.OK) {
                    okCryptorStates.incrementAndGet();
                }
            });
            cryptor.setEnabled(true);
        }

        int cryptorCount() {
            synchronized (cryptors) {
                return cryptors.size();
            }
        }

        String describe() {
            return "frames=" + framesReceived.get()
                    + " cryptors=" + cryptorCount()
                    + " failedStates=" + failedCryptorStates.get()
                    + " okStates=" + okCryptorStates.get()
                    + " lastState=" + lastCryptorState.get()
                    + " track=" + sawRemoteTrack
                    + " candidates=" + localCandidates.get()
                    + " ice=" + pc.iceConnectionState();
        }

        @Override public void onTrack(RtpTransceiver transceiver) {
            if (transceiver == null || transceiver.getReceiver() == null) return;
            RtpReceiver receiver = transceiver.getReceiver();
            if (e2ee) {
                String id = receiver.id();
                synchronized (cryptors) {
                    if (!receiverCryptorIds.contains(id)) {
                        FrameCryptor cryptor = FrameCryptorFactory.createFrameCryptorForRtpReceiver(
                                factory, receiver, REMOTE_PARTICIPANT,
                                FrameCryptorAlgorithm.AES_GCM, keyProvider);
                        assertNotNull(name + " receiver cryptor", cryptor);
                        configure(cryptor);
                        receiverCryptorIds.add(id);
                        cryptors.add(cryptor);
                    }
                }
            }
            MediaStreamTrack track = receiver.track();
            if (track instanceof VideoTrack videoTrack) {
                videoTrack.setEnabled(true);
                if (!sawRemoteTrack) {
                    sawRemoteTrack = true;
                    videoTrack.addSink(sink);
                }
            }
        }

        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            if (state == PeerConnection.IceConnectionState.CONNECTED
                    || state == PeerConnection.IceConnectionState.COMPLETED) {
                connected.countDown();
            }
        }

        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) { }
        @Override public void onSignalingChange(PeerConnection.SignalingState state) { }
        @Override public void onIceConnectionReceivingChange(boolean receiving) { }
        @Override public void onIceCandidate(IceCandidate candidate) {
            localCandidates.incrementAndGet();
            PeerFixture target = remotePeer;
            if (target != null) target.addRemoteIce(candidate);
        }
        @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) { }
        @Override public void onAddStream(org.webrtc.MediaStream stream) { }
        @Override public void onRemoveStream(org.webrtc.MediaStream stream) { }
        @Override public void onDataChannel(org.webrtc.DataChannel dataChannel) { }
        @Override public void onRenegotiationNeeded() { }
    }

    /** Deterministic synthetic camera feeding I420 frames without EGL or camera hardware. */
    private static final class SyntheticVideoCapturer implements VideoCapturer {
        private CapturerObserver observer;
        private Thread thread;
        private volatile boolean running;

        @Override public void initialize(SurfaceTextureHelper helper, Context context,
                                        CapturerObserver capturerObserver) {
            observer = capturerObserver;
        }

        @Override public void startCapture(int width, int height, int fps) {
            running = true;
            observer.onCapturerStarted(true);
            thread = new Thread(() -> {
                long intervalMs = Math.max(10L, 1000L / Math.max(1, fps));
                while (running) {
                    VideoFrame.I420Buffer buffer = JavaI420Buffer.allocate(width, height);
                    fill(buffer.getDataY(), (byte) 0x50);
                    fill(buffer.getDataU(), (byte) 0x80);
                    fill(buffer.getDataV(), (byte) 0x80);
                    VideoFrame frame = new VideoFrame(buffer, 0, System.nanoTime());
                    try {
                        observer.onFrameCaptured(frame);
                    } finally {
                        frame.release();
                    }
                    try {
                        Thread.sleep(intervalMs);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }, "synthetic-capturer");
            thread.setDaemon(true);
            thread.start();
        }

        private static void fill(ByteBuffer buffer, byte value) {
            for (int index = 0; index < buffer.capacity(); index++) buffer.put(index, value);
        }

        @Override public void stopCapture() throws InterruptedException {
            running = false;
            Thread active = thread;
            thread = null;
            if (active != null) active.join(1000L);
            if (observer != null) observer.onCapturerStopped();
        }

        @Override public void changeCaptureFormat(int width, int height, int fps) { }

        @Override public void dispose() {
            running = false;
        }

        @Override public boolean isScreencast() {
            return false;
        }
    }
}
